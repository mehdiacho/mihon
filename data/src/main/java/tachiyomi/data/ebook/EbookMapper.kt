package tachiyomi.data.ebook

import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import kotlin.time.Instant

object EbookMapper {

    fun mapBookmark(
        id: Long,
        mangaId: Long,
        chapterId: Long,
        locator: String,
        label: String,
        excerpt: String,
        createdAt: Instant,
        modifiedAt: Instant,
        deletedAt: Instant?,
    ): EbookBookmark = EbookBookmark(
        id = id,
        mangaId = mangaId,
        chapterId = chapterId,
        locator = locator,
        label = label,
        excerpt = excerpt,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        deletedAt = deletedAt,
    )

    fun mapAnnotation(
        id: Long,
        syncUuid: String,
        mangaId: Long,
        chapterId: Long,
        locatorStart: String,
        locatorEnd: String,
        selectedText: String,
        note: String,
        color: String,
        createdAt: Instant,
        modifiedAt: Instant,
        deletedAt: Instant?,
    ): EbookAnnotation = EbookAnnotation(
        id = id,
        syncUuid = syncUuid,
        mangaId = mangaId,
        chapterId = chapterId,
        locatorStart = locatorStart,
        locatorEnd = locatorEnd,
        selectedText = selectedText,
        note = note,
        color = color,
        createdAt = createdAt,
        modifiedAt = modifiedAt,
        deletedAt = deletedAt,
    )
}
