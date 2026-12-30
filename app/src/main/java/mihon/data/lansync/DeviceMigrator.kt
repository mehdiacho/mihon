package mihon.data.lansync

import android.content.Context
import android.net.Uri
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreWorker
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * One-tap Phone-to-Phone Migration Engine (`migrate/1`):
 * Links to an existing Mihon device on the same Wi-Fi, pulls & restores its full backup
 * (library, reading progress, categories, trackers, extension stores, app/NAS preferences),
 * silently installs all verified extension APKs as private extensions, optionally streams
 * downloaded chapters directly over LAN, and configures ongoing sync mode.
 *
 * Runs inside an application-scoped coroutine guarded by a single-flight [Mutex] so screen
 * rotation or dialog dismissal never cancels an in-progress migration.
 */
@Inject
@SingleIn(AppScope::class)
class DeviceMigrator(
    private val context: Context,
    private val linker: LanSyncLinker,
    private val links: LanSyncLinks,
    private val sync: LanSyncSync,
    private val storageManager: StorageManager,
) {

    enum class SyncModeChoice {
        BOTH_WAYS,
        OLD_LEADS,
        NEW_LEADS,
        ONE_TIME_UNLINK,
    }

    data class Options(
        val includeExtensions: Boolean = true,
        val includeDownloads: Boolean = false,
        val syncMode: SyncModeChoice = SyncModeChoice.BOTH_WAYS,
    )

    data class Summary(
        val peerName: String,
        val extensionsInstalled: Int,
        val extensionsSkipped: Int,
        val extensionsFailed: Int,
        val downloadsCopied: Int,
        val downloadsSkipped: Int,
        val syncMode: SyncModeChoice,
    )

    sealed interface State {
        data object Idle : State
        data class Running(val step: String, val detail: String, val fraction: Float) : State
        data class Completed(val summary: Summary) : State
        data class Failed(val reason: String) : State
    }

    @Serializable
    data class MigrateOffer(
        val deviceName: String,
        val host: String,
        val port: Int,
        val code: String,
    )

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Incoming Smart Switch transfer offer received on the NEW phone via `POST /migrate/offer`. */
    val incomingOffer = MutableStateFlow<MigrateOffer?>(null)

    /** Outgoing `tachimana://migrate?...` deep link scanned by the OLD phone's Camera app. */
    val pendingOutgoingInvite = MutableStateFlow<String?>(null)

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun reset() {
        if (!runMutex.isLocked) {
            _state.value = State.Idle
        }
    }

    fun clearIncomingOffer() {
        incomingOffer.value = null
    }

    /** Called on the OLD phone after scanning the new phone's QR code with the Camera app. */
    suspend fun sendOfferToNewPhone(
        newPhoneHost: String,
        newPhonePort: Int,
        newPhoneCode: String,
        offer: MigrateOffer,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${baseUrl(newPhoneHost, newPhonePort)}/migrate/offer"
            val body = json.encodeToString(offer).toRequestBody("application/json; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(url)
                .post(body)
                .header(LanSyncProtocol.PAIR_CODE_HEADER, newPhoneCode)
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IOException("New phone rejected connection (HTTP ${res.code})")
                }
            }
        }
    }

    /** Launches migration in an app-scoped background coroutine (survives config changes). */
    fun startMigration(host: String, port: Int, code: String, options: Options) {
        if (runMutex.isLocked) return
        appScope.launch {
            migrate(host, port, code, options)
        }
    }

    suspend fun migrate(
        host: String,
        port: Int,
        code: String,
        options: Options,
    ): Summary? = runMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                _state.value = State.Running("Pairing", "Connecting to $host:$port…", 0.05f)
                val link = pairOrJoin(host, port, code)
                val baseUrl = baseUrl(host, port)
                val runId = UUID.randomUUID().toString().take(8)

                // 1. Pull & silently install verified extension APKs FIRST so they are already present
                //    when the library restores (eliminates "62 extensions aren't installed" warnings).
                var extInstalled = 0
                var extSkipped = 0
                var extFailed = 0
                if (options.includeExtensions) {
                    _state.value = State.Running("Installing extensions", "Fetching installed extension list…", 0.12f)
                    val extList = fetchExtensions(baseUrl, link.key)
                    extList.forEachIndexed { idx, ext ->
                        val frac = 0.12f + (0.38f * (idx + 1).toFloat() / extList.size.coerceAtLeast(1))
                        _state.value = State.Running(
                            "Installing extensions (${idx + 1}/${extList.size})",
                            ext.name,
                            frac,
                        )
                        val encodedPkg = URLEncoder.encode(ext.pkgName, "UTF-8")
                        val apkTmp = try {
                            downloadToTemp(
                                "$baseUrl/extension-apk?pkg=$encodedPkg",
                                link.key,
                                "ext-$runId-$idx.apk",
                                MAX_APK_BYTES,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logcat(LogPriority.WARN, e) { "Migration: failed to download extension ${ext.pkgName}" }
                            extFailed++
                            return@forEachIndexed
                        }
                        try {
                            val pkgInfo = ExtensionLoader.getArchivePackageInfo(context, apkTmp)
                            // Security check: exact package name match prevents APK substitution
                            if (pkgInfo == null || pkgInfo.packageName != ext.pkgName) {
                                logcat(LogPriority.WARN) { "Migration: APK package mismatch for ${ext.pkgName}" }
                                extFailed++
                            } else {
                                runCatching {
                                    ExtensionLoader.installPrivateExtensionFile(context, apkTmp, pkgInfo)
                                    extInstalled++
                                }.onFailure { err ->
                                    if (err.message?.contains("newer", ignoreCase = true) == true) {
                                        extSkipped++
                                    } else {
                                        logcat(LogPriority.WARN, err) { "Migration: could not install ${ext.pkgName}" }
                                        extFailed++
                                    }
                                }
                            }
                        } finally {
                            apkTmp.delete()
                        }
                    }
                }

                // 2. Pull & restore full backup (library, progress, categories, repos, app + NAS settings)
                _state.value =
                    State.Running("Restoring library & settings", "Pulling full backup from ${link.peerName}…", 0.55f)
                val backupFile =
                    downloadToTemp("$baseUrl/backup?full=1", link.key, "migrate-$runId.tachibk", MAX_BACKUP_BYTES)
                try {
                    val wm = WorkManager.getInstance(context)
                    val priorFinishedIds = wm.getWorkInfosForUniqueWork("BackupRestore").get()
                        .filter { it.state.isFinished }
                        .map { it.id }
                        .toSet()
                    val alreadyRunning = wm.getWorkInfosForUniqueWork("BackupRestore").get()
                        .any { !it.state.isFinished }
                    if (alreadyRunning) {
                        throw IOException("Another backup restore is already running. Wait for it to finish first.")
                    }
                    BackupRestoreWorker.start(wm, Uri.fromFile(backupFile), RestoreOptions())
                    _state.value =
                        State.Running("Restoring library & settings", "Applying backup on this device…", 0.68f)
                    if (!awaitRestore(wm, priorFinishedIds)) {
                        throw IOException("Backup restore did not complete cleanly")
                    }
                } finally {
                    backupFile.delete()
                }

                // 3. Optionally stream downloaded chapters directly over Wi-Fi (best-effort per chapter)
                var dlCopied = 0
                var dlSkipped = 0
                if (options.includeDownloads) {
                    _state.value = State.Running("Transferring downloads", "Reading download manifest…", 0.78f)
                    val manifest = fetchManifest(baseUrl, link.key)
                    val downloadsRoot = storageManager.getDownloadsDirectory()
                    val localRoot = storageManager.getLocalSourceDirectory()
                    if (downloadsRoot == null && localRoot == null) {
                        throw IOException("Storage folder is not configured on this device")
                    }
                    val files = manifest.files
                    files.forEachIndexed { idx, mf ->
                        val frac = 0.78f + (0.18f * (idx + 1).toFloat() / files.size.coerceAtLeast(1))
                        _state.value = State.Running(
                            "Copying downloads (${idx + 1}/${files.size})",
                            mf.path.substringAfterLast('/'),
                            frac,
                        )
                        val isLocal = isLocalManifestFile(mf)
                        val isSafe = if (isLocal) {
                            LanSyncProtocol.isSafePath(
                                if (mf.path.startsWith(LanSyncProtocol.LOCAL_ROOT)) {
                                    mf.path
                                } else {
                                    LanSyncProtocol.LOCAL_ROOT + mf.path.trimStart('/')
                                },
                            )
                        } else {
                            LanSyncProtocol.isSafePath(mf.path)
                        }
                        if (!isSafe) {
                            dlSkipped++
                            return@forEachIndexed
                        }
                        val copied = try {
                            copyChapterFromPeer(baseUrl, link.key, mf, downloadsRoot, localRoot)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            logcat(LogPriority.WARN, e) { "Migration: failed to copy ${mf.path}" }
                            false
                        }
                        if (copied) dlCopied++ else dlSkipped++
                    }
                }

                // 4. Configure ongoing sync mode best-effort (don't fail migration if old phone slept)
                _state.value = State.Running("Finishing setup", "Applying sync mode…", 0.97f)
                runCatching {
                    when (options.syncMode) {
                        SyncModeChoice.ONE_TIME_UNLINK -> links.remove(link.peerDeviceId)
                        SyncModeChoice.BOTH_WAYS -> sync.changeMode(link, LanSyncRoles.BOTH)
                        SyncModeChoice.OLD_LEADS -> sync.changeMode(link, LanSyncRoles.I_FOLLOW)
                        SyncModeChoice.NEW_LEADS -> sync.changeMode(link, LanSyncRoles.I_LEAD)
                    }
                }.onFailure { err ->
                    logcat(LogPriority.WARN, err) { "Migration: sync mode handshake skipped (peer may have slept)" }
                }

                val summary = Summary(
                    peerName = link.peerName,
                    extensionsInstalled = extInstalled,
                    extensionsSkipped = extSkipped,
                    extensionsFailed = extFailed,
                    downloadsCopied = dlCopied,
                    downloadsSkipped = dlSkipped,
                    syncMode = options.syncMode,
                )
                _state.value = State.Completed(summary)
                summary
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e) { "Device migration failed" }
                _state.value = State.Failed(e.message ?: "Migration failed")
                null
            }
        }
    }

    private suspend fun pairOrJoin(host: String, port: Int, code: String): LanSyncLink.Link {
        return when (val first = linker.link(host, port, code)) {
            is LanSyncLinker.Result.Linked -> first.link
            is LanSyncLinker.Result.OtherProfile -> {
                if (!linker.canJoinOtherProfile()) {
                    throw IOException("This device is already linked to another profile. Unlink it first to migrate.")
                }
                linker.joinProfile(first.peer)
                when (val second = linker.link(host, port, code)) {
                    is LanSyncLinker.Result.Linked -> second.link
                    is LanSyncLinker.Result.Failed -> throw IOException(second.reason)
                    LanSyncLinker.Result.WrongCode -> throw IOException("Wrong pairing code")
                    LanSyncLinker.Result.LockedOut -> throw IOException("Too many wrong pairing attempts")
                    is LanSyncLinker.Result.OtherProfile -> throw IOException("Profile mismatch after join")
                }
            }
            LanSyncLinker.Result.WrongCode -> throw IOException("Wrong pairing code")
            LanSyncLinker.Result.LockedOut -> throw IOException("Too many wrong pairing attempts on the other phone")
            is LanSyncLinker.Result.Failed -> throw IOException(first.reason)
        }
    }

    private fun readBoundedString(url: String, linkKey: String, maxBytes: Long): String {
        val req = Request.Builder()
            .url(url)
            .header(LanSyncLink.LINK_KEY_HEADER, linkKey)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Request failed (HTTP ${res.code})")
            val len = res.body.contentLength()
            if (len > maxBytes) throw IOException("Response exceeds size limit ($len bytes)")
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            res.body.byteStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) throw IOException("Response exceeded size limit")
                    out.write(buf, 0, n)
                }
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun fetchExtensions(baseUrl: String, linkKey: String): List<LanSyncCatalog.ExtensionApkInfo> =
        json.decodeFromString(readBoundedString("$baseUrl/extensions", linkKey, MAX_JSON_BYTES))

    private fun fetchManifest(baseUrl: String, linkKey: String): LanSyncProtocol.Manifest =
        json.decodeFromString(readBoundedString("$baseUrl/manifest", linkKey, MAX_JSON_BYTES))

    private fun isLocalManifestFile(mf: LanSyncProtocol.ManifestFile): Boolean {
        if (mf.kind == "local" || mf.path.startsWith(LanSyncProtocol.LOCAL_ROOT)) return true
        if (mf.path.startsWith(LanSyncProtocol.DOWNLOADS_ROOT)) return false
        val segments = mf.path.split('/').filter { it.isNotEmpty() }
        return segments.size in 1..2
    }

    private fun copyChapterFromPeer(
        baseUrl: String,
        linkKey: String,
        mf: LanSyncProtocol.ManifestFile,
        downloadsRoot: UniFile?,
        localRoot: UniFile?,
    ): Boolean {
        val isLocal = isLocalManifestFile(mf)
        val root = (if (isLocal) localRoot else downloadsRoot) ?: return false
        val rel = if (isLocal) {
            mf.path.removePrefix(LanSyncProtocol.LOCAL_ROOT)
        } else {
            mf.path.removePrefix(LanSyncProtocol.DOWNLOADS_ROOT)
        }
        val parts = rel.split('/').filter { it.isNotEmpty() }
        if (isLocal && parts.isEmpty()) return false
        if (!isLocal && parts.size < 2) return false
        var dir: UniFile = root
        for (segment in parts.dropLast(1)) {
            dir = dir.createDirectory(segment) ?: return false
        }
        val fileName = parts.last()
        val existing = dir.findFile(fileName)
        if (existing != null && existing.isFile) {
            if (existing.length() > 0L) return false // Already present
            existing.delete() // Clean up 0-byte stub so SAF doesn't create "file (1)"
        }
        val encoded = URLEncoder.encode(mf.path, "UTF-8")
        val req = Request.Builder()
            .url("$baseUrl/file?path=$encoded")
            .header(LanSyncLink.LINK_KEY_HEADER, linkKey)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return false
            val contentLen = res.body.contentLength()
            if (contentLen > MAX_CHAPTER_BYTES) return false
            val partName = "$fileName.part"
            dir.findFile(partName)?.delete()
            val part = dir.createFile(partName) ?: return false
            var written = 0L
            try {
                part.openOutputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    val input = res.body.byteStream()
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        written += n
                        if (written > MAX_CHAPTER_BYTES) {
                            throw IOException("Chapter exceeded 1 GiB size cap")
                        }
                        out.write(buf, 0, n)
                    }
                }
                if (written == 0L || !part.renameTo(fileName)) {
                    part.delete()
                    return false
                }
                return true
            } catch (e: Exception) {
                part.delete()
                throw e
            }
        }
    }

    private fun downloadToTemp(url: String, linkKey: String, name: String, maxBytes: Long): File {
        val dir = File(context.cacheDir, "migrate").apply { mkdirs() }
        val file = File(dir, name)
        file.delete()
        val req = Request.Builder()
            .url(url)
            .header(LanSyncLink.LINK_KEY_HEADER, linkKey)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("Download failed (HTTP ${res.code})")
            val len = res.body.contentLength()
            if (len > maxBytes) throw IOException("File exceeds maximum allowed size ($len bytes)")
            var written = 0L
            file.outputStream().use { out ->
                val buf = ByteArray(16 * 1024)
                val input = res.body.byteStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    written += n
                    if (written > maxBytes) {
                        file.delete()
                        throw IOException("File exceeded maximum allowed size")
                    }
                    out.write(buf, 0, n)
                }
            }
        }
        return file
    }

    private suspend fun awaitRestore(workManager: WorkManager, priorFinishedIds: Set<UUID>): Boolean {
        val deadline = System.currentTimeMillis() + RESTORE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val infos = withContext(Dispatchers.IO) {
                workManager.getWorkInfosForUniqueWork("BackupRestore").get()
            }
            val current = infos.filter { it.id !in priorFinishedIds }
            if (current.isNotEmpty() && current.all { it.state.isFinished }) {
                return current.all { it.state == WorkInfo.State.SUCCEEDED }
            }
            delay(500L)
        }
        return false
    }

    private fun baseUrl(host: String, port: Int): String {
        val formattedHost = if (':' in host && !host.startsWith('[')) "[$host]" else host
        return "http://$formattedHost:$port"
    }

    private companion object {
        const val MAX_JSON_BYTES = 16L * 1024L * 1024L
        const val MAX_BACKUP_BYTES = 256L * 1024L * 1024L
        const val MAX_APK_BYTES = 100L * 1024L * 1024L
        const val MAX_CHAPTER_BYTES = 1024L * 1024L * 1024L
        const val RESTORE_TIMEOUT_MS = 5L * 60L * 1000L
    }
}
