package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import mihon.core.ebook.EbookFormat
import tachiyomi.domain.storage.service.StorageManager

@Inject
@SingleIn(AppScope::class)
class LocalSourceFileSystem(
    private val storageManager: StorageManager,
) {

    fun getBaseDirectory(): UniFile? {
        return storageManager.getLocalSourceDirectory()
    }

    fun getFilesInBaseDirectory(): List<UniFile> {
        return getBaseDirectory()?.listFiles().orEmpty().toList()
    }

    fun getMangaDirectory(name: String): UniFile? {
        return getBaseDirectory()
            ?.findFile(name)
            ?.takeIf { it.isDirectory }
    }

    fun getFilesInMangaDirectory(name: String): List<UniFile> {
        return getMangaDirectory(name)?.listFiles().orEmpty().toList()
    }

    fun getSingleBookFile(name: String): UniFile? {
        if (name.isBlank() || '/' in name || '\\' in name) return null
        return getBaseDirectory()
            ?.findFile(name)
            ?.takeIf { it.isFile && isSupportedEbookFile(it.name) }
    }

    fun resolveChapterFile(chapterUrl: String): UniFile? {
        if (chapterUrl.isBlank() || '\\' in chapterUrl || ".." in chapterUrl) return null
        if ('/' !in chapterUrl) {
            return getBaseDirectory()?.findFile(chapterUrl)?.takeIf { it.isFile }
        }
        val (mangaDirName, chapterName) = chapterUrl.split('/', limit = 2)
        if (mangaDirName.isBlank() || chapterName.isBlank()) return null
        return getBaseDirectory()
            ?.findFile(mangaDirName)
            ?.findFile(chapterName)
    }

    fun isSupportedEbookFile(name: String?): Boolean {
        return !name.isNullOrBlank() && EbookFormat.fromExtension(name) != null
    }

    fun stripEbookExtension(name: String): String {
        val lower = name.lowercase()
        if (lower.endsWith(".fb2.zip")) {
            return name.dropLast(".fb2.zip".length)
        }
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }
}
