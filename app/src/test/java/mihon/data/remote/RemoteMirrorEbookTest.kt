package mihon.data.remote

import eu.kanade.tachiyomi.data.download.DownloadProvider
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RemoteMirrorEbookTest {

    @Test
    fun `cacheExtensionFor preserves ebook extensions and defaults to cbz`() {
        assertEquals("epub", RemoteMirror.cacheExtensionFor("Dune.epub"))
        assertEquals("pdf", RemoteMirror.cacheExtensionFor("Paper.PDF"))
        assertEquals("fb2.zip", RemoteMirror.cacheExtensionFor("Novel.fb2.zip"))
        assertEquals("mobi", RemoteMirror.cacheExtensionFor("Old.mobi"))
        assertEquals("azw3", RemoteMirror.cacheExtensionFor("Kindle.azw3"))
        assertEquals("txt", RemoteMirror.cacheExtensionFor("Notes.txt"))
        assertEquals("cbz", RemoteMirror.cacheExtensionFor("Ch 1.cbz"))
        assertEquals("cbz", RemoteMirror.cacheExtensionFor(null))
    }

    @Test
    fun `isEbookFileName recognizes all supported ebook formats`() {
        listOf("a.epub", "b.PDF", "c.fb2", "d.fb2.zip", "e.mobi", "f.azw3", "g.txt").forEach {
            assertTrue(RemoteMirror.isEbookFileName(it), it)
        }
        assertFalse(RemoteMirror.isEbookFileName("ch1.cbz"))
        assertFalse(RemoteMirror.isEbookFileName("cover.jpg"))
    }

    @Test
    fun `remoteChapterFileNames for ebooks uses native extension instead of cbz`() {
        val provider = mockk<DownloadProvider>()
        every { provider.getValidChapterDirNames(any(), any(), any()) } returns listOf("Ch 1", "Ch 1.cbz")

        val ebookCandidates = provider.remoteChapterFileNames(
            name = "Dune",
            scanlator = null,
            url = "Dune.epub",
            isEbook = true,
            ebookFormat = "epub",
        )
        assertTrue("Dune.epub" in ebookCandidates)
        assertFalse(ebookCandidates.any { it.endsWith(".cbz") })

        val mangaCandidates = provider.remoteChapterFileNames(
            name = "Ch 1",
            scanlator = null,
            url = "/c1",
            isEbook = false,
            ebookFormat = null,
        )
        assertEquals(listOf("Ch 1.cbz"), mangaCandidates)
    }
}
