package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The fork's backup additions are read by TachiMana as well, so their wire format is a contract
 * rather than a detail. These pin the bytes, not just a round trip through the same code.
 */
@OptIn(ExperimentalSerializationApi::class)
class BackupSchemaTest {

    private val proto = ProtoBuf

    @Test
    fun `installed extensions are written under tag 900`() {
        val backup = Backup(backupManga = emptyList(), backupExtensions = listOf(BackupExtension(pkgName = "a")))
        val bytes = proto.encodeToByteArray(Backup.serializer(), backup).toUByteList()

        // (900 << 3) | 2, as a varint
        assertEquals(listOf(0xA2u, 0x38u).map { it.toUByte() }, bytes.take(2))
    }

    @Test
    fun `source ids are unpacked`() {
        val bytes = proto.encodeToByteArray(
            BackupExtension.serializer(),
            BackupExtension(pkgName = "a", sourceIds = listOf(1L, 2L)),
        ).toUByteList()

        // One varint key per id, (7 << 3) | 0, and never the packed form (7 << 3) | 2
        assertEquals(2, bytes.count { it == 0x38u.toUByte() })
        assertFalse(0x3Au.toUByte() in bytes)
    }

    @Test
    fun `downloaded is tag 900 on a chapter and absent when false`() {
        val downloaded = proto.encodeToByteArray(
            BackupChapter.serializer(),
            BackupChapter(url = "u", name = "n", downloaded = true),
        ).toUByteList()
        val notDownloaded = proto.encodeToByteArray(
            BackupChapter.serializer(),
            BackupChapter(url = "u", name = "n"),
        ).toUByteList()

        // (900 << 3) | 0, then true
        assertTrue(downloaded.windowed(3).contains(listOf(0xA0u, 0x38u, 0x01u).map { it.toUByte() }))
        assertFalse(notDownloaded.windowed(2).contains(listOf(0xA0u, 0x38u).map { it.toUByte() }))
    }

    @Test
    fun `on server is tag 901 and independent of downloaded`() {
        val bytes = proto.encodeToByteArray(
            BackupChapter.serializer(),
            BackupChapter(url = "u", name = "n", onServer = true),
        ).toUByteList()

        // (901 << 3) | 0, then true; and nothing claiming it is on the device
        assertTrue(bytes.windowed(3).contains(listOf(0xA8u, 0x38u, 0x01u).map { it.toUByte() }))
        assertFalse(bytes.windowed(2).contains(listOf(0xA0u, 0x38u).map { it.toUByte() }))
    }

    @Test
    fun `round trips and reads backups without the new tags`() {
        val extension = BackupExtension(
            pkgName = "eu.kanade.tachiyomi.extension.en.example",
            name = "Example",
            versionCode = 12,
            versionName = "1.4.12",
            lang = "en",
            repoIndexUrl = "https://example.org/index.min.json",
            sourceIds = listOf(1L, -2L),
            signatureHash = "abc",
        )
        val decoded = proto.decodeFromByteArray(
            Backup.serializer(),
            proto.encodeToByteArray(Backup.serializer(), Backup(emptyList(), backupExtensions = listOf(extension))),
        ).backupExtensions.single()

        assertEquals(extension.pkgName, decoded.pkgName)
        assertEquals(extension.versionCode, decoded.versionCode)
        assertEquals(extension.repoIndexUrl, decoded.repoIndexUrl)
        assertEquals(extension.sourceIds, decoded.sourceIds)
        assertEquals(extension.signatureHash, decoded.signatureHash)

        val old = proto.encodeToByteArray(Backup.serializer(), Backup(emptyList()))
        assertTrue(proto.decodeFromByteArray(Backup.serializer(), old).backupExtensions.isEmpty())
    }

    @Test
    fun `NAS connection is tag 901 on a backup and round trips`() {
        val remote = BackupRemoteStorage(
            host = "nas.example.test",
            port = 5006,
            useHttps = true,
            folder = "manga/preview",
            username = "reader",
            encryptedPassword = byteArrayOf(1, 2, 3),
            role = "ARCHIVE",
        )
        val encoded = proto.encodeToByteArray(Backup.serializer(), Backup(emptyList(), remoteStorage = remote))

        // (901 << 3) | 2, as a varint
        assertEquals(listOf(0xAAu, 0x38u).map { it.toUByte() }, encoded.toUByteList().take(2))

        val decoded = proto.decodeFromByteArray(Backup.serializer(), encoded).remoteStorage!!
        assertEquals(remote.host, decoded.host)
        assertEquals(remote.port, decoded.port)
        assertEquals(remote.useHttps, decoded.useHttps)
        assertEquals(remote.folder, decoded.folder)
        assertEquals(remote.username, decoded.username)
        assertEquals(remote.role, decoded.role)
        assertTrue(remote.encryptedPassword!!.contentEquals(decoded.encryptedPassword))

        val old = proto.encodeToByteArray(Backup.serializer(), Backup(emptyList()))
        assertEquals(null, proto.decodeFromByteArray(Backup.serializer(), old).remoteStorage)
    }

    @Test
    fun `BackupManga tags 902 and 903 round trip and preserve mediaType and ebookFormat`() {
        val manga = BackupManga(
            source = 0L,
            url = "Book.epub",
            title = "Book",
            mediaType = 1,
            ebookFormat = "epub",
        )
        val encoded = proto.encodeToByteArray(BackupManga.serializer(), manga).toUByteList()
        // (902 << 3) | 0 = 0xB0 0x38, value 1
        assertTrue(encoded.windowed(3).contains(listOf(0xB0u, 0x38u, 0x01u).map { it.toUByte() }))
        // (903 << 3) | 2 = 0xBA 0x38
        assertTrue(encoded.windowed(2).contains(listOf(0xBAu, 0x38u).map { it.toUByte() }))

        val decoded = proto.decodeFromByteArray(
            BackupManga.serializer(),
            proto.encodeToByteArray(BackupManga.serializer(), manga),
        )
        assertEquals(1, decoded.mediaType)
        assertEquals("epub", decoded.ebookFormat)
        val domain = decoded.getMangaImpl()
        assertEquals(1L, domain.mediaType)
        assertEquals("epub", domain.ebookFormat)
    }

    @Test
    fun `BackupChapter tags 902 903 904 and study models round trip`() {
        val bm = BackupEbookBookmark(
            locator = """{"spineIndex":2,"charOffset":42}""",
            label = "Chapter 3",
            excerpt = "Some text",
            createdAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_001_000L,
            deletedAt = null,
        )
        val ann = BackupEbookAnnotation(
            syncUuid = "uuid-1",
            locatorStart = """{"spineIndex":2,"charOffset":10}""",
            locatorEnd = """{"spineIndex":2,"charOffset":20}""",
            selectedText = "highlight",
            note = "important",
            color = "green",
            createdAt = 1_700_000_000_000L,
            modifiedAt = 1_700_000_002_000L,
            deletedAt = 1_700_000_003_000L,
        )
        val ch = BackupChapter(
            url = "Book.epub",
            name = "Book",
            ebookLocator = """{"spineIndex":2,"charOffset":42,"fraction":0.25}""",
            ebookBookmarks = listOf(bm),
            ebookAnnotations = listOf(ann),
        )
        val bytes = proto.encodeToByteArray(BackupChapter.serializer(), ch)
        val ubytes = bytes.toUByteList()
        // (902 << 3) | 2 = 0xB2 0x38; (903 << 3) | 2 = 0xBA 0x38; (904 << 3) | 2 = 0xC2 0x38
        assertTrue(ubytes.windowed(2).contains(listOf(0xB2u, 0x38u).map { it.toUByte() }))
        assertTrue(ubytes.windowed(2).contains(listOf(0xBAu, 0x38u).map { it.toUByte() }))
        assertTrue(ubytes.windowed(2).contains(listOf(0xC2u, 0x38u).map { it.toUByte() }))

        val decoded = proto.decodeFromByteArray(BackupChapter.serializer(), bytes)
        assertEquals(ch.ebookLocator, decoded.ebookLocator)
        assertEquals(listOf(bm), decoded.ebookBookmarks)
        assertEquals(listOf(ann), decoded.ebookAnnotations)
        val domainCh = decoded.toChapterImpl()
        assertTrue("ebookLocator" in domainCh.memo)
    }

    private fun ByteArray.toUByteList() = map { it.toUByte() }
}
