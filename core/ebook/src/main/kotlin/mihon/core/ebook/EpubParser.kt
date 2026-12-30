package mihon.core.ebook

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

object EpubParser {

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: Set<String>,
    )

    fun parse(bytes: ByteArray): EbookDocument {
        if (bytes.size.toLong() > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "EPUB exceeds maximum size (${bytes.size} > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }

        val entries = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }
                val norm = HtmlSanitizer.normalizeArchivePath(entry.name)
                    ?: throw EbookException.UnsafePathException(entry.name)
                val declared = entry.size
                if (declared > EbookLimits.MAX_ENTRY_BYTES) {
                    throw EbookException.TooLargeException(
                        "Entry $norm exceeds maximum size ($declared > ${EbookLimits.MAX_ENTRY_BYTES})",
                    )
                }
                val data = HtmlSanitizer.readBounded(zis, EbookLimits.MAX_ENTRY_BYTES, norm)
                entries.putIfAbsent(norm.lowercase(), data)
                zis.closeEntry()
            }
        }

        // Note: META-INF/encryption.xml is intentionally not rejected here because many retail EPUBs
        // include it solely for font obfuscation, causing false positives.

        val opfPath = resolveOpfPath(entries)
        val opfBytes = entries[opfPath.lowercase()]
            ?: throw EbookException.InvalidFormatException("Missing OPF package: $opfPath")
        val opfDoc = Jsoup.parse(opfBytes.decodeToString(), "", Parser.xmlParser())

        val title = opfDoc.select("metadata > dc|title, metadata > title")
            .firstOrNull()?.text()?.let(HtmlSanitizer::collapseAsciiWhitespace)?.takeIf { it.isNotEmpty() }
        val authors = opfDoc.select("metadata > dc|creator, metadata > creator")
            .mapNotNull { it.text().let(HtmlSanitizer::collapseAsciiWhitespace).takeIf(String::isNotEmpty) }
        val author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ")
        val description = opfDoc.select("metadata > dc|description, metadata > description")
            .firstOrNull()?.text()
            ?.let(::cleanHtmlDescription)
            ?.takeIf { it.isNotEmpty() }
        val subjects = opfDoc.select("metadata > dc|subject, metadata > subject")
            .mapNotNull { it.text().let(HtmlSanitizer::collapseAsciiWhitespace).takeIf(String::isNotEmpty) }
        val coverMetaId = opfDoc.select("metadata > meta[name=cover]")
            .firstOrNull()?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }

        val manifest = ArrayList<ManifestItem>()
        val manifestById = HashMap<String, ManifestItem>()
        for (el in opfDoc.select("manifest > item")) {
            val id = el.attr("id").trim()
            val rawHref = el.attr("href").trim()
            if (id.isEmpty() || rawHref.isEmpty()) continue
            val resolved = HtmlSanitizer.resolveRelativePath(opfPath, rawHref)
                ?: throw EbookException.UnsafePathException(rawHref)
            val mediaType = el.attr("media-type").trim()
            val props = el.attr("properties")
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
                .map { it.lowercase() }
                .toSet()
            val item = ManifestItem(id, resolved, mediaType, props)
            manifest.add(item)
            manifestById[id] = item
        }

        val spineEl = opfDoc.selectFirst("spine")
        val spineTocId = spineEl?.attr("toc")?.trim()?.takeIf { it.isNotEmpty() }
        val spineIdrefs = opfDoc.select("spine > itemref")
            .mapNotNull { it.attr("idref").trim().takeIf(String::isNotEmpty) }

        if (spineIdrefs.size > EbookLimits.MAX_SPINE_ITEMS) {
            throw EbookException.InvalidFormatException(
                "Spine item count ${spineIdrefs.size} exceeds maximum ${EbookLimits.MAX_SPINE_ITEMS}",
            )
        }

        val spinePaths = ArrayList<String>(spineIdrefs.size)
        val spineIndexByPath = HashMap<String, Int>()
        for (idref in spineIdrefs) {
            val item = manifestById[idref] ?: continue
            val idx = spinePaths.size
            spineIndexByPath.putIfAbsent(item.href.lowercase(), idx)
            spinePaths.add(item.href)
        }

        // ToC: EPUB3 nav.xhtml first, then NCX fallback.
        var toc: List<TocEntry> = emptyList()
        val navItem = manifest.firstOrNull { "nav" in it.properties }
        if (navItem != null) {
            entries[navItem.href.lowercase()]?.let { navBytes ->
                toc = parseNavXhtml(navBytes.decodeToString(), navItem.href, spineIndexByPath)
            }
        }
        if (toc.isEmpty()) {
            val ncxItem = spineTocId?.let { manifestById[it] }
                ?: manifest.firstOrNull { it.mediaType.equals("application/x-dtbncx+xml", ignoreCase = true) }
            if (ncxItem != null) {
                entries[ncxItem.href.lowercase()]?.let { ncxBytes ->
                    toc = parseNcx(ncxBytes.decodeToString(), ncxItem.href, spineIndexByPath)
                }
            }
        }

        val tocTitleBySpine = HashMap<Int, String>()
        collectTocTitles(toc, tocTitleBySpine)

        val chapters = ArrayList<BookChapter>(spinePaths.size)
        for ((idx, spinePath) in spinePaths.withIndex()) {
            val rawBytes = entries[spinePath.lowercase()] ?: continue
            val rawHtml = rawBytes.decodeToString()
            val sanitized = HtmlSanitizer.sanitizeHtml(rawHtml) { tagLower, url ->
                val trimmed = url.trim()
                if (trimmed.isEmpty() ||
                    trimmed.startsWith('#') ||
                    trimmed.startsWith("http://") ||
                    trimmed.startsWith("https://") ||
                    trimmed.startsWith("data:") ||
                    trimmed.startsWith("mailto:")
                ) {
                    trimmed
                } else if (tagLower == "a") {
                    val (pathPart, frag) = HtmlSanitizer.splitHref(trimmed)
                    val resolved = HtmlSanitizer.resolveRelativePath(spinePath, pathPart)
                    val targetIdx = resolved?.let { spineIndexByPath[it.lowercase()] }
                    if (targetIdx != null) {
                        if (frag != null) "#spine-$targetIdx:$frag" else "#spine-$targetIdx"
                    } else {
                        resolved ?: trimmed
                    }
                } else {
                    HtmlSanitizer.resolveRelativePath(spinePath, trimmed) ?: trimmed
                }
            }
            val plain = HtmlSanitizer.htmlToPlainText(sanitized)
            val chTitle = tocTitleBySpine[idx]
                ?: HtmlSanitizer.extractHeadingOrTitle(sanitized)
                ?: "Chapter ${idx + 1}"
            chapters.add(BookChapter(idx, chTitle, sanitized, plain))
        }

        if (toc.isEmpty()) {
            toc = chapters.map { TocEntry(it.title, it.index, null, emptyList()) }
        }

        val resources = LinkedHashMap<String, EbookResource>()
        for (item in manifest) {
            if (item.href.lowercase() in spineIndexByPath) continue
            val resBytes = entries[item.href.lowercase()] ?: continue
            val mime = item.mediaType.ifBlank { HtmlSanitizer.guessMimeFromPath(item.href) }
            resources[item.href] = EbookResource(mime, resBytes)
        }

        val coverItem = manifest.firstOrNull { "cover-image" in it.properties }
            ?: coverMetaId?.let { manifestById[it] }
            ?: manifest.firstOrNull {
                it.mediaType.startsWith("image/") &&
                    (it.id.equals("cover", ignoreCase = true) || it.id.equals("cover-image", ignoreCase = true))
            }
        val coverBytes = coverItem?.let { resources[it.href]?.bytes ?: entries[it.href.lowercase()] }
        val coverMime = if (coverBytes != null) {
            HtmlSanitizer.sniffImageMime(coverBytes) ?: coverItem.mediaType.takeIf { it.isNotBlank() }
        } else {
            null
        }

        return EbookDocument(
            metadata = EbookMetadata(
                title = title,
                author = author,
                description = description,
                subjects = subjects,
                format = EbookFormat.EPUB,
                pageCount = null,
                coverBytes = coverBytes,
                coverMime = coverMime,
            ),
            toc = toc,
            chapters = chapters,
            resources = resources,
        )
    }

    fun classify(bytes: ByteArray): EbookClassification {
        val doc = parse(bytes)
        return classifyDocument(doc)
    }

    fun classifyDocument(doc: EbookDocument): EbookClassification {
        return HtmlSanitizer.classifySpineItems(doc.chapters.map { it.html to it.plainText })
    }

    private fun resolveOpfPath(entries: Map<String, ByteArray>): String {
        entries["meta-inf/container.xml"]?.let { containerBytes ->
            val doc = Jsoup.parse(containerBytes.decodeToString(), "", Parser.xmlParser())
            val fullPath = doc.selectFirst("rootfile")?.attr("full-path")?.trim()
            if (!fullPath.isNullOrEmpty()) {
                return HtmlSanitizer.normalizeArchivePath(fullPath)
                    ?: throw EbookException.UnsafePathException(fullPath)
            }
        }
        if ("oebps/content.opf" in entries) return "OEBPS/content.opf"
        return entries.keys.firstOrNull { it.endsWith(".opf") }
            ?: throw EbookException.InvalidFormatException("No OPF package document found in EPUB")
    }

    private fun parseNavXhtml(
        html: String,
        navPath: String,
        spineIndexByPath: Map<String, Int>,
    ): List<TocEntry> {
        val doc = Jsoup.parse(html, "", Parser.xmlParser())
        val nav = doc.select("nav").firstOrNull { el ->
            el.attributes().any { a ->
                (a.key.endsWith("type") || a.key == "id" || a.key == "role") &&
                    a.value.contains("toc", ignoreCase = true)
            }
        } ?: doc.selectFirst("nav") ?: return emptyList()

        val rootList = nav.selectFirst("ol, ul") ?: return emptyList()
        return parseNavList(rootList, navPath, spineIndexByPath)
    }

    private fun parseNavList(
        listEl: Element,
        navPath: String,
        spineIndexByPath: Map<String, Int>,
    ): List<TocEntry> {
        val entries = ArrayList<TocEntry>()
        for (li in listEl.children()) {
            if (!li.tagName().equals("li", ignoreCase = true)) continue
            val anchorEl = li.children().firstOrNull { it.tagName().equals("a", ignoreCase = true) }
                ?: li.selectFirst("a")
            val title = anchorEl?.text()?.let(HtmlSanitizer::collapseAsciiWhitespace) ?: ""
            val href = anchorEl?.attr("href")?.trim().orEmpty()
            var spineIdx: Int? = null
            var fragment: String? = null
            if (href.isNotEmpty()) {
                val (pathPart, frag) = HtmlSanitizer.splitHref(href)
                val resolved = HtmlSanitizer.resolveRelativePath(navPath, pathPart)
                spineIdx = resolved?.let { spineIndexByPath[it.lowercase()] }
                fragment = frag
            }
            val nestedList = li.children().firstOrNull {
                it.tagName().equals("ol", ignoreCase = true) || it.tagName().equals("ul", ignoreCase = true)
            }
            val children = if (nestedList != null) {
                parseNavList(nestedList, navPath, spineIndexByPath)
            } else {
                emptyList()
            }
            if (title.isNotEmpty() || children.isNotEmpty()) {
                entries.add(TocEntry(title, spineIdx, fragment, children))
            }
        }
        return entries
    }

    private fun parseNcx(
        xml: String,
        ncxPath: String,
        spineIndexByPath: Map<String, Int>,
    ): List<TocEntry> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val navMap = doc.selectFirst("navMap") ?: return emptyList()
        return navMap.children()
            .filter { it.tagName().equals("navPoint", ignoreCase = true) }
            .mapNotNull { parseNavPoint(it, ncxPath, spineIndexByPath) }
    }

    private fun parseNavPoint(
        el: Element,
        ncxPath: String,
        spineIndexByPath: Map<String, Int>,
    ): TocEntry? {
        val title = el.children()
            .firstOrNull { it.tagName().equals("navLabel", ignoreCase = true) }
            ?.selectFirst("text")
            ?.text()
            ?.let(HtmlSanitizer::collapseAsciiWhitespace)
            .orEmpty()
        val src = el.children()
            .firstOrNull { it.tagName().equals("content", ignoreCase = true) }
            ?.attr("src")
            ?.trim()
            .orEmpty()
        var spineIdx: Int? = null
        var fragment: String? = null
        if (src.isNotEmpty()) {
            val (pathPart, frag) = HtmlSanitizer.splitHref(src)
            val resolved = HtmlSanitizer.resolveRelativePath(ncxPath, pathPart)
            spineIdx = resolved?.let { spineIndexByPath[it.lowercase()] }
            fragment = frag
        }
        val children = el.children()
            .filter { it.tagName().equals("navPoint", ignoreCase = true) }
            .mapNotNull { parseNavPoint(it, ncxPath, spineIndexByPath) }
        return if (title.isNotEmpty() || children.isNotEmpty()) {
            TocEntry(title, spineIdx, fragment, children)
        } else {
            null
        }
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

    private fun cleanHtmlDescription(raw: String): String {
        val withBreaks = raw
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n\n")
            .replace(Regex("(?i)</div\\s*>"), "\n")
        val text = Jsoup.parse(withBreaks).wholeText()
        return text
            .lines()
            .map { it.trim() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }
}
