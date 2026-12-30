package mihon.core.ebook

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

object PdfParser {

    private val initialized = AtomicBoolean(false)

    fun init(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    fun parse(bytes: ByteArray, fallbackTitle: String? = null): EbookDocument {
        if (bytes.size.toLong() > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "PDF exceeds maximum size (${bytes.size} > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }

        val doc = try {
            PDDocument.load(ByteArrayInputStream(bytes))
        } catch (e: InvalidPasswordException) {
            throw EbookException.DrmProtectedException(e)
        } catch (e: Exception) {
            if (e.message?.contains("encrypt", ignoreCase = true) == true ||
                e.message?.contains("password", ignoreCase = true) == true
            ) {
                throw EbookException.DrmProtectedException(e)
            }
            throw EbookException.InvalidFormatException("Failed to parse PDF: ${e.message}", e)
        }

        doc.use { pd ->
            if (pd.isEncrypted || pd.document.trailer.getDictionaryObject(COSName.ENCRYPT) != null) {
                throw EbookException.DrmProtectedException()
            }
            val pageCount = pd.numberOfPages
            if (pageCount > EbookLimits.MAX_SPINE_ITEMS) {
                throw EbookException.InvalidFormatException(
                    "PDF page count $pageCount exceeds maximum ${EbookLimits.MAX_SPINE_ITEMS}",
                )
            }

            val info = pd.documentInformation
            val title = info?.title?.let(HtmlSanitizer::collapseAsciiWhitespace)?.takeIf { it.isNotEmpty() }
                ?: fallbackTitle
            val author = info?.author?.let(HtmlSanitizer::collapseAsciiWhitespace)?.takeIf { it.isNotEmpty() }
            val subject = info?.subject?.let(HtmlSanitizer::collapseAsciiWhitespace)?.takeIf { it.isNotEmpty() }

            val toc = extractOutlines(pd)
            val tocTitleByPage = HashMap<Int, String>()
            collectTocTitles(toc, tocTitleByPage)

            val stripper = PDFTextStripper()
            val chapters = ArrayList<BookChapter>(pageCount)
            for (pageIdx in 0 until pageCount) {
                stripper.startPage = pageIdx + 1
                stripper.endPage = pageIdx + 1
                val raw = stripper.getText(pd).orEmpty()
                val cleanLines = raw.replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .split('\n')
                    .map(HtmlSanitizer::collapseAsciiWhitespace)
                    .filter { it.isNotEmpty() }
                val html = if (cleanLines.isEmpty()) {
                    "<p></p>"
                } else {
                    cleanLines.joinToString("") { "<p>${HtmlSanitizer.escapeHtmlText(it)}</p>" }
                }
                val plain = HtmlSanitizer.collapseAsciiWhitespace(cleanLines.joinToString(" "))
                val chTitle = tocTitleByPage[pageIdx] ?: "Page ${pageIdx + 1}"
                chapters.add(BookChapter(pageIdx, chTitle, html, plain))
            }

            return EbookDocument(
                metadata = EbookMetadata(
                    title = title,
                    author = author,
                    description = null,
                    subjects = listOfNotNull(subject),
                    format = EbookFormat.PDF,
                    pageCount = pageCount,
                ),
                toc = toc,
                chapters = chapters,
                resources = emptyMap(),
            )
        }
    }

    /**
     * Find [0..1] normalized bounding rects (top-left origin) on [pageIndex] for [query].
     */
    fun findTextLocators(bytes: ByteArray, pageIndex: Int, query: String): List<PdfLocator> {
        val needle = HtmlSanitizer.collapseAsciiWhitespace(query)
        if (needle.isEmpty()) return emptyList()

        val pd = try {
            PDDocument.load(ByteArrayInputStream(bytes))
        } catch (e: InvalidPasswordException) {
            throw EbookException.DrmProtectedException(e)
        }
        pd.use { doc ->
            if (doc.isEncrypted) throw EbookException.DrmProtectedException()
            if (pageIndex !in 0 until doc.numberOfPages) return emptyList()

            val pdPage = doc.getPage(pageIndex)
            val box = pdPage.cropBox ?: pdPage.mediaBox
            val pageW = box.width.toDouble().coerceAtLeast(1.0)
            val pageH = box.height.toDouble().coerceAtLeast(1.0)

            val positionedChars = ArrayList<Pair<Char, PdfRect>>()
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String, textPositions: List<TextPosition>) {
                    for (tp in textPositions) {
                        val u = tp.unicode
                        if (u.isNullOrEmpty()) continue
                        val nx = (tp.xDirAdj / pageW).coerceIn(0.0, 1.0)
                        val nyTop = ((tp.yDirAdj - tp.heightDir) / pageH).coerceIn(0.0, 1.0)
                        val nw = (tp.widthDirAdj / pageW).coerceIn(0.0, 1.0 - nx)
                        val nh = (tp.heightDir / pageH).coerceIn(0.005, 1.0 - nyTop)
                        val rect = PdfRect(nx, nyTop, nw, nh)
                        for (ch in u) {
                            positionedChars.add(ch to rect)
                        }
                    }
                    positionedChars.add(' ' to PdfRect(0.0, 0.0, 0.0, 0.0))
                }
            }
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.getText(doc)

            // Build normalized text while preserving index mapping into positionedChars.
            val normText = StringBuilder()
            val normToOrig = ArrayList<Int>()
            var inWs = true
            positionedChars.forEachIndexed { origIdx, (ch, _) ->
                if (ch.isWhitespace()) {
                    if (!inWs) {
                        normText.append(' ')
                        normToOrig.add(origIdx)
                        inWs = true
                    }
                } else {
                    normText.append(ch)
                    normToOrig.add(origIdx)
                    inWs = false
                }
            }
            val fullStr = normText.toString().trimEnd()
            val lowerFull = fullStr.lowercase()
            val lowerNeedle = needle.lowercase()

            val results = ArrayList<PdfLocator>()
            var cursor = 0
            var occ = 0
            while (true) {
                val matchIdx = lowerFull.indexOf(lowerNeedle, cursor)
                if (matchIdx < 0) break
                val matchEnd = matchIdx + lowerNeedle.length
                val rects = mergeLineRects(
                    (matchIdx until matchEnd).mapNotNull { i ->
                        val orig = normToOrig.getOrNull(i) ?: return@mapNotNull null
                        val (ch, rect) = positionedChars.getOrNull(orig) ?: return@mapNotNull null
                        if (ch.isWhitespace() || rect.w <= 0.0) null else rect
                    },
                )
                val prefixStart = (matchIdx - 24).coerceAtLeast(0)
                val suffixEnd = (matchEnd + 24).coerceAtMost(fullStr.length)
                results.add(
                    PdfLocator(
                        page = pageIndex,
                        quote = fullStr.substring(matchIdx, matchEnd),
                        prefix = fullStr.substring(prefixStart, matchIdx),
                        suffix = fullStr.substring(matchEnd, suffixEnd),
                        occ = occ,
                        rects = rects,
                    ),
                )
                occ++
                cursor = matchEnd.coerceAtLeast(cursor + 1)
            }
            return results
        }
    }

    private fun mergeLineRects(rects: List<PdfRect>): List<PdfRect> {
        if (rects.isEmpty()) return emptyList()
        val merged = ArrayList<PdfRect>()
        var current = rects[0]
        for (i in 1 until rects.size) {
            val next = rects[i]
            if (kotlin.math.abs(next.y - current.y) < 0.015) {
                val minX = minOf(current.x, next.x)
                val minY = minOf(current.y, next.y)
                val maxX = maxOf(current.x + current.w, next.x + next.w)
                val maxY = maxOf(current.y + current.h, next.y + next.h)
                current = PdfRect(minX, minY, maxX - minX, maxY - minY)
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    private fun extractOutlines(pd: PDDocument): List<TocEntry> {
        val outline = pd.documentCatalog?.documentOutline ?: return emptyList()
        return readOutlineSiblings(pd, outline.firstChild, HashSet(), 0)
    }

    private fun readOutlineSiblings(
        pd: PDDocument,
        first: PDOutlineItem?,
        visited: MutableSet<PDOutlineItem>,
        depth: Int,
    ): List<TocEntry> {
        if (depth > 16 || first == null) return emptyList()
        val out = ArrayList<TocEntry>()
        var current: PDOutlineItem? = first
        var guard = 0
        while (current != null && guard < 2048) {
            if (!visited.add(current)) break
            val title = current.title?.let(HtmlSanitizer::collapseAsciiWhitespace).orEmpty()
            val pageIdx = runCatching {
                current.findDestinationPage(pd)?.let { pd.pages.indexOf(it) }?.takeIf { it >= 0 }
            }.getOrNull()
            val children = readOutlineSiblings(pd, current.firstChild, visited, depth + 1)
            if (title.isNotEmpty() || children.isNotEmpty()) {
                out.add(TocEntry(title, pageIdx, null, children))
            }
            current = current.nextSibling
            guard++
        }
        return out
    }

    private fun collectTocTitles(entries: List<TocEntry>, out: MutableMap<Int, String>) {
        for (entry in entries) {
            val idx = entry.spineIndex
            if (idx != null && entry.title.isNotEmpty()) {
                out.putIfAbsent(idx, entry.title)
            }
            collectTocTitles(entry.children, out)
        }
    }
}

/**
 * Thread-safe Android [PdfRenderer] wrapper enforcing max 1 open [PdfRenderer.Page] at a time
 * and capping rendered bitmap dimensions at [MAX_EDGE_PX].
 */
class PdfPageRenderer(file: File) : Closeable {
    companion object {
        const val MAX_EDGE_PX = 2048
    }

    private val mutex = Mutex()
    private val pfd: ParcelFileDescriptor
    private val renderer: PdfRenderer

    init {
        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
        } catch (e: SecurityException) {
            throw EbookException.DrmProtectedException(e)
        }
    }

    val pageCount: Int
        get() = renderer.pageCount

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap = mutex.withLock {
        renderer.openPage(pageIndex).use { page ->
            val srcW = page.width.coerceAtLeast(1)
            val srcH = page.height.coerceAtLeast(1)
            val desiredW = targetWidthPx.coerceIn(1, MAX_EDGE_PX)
            val scale = desiredW.toFloat() / srcW.toFloat()
            var outW = desiredW
            var outH = (srcH * scale).roundToInt().coerceAtLeast(1)
            if (outH > MAX_EDGE_PX) {
                val clampScale = MAX_EDGE_PX.toFloat() / outH.toFloat()
                outH = MAX_EDGE_PX
                outW = (outW * clampScale).roundToInt().coerceAtLeast(1)
            }
            val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }
}
