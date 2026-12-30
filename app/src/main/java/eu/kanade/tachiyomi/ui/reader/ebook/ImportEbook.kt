package eu.kanade.tachiyomi.ui.reader.ebook

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.ebook.EbookFormat
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.IOException
import kotlin.time.Clock

@Inject
@SingleIn(AppScope::class)
class ImportEbook(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
    private val sourceManager: SourceManager,
    private val networkToLocalManga: NetworkToLocalManga,
    private val updateManga: UpdateManga,
    private val syncChaptersWithSource: SyncChaptersWithSource,
) {

    data class Result(
        val importedCount: Int,
        val firstMangaId: Long?,
        val firstTitle: String?,
        val errors: List<String>,
    )

    suspend fun importUris(uris: List<Uri>): Result = withContext(Dispatchers.IO) {
        val baseDir = fileSystem.getBaseDirectory()
            ?: return@withContext Result(
                importedCount = 0,
                firstMangaId = null,
                firstTitle = null,
                errors = listOf("Storage folder is not configured yet. Pick a storage folder in Settings first."),
            )

        val localSource = sourceManager.get(LocalSource.ID) as? LocalSource
            ?: return@withContext Result(
                importedCount = 0,
                firstMangaId = null,
                firstTitle = null,
                errors = listOf("Local source is unavailable."),
            )

        var imported = 0
        var firstId: Long? = null
        var firstTitle: String? = null
        val errors = mutableListOf<String>()

        for (uri in uris) {
            try {
                val rawName = resolveDisplayName(uri)
                val safeName = sanitizeFileName(rawName)
                val format = EbookFormat.fromExtension(safeName)
                if (format == null) {
                    errors.add("$safeName: unsupported format (supported: EPUB, PDF, FB2, MOBI, AZW3, TXT)")
                    continue
                }

                val targetName = deduplicateFileName(baseDir, safeName)
                val targetFile = baseDir.createFile(targetName)
                    ?: throw IOException("Could not create $targetName in local/ folder")

                context.contentResolver.openInputStream(uri)?.use { input ->
                    targetFile.openOutputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: throw IOException("Could not open selected file")

                val strippedTitle = fileSystem.stripEbookExtension(targetName)
                val stub = SManga.create().apply {
                    url = targetName
                    title = strippedTitle
                }
                val update = localSource.getMangaUpdate(
                    manga = stub,
                    chapters = emptyList(),
                    fetchDetails = true,
                    fetchChapters = true,
                )
                val remoteManga = update.manga
                val domainSeed = Manga.create().copy(
                    source = LocalSource.ID,
                    url = targetName,
                    title = remoteManga.title.ifBlank { strippedTitle },
                    author = remoteManga.author,
                    artist = remoteManga.artist,
                    description = remoteManga.description,
                    genre = remoteManga.getGenres(),
                    status = remoteManga.status.toLong(),
                    thumbnailUrl = remoteManga.thumbnail_url,
                    initialized = true,
                    mediaType = Manga.MEDIA_TYPE_EBOOK,
                    ebookFormat = format.extension,
                )
                val localManga = networkToLocalManga(domainSeed)
                val now = Clock.System.now()
                updateManga.await(
                    MangaUpdate(localManga.id) {
                        favoriteAt = now
                        mediaType = Manga.MEDIA_TYPE_EBOOK
                        ebookFormat = format.extension
                    },
                )
                val refreshed = localManga.copy(
                    favoriteAt = now,
                    mediaType = Manga.MEDIA_TYPE_EBOOK,
                    ebookFormat = format.extension,
                )
                if (update.chapters.isNotEmpty()) {
                    syncChaptersWithSource.await(update.chapters, refreshed, localSource, manualFetch = true)
                }

                imported++
                if (firstId == null) {
                    firstId = localManga.id
                    firstTitle = remoteManga.title.ifBlank { strippedTitle }
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to import ebook from $uri" }
                errors.add(e.message ?: "Failed to import file")
            }
        }

        Result(
            importedCount = imported,
            firstMangaId = firstId,
            firstTitle = firstTitle,
            errors = errors,
        )
    }

    private fun resolveDisplayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        val segment = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
        if (!segment.isNullOrBlank() && '.' in segment) return segment
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        val ext = when {
            "epub" in mime -> "epub"
            "pdf" in mime -> "pdf"
            "fictionbook" in mime || "fb2" in mime -> "fb2"
            "mobipocket" in mime -> "mobi"
            "amazon.ebook" in mime || "azw" in mime -> "azw3"
            "text/plain" in mime -> "txt"
            else -> "epub"
        }
        val base = segment?.takeIf { it.isNotBlank() } ?: "Book_${System.currentTimeMillis()}"
        return "$base.$ext"
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace('/', '_')
            .replace('\\', '_')
            .replace(':', '_')
            .trim()
            .trimStart('.')
        return cleaned.ifBlank { "Book_${System.currentTimeMillis()}.epub" }
    }

    private fun deduplicateFileName(baseDir: com.hippo.unifile.UniFile, fileName: String): String {
        if (baseDir.findFile(fileName) == null) return fileName
        val lower = fileName.lowercase()
        val (stem, ext) = if (lower.endsWith(".fb2.zip")) {
            fileName.dropLast(".fb2.zip".length) to ".fb2.zip"
        } else {
            val dot = fileName.lastIndexOf('.')
            if (dot > 0) fileName.substring(0, dot) to fileName.substring(dot) else fileName to ""
        }
        for (i in 1..999) {
            val candidate = "$stem ($i)$ext"
            if (baseDir.findFile(candidate) == null) return candidate
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    companion object {
        val PICKER_MIME_TYPES = arrayOf(
            "application/epub+zip",
            "application/pdf",
            "application/x-fictionbook+xml",
            "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook",
            "text/plain",
            "application/zip",
            "application/octet-stream",
        )
    }
}
