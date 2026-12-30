package mihon.core.ebook

import java.nio.charset.Charset

object TxtParser {

    private const val AUTO_CHUNK_CHARS = 12_000

    fun parse(bytes: ByteArray, fallbackTitle: String? = null): EbookDocument {
        if (bytes.size.toLong() > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "TXT exceeds maximum size (${bytes.size} > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }

        val text = decodeTextWithBom(bytes)
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')

        val firstHeadingIdx = lines.indexOfFirst { isChapterHeading(it.trim()) }
        var headerTitle: String? = null
        var headerAuthor: String? = null

        if (firstHeadingIdx > 0) {
            val preamble = lines.subList(0, firstHeadingIdx)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            preamble.firstOrNull()?.let { first ->
                if (first.length <= 140) headerTitle = first
            }
            preamble.getOrNull(1)?.let { second ->
                val lower = second.lowercase()
                if (lower.startsWith("by ")) {
                    val a = second.substring(3).trim()
                    if (a.isNotEmpty()) headerAuthor = a
                }
            }
        }

        val chapters = ArrayList<BookChapter>()
        val toc = ArrayList<TocEntry>()

        if (firstHeadingIdx >= 0) {
            var currentTitle: String? = null
            val currentLines = ArrayList<String>()

            for (line in lines) {
                val trimmed = line.trim()
                if (isChapterHeading(trimmed)) {
                    if (currentTitle != null) {
                        pushChapter(chapters, toc, currentTitle, currentLines)
                        currentLines.clear()
                    } else if (currentLines.isNotEmpty()) {
                        val hasBody = currentLines.any { l ->
                            val t = l.trim()
                            t.isNotEmpty() &&
                                t != headerTitle &&
                                !t.equals("by ${headerAuthor.orEmpty()}", ignoreCase = true)
                        }
                        if (hasBody) {
                            pushChapter(chapters, toc, "Front Matter", currentLines)
                        }
                        currentLines.clear()
                    }
                    currentTitle = trimmed
                } else {
                    currentLines.add(line)
                }
            }
            if (currentTitle != null) {
                pushChapter(chapters, toc, currentTitle, currentLines)
            }
        } else {
            val paragraphs = splitParagraphs(lines)
            if (paragraphs.isEmpty()) {
                val chTitle = headerTitle ?: fallbackTitle ?: "Chapter 1"
                chapters.add(BookChapter(0, chTitle, "<p></p>", ""))
                toc.add(TocEntry(chTitle, 0, null, emptyList()))
            } else {
                val chunkParas = ArrayList<String>()
                var chunkChars = 0
                for (p in paragraphs) {
                    if (chunkParas.isNotEmpty() && chunkChars + p.length > AUTO_CHUNK_CHARS) {
                        val idx = chapters.size
                        val chTitle = if (idx == 0) (headerTitle ?: fallbackTitle ?: "Part 1") else "Part ${idx + 1}"
                        pushParagraphChapter(chapters, toc, chTitle, chunkParas)
                        chunkParas.clear()
                        chunkChars = 0
                    }
                    chunkChars += p.length
                    chunkParas.add(p)
                }
                if (chunkParas.isNotEmpty()) {
                    val idx = chapters.size
                    val chTitle = if (idx == 0) (headerTitle ?: fallbackTitle ?: "Chapter 1") else "Part ${idx + 1}"
                    pushParagraphChapter(chapters, toc, chTitle, chunkParas)
                }
            }
        }

        return EbookDocument(
            metadata = EbookMetadata(
                title = headerTitle ?: fallbackTitle,
                author = headerAuthor,
                description = null,
                subjects = emptyList(),
                format = EbookFormat.TXT,
                pageCount = null,
            ),
            toc = toc,
            chapters = chapters,
            resources = emptyMap(),
        )
    }

    fun decodeTextWithBom(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return decodeUtf8OrLatin1(bytes.copyOfRange(3, bytes.size))
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        return decodeUtf8OrLatin1(bytes)
    }

    private fun decodeUtf8OrLatin1(bytes: ByteArray): String {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return try {
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charset.forName("ISO-8859-1"))
        }
    }

    private fun isChapterHeading(trimmed: String): Boolean {
        if (trimmed.isEmpty() || trimmed.length > 100) return false
        val lower = trimmed.lowercase()
        return lower.startsWith("chapter ") ||
            lower.startsWith("part ") ||
            lower.startsWith("book ") ||
            lower == "prologue" ||
            lower.startsWith("prologue:") ||
            lower == "epilogue" ||
            lower.startsWith("epilogue:")
    }

    private fun splitParagraphs(lines: List<String>): List<String> {
        val paragraphs = ArrayList<String>()
        val current = StringBuilder()
        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty()) {
                if (current.isNotEmpty()) {
                    paragraphs.add(HtmlSanitizer.collapseAsciiWhitespace(current.toString()))
                    current.setLength(0)
                }
            } else {
                if (current.isNotEmpty()) current.append(' ')
                current.append(t)
            }
        }
        if (current.isNotEmpty()) {
            paragraphs.add(HtmlSanitizer.collapseAsciiWhitespace(current.toString()))
        }
        return paragraphs
    }

    private fun pushChapter(
        chapters: MutableList<BookChapter>,
        toc: MutableList<TocEntry>,
        title: String,
        lines: List<String>,
    ) {
        val paragraphs = splitParagraphs(lines)
        val html = StringBuilder("<h1>").append(HtmlSanitizer.escapeHtmlText(title)).append("</h1>")
        val plainParts = ArrayList<String>(paragraphs.size + 1)
        plainParts.add(title)
        for (p in paragraphs) {
            html.append("<p>").append(HtmlSanitizer.escapeHtmlText(p)).append("</p>")
            plainParts.add(p)
        }
        val idx = chapters.size
        chapters.add(
            BookChapter(
                index = idx,
                title = title,
                html = html.toString(),
                plainText = HtmlSanitizer.collapseAsciiWhitespace(plainParts.joinToString(" ")),
            ),
        )
        toc.add(TocEntry(title, idx, null, emptyList()))
    }

    private fun pushParagraphChapter(
        chapters: MutableList<BookChapter>,
        toc: MutableList<TocEntry>,
        title: String,
        paragraphs: List<String>,
    ) {
        val html = StringBuilder()
        for (p in paragraphs) {
            html.append("<p>").append(HtmlSanitizer.escapeHtmlText(p)).append("</p>")
        }
        val idx = chapters.size
        chapters.add(
            BookChapter(
                index = idx,
                title = title,
                html = html.toString(),
                plainText = HtmlSanitizer.collapseAsciiWhitespace(paragraphs.joinToString(" ")),
            ),
        )
        toc.add(TocEntry(title, idx, null, emptyList()))
    }
}
