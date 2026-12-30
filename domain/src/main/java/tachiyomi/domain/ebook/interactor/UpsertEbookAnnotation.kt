package tachiyomi.domain.ebook.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.repository.EbookAnnotationRepository

@Inject
class UpsertEbookAnnotation(
    private val repository: EbookAnnotationRepository,
) {
    suspend fun await(annotation: EbookAnnotation): EbookAnnotation = repository.upsert(annotation)
}
