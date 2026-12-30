package tachiyomi.source.local

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.io.Format
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalSourceEbookTest {

    @TempDir
    lateinit var tempDir: File

    private fun setupSource(): Pair<LocalSource, File> {
        val localDir = File(tempDir, "local").apply { mkdirs() }
        val appFilesDir = File(tempDir, "app_files").apply { mkdirs() }
        val appCacheDir = File(tempDir, "cache").apply { mkdirs() }
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(any()) } returns null
            every { filesDir } returns appFilesDir
            every { cacheDir } returns appCacheDir
        }
        val storageManager = mockk<StorageManager> {
            every { getLocalSourceDirectory() } returns UniFile.fromFile(localDir)
        }
        val fs = LocalSourceFileSystem(storageManager)
        val coverManager = LocalCoverManager(context, fs)
        return LocalSource(context, fs, coverManager) to localDir
    }

    @Test
    fun `supported extensions and single-file path resolution work`() {
        val (_, localDir) = setupSource()
        val storageManager = mockk<StorageManager> {
            every { getLocalSourceDirectory() } returns UniFile.fromFile(localDir)
        }
        val fs = LocalSourceFileSystem(storageManager)

        assertTrue(fs.isSupportedEbookFile("Book.epub"))
        assertTrue(fs.isSupportedEbookFile("BOOK.PDF"))
        assertTrue(fs.isSupportedEbookFile("Novel.fb2"))
        assertTrue(fs.isSupportedEbookFile("Novel.FB2.ZIP"))
        assertTrue(fs.isSupportedEbookFile("Old.mobi"))
        assertTrue(fs.isSupportedEbookFile("Kindle.azw3"))
        assertTrue(fs.isSupportedEbookFile("Notes.txt"))
        assertFalse(fs.isSupportedEbookFile("Chapter 1.cbz"))
        assertFalse(fs.isSupportedEbookFile("cover.jpg"))

        assertEquals("Novel", fs.stripEbookExtension("Novel.fb2.zip"))
        assertEquals("Book", fs.stripEbookExtension("Book.epub"))

        File(localDir, "Single.epub").writeBytes(buildReflowableEpub())
        val folder = File(localDir, "FolderBook").apply { mkdirs() }
        File(folder, "Vol 1.epub").writeBytes(buildReflowableEpub())

        assertNotNull(fs.getSingleBookFile("Single.epub"))
        assertNull(fs.getMangaDirectory("Single.epub"))
        assertNotNull(fs.resolveChapterFile("Single.epub"))
        assertNotNull(fs.resolveChapterFile("FolderBook/Vol 1.epub"))
        assertNull(fs.resolveChapterFile("../escape.epub"))
    }

    @Test
    fun `getSearchManga discovers single-file ebooks and folder books`() = runTest {
        val (source, localDir) = setupSource()
        File(localDir, "Alpha.txt").writeText("Chapter 1\n\nHello world from text book.")
        File(localDir, "Beta.epub").writeBytes(buildReflowableEpub())
        File(localDir, "Comic.epub").writeBytes(buildComicEpub())
        File(localDir, "MangaDir").apply { mkdirs() }

        val page = source.getSearchManga(1, "", FilterList())
        val urls = page.mangas.map { it.url }.toSet()
        assertEquals(setOf("Alpha.txt", "Beta.epub", "Comic.epub", "MangaDir"), urls)

        val alpha = page.mangas.first { it.url == "Alpha.txt" }
        assertEquals("Alpha", alpha.title)
        assertEquals("ebook", (alpha.memo["mediaType"] as? JsonPrimitive)?.contentOrNull)
        assertEquals("txt", (alpha.memo["ebookFormat"] as? JsonPrimitive)?.contentOrNull)

        val beta = page.mangas.first { it.url == "Beta.epub" }
        assertEquals("ebook", (beta.memo["mediaType"] as? JsonPrimitive)?.contentOrNull)

        val comic = page.mangas.first { it.url == "Comic.epub" }
        assertNull((comic.memo["mediaType"] as? JsonPrimitive)?.contentOrNull)
    }

    @Test
    fun `single-file book skips noxml, extracts metadata & cover, and resolves chapter without slash`() = runTest {
        val (source, localDir) = setupSource()
        val epubFile = File(localDir, "Dune.epub").apply { writeBytes(buildReflowableEpub(withCover = true)) }

        val sManga = SManga.create().apply {
            url = "Dune.epub"
            title = "Dune"
        }
        val update = source.getMangaUpdate(sManga, emptyList(), fetchDetails = true, fetchChapters = true)
        assertEquals("Dune Novel", update.manga.title)
        assertEquals("Frank Herbert", update.manga.author)
        assertEquals("ebook", (update.manga.memo["mediaType"] as? JsonPrimitive)?.contentOrNull)
        assertEquals("epub", (update.manga.memo["ebookFormat"] as? JsonPrimitive)?.contentOrNull)
        assertNotNull(update.manga.thumbnail_url)
        assertFalse(File(localDir, ".noxml").exists())
        assertTrue(epubFile.exists())

        assertEquals(1, update.chapters.size)
        val ch = update.chapters.single()
        assertEquals("Dune.epub", ch.url)
        assertTrue(source.getFormat(ch) is Format.Epub)
    }

    @Test
    fun `drm protected epub surfaces clear DRM error`() = runTest {
        val (source, localDir) = setupSource()
        File(localDir, "Locked.epub").writeBytes(buildDrmEpub())

        val sManga = SManga.create().apply {
            url = "Locked.epub"
            title = "Locked"
        }
        val err = assertThrows(Exception::class.java) {
            kotlinx.coroutines.runBlocking {
                source.getMangaUpdate(sManga, emptyList(), fetchDetails = true, fetchChapters = false)
            }
        }
        assertTrue(err.message?.contains("DRM-protected books are not supported") == true)
    }

    private fun buildReflowableEpub(withCover: Boolean = false): ByteArray {
        val bodyText = "This is a long enough paragraph of reflowable book text. ".repeat(8)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            val coverItem = if (withCover) {
                """<item id="cover" href="cover.png" media-type="image/png" properties="cover-image"/>"""
            } else {
                ""
            }
            zip.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Dune Novel</dc:title>
                    <dc:creator>Frank Herbert</dc:creator>
                    <dc:description>Arrakis</dc:description>
                    <dc:subject>Sci-Fi</dc:subject>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    $coverItem
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write(
                """
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body><h1>Chapter 1</h1><p>$bodyText</p></body>
                </html>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            if (withCover) {
                zip.putNextEntry(ZipEntry("OEBPS/cover.png"))
                // 1x1 PNG header
                zip.write(
                    byteArrayOf(
                        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                    ),
                )
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun buildComicEpub(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """
                <?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Comic Book</dc:title>
                  </metadata>
                  <manifest>
                    <item id="p1" href="p1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="p1"/></spine>
                </package>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/p1.xhtml"))
            val pageHtml =
                """<html xmlns="http://www.w3.org/1999/xhtml"><body><img src="img1.jpg"/></body></html>"""
            zip.write(pageHtml.toByteArray())
            zip.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun buildDrmEpub(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("META-INF/encryption.xml"))
            zip.write("<encryption/>".toByteArray())
            zip.closeEntry()
        }
        return baos.toByteArray()
    }
}
