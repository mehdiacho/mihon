package mihon.core.ebook

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.InputStream

object HtmlSanitizer {

    private val blockedTags = setOf("script", "iframe", "object", "embed", "applet", "form", "base")
    private val urlAttrs = setOf("href", "src", "xlink:href", "action", "formaction", "poster", "data")
    private val blockTags = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote",
        "br", "hr", "tr", "td", "th", "section", "article", "header", "footer",
        "figure", "figcaption", "pre",
    )

    fun normalizeArchivePath(raw: String): String? {
        if (raw.contains('\u0000')) return null
        val replaced = raw.replace('\\', '/')
        val stripped = replaced.substringBefore('#').substringBefore('?')
        if (stripped.startsWith('/')) return null
        if (stripped.length >= 2 && stripped[1] == ':' && stripped[0].isLetter()) return null

        val parts = ArrayList<String>()
        for (seg in stripped.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") return null
            parts.add(seg)
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    fun resolveRelativePath(baseFile: String, rel: String): String? {
        val trimmed = rel.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        val noFrag = trimmed.substringBefore('#').substringBefore('?')
        if (noFrag.isEmpty()) return normalizeArchivePath(baseFile)

        val replaced = noFrag.replace('\\', '/')
        if (replaced.startsWith('/')) return null
        if (replaced.length >= 2 && replaced[1] == ':' && replaced[0].isLetter()) return null

        val stack = ArrayDeque<String>()
        val normalizedBase = baseFile.replace('\\', '/')
        val slash = normalizedBase.lastIndexOf('/')
        if (slash > 0) {
            for (seg in normalizedBase.substring(0, slash).split('/')) {
                if (seg.isNotEmpty() && seg != "." && seg != "..") {
                    stack.addLast(seg)
                }
            }
        }
        for (seg in replaced.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                if (stack.isEmpty()) return null
                stack.removeLast()
            } else {
                stack.addLast(seg)
            }
        }
        return if (stack.isEmpty()) null else stack.joinToString("/")
    }

    fun splitHref(raw: String): Pair<String, String?> {
        val idx = raw.indexOf('#')
        return if (idx >= 0) {
            val path = raw.substring(0, idx)
            val frag = raw.substring(idx + 1).trim().takeIf { it.isNotEmpty() }
            path to frag
        } else {
            raw to null
        }
    }

    fun readBounded(input: InputStream, limit: Long, entryName: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > limit) {
                throw EbookException.TooLargeException(
                    "Archive entry $entryName exceeds maximum size ($total > $limit bytes)",
                )
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun sniffImageMime(bytes: ByteArray): String? {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'N'.code.toByte() &&
            bytes[3] == 'G'.code.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) {
            return "image/jpeg"
        }
        if (bytes.size >= 6) {
            val head = bytes.copyOfRange(0, 6).decodeToString()
            if (head == "GIF87a" || head == "GIF89a") return "image/gif"
        }
        if (bytes.size >= 12 &&
            bytes.copyOfRange(0, 4).decodeToString() == "RIFF" &&
            bytes.copyOfRange(8, 12).decodeToString() == "WEBP"
        ) {
            return "image/webp"
        }
        return null
    }

    fun guessMimeFromPath(path: String): String {
        return when (path.substringAfterLast('.', "").lowercase()) {
            "xhtml", "html", "htm" -> "application/xhtml+xml"
            "css" -> "text/css"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "otf" -> "font/otf"
            "ttf" -> "font/ttf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ncx" -> "application/x-dtbncx+xml"
            "xml" -> "application/xml"
            else -> "application/octet-stream"
        }
    }

    fun isSafeUrl(url: String): Boolean {
        val compact = buildString(url.length) {
            for (ch in url) {
                if (!ch.isISOControl() && !ch.isWhitespace()) append(ch)
            }
        }.lowercase()
        if (compact.startsWith("javascript:") || compact.startsWith("vbscript:")) {
            return false
        }
        if (compact.startsWith("data:")) {
            return compact.startsWith("data:image/")
        }
        return true
    }

    fun sanitizeHtml(
        html: String,
        rewriteUrl: ((tagLower: String, url: String) -> String)? = null,
    ): String {
        val doc: Document = Jsoup.parse(html)
        doc.outputSettings()
            .prettyPrint(false)
            .syntax(Document.OutputSettings.Syntax.html)

        // Remove blocked tags completely.
        for (tag in blockedTags) {
            doc.select(tag).remove()
        }
        doc.select("meta[http-equiv]").forEach { el ->
            if (el.attr("http-equiv").trim().equals("refresh", ignoreCase = true)) {
                el.remove()
            }
        }

        // Strip on* attributes, srcdoc, and unsafe URLs across all remaining elements.
        doc.allElements.forEach { el ->
            val tagLower = el.tagName().lowercase()
            val toRemove = ArrayList<String>()
            for (attr in el.attributes()) {
                val keyLower = attr.key.lowercase()
                if (keyLower.startsWith("on") || keyLower == "srcdoc") {
                    toRemove.add(attr.key)
                    continue
                }
                if (keyLower in urlAttrs) {
                    val value = attr.value
                    if (!isSafeUrl(value)) {
                        toRemove.add(attr.key)
                    } else if (rewriteUrl != null) {
                        el.attr(attr.key, rewriteUrl(tagLower, value))
                    }
                }
            }
            for (key in toRemove) {
                el.removeAttr(key)
            }
        }

        // Preserve full body HTML if present; otherwise full doc html.
        val bodyHtml = doc.body().html().takeIf {
            html.contains("<body", ignoreCase = true) ||
                !html.contains("<html", ignoreCase = true)
        }
        return bodyHtml ?: doc.html()
    }

    fun htmlToPlainText(html: String): String {
        val doc = Jsoup.parse(html)
        doc.select("script, style, head, title, iframe, object").remove()
        val sb = StringBuilder(html.length / 2)
        appendPlainNodes(doc.body(), sb)
        return collapseAsciiWhitespace(sb.toString())
    }

    private fun appendPlainNodes(node: Node, out: StringBuilder) {
        when (node) {
            is TextNode -> out.append(node.wholeText)
            is Element -> {
                val local = node.tagName().substringAfterLast(':').lowercase()
                val isBlock = local in blockTags
                if (isBlock && out.isNotEmpty() && out[out.length - 1] != ' ') {
                    out.append(' ')
                }
                for (child in node.childNodes()) {
                    appendPlainNodes(child, out)
                }
                if (isBlock && out.isNotEmpty() && out[out.length - 1] != ' ') {
                    out.append(' ')
                }
            }
        }
    }

    fun collapseAsciiWhitespace(input: String): String {
        val out = StringBuilder(input.length)
        var inWs = true
        for (ch in input) {
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C') {
                if (!inWs) {
                    out.append(' ')
                    inWs = true
                }
            } else {
                out.append(ch)
                inWs = false
            }
        }
        if (out.isNotEmpty() && out[out.length - 1] == ' ') {
            out.setLength(out.length - 1)
        }
        return out.toString()
    }

    fun extractHeadingOrTitle(html: String): String? {
        val doc = Jsoup.parse(html)
        for (tag in listOf("h1", "h2", "h3")) {
            val found = doc.selectFirst(tag)?.text()?.let(::collapseAsciiWhitespace)
            if (!found.isNullOrEmpty()) return found
        }
        return doc.title().let(::collapseAsciiWhitespace).takeIf { it.isNotEmpty() }
    }

    fun classifySpineItems(chapters: List<Pair<String, String>>): EbookClassification {
        if (chapters.isEmpty()) return EbookClassification.MANGA
        var totalTextChars = 0
        var imageOnlyItems = 0
        for ((html, plain) in chapters) {
            val nonWs = plain.count { !it.isWhitespace() }
            totalTextChars += nonWs
            val doc = Jsoup.parse(html)
            val hasImg = doc.selectFirst("img, image") != null
            if (hasImg && nonWs < 40) {
                imageOnlyItems++
            }
        }
        val under85Pct = imageOnlyItems * 100 < chapters.size * 85
        return if (totalTextChars >= 200 && under85Pct) {
            EbookClassification.EBOOK
        } else {
            EbookClassification.MANGA
        }
    }

    fun escapeHtmlText(text: String): String =
        org.jsoup.nodes.Entities.escape(text)
}
