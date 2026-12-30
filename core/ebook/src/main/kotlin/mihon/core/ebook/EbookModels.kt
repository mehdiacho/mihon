package mihon.core.ebook

import kotlinx.serialization.Serializable

object EbookLimits {
    const val MAX_BOOK_BYTES: Long = 512L * 1024L * 1024L
    const val MAX_ENTRY_BYTES: Long = 64L * 1024L * 1024L
    const val MAX_SPINE_ITEMS: Int = 5_000
}

@Serializable
enum class EbookFormat(val extension: String) {
    EPUB("epub"),
    PDF("pdf"),
    FB2("fb2"),
    MOBI("mobi"),
    AZW3("azw3"),
    TXT("txt"),
    ;

    companion object {
        fun fromExtension(nameOrExt: String): EbookFormat? {
            val lower = nameOrExt.trim().lowercase()
            if (lower == "fb2.zip" || lower.endsWith(".fb2.zip")) {
                return FB2
            }
            return when (lower.substringAfterLast('.')) {
                "epub" -> EPUB
                "pdf" -> PDF
                "fb2" -> FB2
                "mobi", "prc" -> MOBI
                "azw3", "azw", "kf8" -> AZW3
                "txt" -> TXT
                else -> null
            }
        }
    }
}

enum class EbookClassification {
    EBOOK,
    MANGA,
}

data class EbookMetadata(
    val title: String?,
    val author: String?,
    val description: String?,
    val subjects: List<String>,
    val format: EbookFormat,
    val pageCount: Int? = null,
    val coverBytes: ByteArray? = null,
    val coverMime: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EbookMetadata) return false
        return title == other.title &&
            author == other.author &&
            description == other.description &&
            subjects == other.subjects &&
            format == other.format &&
            pageCount == other.pageCount &&
            coverBytes.contentEquals(other.coverBytes) &&
            coverMime == other.coverMime
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (author?.hashCode() ?: 0)
        result = 31 * result + (description?.hashCode() ?: 0)
        result = 31 * result + subjects.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + (pageCount ?: 0)
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        result = 31 * result + (coverMime?.hashCode() ?: 0)
        return result
    }
}

data class TocEntry(
    val title: String,
    val spineIndex: Int? = null,
    val anchor: String? = null,
    val children: List<TocEntry> = emptyList(),
)

data class BookChapter(
    val index: Int,
    val title: String,
    val html: String,
    val plainText: String,
)

data class EbookResource(
    val mimeType: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EbookResource) return false
        return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

data class EbookDocument(
    val metadata: EbookMetadata,
    val toc: List<TocEntry>,
    val chapters: List<BookChapter>,
    val resources: Map<String, EbookResource>,
)

@Serializable
data class EbookLocator(
    val spineIndex: Int,
    val elementId: String? = null,
    val charOffset: Int,
    val fraction: Double,
    val page: Int? = null,
    val totalPages: Int? = null,
)

@Serializable
data class PdfRect(
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
)

@Serializable
data class PdfLocator(
    val page: Int,
    val quote: String,
    val prefix: String = "",
    val suffix: String = "",
    val occ: Int = 0,
    val rects: List<PdfRect> = emptyList(),
)

data class SearchMatch(
    val charOffset: Int,
    val snippet: String,
    val matchStart: Int,
    val matchLen: Int,
)

data class ChapterSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    val matches: List<SearchMatch>,
)

sealed class EbookException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class DrmProtectedException(cause: Throwable? = null) :
        EbookException("DRM-protected books are not supported", cause)

    class TooLargeException(message: String) : EbookException(message)

    class UnsafePathException(path: String) : EbookException("Invalid or unsafe archive path: $path")

    class InvalidFormatException(message: String, cause: Throwable? = null) :
        EbookException(message, cause)

    class UnsupportedFormatException(format: String) :
        EbookException("Unsupported ebook format: $format")
}
