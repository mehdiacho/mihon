package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.domain.ebook.model.EbookAnnotation
import kotlin.time.Instant

@Serializable
data class BackupEbookAnnotation(
    @ProtoNumber(1) var syncUuid: String = "",
    @ProtoNumber(2) var locatorStart: String = "",
    @ProtoNumber(3) var locatorEnd: String = "",
    @ProtoNumber(4) var selectedText: String = "",
    @ProtoNumber(5) var note: String = "",
    @ProtoNumber(6) var color: String = EbookAnnotation.DEFAULT_COLOR,
    @ProtoNumber(7) var createdAt: Long = 0L,
    @ProtoNumber(8) var modifiedAt: Long = 0L,
    @ProtoNumber(9) var deletedAt: Long? = null,
) {
    fun toAnnotationImpl(): EbookAnnotation {
        return EbookAnnotation(
            syncUuid = syncUuid,
            locatorStart = locatorStart,
            locatorEnd = locatorEnd,
            selectedText = selectedText,
            note = note,
            color = color.ifBlank { EbookAnnotation.DEFAULT_COLOR },
            createdAt = Instant.fromEpochMilliseconds(createdAt),
            modifiedAt = Instant.fromEpochMilliseconds(modifiedAt),
            deletedAt = deletedAt?.let(Instant::fromEpochMilliseconds),
        )
    }
}

fun EbookAnnotation.toBackupEbookAnnotation(): BackupEbookAnnotation = BackupEbookAnnotation(
    syncUuid = syncUuid,
    locatorStart = locatorStart,
    locatorEnd = locatorEnd,
    selectedText = selectedText,
    note = note,
    color = color,
    createdAt = createdAt.toEpochMilliseconds(),
    modifiedAt = modifiedAt.toEpochMilliseconds(),
    deletedAt = deletedAt?.toEpochMilliseconds(),
)
