package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.repository.EbookBookmarkRepository
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class DeleteEbookBookmark(
    private val repository: EbookBookmarkRepository,
) {
    suspend fun await(chapterId: Long, locator: String, now: Instant = Clock.System.now()): EbookBookmark? {
        return repository.softDelete(chapterId, locator, now)
    }
}
