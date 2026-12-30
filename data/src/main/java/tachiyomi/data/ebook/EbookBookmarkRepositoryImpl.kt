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
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.repository.EbookBookmarkRepository
import kotlin.time.Instant

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class EbookBookmarkRepositoryImpl(
    private val database: Database,
) : EbookBookmarkRepository {

    override suspend fun getByMangaId(mangaId: Long): List<EbookBookmark> {
        return database.ebook_bookmarkQueries
            .getByMangaId(mangaId, EbookMapper::mapBookmark)
            .awaitAsList()
    }

    override fun getByMangaIdAsFlow(mangaId: Long): Flow<List<EbookBookmark>> {
        return database.ebook_bookmarkQueries
            .getByMangaId(mangaId, EbookMapper::mapBookmark)
            .subscribeToList()
    }

    override suspend fun getByChapterId(chapterId: Long): List<EbookBookmark> {
        return database.ebook_bookmarkQueries
            .getByChapterId(chapterId, EbookMapper::mapBookmark)
            .awaitAsList()
    }

    override fun getByChapterIdAsFlow(chapterId: Long): Flow<List<EbookBookmark>> {
        return database.ebook_bookmarkQueries
            .getByChapterId(chapterId, EbookMapper::mapBookmark)
            .subscribeToList()
    }

    override suspend fun getByMangaIdsIncludingDeleted(mangaIds: List<Long>): Map<Long, List<EbookBookmark>> {
        if (mangaIds.isEmpty()) return emptyMap()
        return database.ebook_bookmarkQueries
            .getByMangaIdsIncludingDeleted(mangaIds, EbookMapper::mapBookmark)
            .awaitAsList()
            .groupBy { it.mangaId }
    }

    override suspend fun getByChapterAndLocator(chapterId: Long, locator: String): EbookBookmark? {
        return database.ebook_bookmarkQueries
            .getByChapterAndLocator(chapterId, locator, EbookMapper::mapBookmark)
            .awaitAsOneOrNull()
    }

    override suspend fun upsert(bookmark: EbookBookmark): EbookBookmark {
        return database.ebook_bookmarkQueries
            .upsert(
                mangaId = bookmark.mangaId,
                chapterId = bookmark.chapterId,
                locator = bookmark.locator,
                label = bookmark.label,
                excerpt = bookmark.excerpt,
                createdAt = bookmark.createdAt,
                modifiedAt = bookmark.modifiedAt,
                deletedAt = bookmark.deletedAt,
                mapper = EbookMapper::mapBookmark,
            )
            .awaitAsOne()
    }

    override suspend fun softDelete(chapterId: Long, locator: String, deletedAt: Instant): EbookBookmark? {
        return database.ebook_bookmarkQueries
            .softDelete(
                deletedAt = deletedAt,
                chapterId = chapterId,
                locator = locator,
                mapper = EbookMapper::mapBookmark,
            )
            .awaitAsOneOrNull()
    }
}
