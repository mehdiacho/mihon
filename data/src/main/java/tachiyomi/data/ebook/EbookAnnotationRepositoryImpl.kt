package tachiyomi.data.ebook

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.repository.EbookAnnotationRepository
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class EbookAnnotationRepositoryImpl(
    private val database: Database,
) : EbookAnnotationRepository {

    override suspend fun getByMangaId(mangaId: Long): List<EbookAnnotation> {
        return database.ebook_annotationQueries
            .getByMangaId(mangaId, EbookMapper::mapAnnotation)
            .awaitAsList()
    }

    override fun getByMangaIdAsFlow(mangaId: Long): Flow<List<EbookAnnotation>> {
        return database.ebook_annotationQueries
            .getByMangaId(mangaId, EbookMapper::mapAnnotation)
            .subscribeToList()
    }

    override suspend fun getByChapterId(chapterId: Long): List<EbookAnnotation> {
        return database.ebook_annotationQueries
            .getByChapterId(chapterId, EbookMapper::mapAnnotation)
            .awaitAsList()
    }

    override fun getByChapterIdAsFlow(chapterId: Long): Flow<List<EbookAnnotation>> {
        return database.ebook_annotationQueries
            .getByChapterId(chapterId, EbookMapper::mapAnnotation)
            .subscribeToList()
    }

    override suspend fun getByMangaIdsIncludingDeleted(mangaIds: List<Long>): Map<Long, List<EbookAnnotation>> {
        if (mangaIds.isEmpty()) return emptyMap()
        return database.ebook_annotationQueries
            .getByMangaIdsIncludingDeleted(mangaIds, EbookMapper::mapAnnotation)
            .awaitAsList()
            .groupBy { it.mangaId }
    }

    override suspend fun getBySyncUuid(syncUuid: String): EbookAnnotation? {
        return database.ebook_annotationQueries
            .getBySyncUuid(syncUuid, EbookMapper::mapAnnotation)
            .awaitAsOneOrNull()
    }

    override suspend fun upsert(annotation: EbookAnnotation): EbookAnnotation {
        return database.ebook_annotationQueries
            .upsert(
                syncUuid = annotation.syncUuid,
                mangaId = annotation.mangaId,
                chapterId = annotation.chapterId,
                locatorStart = annotation.locatorStart,
                locatorEnd = annotation.locatorEnd,
                selectedText = annotation.selectedText,
                note = annotation.note,
                color = annotation.color,
                createdAt = annotation.createdAt,
                modifiedAt = annotation.modifiedAt,
                deletedAt = annotation.deletedAt,
                mapper = EbookMapper::mapAnnotation,
            )
            .awaitAsOne()
    }

    override suspend fun softDelete(syncUuid: String, deletedAt: Instant): EbookAnnotation? {
        return database.ebook_annotationQueries
            .softDelete(
                deletedAt = deletedAt,
                syncUuid = syncUuid,
                mapper = EbookMapper::mapAnnotation,
            )
            .awaitAsOneOrNull()
    }
}
