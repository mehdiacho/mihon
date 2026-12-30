package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.ebook.model.EbookBookmark
import kotlin.time.Instant

@Serializable
data class BackupEbookBookmark(
    @ProtoNumber(1) var locator: String = "",
    @ProtoNumber(2) var label: String = "",
    @ProtoNumber(3) var excerpt: String = "",
    @ProtoNumber(4) var createdAt: Long = 0L,
    @ProtoNumber(5) var modifiedAt: Long = 0L,
    @ProtoNumber(6) var deletedAt: Long? = null,
) {
    fun toBookmarkImpl(): EbookBookmark {
        return EbookBookmark(
            locator = locator,
            label = label,
            excerpt = excerpt,
            createdAt = Instant.fromEpochMilliseconds(createdAt),
            modifiedAt = Instant.fromEpochMilliseconds(modifiedAt),
            deletedAt = deletedAt?.let(Instant::fromEpochMilliseconds),
        )
    }
}

fun EbookBookmark.toBackupEbookBookmark(): BackupEbookBookmark = BackupEbookBookmark(
    locator = locator,
    label = label,
    excerpt = excerpt,
    createdAt = createdAt.toEpochMilliseconds(),
    modifiedAt = modifiedAt.toEpochMilliseconds(),
    deletedAt = deletedAt?.toEpochMilliseconds(),
)
