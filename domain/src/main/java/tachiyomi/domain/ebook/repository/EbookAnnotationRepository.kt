package tachiyomi.domain.ebook.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.ebook.model.EbookAnnotation
import kotlin.time.Instant

interface EbookAnnotationRepository {

    suspend fun getByMangaId(mangaId: Long): List<EbookAnnotation>

    fun getByMangaIdAsFlow(mangaId: Long): Flow<List<EbookAnnotation>>

    suspend fun getByChapterId(chapterId: Long): List<EbookAnnotation>

    fun getByChapterIdAsFlow(chapterId: Long): Flow<List<EbookAnnotation>>

    suspend fun getByMangaIdsIncludingDeleted(mangaIds: List<Long>): Map<Long, List<EbookAnnotation>>

    suspend fun getBySyncUuid(syncUuid: String): EbookAnnotation?

    suspend fun upsert(annotation: EbookAnnotation): EbookAnnotation

    suspend fun softDelete(syncUuid: String, deletedAt: Instant): EbookAnnotation?
}
