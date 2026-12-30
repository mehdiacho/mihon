package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.repository.EbookAnnotationRepository
import kotlin.time.Clock
import kotlin.time.Instant

@Inject
class DeleteEbookAnnotation(
    private val repository: EbookAnnotationRepository,
) {
    suspend fun await(syncUuid: String, now: Instant = Clock.System.now()): EbookAnnotation? {
        return repository.softDelete(syncUuid, now)
    }
}
