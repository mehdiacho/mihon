package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.protobuf.ProtoNumber
import mihon.core.common.extensions.JsonObjectEmptyBytes
import mihon.core.common.extensions.toByteArray
import mihon.core.common.extensions.toEpochMillisOrZero
import mihon.core.common.extensions.toInstantOrNull
import mihon.core.common.extensions.toJsonObject
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import kotlin.time.Instant

@Serializable
class BackupChapter(
    // in 1.x some of these values have different names
    // url is called key in 1.x
    @ProtoNumber(1) var url: String,
    @ProtoNumber(2) var name: String,
    @ProtoNumber(3) var scanlator: String? = null,
    @ProtoNumber(4) var read: Boolean = false,
    @ProtoNumber(5) var bookmark: Boolean = false,
    // lastPageRead is called progress in 1.x
    @ProtoNumber(6) var lastPageRead: Long = 0,
    @ProtoNumber(7) var dateFetch: Long = 0,
    @ProtoNumber(8) var dateUpload: Long = 0,
    // chapterNumber is called number is 1.x
    @ProtoNumber(9) var chapterNumber: Float = 0F,
    @ProtoNumber(10) var sourceOrder: Long = 0,
    // @ProtoNumber(11) var lastModifiedAt: Long, artifact of the abandoned sync attempt
    // @ProtoNumber(12) var version: Long, artifact of the abandoned sync attempt
    @ProtoNumber(13) var memo: ByteArray = JsonObjectEmptyBytes,
    // Whether the chapter was on disk where the backup was made. Only ever acted on by asking.
    @ProtoNumber(900) var downloaded: Boolean = false,
    // Whether the configured server held a copy, kept apart from the above the same way the app
    // shows it: a chapter moved off the device to the server is on the server, not downloaded.
    @ProtoNumber(901) var onServer: Boolean = false,
    @ProtoNumber(902) var ebookLocator: String? = null,
    @ProtoNumber(903) var ebookBookmarks: List<BackupEbookBookmark> = emptyList(),
    @ProtoNumber(904) var ebookAnnotations: List<BackupEbookAnnotation> = emptyList(),
) {
    fun toChapterImpl(): Chapter {
        val parsedMemo = this@BackupChapter.memo.toJsonObject()
        val mergedMemo = if (!ebookLocator.isNullOrBlank() && "ebookLocator" !in parsedMemo) {
            val elem = runCatching { Json.parseToJsonElement(ebookLocator!!) }.getOrNull()
                ?: JsonPrimitive(ebookLocator)
            JsonObject(parsedMemo + ("ebookLocator" to elem))
        } else {
            parsedMemo
        }
        return Chapter.create().copy(
            url = this@BackupChapter.url,
            name = this@BackupChapter.name,
            chapterNumber = this@BackupChapter.chapterNumber.toDouble(),
            scanlator = this@BackupChapter.scanlator,
            read = this@BackupChapter.read,
            bookmark = this@BackupChapter.bookmark,
            // Only untrusted source of this value, and a truncating narrow can land negative
            lastPageRead = this@BackupChapter.lastPageRead.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            dateFetch = Instant.fromEpochMilliseconds(this@BackupChapter.dateFetch),
            dateUpload = this@BackupChapter.dateUpload.toInstantOrNull(),
            sourceOrder = this@BackupChapter.sourceOrder,
            memo = mergedMemo,
        )
    }
}

fun Chapter.toBackupChapter(
    bookmarks: List<EbookBookmark> = emptyList(),
    annotations: List<EbookAnnotation> = emptyList(),
): BackupChapter {
    val locatorElement = memo["ebookLocator"]
    val locatorStr = when (locatorElement) {
        null -> null
        is JsonPrimitive -> if (locatorElement.isString) locatorElement.content else locatorElement.toString()
        else -> locatorElement.toString()
    }
    return BackupChapter(
        url = url,
        name = name,
        chapterNumber = chapterNumber.toFloat(),
        scanlator = scanlator,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead.toLong(),
        dateFetch = dateFetch.toEpochMilliseconds(),
        dateUpload = dateUpload.toEpochMillisOrZero(),
        sourceOrder = sourceOrder,
        memo = memo.toByteArray(),
        ebookLocator = locatorStr,
        ebookBookmarks = bookmarks.map { it.toBackupEbookBookmark() },
        ebookAnnotations = annotations.map { it.toBackupEbookAnnotation() },
    )
}
