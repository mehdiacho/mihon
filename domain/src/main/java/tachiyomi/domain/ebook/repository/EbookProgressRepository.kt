package tachiyomi.domain.ebook.repository

import kotlinx.serialization.json.JsonObject

interface EbookProgressRepository {
    suspend fun updateChapterProgress(
        chapterId: Long,
        read: Boolean? = null,
        lastPageRead: Int? = null,
        locator: JsonObject? = null,
    )
}
