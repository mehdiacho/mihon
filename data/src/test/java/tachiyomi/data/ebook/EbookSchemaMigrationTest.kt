package tachiyomi.data.ebook

import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.async.coroutines.awaitCreate
import app.cash.sqldelight.async.coroutines.awaitMigrate
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.Database
import tachiyomi.data.manga.MangaMapper
import kotlin.time.Instant

class EbookSchemaMigrationTest {

    private class RecordingSqlDriver : SqlDriver {
        val executedSql = mutableListOf<String>()

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            executedSql.add(sql)
            @Suppress("UNCHECKED_CAST")
            return QueryResult.Value(Unit as R)
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            executedSql.add(sql)
            return QueryResult.Value(0L)
        }

        override fun newTransaction(): QueryResult<Transacter.Transaction> {
            return QueryResult.Value(
                object : Transacter.Transaction() {
                    override val enclosingTransaction: Transacter.Transaction? = null
                    override fun endTransaction(successful: Boolean): QueryResult<Unit> = QueryResult.Unit
                },
            )
        }

        override fun currentTransaction(): Transacter.Transaction? = null
        override fun addListener(vararg queryKeys: String, listener: Query.Listener) {}
        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {}
        override fun notifyListeners(vararg queryKeys: String) {}
        override fun close() {}
    }

    @Test
    fun `schema version is 22`() {
        assertEquals(22L, Database.Schema.version)
    }

    @Test
    fun `v21 to v22 migration adds media_type to category`() = runTest {
        val driver = RecordingSqlDriver()
        Database.Schema.awaitMigrate(driver, 21L, 22L)

        val joined = driver.executedSql.joinToString("\n")
        assertTrue(joined.contains("ALTER TABLE category ADD COLUMN media_type INTEGER NOT NULL DEFAULT 0"))
    }

    @Test
    fun `v20 to v21 migration alters manga, recreates libraryView, and creates ebook study tables`() = runTest {
        val driver = RecordingSqlDriver()
        Database.Schema.awaitMigrate(driver, 20L, 21L)

        val joined = driver.executedSql.joinToString("\n")
        assertTrue(joined.contains("DROP VIEW libraryView"))
        assertTrue(joined.contains("ALTER TABLE manga ADD COLUMN media_type INTEGER NOT NULL DEFAULT 0"))
        assertTrue(joined.contains("ALTER TABLE manga ADD COLUMN ebook_format TEXT"))
        assertTrue(joined.contains("CREATE VIEW libraryView"))
        assertTrue(joined.contains("CREATE TABLE ebook_bookmark"))
        assertTrue(joined.contains("CREATE TABLE ebook_annotation"))
    }

    @Test
    fun `fresh schema creation at v21 includes media_type, ebook_format, and study tables`() = runTest {
        val driver = RecordingSqlDriver()
        Database.Schema.awaitCreate(driver)

        val joined = driver.executedSql.joinToString("\n")
        assertTrue(joined.contains("media_type INTEGER NOT NULL DEFAULT 0"))
        assertTrue(joined.contains("ebook_format TEXT"))
        assertTrue(joined.contains("CREATE TABLE ebook_bookmark"))
        assertTrue(joined.contains("CREATE TABLE ebook_annotation"))
    }

    @Test
    fun `MangaMapper and EbookMapper map mediaType, ebookFormat, bookmarks, and annotations`() {
        val now = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val manga = MangaMapper.mapManga(
            id = 1L,
            sourceId = 0L,
            remoteUrl = "Book.epub",
            remoteTitle = "Book",
            remoteAuthor = "Author",
            remoteArtist = null,
            remoteDescription = "Desc",
            remoteGenre = listOf("Sci-Fi"),
            remoteStatus = 0L,
            remoteCover = null,
            remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            remoteMemo = JsonObject(emptyMap()),
            userFavoriteAt = now,
            userNotes = "",
            userReaderFlags = 0L,
            userChapterFlags = 0L,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = 0L,
            stateCoverLastModified = null,
            stateInitialized = true,
            mediaType = 1L,
            ebookFormat = "epub",
        )
        assertTrue(manga.isEbook)
        assertEquals("epub", manga.ebookFormat)

        val libManga = MangaMapper.mapLibraryManga(
            id = 2L,
            sourceId = 0L,
            remoteUrl = "Legacy.cbz",
            remoteTitle = "Legacy",
            remoteAuthor = null,
            remoteArtist = null,
            remoteDescription = null,
            remoteGenre = null,
            remoteStatus = 0L,
            remoteCover = null,
            remoteUpdateStrategy = UpdateStrategy.ALWAYS_UPDATE,
            remoteMemo = JsonObject(emptyMap()),
            userFavoriteAt = now,
            userNotes = "",
            userReaderFlags = 0L,
            userChapterFlags = 0L,
            stateChapterLastUpdate = null,
            stateChapterNextUpdate = null,
            stateChapterFetchInterval = 0L,
            stateCoverLastModified = null,
            stateInitialized = true,
            mediaType = 0L,
            ebookFormat = null,
            totalCount = 1L,
            readCount = 0.0,
            latestUpload = null,
            chapterFetchedAt = null,
            lastRead = null,
            bookmarkCount = 0.0,
            categories = "0",
        )
        assertEquals(0L, libManga.mediaType)
        assertNull(libManga.ebookFormat)

        val bm = EbookMapper.mapBookmark(1L, 1L, 10L, "loc", "Label", "Excerpt", now, now, null)
        assertEquals("loc", bm.locator)

        val ann = EbookMapper.mapAnnotation(
            1L, "uuid-1", 1L, 10L, "s", "e", "txt", "note", "yellow", now, now, null,
        )
        assertEquals("uuid-1", ann.syncUuid)
    }
}
