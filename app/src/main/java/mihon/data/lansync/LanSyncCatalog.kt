package mihon.data.lansync

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.core.content.pm.PackageInfoCompat
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.source.local.LocalSource
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What this phone offers a puller: its downloaded chapters and a fresh backup.
 *
 * Only a file listed in the manifest last built here can be fetched. A request is matched against
 * that list by its exact path, never resolved against the storage, so a crafted path has nothing
 * to walk.
 */
@Inject
@SingleIn(AppScope::class)
class LanSyncCatalog(
    private val context: Context,
    private val preferences: LanSyncPreferences,
    private val getFavorites: GetFavorites,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val sourceManager: SourceManager,
    private val downloadProvider: DownloadProvider,
    private val storageManager: StorageManager,
    private val backupCreatorFactory: BackupCreator.Factory,
) {

    private class Entry(val file: LanSyncProtocol.ManifestFile, val source: UniFile)

    private val mutex = Mutex()
    private var entries: Map<String, Entry> = emptyMap()

    @Serializable
    data class ExtensionApkInfo(
        val pkgName: String,
        val name: String,
        val versionName: String,
        val versionCode: Long,
        val sizeBytes: Long,
    )

    private var backupFile: File? = null
    private var backupBuiltAt = 0L
    private var fullBackupFile: File? = null
    private var fullBackupBuiltAt = 0L

    @Volatile
    private var cachedExtensions: Map<String, Pair<ExtensionApkInfo, File>>? = null

    @Volatile
    private var cachedExtensionsAt = 0L

    suspend fun manifest(deviceName: String): LanSyncProtocol.Manifest = mutex.withLock {
        val backup = freshBackup()
        entries = scanDownloads()
        LanSyncProtocol.Manifest(
            deviceId = preferences.deviceId,
            deviceName = deviceName,
            backupSize = backup.length(),
            files = entries.values.map { it.file },
        )
    }

    suspend fun backup(): File = mutex.withLock { freshBackup() }

    /**
     * Full migration backup including private app settings & NAS settings.
     * Served only to authenticated linked devices (`X-Link-Key`).
     * Written atomically via a unique temp file so concurrent streams never observe partial writes.
     */
    suspend fun fullBackup(): File = mutex.withLock {
        fullBackupFile?.takeIf { it.exists() && System.currentTimeMillis() - fullBackupBuiltAt < BACKUP_MAX_AGE_MS }
            ?.let { return@withLock it }

        val dir = File(context.cacheDir, "lansync").apply { mkdirs() }
        val tmp = File(dir, "backup-full-${System.currentTimeMillis()}.part")
        val target = File(dir, "backup-full.tachibk")
        try {
            tmp.delete()
            tmp.createNewFile()
            backupCreatorFactory.create(isAutoBackup = false).backup(
                Uri.fromFile(tmp),
                BackupOptions(privateSettings = true, remoteStorage = true),
            )
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        fullBackupFile = target
        fullBackupBuiltAt = System.currentTimeMillis()
        target
    }

    /** Deletes any cached sensitive full backup when the LAN sync server stops. */
    fun clearSensitiveCache() {
        fullBackupFile?.delete()
        fullBackupFile = null
        fullBackupBuiltAt = 0L
        File(context.cacheDir, "lansync/backup-full.tachibk").delete()
    }

    /**
     * Lists all verified Mihon extensions currently installed on this phone (both shared APKs and
     * private `.ext` files). Never exposes non-extension apps.
     */
    fun installedExtensions(): List<ExtensionApkInfo> = discoverExtensions(forceRefresh = true).values
        .map { it.first }
        .sortedBy { it.name.lowercase() }

    /**
     * Resolves an extension APK file strictly by exact package name match against installed Mihon
     * extensions, preventing any arbitrary file or non-extension app access.
     */
    fun extensionApkFile(pkgName: String): File? {
        if (pkgName.isBlank() || '/' in pkgName || '\\' in pkgName || ".." in pkgName) return null
        return discoverExtensions(forceRefresh = false)[pkgName]?.second?.takeIf { it.isFile && it.canRead() }
    }

    private fun discoverExtensions(forceRefresh: Boolean): Map<String, Pair<ExtensionApkInfo, File>> {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cachedExtensions?.takeIf { now - cachedExtensionsAt < BACKUP_MAX_AGE_MS }?.let { return it }
        }
        val out = LinkedHashMap<String, Pair<ExtensionApkInfo, File>>()
        val pm = context.packageManager

        // 1. Private extensions in filesDir/exts/*.ext (must declare tachiyomi.extension feature)
        val privDir = File(context.filesDir, "exts")
        privDir.listFiles { f -> f.isFile && f.name.endsWith(".ext") }.orEmpty().forEach { apk ->
            val info = ExtensionLoader.getArchivePackageInfo(context, apk) ?: return@forEach
            val isExt = info.reqFeatures?.any { it.name == "tachiyomi.extension" } == true
            if (!isExt) return@forEach
            val pkg = info.packageName ?: return@forEach
            val label = info.applicationInfo?.let {
                it.sourceDir = apk.absolutePath
                it.publicSourceDir = apk.absolutePath
                pm.getApplicationLabel(it)?.toString()
            } ?: pkg
            out[pkg] = ExtensionApkInfo(
                pkgName = pkg,
                name = label.removePrefix("Tachiyomi: ").removePrefix("Mihon: "),
                versionName = info.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(info),
                sizeBytes = apk.length(),
            ) to apk
        }

        // 2. Shared extensions installed via Android PackageManager (GET_CONFIGURATIONS only, avoiding Binder 1MB limit)
        val flags = PackageManager.GET_CONFIGURATIONS
        val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
        for (pkgInfo in installed) {
            val isExt = pkgInfo.reqFeatures?.any { it.name == "tachiyomi.extension" } == true
            if (!isExt) continue
            val srcPath = pkgInfo.applicationInfo?.sourceDir ?: continue
            val apk = File(srcPath)
            if (!apk.isFile || !apk.canRead()) continue
            val pkg = pkgInfo.packageName
            val vc = PackageInfoCompat.getLongVersionCode(pkgInfo)
            val existing = out[pkg]
            if (existing != null && existing.first.versionCode >= vc) continue
            val label = pkgInfo.applicationInfo?.let { pm.getApplicationLabel(it)?.toString() } ?: pkg
            out[pkg] = ExtensionApkInfo(
                pkgName = pkg,
                name = label.removePrefix("Tachiyomi: ").removePrefix("Mihon: "),
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = vc,
                sizeBytes = apk.length(),
            ) to apk
        }
        cachedExtensions = out
        cachedExtensionsAt = now
        return out
    }

    /** The manifest entry for [path], building the manifest first if nobody has asked for one yet. */
    suspend fun find(path: String): Pair<LanSyncProtocol.ManifestFile, UniFile>? {
        if (!LanSyncProtocol.isSafePath(path)) return null
        val known = mutex.withLock {
            if (entries.isEmpty()) entries = scanDownloads()
            entries[path]
        } ?: return null
        return known.file to known.source
    }

    /** Writes a chapter: an archive as it is, a folder of images zipped as it goes. */
    fun write(file: LanSyncProtocol.ManifestFile, source: UniFile, out: OutputStream) {
        if (!file.packed) {
            source.openInputStream().use { it.copyTo(out) }
            return
        }
        // Images are already compressed, so storing them costs nothing and saves the phone the work
        val zip = ZipOutputStream(out)
        zip.setLevel(Deflater.NO_COMPRESSION)
        source.listFiles().orEmpty()
            .filter { it.isFile && it.name != null }
            .sortedBy { it.name }
            .forEach { image ->
                zip.putNextEntry(ZipEntry(image.name!!))
                image.openInputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        zip.finish()
    }

    /** Writes an inclusive byte slice `[start, endInclusive]` from a non-packed file. */
    fun writeRange(
        source: UniFile,
        out: OutputStream,
        start: Long,
        endInclusive: Long,
    ) {
        var remaining = (endInclusive - start + 1L).coerceAtLeast(0L)
        if (remaining == 0L) return
        if (source.uri.scheme == "file" && !source.uri.path.isNullOrEmpty()) {
            val f = File(source.uri.path!!)
            if (f.isFile) {
                RandomAccessFile(f, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray(16 * 1024)
                    while (remaining > 0L) {
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val n = raf.read(buf, 0, toRead)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
                return
            }
        }
        source.openInputStream().use { input ->
            var toSkip = start
            val skipBuf = ByteArray(8 * 1024)
            while (toSkip > 0L) {
                val skipped = input.skip(toSkip)
                if (skipped > 0L) {
                    toSkip -= skipped
                } else {
                    val n = input.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                    if (n < 0) return
                    toSkip -= n
                }
            }
            val buf = ByteArray(16 * 1024)
            while (remaining > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) break
                out.write(buf, 0, n)
                remaining -= n
            }
        }
    }

    /**
     * A backup at most [BACKUP_MAX_AGE_MS] old. A puller asks for the manifest and then the backup,
     * and building one takes long enough that doing it twice in a row would be noticed.
     */
    private suspend fun freshBackup(): File {
        backupFile?.takeIf { it.exists() && System.currentTimeMillis() - backupBuiltAt < BACKUP_MAX_AGE_MS }
            ?.let { return it }

        val dir = File(context.cacheDir, "lansync").apply { mkdirs() }
        val file = File(dir, "backup.tachibk")
        file.delete()
        file.createNewFile()
        // Private settings stay out: this goes to whoever has the pairing code
        backupCreatorFactory.create(isAutoBackup = false).backup(Uri.fromFile(file), BackupOptions())
        backupFile = file
        backupBuiltAt = System.currentTimeMillis()
        return file
    }

    private suspend fun scanDownloads(): Map<String, Entry> {
        val start = System.currentTimeMillis()
        val sourceDirs = downloadProvider.listSourceDirs()
        val mangaDirsBySource = HashMap<String, Map<String, UniFile>>()
        val result = LinkedHashMap<String, Entry>()

        val mangas = (getFavorites.await() + mangaRepository.getReadMangaNotInLibrary()).distinctBy { it.id }
        for (manga in mangas) {
            val sourceDirName = downloadProvider.getSourceDirName(sourceManager.getOrStub(manga.source))
            val mangaDirs = mangaDirsBySource.getOrPut(sourceDirName) {
                sourceDirs[sourceDirName]?.listFiles()
                    ?.mapNotNull { dir -> dir.name?.let { it to dir } }
                    ?.toMap()
                    .orEmpty()
            }
            val mangaDirName = downloadProvider.getMangaDirName(manga.title)
            val mangaDir = mangaDirs[mangaDirName] ?: continue
            val onDisk = describeChildren(mangaDir).takeIf { it.isNotEmpty() } ?: continue

            for (chapter in chapterRepository.getChapterByMangaId(manga.id)) {
                val names = downloadProvider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                val child = names.firstNotNullOfOrNull { onDisk[it] } ?: continue

                val path = "${LanSyncProtocol.DOWNLOADS_ROOT}$sourceDirName/$mangaDirName/" +
                    if (child.isDirectory) "${child.name}.cbz" else child.name
                // A name the path check would refuse can't be fetched, so don't offer it
                if (!LanSyncProtocol.isSafePath(path)) continue

                result[path] = Entry(
                    LanSyncProtocol.ManifestFile(
                        path = path,
                        // Unknown for a folder: adding up its images costs one storage query each
                        size = if (child.isDirectory) 0 else child.size,
                        lastModified = child.lastModified,
                        sourceId = manga.source.toString(),
                        mangaUrl = manga.url,
                        chapterUrl = chapter.url,
                        packed = child.isDirectory,
                    ),
                    child.file,
                )
            }
        }
        scanLocalFiles(mangas, result)
        logcat(LogPriority.INFO) {
            "LAN sync manifest: ${result.size} chapters in ${System.currentTimeMillis() - start} ms"
        }
        return result
    }

    private suspend fun scanLocalFiles(
        mangas: List<tachiyomi.domain.manga.model.Manga>,
        result: LinkedHashMap<String, Entry>,
    ) {
        val localRoot = storageManager.getLocalSourceDirectory() ?: return
        val localChildren = describeChildren(localRoot)
        if (localChildren.isEmpty()) return

        for (manga in mangas) {
            if (manga.source != LocalSource.ID) continue
            val topEntry = localChildren[manga.url] ?: continue
            val chapters = chapterRepository.getChapterByMangaId(manga.id)
            if (!topEntry.isDirectory) {
                val path = "${LanSyncProtocol.LOCAL_ROOT}${topEntry.name}"
                if (!LanSyncProtocol.isSafePath(path)) continue
                val chapterUrl = chapters.firstOrNull()?.url ?: manga.url
                result[path] = Entry(
                    LanSyncProtocol.ManifestFile(
                        path = path,
                        size = topEntry.size,
                        lastModified = topEntry.lastModified,
                        kind = "local",
                        sourceId = LocalSource.ID.toString(),
                        mangaUrl = manga.url,
                        chapterUrl = chapterUrl,
                        packed = false,
                    ),
                    topEntry.file,
                )
            } else {
                val subChildren = describeChildren(topEntry.file)
                if (subChildren.isEmpty()) continue
                for (chapter in chapters) {
                    val leaf = chapter.url.substringAfterLast('/')
                    val child = subChildren[leaf] ?: subChildren[chapter.url] ?: continue
                    val path = "${LanSyncProtocol.LOCAL_ROOT}${topEntry.name}/" +
                        if (child.isDirectory) "${child.name}.cbz" else child.name
                    if (!LanSyncProtocol.isSafePath(path)) continue
                    result[path] = Entry(
                        LanSyncProtocol.ManifestFile(
                            path = path,
                            size = if (child.isDirectory) 0 else child.size,
                            lastModified = child.lastModified,
                            kind = "local",
                            sourceId = LocalSource.ID.toString(),
                            mangaUrl = manga.url,
                            chapterUrl = chapter.url,
                            packed = child.isDirectory,
                        ),
                        child.file,
                    )
                }
            }
        }
    }

    private class Child(
        val name: String,
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,
        val file: UniFile,
    )

    /**
     * A folder's children with their type, size and date. On a storage tree each of those is a
     * separate query per file when asked through UniFile, which for a library of image-folder
     * chapters is minutes; asking the provider for the columns once per folder is one query.
     */
    private fun describeChildren(dir: UniFile): Map<String, Child> {
        val files = dir.listFiles().orEmpty().mapNotNull { file -> file.name?.let { it to file } }.toMap()
        if (files.isEmpty()) return emptyMap()

        val uri = dir.uri
        if (uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                uri,
                DocumentsContract.getDocumentId(uri),
            )
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
            val described = runCatching {
                context.contentResolver.query(childrenUri, columns, null, null, null)?.use { cursor ->
                    buildMap {
                        while (cursor.moveToNext()) {
                            val name = cursor.getString(0) ?: continue
                            val file = files[name] ?: continue
                            put(
                                name,
                                Child(
                                    name = name,
                                    isDirectory = cursor.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR,
                                    size = cursor.getLong(2),
                                    lastModified = cursor.getLong(3),
                                    file = file,
                                ),
                            )
                        }
                    }
                }
            }.getOrNull()
            if (described != null) return described
        }

        return files.mapValues { (name, file) ->
            Child(name, file.isDirectory, file.length(), file.lastModified(), file)
        }
    }

    private companion object {
        const val BACKUP_MAX_AGE_MS = 10 * 60_000L
    }
}
