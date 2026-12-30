package eu.kanade.tachiyomi.ui.reader.ebook

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import mihon.core.ebook.EbookException
import mihon.core.ebook.EbookFormat
import mihon.core.ebook.EbookLimits
import mihon.data.lansync.DeviceHoldingsStore
import mihon.data.remote.RemoteMirror
import mihon.data.remote.remoteChapterFileNames
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.io.LocalSourceFileSystem
import tachiyomi.source.local.isLocal
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File

@Inject
@SingleIn(AppScope::class)
class EbookChapterResolver(
    private val localSourceFileSystem: LocalSourceFileSystem,
    private val downloadProvider: DownloadProvider,
    private val remoteMirror: RemoteMirror,
    private val deviceHoldings: DeviceHoldingsStore,
) {

    class ResolvedBook(
        val format: EbookFormat,
        val fileName: String,
        val fileSizeBytes: Long,
        private val uniFile: UniFile?,
        private val backingFile: File?,
        private val isTempFile: Boolean,
    ) : Closeable {

        fun readBoundedBytes(): ByteArray {
            if (backingFile != null && backingFile.exists()) {
                val len = backingFile.length()
                if (len > EbookLimits.MAX_BOOK_BYTES) {
                    throw EbookException.TooLargeException(
                        "Book file exceeds maximum allowed size ($len > ${EbookLimits.MAX_BOOK_BYTES})",
                    )
                }
                return backingFile.readBytes()
            }
            val uf = uniFile ?: throw EbookException.InvalidFormatException("Book file unavailable")
            val len = uf.length()
            if (len > EbookLimits.MAX_BOOK_BYTES) {
                throw EbookException.TooLargeException(
                    "Book file exceeds maximum allowed size ($len > ${EbookLimits.MAX_BOOK_BYTES})",
                )
            }
            return uf.openInputStream().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > EbookLimits.MAX_BOOK_BYTES) {
                        throw EbookException.TooLargeException(
                            "Book file exceeds maximum allowed size ($total > ${EbookLimits.MAX_BOOK_BYTES})",
                        )
                    }
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }

        fun requireLocalFileForPdf(cacheDir: File, chapterId: Long): File {
            if (backingFile != null && backingFile.exists()) {
                return backingFile
            }
            val uf = uniFile ?: throw EbookException.InvalidFormatException("PDF file unavailable")
            if (uf.uri.scheme == "file" && !uf.uri.path.isNullOrEmpty()) {
                val direct = File(uf.uri.path!!)
                if (direct.exists()) return direct
            }
            cacheDir.mkdirs()
            val temp = File(cacheDir, "ebook_pdf_${chapterId}_${System.currentTimeMillis()}.pdf")
            uf.openInputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            return temp
        }

        override fun close() {
            if (isTempFile) {
                backingFile?.delete()
            }
        }
    }

    suspend fun resolve(manga: Manga, chapter: Chapter, source: Source): ResolvedBook? {
        // 1. LocalSource single-file or folder layout
        if (manga.isLocal()) {
            val localFile = localSourceFileSystem.resolveChapterFile(chapter.url)
            if (localFile != null && localFile.exists()) {
                val fileName = localFile.name ?: chapter.url.substringAfterLast('/')
                val format = EbookLocatorUtils.resolveBookFormat(manga.ebookFormat, chapter.url, fileName)
                    ?: return null
                val directFile = if (localFile.uri.scheme == "file" && !localFile.uri.path.isNullOrEmpty()) {
                    File(localFile.uri.path!!).takeIf { it.exists() }
                } else {
                    null
                }
                return ResolvedBook(
                    format = format,
                    fileName = fileName,
                    fileSizeBytes = directFile?.length() ?: localFile.length(),
                    uniFile = localFile,
                    backingFile = directFile,
                    isTempFile = false,
                )
            }
        }

        // 2. Downloaded chapter on disk (download provider dir or direct ebook file)
        val downloaded = findDownloadedBookFile(manga, chapter, source)
        if (downloaded != null && downloaded.exists()) {
            val fileName = downloaded.name ?: chapter.url.substringAfterLast('/')
            val format = EbookLocatorUtils.resolveBookFormat(manga.ebookFormat, chapter.url, fileName)
            if (format != null) {
                val directFile = if (downloaded.uri.scheme == "file" && !downloaded.uri.path.isNullOrEmpty()) {
                    File(downloaded.uri.path!!).takeIf { it.exists() }
                } else {
                    null
                }
                return ResolvedBook(
                    format = format,
                    fileName = fileName,
                    fileSizeBytes = directFile?.length() ?: downloaded.length(),
                    uniFile = downloaded,
                    backingFile = directFile,
                    isTempFile = false,
                )
            }
        }

        // 3. NAS-mirrored chapter via RemoteMirror
        val mirrored = fetchFromRemoteMirror(manga, chapter, source)
        if (mirrored != null && mirrored.exists()) {
            val fileName = chapter.url.substringAfterLast('/').ifBlank { mirrored.name }
            val format = EbookLocatorUtils.resolveBookFormat(manga.ebookFormat, chapter.url, fileName)
                ?: EbookLocatorUtils.resolveBookFormat(manga.ebookFormat, chapter.url, mirrored.name)
            if (format != null) {
                return ResolvedBook(
                    format = format,
                    fileName = fileName,
                    fileSizeBytes = mirrored.length(),
                    uniFile = null,
                    backingFile = mirrored,
                    isTempFile = false,
                )
            }
        }

        // 4. Linked peer device via DeviceHoldingsStore
        val fromPeer = fetchFromDeviceHoldings(manga, chapter, source)
        if (fromPeer != null && fromPeer.exists()) {
            val fileName = chapter.url.substringAfterLast('/').ifBlank { chapter.name }
            val format = EbookLocatorUtils.resolveBookFormat(manga.ebookFormat, chapter.url, fileName)
            if (format != null) {
                return ResolvedBook(
                    format = format,
                    fileName = fileName,
                    fileSizeBytes = fromPeer.length(),
                    uniFile = null,
                    backingFile = fromPeer,
                    isTempFile = false,
                )
            }
        }

        return null
    }

    private suspend fun findDownloadedBookFile(manga: Manga, chapter: Chapter, source: Source): UniFile? {
        val mangaDir = downloadProvider.findMangaDir(manga.title, source) ?: return null
        val candidates = downloadProvider.remoteChapterFileNames(
            name = chapter.name,
            scanlator = chapter.scanlator,
            url = chapter.url,
            isEbook = true,
            ebookFormat = manga.ebookFormat,
        )
        for (candidate in candidates) {
            val found = mangaDir.findFile(candidate)
            if (found != null && found.isFile) return found
        }
        val chapterDir = downloadProvider.findChapterDir(
            chapterName = chapter.name,
            chapterScanlator = chapter.scanlator,
            chapterUrl = chapter.url,
            mangaTitle = manga.title,
            source = source,
        ) ?: return null
        if (chapterDir.isFile) return chapterDir
        return chapterDir.listFiles()
            ?.firstOrNull { it.isFile && EbookFormat.fromExtension(it.name.orEmpty()) != null }
    }

    private fun fetchFromRemoteMirror(manga: Manga, chapter: Chapter, source: Source): File? {
        if (!remoteMirror.isEnabled) return null
        val candidateNames = downloadProvider.remoteChapterFileNames(
            name = chapter.name,
            scanlator = chapter.scanlator,
            url = chapter.url,
            isEbook = true,
            ebookFormat = manga.ebookFormat,
        )
        val segmentCandidates = buildList {
            if (manga.isLocal()) {
                val leaf = chapter.url.substringAfterLast('/')
                if (leaf.isNotBlank()) {
                    add(remoteMirror.segmentsForLocalEbook(manga.title, leaf, disallowNonAscii = false))
                    add(remoteMirror.segmentsForLocalEbook(manga.title, leaf, disallowNonAscii = true))
                }
                add(
                    remoteMirror.segmentsFor(
                        RemoteMirror.LOCAL_SOURCE_DIR_NAME,
                        downloadProvider.getMangaDirName(manga.title),
                        candidateNames,
                    ),
                )
            } else {
                add(
                    remoteMirror.segmentsFor(
                        downloadProvider.getSourceDirName(source),
                        downloadProvider.getMangaDirName(manga.title),
                        candidateNames,
                    ),
                )
            }
        }
        for (segments in segmentCandidates) {
            if (segments.size < 3) continue
            val fetched = remoteMirror.fetch(segments)
            if (fetched != null && fetched.exists()) return fetched
        }
        return null
    }

    private fun fetchFromDeviceHoldings(manga: Manga, chapter: Chapter, source: Source): File? {
        val holders = deviceHoldings.index.value.holders(source.id, manga.url, chapter.url)
        if (holders.isEmpty()) return null
        val fallbackPath = if (manga.isLocal()) {
            "local/${chapter.url.trimStart('/')}"
        } else {
            val leaf = downloadProvider.remoteChapterFileNames(
                name = chapter.name,
                scanlator = chapter.scanlator,
                url = chapter.url,
                isEbook = true,
                ebookFormat = manga.ebookFormat,
            ).firstOrNull() ?: return null
            listOf(
                "downloads",
                downloadProvider.getSourceDirName(source),
                downloadProvider.getMangaDirName(manga.title),
                leaf,
            ).joinToString("/")
        }
        return deviceHoldings.fetch(holders, fallbackPath)
    }
}
