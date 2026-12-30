package mihon.core.ebook

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.ZipInputStream

object Fb2Parser {

    fun parse(bytes: ByteArray): EbookDocument {
        if (bytes.size.toLong() > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "FB2 exceeds maximum size (${bytes.size} > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }

        val xmlBytes = if (isZipMagic(bytes)) {
            extractFb2FromZip(bytes)
        } else {
            bytes
        }

        val xml = decodeXmlText(xmlBytes)
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())

        val titleInfo = doc.selectFirst("description > title-info")
        val title = titleInfo?.selectFirst("book-title")
            ?.text()
            ?.let(HtmlSanitizer::collapseAsciiWhitespace)
            ?.takeIf { it.isNotEmpty() }

        val authors = titleInfo?.select("author")?.mapNotNull { authorEl ->
            val parts = listOf("first-name", "middle-name", "last-name")
                .mapNotNull { tag ->
                    authorEl.selectFirst(tag)?.text()?.let(HtmlSanitizer::collapseAsciiWhitespace)
                        ?.takeIf { it.isNotEmpty() }
                }
            if (parts.isNotEmpty()) {
                parts.joinToString(" ")
            } else {
                authorEl.selectFirst("nickname")?.text()?.let(HtmlSanitizer::collapseAsciiWhitespace)
                    ?.takeIf { it.isNotEmpty() }
            }
        }.orEmpty()
        val author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ")

        val subjects = titleInfo?.select("genre")
            ?.mapNotNull { it.text().let(HtmlSanitizer::collapseAsciiWhitespace).takeIf(String::isNotEmpty) }
            .orEmpty()

        val description = titleInfo?.selectFirst("annotation")
            ?.text()
            ?.let(HtmlSanitizer::collapseAsciiWhitespace)
            ?.takeIf { it.isNotEmpty() }

        val coverId = titleInfo?.selectFirst("coverpage > image")
            ?.let(::extractHrefAttr)
            ?.removePrefix("#")

        // Decode <binary> resources
        val resources = LinkedHashMap<String, EbookResource>()
        for (binEl in doc.select("binary")) {
            val id = binEl.attr("id").trim()
            if (id.isEmpty()) continue
            val declaredMime = binEl.attr("content-type").trim().ifBlank { "application/octet-stream" }
            val cleanedB64 = binEl.text().filterNot { it.isWhitespace() }
            val decoded = try {
                Base64.getDecoder().decode(cleanedB64)
            } catch (_: IllegalArgumentException) {
                continue
            }
            val mime = HtmlSanitizer.sniffImageMime(decoded) ?: declaredMime
            resources[id] = EbookResource(mime, decoded)
        }

        val chapters = ArrayList<BookChapter>()
        val toc = ArrayList<TocEntry>()

        val mainBodies = doc.select("body").filterNot {
            it.attr("name").equals("notes", ignoreCase = true)
        }
        for (body in mainBodies) {
            val topSections = body.children().filter { it.tagName().equals("section", ignoreCase = true) }
            if (topSections.isNotEmpty()) {
                for (sec in topSections) {
                    toc.add(parseSection(sec, chapters))
                }
            } else {
                val html = buildSectionHtml(body, skipChildSections = false)
                val sanitized = HtmlSanitizer.sanitizeHtml(html)
                val plain = HtmlSanitizer.htmlToPlainText(sanitized)
                if (plain.isNotEmpty()) {
                    val idx = chapters.size
                    val chTitle = title ?: "Chapter ${idx + 1}"
                    chapters.add(BookChapter(idx, chTitle, sanitized, plain))
                    toc.add(TocEntry(chTitle, idx, null, emptyList()))
                }
            }
        }

        val coverRes = coverId?.let { resources[it] }
        return EbookDocument(
            metadata = EbookMetadata(
                title = title,
                author = author,
                description = description,
                subjects = subjects,
                format = EbookFormat.FB2,
                pageCount = null,
                coverBytes = coverRes?.bytes,
                coverMime = coverRes?.mimeType,
            ),
            toc = toc,
            chapters = chapters,
            resources = resources,
        )
    }

    private fun parseSection(sectionEl: Element, chapters: MutableList<BookChapter>): TocEntry {
        if (chapters.size >= EbookLimits.MAX_SPINE_ITEMS) {
            throw EbookException.InvalidFormatException("FB2 section count exceeds limit")
        }
        val idx = chapters.size
        val titleEl = sectionEl.children().firstOrNull { it.tagName().equals("title", ignoreCase = true) }
        val chTitle = titleEl?.text()?.let(HtmlSanitizer::collapseAsciiWhitespace)
            ?.takeIf { it.isNotEmpty() }
            ?: "Section ${idx + 1}"

        val rawHtml = buildSectionHtml(sectionEl, skipChildSections = true)
        val sanitized = HtmlSanitizer.sanitizeHtml(rawHtml)
        val plain = HtmlSanitizer.htmlToPlainText(sanitized)
        chapters.add(BookChapter(idx, chTitle, sanitized, plain))

        val subSections = sectionEl.children().filter { it.tagName().equals("section", ignoreCase = true) }
        val children = subSections.map { parseSection(it, chapters) }
        return TocEntry(chTitle, idx, null, children)
    }

    private fun buildSectionHtml(container: Element, skipChildSections: Boolean): String {
        val sb = StringBuilder()
        for (child in container.childNodes()) {
            appendFb2Node(child, sb, inPoem = false, inTitle = false, skipChildSections = skipChildSections)
        }
        return sb.toString()
    }

    private fun appendFb2Node(
        node: Node,
        sb: StringBuilder,
        inPoem: Boolean,
        inTitle: Boolean,
        skipChildSections: Boolean,
    ) {
        when (node) {
            is TextNode -> sb.append(HtmlSanitizer.escapeHtmlText(node.wholeText))
            is Element -> {
                val tag = node.tagName().substringAfterLast(':').lowercase()
                if (skipChildSections && tag == "section") return

                when (tag) {
                    "title" -> {
                        val open = if (inPoem) "<h3 class=\"fb2-poem-title\">" else "<h1>"
                        val close = if (inPoem) "</h3>" else "</h1>"
                        sb.append(open)
                        for (c in node.childNodes()) {
                            appendFb2Node(c, sb, inPoem, inTitle = true, skipChildSections = false)
                        }
                        sb.append(close)
                    }
                    "subtitle" -> {
                        sb.append("<h2>")
                        for (c in node.childNodes()) {
                            appendFb2Node(
                                c,
                                sb,
                                inPoem,
                                inTitle = true,
                                skipChildSections = false,
                            )
                        }
                        sb.append("</h2>")
                    }
                    "p" -> {
                        if (!inTitle) sb.append("<p>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append(if (!inTitle) "</p>" else " ")
                    }
                    "epigraph" -> {
                        sb.append("<blockquote class=\"fb2-epigraph\">")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</blockquote>")
                    }
                    "cite" -> {
                        sb.append("<blockquote class=\"fb2-cite\">")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</blockquote>")
                    }
                    "poem" -> {
                        sb.append("<div class=\"fb2-poem\">")
                        for (c in node.childNodes()) {
                            appendFb2Node(
                                c,
                                sb,
                                inPoem = true,
                                inTitle = false,
                                skipChildSections = false,
                            )
                        }
                        sb.append("</div>")
                    }
                    "stanza" -> {
                        sb.append("<div class=\"fb2-stanza\">")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</div>")
                    }
                    "v" -> {
                        sb.append("<p class=\"fb2-verse\">")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</p>")
                    }
                    "text-author" -> {
                        sb.append("<p class=\"fb2-author\"><em>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</em></p>")
                    }
                    "emphasis" -> {
                        sb.append("<em>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</em>")
                    }
                    "strong" -> {
                        sb.append("<strong>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</strong>")
                    }
                    "strikethrough" -> {
                        sb.append("<del>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</del>")
                    }
                    "code" -> {
                        sb.append("<code>")
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</code>")
                    }
                    "a" -> {
                        val href = extractHrefAttr(node)
                        if (href != null) {
                            sb.append("<a href=\"").append(HtmlSanitizer.escapeHtmlText(href)).append("\">")
                        } else {
                            sb.append("<a>")
                        }
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                        sb.append("</a>")
                    }
                    "image" -> {
                        val id = extractHrefAttr(node)?.removePrefix("#")
                        if (!id.isNullOrEmpty()) {
                            sb.append("<img src=\"").append(HtmlSanitizer.escapeHtmlText(id)).append("\" alt=\"\" />")
                        }
                    }
                    "empty-line" -> sb.append("<br />")
                    else -> {
                        for (c in node.childNodes()) appendFb2Node(c, sb, inPoem, inTitle, skipChildSections = false)
                    }
                }
            }
        }
    }

    private fun extractHrefAttr(el: Element): String? {
        for (attr in el.attributes()) {
            val local = attr.key.substringAfterLast(':').lowercase()
            if (local == "href") {
                val v = attr.value.trim()
                if (v.isNotEmpty()) return v
            }
        }
        return null
    }

    private fun isZipMagic(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 'P'.code.toByte() &&
            bytes[1] == 'K'.code.toByte() &&
            (
                (bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()) ||
                    (bytes[2] == 0x05.toByte() && bytes[3] == 0x06.toByte())
                )
    }

    private fun extractFb2FromZip(bytes: ByteArray): ByteArray {
        var fallback: ByteArray? = null
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val norm = HtmlSanitizer.normalizeArchivePath(entry.name)
                    ?: throw EbookException.UnsafePathException(entry.name)
                if (entry.size > EbookLimits.MAX_ENTRY_BYTES) {
                    throw EbookException.TooLargeException("FB2 zip entry too large: $norm")
                }
                val data = HtmlSanitizer.readBounded(zis, EbookLimits.MAX_ENTRY_BYTES, norm)
                zis.closeEntry()
                if (norm.lowercase().endsWith(".fb2")) {
                    return data
                }
                if (fallback == null) {
                    fallback = data
                }
            }
        }
        return fallback ?: throw EbookException.InvalidFormatException("Empty .fb2.zip archive")
    }

    private fun decodeXmlText(bytes: ByteArray): String {
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return bytes.copyOfRange(3, bytes.size).toString(Charsets.UTF_8)
        }
        return bytes.toString(Charsets.UTF_8)
    }
}
