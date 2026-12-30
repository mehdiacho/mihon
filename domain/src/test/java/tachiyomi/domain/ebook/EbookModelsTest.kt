package tachiyomi.domain.ebook

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.model.LibraryMediaFilter
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Instant

class EbookModelsTest {

    @Test
    fun `manga defaults to manga mediaType and null ebookFormat`() {
        val manga = Manga.create()
        assertEquals(Manga.MEDIA_TYPE_MANGA, manga.mediaType)
        assertNull(manga.ebookFormat)
        assertFalse(manga.isEbook)

        val ebook = manga.copy(mediaType = Manga.MEDIA_TYPE_EBOOK, ebookFormat = "epub")
        assertTrue(ebook.isEbook)
        assertEquals("epub", ebook.ebookFormat)
    }

    @Test
    fun `libraryManga inherits manga mediaType and ebookFormat by default`() {
        val manga = Manga.create().copy(id = 42L, mediaType = Manga.MEDIA_TYPE_EBOOK, ebookFormat = "pdf")
        val lib = LibraryManga(
            manga = manga,
            categories = listOf(0L),
            totalChapters = 1L,
            readCount = 0L,
            bookmarkCount = 0L,
            latestUpload = null,
            chapterFetchedAt = null,
            lastRead = null,
        )
        assertTrue(lib.isEbook)
        assertEquals(Manga.MEDIA_TYPE_EBOOK, lib.mediaType)
        assertEquals("pdf", lib.ebookFormat)
    }

    @Test
    fun `bookmark and annotation deleted state reflects deletedAt`() {
        val t = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val bm = EbookBookmark(locator = "{}", createdAt = t, modifiedAt = t)
        assertFalse(bm.isDeleted)
        assertTrue(bm.copy(deletedAt = t).isDeleted)

        val ann = EbookAnnotation(
            syncUuid = "u1",
            locatorStart = "s",
            locatorEnd = "e",
            selectedText = "hi",
            createdAt = t,
            modifiedAt = t,
        )
        assertFalse(ann.isDeleted)
        assertEquals(EbookAnnotation.COLOR_YELLOW, ann.color)
        assertTrue(ann.copy(deletedAt = t).isDeleted)
    }

    @Test
    fun `libraryMediaFilter contains ALL MANGA BOOKS`() {
        assertEquals(
            listOf(LibraryMediaFilter.ALL, LibraryMediaFilter.MANGA, LibraryMediaFilter.BOOKS),
            LibraryMediaFilter.entries,
        )
    }
}
