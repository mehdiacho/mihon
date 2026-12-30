package tachiyomi.domain.ebook.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.ebook.model.EbookBookmark
import kotlin.time.Instant

interface EbookBookmarkRepository {

    suspend fun getByMangaId(mangaId: Long): List<EbookBookmark>

    fun getByMangaIdAsFlow(mangaId: Long): Flow<List<EbookBookmark>>

    suspend fun getByChapterId(chapterId: Long): List<EbookBookmark>

    fun getByChapterIdAsFlow(chapterId: Long): Flow<List<EbookBookmark>>

    suspend fun getByMangaIdsIncludingDeleted(mangaIds: List<Long>): Map<Long, List<EbookBookmark>>

    suspend fun getByChapterAndLocator(chapterId: Long, locator: String): EbookBookmark?

    suspend fun upsert(bookmark: EbookBookmark): EbookBookmark

    suspend fun softDelete(chapterId: Long, locator: String, deletedAt: Instant): EbookBookmark?
}
