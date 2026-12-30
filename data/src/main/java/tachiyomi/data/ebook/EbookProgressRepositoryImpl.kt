package tachiyomi.data.ebook

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.JsonObject
import tachiyomi.data.Database
import tachiyomi.domain.ebook.repository.EbookProgressRepository

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class EbookProgressRepositoryImpl(
    private val database: Database,
) : EbookProgressRepository {

    override suspend fun updateChapterProgress(
        chapterId: Long,
        read: Boolean?,
        lastPageRead: Int?,
        locator: JsonObject?,
    ) {
        val current = database.chapterQueries.getChapterById(chapterId).awaitAsOneOrNull() ?: return
        val nextMemo = if (locator != null) {
            JsonObject(current.remote_memo + ("ebookLocator" to locator))
        } else {
            null
        }
        database.chapterQueries.updateFromBackup(
            userRead = read,
            userBookmark = null,
            userLastPageRead = lastPageRead,
            remoteMemo = nextMemo,
            id = chapterId,
        )
    }
}
