package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.repository.EbookAnnotationRepository

@Inject
class GetEbookAnnotations(
    private val repository: EbookAnnotationRepository,
) {
    suspend fun awaitByMangaId(mangaId: Long): List<EbookAnnotation> = repository.getByMangaId(mangaId)

    fun subscribeByMangaId(mangaId: Long): Flow<List<EbookAnnotation>> = repository.getByMangaIdAsFlow(mangaId)

    suspend fun awaitByChapterId(chapterId: Long): List<EbookAnnotation> = repository.getByChapterId(chapterId)

    fun subscribeByChapterId(chapterId: Long): Flow<List<EbookAnnotation>> = repository.getByChapterIdAsFlow(chapterId)
}
