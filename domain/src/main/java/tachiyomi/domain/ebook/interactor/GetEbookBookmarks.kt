package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.repository.EbookBookmarkRepository

@Inject
class GetEbookBookmarks(
    private val repository: EbookBookmarkRepository,
) {
    suspend fun awaitByMangaId(mangaId: Long): List<EbookBookmark> = repository.getByMangaId(mangaId)

    fun subscribeByMangaId(mangaId: Long): Flow<List<EbookBookmark>> = repository.getByMangaIdAsFlow(mangaId)

    suspend fun awaitByChapterId(chapterId: Long): List<EbookBookmark> = repository.getByChapterId(chapterId)

    fun subscribeByChapterId(chapterId: Long): Flow<List<EbookBookmark>> = repository.getByChapterIdAsFlow(chapterId)
}
