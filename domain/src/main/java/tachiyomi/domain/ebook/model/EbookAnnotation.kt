package tachiyomi.domain.ebook.model

import kotlin.time.Instant

data class EbookAnnotation(
    val id: Long = 0L,
    val syncUuid: String,
    val mangaId: Long = 0L,
    val chapterId: Long = 0L,
    val locatorStart: String,
    val locatorEnd: String,
    val selectedText: String,
    val note: String = "",
    val color: String = DEFAULT_COLOR,
    val createdAt: Instant,
    val modifiedAt: Instant,
    val deletedAt: Instant? = null,
) {
    val isDeleted: Boolean
        get() = deletedAt != null

    companion object {
        const val COLOR_YELLOW = "yellow"
        const val COLOR_GREEN = "green"
        const val COLOR_BLUE = "blue"
        const val COLOR_PINK = "pink"
        const val DEFAULT_COLOR = COLOR_YELLOW
    }
}
