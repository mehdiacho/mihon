package eu.kanade.tachiyomi.ui.reader.ebook

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mihon.core.ebook.EbookDocument
import mihon.core.ebook.EbookFormat
import mihon.core.ebook.EbookLocator
import mihon.core.ebook.EbookSearcher
import mihon.core.ebook.HtmlSanitizer
import mihon.core.ebook.PdfLocator
import mihon.core.ebook.PdfRect
import tachiyomi.domain.chapter.model.Chapter
import kotlin.math.roundToInt

object EbookLocatorUtils {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    const val PERMILLE_MAX = 10_000

    fun toPermille(fraction: Double): Int {
        if (fraction.isNaN()) return 0
        return (fraction.coerceIn(0.0, 1.0) * PERMILLE_MAX).roundToInt().coerceIn(0, PERMILLE_MAX)
    }

    fun fromPermille(permille: Int): Double {
        return (permille.coerceIn(0, PERMILLE_MAX).toDouble()) / PERMILLE_MAX.toDouble()
    }

    fun computeOverallFraction(
        spineIndex: Int,
        chapterFraction: Double,
        chapterWeights: List<Int>,
    ): Double {
        if (chapterWeights.isEmpty()) return chapterFraction.coerceIn(0.0, 1.0)
        val idx = spineIndex.coerceIn(0, chapterWeights.lastIndex)
        val clampedLocal = chapterFraction.coerceIn(0.0, 1.0)
        val safeWeights = chapterWeights.map { it.coerceAtLeast(1) }
        val total = safeWeights.sum().toDouble()
        if (total <= 0.0) return 0.0
        var before = 0.0
        for (i in 0 until idx) {
            before += safeWeights[i]
        }
        val current = safeWeights[idx] * clampedLocal
        return ((before + current) / total).coerceIn(0.0, 1.0)
    }

    fun toJsonObject(locator: EbookLocator): JsonObject {
        return buildJsonObject {
            put("spineIndex", JsonPrimitive(locator.spineIndex))
            if (locator.elementId != null) {
                put("elementId", JsonPrimitive(locator.elementId))
            }
            put("charOffset", JsonPrimitive(locator.charOffset))
            put("fraction", JsonPrimitive(locator.fraction))
            if (locator.page != null) {
                put("page", JsonPrimitive(locator.page))
            }
            if (locator.totalPages != null) {
                put("totalPages", JsonPrimitive(locator.totalPages))
            }
        }
    }

    fun fromJsonObject(obj: JsonObject): EbookLocator? {
        val spineIndex = obj["spineIndex"]?.jsonPrimitive?.intOrNull ?: 0
        val elementId = obj["elementId"]?.jsonPrimitive?.contentOrNull
        val charOffset = obj["charOffset"]?.jsonPrimitive?.intOrNull ?: 0
        val fraction = obj["fraction"]?.jsonPrimitive?.doubleOrNull
        val page = obj["page"]?.jsonPrimitive?.intOrNull
        val totalPages = obj["totalPages"]?.jsonPrimitive?.intOrNull
        if (fraction == null && page == null && obj["spineIndex"] == null) {
            return null
        }
        return EbookLocator(
            spineIndex = spineIndex.coerceAtLeast(0),
            elementId = elementId,
            charOffset = charOffset.coerceAtLeast(0),
            fraction = (fraction ?: 0.0).coerceIn(0.0, 1.0),
            page = page,
            totalPages = totalPages,
        )
    }

    fun fromChapterMemo(chapter: Chapter): EbookLocator? {
        val obj = chapter.memo["ebookLocator"] as? JsonObject ?: return null
        return fromJsonObject(obj)
    }

    fun initialLocatorForChapter(chapter: Chapter, isPdf: Boolean): EbookLocator? {
        fromChapterMemo(chapter)?.let { return it }
        if (chapter.lastPageRead <= 0) return null
        return if (isPdf) {
            EbookLocator(
                spineIndex = chapter.lastPageRead,
                charOffset = 0,
                fraction = 0.0,
                page = chapter.lastPageRead,
            )
        } else {
            val fraction = fromPermille(chapter.lastPageRead)
            EbookLocator(
                spineIndex = 0,
                charOffset = 0,
                fraction = fraction,
            )
        }
    }

    fun pdfLocatorToJsonObject(locator: PdfLocator): JsonObject {
        return buildJsonObject {
            put("page", JsonPrimitive(locator.page))
            put("quote", JsonPrimitive(locator.quote))
            put("prefix", JsonPrimitive(locator.prefix))
            put("suffix", JsonPrimitive(locator.suffix))
            put("occ", JsonPrimitive(locator.occ))
            put(
                "rects",
                buildJsonArray {
                    for (rect in locator.rects) {
                        add(
                            buildJsonObject {
                                put("x", JsonPrimitive(rect.x))
                                put("y", JsonPrimitive(rect.y))
                                put("w", JsonPrimitive(rect.w))
                                put("h", JsonPrimitive(rect.h))
                            },
                        )
                    }
                },
            )
        }
    }

    fun parseEbookLocator(raw: String): EbookLocator? {
        if (raw.isBlank()) return null
        return runCatching {
            val el = json.parseToJsonElement(raw)
            if (el is JsonObject) {
                fromJsonObject(el)
            } else {
                EbookSearcher.deserializeEbookLocator(raw)
            }
        }.getOrNull()
    }

    fun parsePdfLocator(raw: String): PdfLocator? {
        if (raw.isBlank()) return null
        return runCatching {
            val el = json.parseToJsonElement(raw).jsonObject
            val page = el["page"]?.jsonPrimitive?.intOrNull ?: return null
            val quote = el["quote"]?.jsonPrimitive?.contentOrNull ?: ""
            val prefix = el["prefix"]?.jsonPrimitive?.contentOrNull ?: ""
            val suffix = el["suffix"]?.jsonPrimitive?.contentOrNull ?: ""
            val occ = el["occ"]?.jsonPrimitive?.intOrNull ?: 0
            val rectsArray: JsonArray? = el["rects"]?.jsonArray
            val rects = rectsArray?.mapNotNull { item ->
                val obj = item.jsonObject
                val x = obj["x"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val y = obj["y"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val w = obj["w"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                val h = obj["h"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                PdfRect(x, y, w, h)
            }.orEmpty()
            PdfLocator(
                page = page,
                quote = quote,
                prefix = prefix,
                suffix = suffix,
                occ = occ,
                rects = rects,
            )
        }.getOrNull()
    }

    fun serializeEbookLocator(locator: EbookLocator): String =
        EbookSearcher.serializeEbookLocator(locator)

    fun serializePdfLocator(locator: PdfLocator): String =
        EbookSearcher.serializePdfLocator(locator)

    fun formatLocatorLabel(rawLocator: String, document: EbookDocument?, isPdf: Boolean): String {
        if (isPdf) {
            val pdfLoc = parsePdfLocator(rawLocator)
            if (pdfLoc != null) {
                return "Page ${pdfLoc.page + 1}"
            }
            val ebLoc = parseEbookLocator(rawLocator)
            if (ebLoc != null) {
                val p = ebLoc.page ?: ebLoc.spineIndex
                return "Page ${p + 1}"
            }
            return "Page 1"
        }
        val loc = parseEbookLocator(rawLocator) ?: return "Bookmark"
        val chTitle = document?.chapters?.getOrNull(loc.spineIndex)?.title
            ?: "Chapter ${loc.spineIndex + 1}"
        val pct = (loc.fraction.coerceIn(0.0, 1.0) * 100.0).roundToInt()
        return "$chTitle · $pct%"
    }

    fun resolveBookFormat(
        mangaFormat: String?,
        chapterUrl: String?,
        fileName: String?,
    ): EbookFormat? {
        return fileName?.let(EbookFormat::fromExtension)
            ?: chapterUrl?.substringAfterLast('/')?.let(EbookFormat::fromExtension)
            ?: mangaFormat?.let(EbookFormat::fromExtension)
    }

    /**
     * Collapses ASCII whitespace matching `HtmlSanitizer.collapseAsciiWhitespace` and our
     * WebView TreeWalker text normalization rule (`[ \t\r\n\f]+` -> single `' '`, trimmed).
     */
    fun normalizeCollapsedText(raw: String): String = HtmlSanitizer.collapseAsciiWhitespace(raw)
}
