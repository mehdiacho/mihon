package eu.kanade.tachiyomi.ui.reader.ebook

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import mihon.core.ebook.HtmlSanitizer
import mihon.core.ebook.PdfLocator
import mihon.core.ebook.PdfRect
import java.io.ByteArrayInputStream
import kotlin.math.abs

data class PdfWordToken(
    val index: Int,
    val text: String,
    val rect: PdfRect,
)

data class PdfPageTextLayout(
    val pageIndex: Int,
    val words: List<PdfWordToken>,
    val fullNormalizedText: String,
)

object EbookPdfTextHelper {

    fun extractPageWordLayout(pdfBytes: ByteArray, pageIndex: Int): PdfPageTextLayout {
        val pd = PDDocument.load(ByteArrayInputStream(pdfBytes))
        pd.use { doc ->
            if (doc.isEncrypted || pageIndex !in 0 until doc.numberOfPages) {
                return PdfPageTextLayout(pageIndex, emptyList(), "")
            }
            val pdPage = doc.getPage(pageIndex)
            val box = pdPage.cropBox ?: pdPage.mediaBox
            val pageW = box.width.toDouble().coerceAtLeast(1.0)
            val pageH = box.height.toDouble().coerceAtLeast(1.0)

            val tokens = ArrayList<PdfWordToken>()
            val currentWord = StringBuilder()
            var curMinX = 1.0
            var curMinY = 1.0
            var curMaxX = 0.0
            var curMaxY = 0.0

            fun flushWord() {
                val wText = HtmlSanitizer.collapseAsciiWhitespace(currentWord.toString())
                if (wText.isNotEmpty() && curMaxX > curMinX && curMaxY > curMinY) {
                    tokens.add(
                        PdfWordToken(
                            index = tokens.size,
                            text = wText,
                            rect = PdfRect(
                                x = curMinX.coerceIn(0.0, 1.0),
                                y = curMinY.coerceIn(0.0, 1.0),
                                w = (curMaxX - curMinX).coerceIn(0.0, 1.0 - curMinX.coerceIn(0.0, 1.0)),
                                h = (curMaxY - curMinY).coerceIn(0.005, 1.0 - curMinY.coerceIn(0.0, 1.0)),
                            ),
                        ),
                    )
                }
                currentWord.clear()
                curMinX = 1.0
                curMinY = 1.0
                curMaxX = 0.0
                curMaxY = 0.0
            }

            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String, textPositions: List<TextPosition>) {
                    for (tp in textPositions) {
                        val u = tp.unicode
                        if (u.isNullOrEmpty()) continue
                        val nx = (tp.xDirAdj / pageW).coerceIn(0.0, 1.0)
                        val nyTop = ((tp.yDirAdj - tp.heightDir) / pageH).coerceIn(0.0, 1.0)
                        val nw = (tp.widthDirAdj / pageW).coerceIn(0.0, 1.0 - nx)
                        val nh = (tp.heightDir / pageH).coerceIn(0.005, 1.0 - nyTop)

                        for (ch in u) {
                            if (ch.isWhitespace()) {
                                flushWord()
                            } else {
                                currentWord.append(ch)
                                curMinX = minOf(curMinX, nx)
                                curMinY = minOf(curMinY, nyTop)
                                curMaxX = maxOf(curMaxX, nx + nw)
                                curMaxY = maxOf(curMaxY, nyTop + nh)
                            }
                        }
                    }
                    flushWord()
                }
            }
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.getText(doc)
            flushWord()

            val fullNorm = tokens.joinToString(" ") { it.text }
            return PdfPageTextLayout(
                pageIndex = pageIndex,
                words = tokens,
                fullNormalizedText = fullNorm,
            )
        }
    }

    fun findWordAt(layout: PdfPageTextLayout, normX: Double, normY: Double): PdfWordToken? {
        if (layout.words.isEmpty()) return null
        val exact = layout.words.firstOrNull { w ->
            val r = w.rect
            normX >= r.x - 0.015 && normX <= r.x + r.w + 0.015 &&
                normY >= r.y - 0.015 && normY <= r.y + r.h + 0.015
        }
        if (exact != null) return exact

        // Fallback to nearest word on same visual line if close enough.
        return layout.words
            .filter { abs((it.rect.y + it.rect.h * 0.5) - normY) < 0.045 }
            .minByOrNull { w ->
                val cx = w.rect.x + w.rect.w * 0.5
                val cy = w.rect.y + w.rect.h * 0.5
                (cx - normX) * (cx - normX) + (cy - normY) * (cy - normY)
            }
    }

    fun buildLocatorFromWordRange(
        layout: PdfPageTextLayout,
        startWordIndex: Int,
        endWordIndex: Int,
    ): PdfLocator? {
        if (layout.words.isEmpty()) return null
        val lo = minOf(startWordIndex, endWordIndex).coerceIn(0, layout.words.lastIndex)
        val hi = maxOf(startWordIndex, endWordIndex).coerceIn(lo, layout.words.lastIndex)
        val slice = layout.words.subList(lo, hi + 1)
        val quote = slice.joinToString(" ") { it.text }
        if (quote.isBlank()) return null

        val prefixWords = layout.words.subList(0, lo).joinToString(" ") { it.text }
        val suffixWords = if (hi + 1 < layout.words.size) {
            layout.words.subList(hi + 1, layout.words.size).joinToString(" ") { it.text }
        } else {
            ""
        }
        val prefix = if (prefixWords.length > 24) prefixWords.takeLast(24) else prefixWords
        val suffix = if (suffixWords.length > 24) suffixWords.take(24) else suffixWords

        val rects = mergeLineRects(slice.map { it.rect })
        val occ = countOccurrencesBefore(layout.fullNormalizedText, quote, prefixWords.length)
        return PdfLocator(
            page = layout.pageIndex,
            quote = quote,
            prefix = prefix,
            suffix = suffix,
            occ = occ,
            rects = rects,
        )
    }

    private fun countOccurrencesBefore(fullText: String, quote: String, charPos: Int): Int {
        if (quote.isEmpty() || charPos <= 0) return 0
        val needle = quote.lowercase()
        val hay = fullText.lowercase()
        var occ = 0
        var cursor = 0
        while (cursor < charPos) {
            val idx = hay.indexOf(needle, cursor)
            if (idx < 0 || idx >= charPos) break
            occ++
            cursor = idx + needle.length.coerceAtLeast(1)
        }
        return occ
    }

    fun mergeLineRects(rects: List<PdfRect>): List<PdfRect> {
        if (rects.isEmpty()) return emptyList()
        val merged = ArrayList<PdfRect>()
        var current = rects[0]
        for (i in 1 until rects.size) {
            val next = rects[i]
            if (abs(next.y - current.y) < 0.015) {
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
}
