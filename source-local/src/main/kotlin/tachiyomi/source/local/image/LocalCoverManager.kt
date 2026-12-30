package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

private const val DEFAULT_COVER_NAME = "cover.jpg"
private const val LOCAL_COVER_CACHE_DIR = "covers/local"

@Inject
@SingleIn(AppScope::class)
class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    private val fallbackCacheDir: File
        get() = (
            context.getExternalFilesDir(LOCAL_COVER_CACHE_DIR)
                ?: File(context.filesDir, LOCAL_COVER_CACHE_DIR)
            )
            .apply { mkdirs() }

    fun find(mangaUrl: String): UniFile? {
        val dirCover = fileSystem.getFilesInMangaDirectory(mangaUrl)
            // Get all file whose names start with "cover"
            .filter { it.isFile && it.nameWithoutExtension.equals("cover", ignoreCase = true) }
            // Get the first actual image
            .firstOrNull { ImageUtil.isImage(it.name) { it.openInputStream() } }
        if (dirCover != null) return dirCover

        if (fileSystem.getMangaDirectory(mangaUrl) == null) {
            val cached = cacheFileFor(mangaUrl)
            if (cached.isFile && cached.length() > 0L) {
                return UniFile.fromFile(cached)
            }
        }
        return null
    }

    fun update(
        manga: SManga,
        inputStream: InputStream,
    ): UniFile? {
        val directory = fileSystem.getMangaDirectory(manga.url)
        if (directory == null) {
            if (fileSystem.getSingleBookFile(manga.url) == null) {
                inputStream.close()
                return null
            }
            val target = cacheFileFor(manga.url)
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, "${target.name}.part")
            inputStream.use { input ->
                part.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            runCatching {
                UniFile.fromFile(target.parentFile!!)?.let { DiskUtil.createNoMediaFile(it, context) }
            }
            val uniFile = UniFile.fromFile(target) ?: return null
            val uriStr = runCatching { uniFile.uri.toString() }.getOrNull() ?: target.toURI().toString()
            manga.thumbnail_url = uriStr
            return uniFile
        }

        val targetFile = find(manga.url) ?: directory.createFile(DEFAULT_COVER_NAME)!!

        inputStream.use { input ->
            targetFile.openOutputStream().use { output ->
                input.copyTo(output)
            }
        }

        DiskUtil.createNoMediaFile(directory, context)

        manga.thumbnail_url = targetFile.uri.toString()
        return targetFile
    }

    private fun cacheFileFor(mangaUrl: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(mangaUrl.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(fallbackCacheDir, "$digest.jpg")
    }
}
