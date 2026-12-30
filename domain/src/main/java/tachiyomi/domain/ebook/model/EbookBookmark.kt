package tachiyomi.domain.ebook.model

import kotlin.time.Instant

data class EbookBookmark(
    val id: Long = 0L,
    val mangaId: Long = 0L,
    val chapterId: Long = 0L,
    val locator: String,
    val label: String = "",
    val excerpt: String = "",
    val createdAt: Instant,
    val modifiedAt: Instant,
    val deletedAt: Instant? = null,
) {
    val isDeleted: Boolean
        get() = deletedAt != null
}
