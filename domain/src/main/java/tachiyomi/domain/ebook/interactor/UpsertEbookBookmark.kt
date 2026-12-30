package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.repository.EbookBookmarkRepository
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class UpsertEbookBookmark(
    private val repository: EbookBookmarkRepository,
) {
    suspend fun await(bookmark: EbookBookmark): EbookBookmark = repository.upsert(bookmark)

    suspend fun await(
        mangaId: Long,
        chapterId: Long,
        locator: String,
        label: String = "",
        excerpt: String = "",
        now: Instant = Clock.System.now(),
    ): EbookBookmark {
        val existing = repository.getByChapterAndLocator(chapterId, locator)
        val bookmark = EbookBookmark(
            id = existing?.id ?: 0L,
            mangaId = mangaId,
            chapterId = chapterId,
            locator = locator,
            label = label,
            excerpt = excerpt,
            createdAt = existing?.createdAt ?: now,
            modifiedAt = now,
            deletedAt = null,
        )
        return repository.upsert(bookmark)
    }
}
