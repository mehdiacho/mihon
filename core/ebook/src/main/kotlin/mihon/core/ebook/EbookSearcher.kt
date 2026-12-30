package mihon.core.ebook

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object EbookSearcher {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun search(
        document: EbookDocument,
        query: String,
        maxHitsPerChapter: Int = 20,
    ): List<ChapterSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || maxHitsPerChapter <= 0) return emptyList()
        val queryLower = trimmed.lowercase()
        val results = ArrayList<ChapterSearchHit>()

        for (chapter in document.chapters) {
            if (chapter.plainText.isEmpty()) continue
            val matches = searchPlainText(chapter.plainText, queryLower, maxHitsPerChapter)
            if (matches.isNotEmpty()) {
                results.add(ChapterSearchHit(chapter.index, chapter.title, matches))
            }
        }
        return results
    }

    private fun searchPlainText(plain: String, queryLower: String, limit: Int): List<SearchMatch> {
        val hits = ArrayList<SearchMatch>()
        val lower = plain.lowercase()
        var cursor = 0
        while (hits.size < limit) {
            val idx = lower.indexOf(queryLower, cursor)
            if (idx < 0) break
            val end = (idx + queryLower.length).coerceAtMost(plain.length)
            val snipStart = (idx - 36).coerceAtLeast(0)
            val snipEnd = (end + 48).coerceAtMost(plain.length)
            val prefixEllipsis = if (snipStart > 0) "..." else ""
            val suffixEllipsis = if (snipEnd < plain.length) "..." else ""
            val body = plain.substring(snipStart, snipEnd)
            val snippet = "$prefixEllipsis$body$suffixEllipsis"
            val matchStart = prefixEllipsis.length + (idx - snipStart)
            hits.add(
                SearchMatch(
                    charOffset = idx,
                    snippet = snippet,
                    matchStart = matchStart,
                    matchLen = end - idx,
                ),
            )
            cursor = end.coerceAtLeast(cursor + 1)
        }
        return hits
    }

    fun serializeEbookLocator(locator: EbookLocator): String = json.encodeToString(locator)

    fun deserializeEbookLocator(raw: String): EbookLocator = json.decodeFromString(raw)

    fun serializePdfLocator(locator: PdfLocator): String = json.encodeToString(locator)

    fun deserializePdfLocator(raw: String): PdfLocator = json.decodeFromString(raw)
}
