package mihon.data.lansync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.data.lansync.changes.ChangesWire
import tachiyomi.core.common.util.system.logcat
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Serves [LanSyncProtocol] while "Let other devices pull from this phone" is on.
 *
 * It runs for as long as the app's process does. Android may stop a backgrounded app, so the
 * Sync screen says to keep the app open while another device pulls.
 */
@Inject
@SingleIn(AppScope::class)
class LanSyncServer(
    private val context: Context,
    private val preferences: LanSyncPreferences,
    private val catalog: LanSyncCatalog,
    private val links: LanSyncLinks,
    private val queue: LanSyncQueue,
    private val receiver: LanSyncReceiver,
    private val sync: LanSyncSync,
    private val migrator: Lazy<DeviceMigrator>,
) {

    sealed interface State {
        data object Off : State
        data class Running(val port: Int, val addresses: List<String>) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    // explicitNulls off so a 409's LinkResponse leaves `key` out rather than sending null
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
    }
    private val lockout = PairCodeLockout()

    private var socket: ServerSocket? = null
    private var workers: ExecutorService? = null
    private var registration: NsdManager.RegistrationListener? = null

    val deviceName: String
        get() = Settings.Global.getString(context.contentResolver, "device_name")
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    /** Follows the setting for the life of the process. Called once, from the application. */
    fun bind(scope: CoroutineScope) {
        preferences.enabled.changes()
            .distinctUntilChanged()
            .onEach { enabled -> if (enabled) start() else stop() }
            .launchIn(scope)
    }

    @Synchronized
    fun start() {
        if (socket != null) return
        preferences.currentPairCode()

        // This install's own port first, so two installs on one phone keep theirs whatever order they start in
        val range = LanSyncProtocol.DEFAULT_PORT until LanSyncProtocol.DEFAULT_PORT + LanSyncProtocol.PORT_ATTEMPTS
        val ports = listOfNotNull(preferences.lastPort.get().takeIf { it in range }) + range
        val server = ports.distinct().firstNotNullOfOrNull { port ->
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            } catch (_: IOException) {
                null
            }
        }
        if (server == null) {
            _state.value = State.Failed("No free port from ${LanSyncProtocol.DEFAULT_PORT}")
            return
        }
        socket = server
        preferences.lastPort.set(server.localPort)
        lockout.reset()

        // A few pulls at once at most; past that a caller gets refused rather than queued forever
        val pool = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue())
        workers = pool
        Thread({ acceptLoop(server, pool) }, "LanSyncAccept").apply { isDaemon = true }.start()

        advertise(server.localPort)
        _state.value = State.Running(server.localPort, localAddresses())
        logcat(LogPriority.INFO) { "LAN sync serving on port ${server.localPort}" }
    }

    @Synchronized
    fun stop() {
        registration?.let { listener ->
            runCatching { context.getSystemService(NsdManager::class.java).unregisterService(listener) }
        }
        registration = null
        runCatching { socket?.close() }
        socket = null
        workers?.shutdownNow()
        workers = null
        catalog.clearSensitiveCache()
        LanSyncMigrationService.stop(context)
        _state.value = State.Off
    }

    private fun acceptLoop(server: ServerSocket, pool: ExecutorService) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                break
            }
            try {
                pool.execute { client.use(::handle) }
            } catch (_: RejectedExecutionException) {
                runCatching {
                    client.use {
                        respondJson(it.getOutputStream(), 503, LanSyncProtocol.Error("busy"))
                    }
                }
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = READ_TIMEOUT_MS
        val out = BufferedOutputStream(client.getOutputStream())
        try {
            val request = LanSyncProtocol.readRequest(client.getInputStream())
            val linkKey = request?.header(LanSyncLink.LINK_KEY_HEADER)
            when {
                request == null -> respondJson(out, 400, LanSyncProtocol.Error("bad request"))
                request.path == "/link" -> link(request, client, out)
                request.path == "/migrate/offer" -> migrateOffer(request, client, out)
                request.path == "/hello" && request.method == "GET" ->
                    respondJson(out, 200, sync.hello(deviceName))
                request.path in SYNC_ROUTES -> synced(request, client, out)
                request.path in KEYED_ROUTES -> keyed(request, client, out)
                request.path == "/file" && request.method == "PUT" -> keyed(request, client, out)
                request.method != "GET" -> respondJson(out, 405, LanSyncProtocol.Error("GET only"))
                request.path == "/ping" -> respondJson(
                    out,
                    200,
                    LanSyncProtocol.Ping(preferences.deviceId, deviceName, links.profileId, links.profileName),
                )
                request.path !in AUTHED_ROUTES -> respondJson(out, 404, LanSyncProtocol.Error("not found"))
                // A linked device skips the code, and the lockout: someone guessing codes mustn't
                // cut off a device that already has a key
                linkKey != null -> {
                    val link = links.findByKey(linkKey)
                    if (link == null) {
                        respondJson(out, 401, LanSyncProtocol.Error("unknown link key"))
                    } else {
                        client.inetAddress?.hostAddress?.let { host ->
                            links.touch(link, withPort(host, link.lastAddress))
                        }
                        serve(request, out, isLinked = true)
                    }
                }
                lockout.isLocked() -> respondJson(out, 429, LanSyncProtocol.Error("too many wrong codes, try later"))
                !LanSyncProtocol.codeMatches(
                    preferences.currentPairCode(),
                    request.header(LanSyncProtocol.PAIR_CODE_HEADER),
                ) -> {
                    lockout.recordFailure()
                    respondJson(out, 401, LanSyncProtocol.Error("wrong pairing code"))
                }
                else -> serve(request, out, isLinked = false)
            }
            out.flush()
            finishGracefully(client)
        } catch (e: IOException) {
            // The other side went away mid-transfer; nothing to tell it
            logcat(LogPriority.DEBUG, e) { "LAN sync connection ended" }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "LAN sync request failed" }
            runCatching {
                respondJson(out, 500, LanSyncProtocol.Error("server error"))
                out.flush()
            }
        }
    }

    /**
     * Closing with request bytes still unread makes the OS send a reset, and a reset can reach the
     * client before the response it just sent: an upload refused early would then look like a
     * dropped connection instead of a 400. So half-close, and discard what's left of the body,
     * up to a limit and a short deadline, before the socket is closed.
     */
    private fun finishGracefully(client: Socket) {
        runCatching {
            client.shutdownOutput()
            client.soTimeout = DRAIN_TIMEOUT_MS
            val input = client.getInputStream()
            val buffer = ByteArray(16 * 1024)
            var left = DRAIN_MAX_BYTES
            while (left > 0) {
                val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (n < 0) break
                left -= n
            }
        }
    }

    /**
     * Pairing v2. Needs the code, counts toward the lockout like any other wrong code, and stores
     * nothing unless the asking device is the same profile as this install.
     */
    private fun link(request: LanSyncProtocol.Request, client: Socket, out: OutputStream) {
        if (request.method != "POST") {
            respondJson(out, 405, LanSyncProtocol.Error("POST only"))
            return
        }
        if (lockout.isLocked()) {
            respondJson(out, 429, LanSyncProtocol.Error("too many wrong codes, try later"))
            return
        }
        if (!LanSyncProtocol.codeMatches(
                preferences.currentPairCode(),
                request.header(LanSyncProtocol.PAIR_CODE_HEADER),
            )
        ) {
            lockout.recordFailure()
            respondJson(out, 401, LanSyncProtocol.Error("wrong pairing code"))
            return
        }
        val body = LanSyncLink.readBody(client.getInputStream(), request.header("content-length"))
            ?.let(LanSyncLink::parseRequest)
        if (body == null) {
            respondJson(out, 400, LanSyncProtocol.Error("bad link request"))
            return
        }

        val me = LanSyncLink.LinkResponse(
            deviceId = preferences.deviceId,
            deviceName = deviceName,
            profileId = links.profileId,
            profileName = links.profileName,
            platform = LanSyncLink.PLATFORM_ANDROID,
        )
        if (body.profileId != me.profileId) {
            respondJson(out, 409, me)
            return
        }

        val key = LanSyncLink.newKey()
        val host = client.inetAddress?.hostAddress
        links.save(
            LanSyncLink.Link(
                peerDeviceId = body.deviceId,
                peerName = body.deviceName,
                profileId = body.profileId,
                key = key,
                lastAddress = host?.let { if (body.port != null) "$it:${body.port}" else it },
                platform = body.platform,
            ),
        )
        logcat(LogPriority.INFO) { "LAN sync linked ${body.deviceName} (${body.platform})" }
        respondJson(out, 200, me.copy(key = key))
    }

    /**
     * Smart Switch reverse-QR handshake: the OLD phone scans the NEW phone's QR code with its
     * Camera app and posts its connection details here, authenticated by the new phone's one-time
     * pairing code embedded in the QR.
     */
    private fun migrateOffer(request: LanSyncProtocol.Request, client: Socket, out: OutputStream) {
        if (request.method != "POST") {
            respondJson(out, 405, LanSyncProtocol.Error("POST only"))
            return
        }
        if (lockout.isLocked()) {
            respondJson(out, 429, LanSyncProtocol.Error("too many wrong codes, try later"))
            return
        }
        if (!LanSyncProtocol.codeMatches(
                preferences.currentPairCode(),
                request.header(LanSyncProtocol.PAIR_CODE_HEADER),
            )
        ) {
            lockout.recordFailure()
            respondJson(out, 401, LanSyncProtocol.Error("wrong pairing code"))
            return
        }
        val raw = LanSyncLink.readBody(client.getInputStream(), request.header("content-length"))
            ?.decodeToString()
        val offer = raw?.let {
            runCatching { json.decodeFromString<DeviceMigrator.MigrateOffer>(it) }.getOrNull()
        }
        if (offer == null || offer.host.isBlank() || offer.port !in 1..65535 || offer.code.length != 6) {
            respondJson(out, 400, LanSyncProtocol.Error("bad migrate offer"))
            return
        }
        // Prefer the actual socket peer IP if reachable, falling back to reported host.
        val peerIp = client.inetAddress?.hostAddress?.takeIf { it.isNotBlank() } ?: offer.host
        migrator.value.incomingOffer.value = offer.copy(host = peerIp)
        logcat(LogPriority.INFO) {
            "LAN sync received Smart Switch migration offer from ${offer.deviceName} ($peerIp:${offer.port})"
        }
        respondJson(out, 200, UploadResult("accepted"))
    }

    /**
     * The routes only a linked device may use: the phone's queue, downloaded on a PC. The pairing
     * code doesn't open these, so there's nothing here for someone guessing codes.
     */
    private fun keyed(request: LanSyncProtocol.Request, client: Socket, out: OutputStream) {
        val link = links.findByKey(request.header(LanSyncLink.LINK_KEY_HEADER))
        if (link == null) {
            respondJson(out, 401, LanSyncProtocol.Error("needs a link key"))
            return
        }
        client.inetAddress?.hostAddress?.let { links.touch(link, withPort(it, link.lastAddress)) }

        val expected = when (request.path) {
            "/queue" -> "GET"
            "/file" -> "PUT"
            else -> "POST"
        }
        if (request.method != expected) {
            respondJson(out, 405, LanSyncProtocol.Error("$expected only"))
            return
        }
        if (request.path == "/queue") {
            respondJson(out, 200, queue.items())
            return
        }
        if (request.path == "/file") {
            upload(request, client, out)
            return
        }

        val body = LanSyncLink.readBody(
            client.getInputStream(),
            request.header("content-length"),
            RemoteQueue.MAX_BODY_BYTES,
        )
        if (body == null) {
            respondJson(out, 400, LanSyncProtocol.Error("bad body"))
            return
        }
        when (request.path) {
            "/queue/claim" -> {
                val claim = RemoteQueue.parse<RemoteQueue.ClaimRequest>(body)
                when {
                    claim == null -> respondJson(out, 400, LanSyncProtocol.Error("bad claim"))
                    claim.by != link.peerDeviceId ->
                        respondJson(out, 400, LanSyncProtocol.Error("by must be the linked device's id"))
                    else -> respondJson(out, 200, queue.claim(claim, link))
                }
            }
            "/queue/release" -> {
                val release = RemoteQueue.parse<RemoteQueue.ReleaseRequest>(body)
                if (release == null) {
                    respondJson(out, 400, LanSyncProtocol.Error("bad release"))
                } else {
                    queue.release(release, link)
                    respondJson(out, 200, RemoteQueue.ReleaseRequest(release.items))
                }
            }
            "/downloads/done" -> {
                val done = RemoteQueue.parse<RemoteQueue.DoneRequest>(body)
                if (done == null) {
                    respondJson(out, 400, LanSyncProtocol.Error("bad events"))
                } else {
                    respondJson(out, 200, queue.done(done))
                }
            }
        }
    }

    /** `changes/1`, `roles/1` and this phone's outbox. Only a linked device's key opens them. */
    private fun synced(request: LanSyncProtocol.Request, client: Socket, out: OutputStream) {
        val link = links.findByKey(request.header(LanSyncLink.LINK_KEY_HEADER))
        if (link == null) {
            respondJson(out, 401, LanSyncProtocol.Error("needs a link key"))
            return
        }
        client.inetAddress?.hostAddress?.let { links.touch(link, withPort(it, link.lastAddress)) }
        val method = request.method
        val allowed = when (request.path) {
            "/changes" -> setOf("GET", "POST")
            "/roles" -> setOf("GET", "PUT")
            "/roles/take" -> setOf("POST")
            else -> setOf("GET")
        }
        if (method !in allowed) {
            respondJson(out, 405, LanSyncProtocol.Error("${allowed.joinToString(" or ")} only"))
            return
        }
        fun body(max: Long): String? = LanSyncLink.readBody(
            client.getInputStream(),
            request.header("content-length"),
            max.toInt(),
        )?.decodeToString()

        val reply = when {
            request.path == "/changes" && method == "GET" -> sync.getChanges(link, request.query)
            request.path == "/changes" -> {
                client.soTimeout = UPLOAD_READ_TIMEOUT_MS
                val length = request.header("content-length")?.trim()?.toLongOrNull()
                if (length != null && length > ChangesWire.MAX_BODY_BYTES) {
                    LanSyncSync.Reply(413, json.encodeToString(LanSyncProtocol.Error("body too large")))
                } else {
                    body(ChangesWire.MAX_BODY_BYTES)?.let { runBlocking { sync.postChanges(link, it) } }
                }
            }
            request.path == "/roles" && method == "GET" -> sync.getRoles(link)
            request.path == "/roles" -> body(RemoteQueue.MAX_BODY_BYTES.toLong())?.let {
                runBlocking { sync.putRoles(link, it) }
            }
            request.path == "/roles/take" -> body(RemoteQueue.MAX_BODY_BYTES.toLong())?.let { sync.postTake(link, it) }
            else -> sync.outbox(link, request.query["since"])
        }
        if (reply == null) {
            respondJson(out, 400, LanSyncProtocol.Error("bad body"))
        } else {
            respondRaw(out, reply.status, reply.body)
        }
    }

    private fun respondRaw(out: OutputStream, status: Int, text: String) {
        val bytes = text.toByteArray()
        LanSyncProtocol.writeHead(out, status, "application/json; charset=utf-8", bytes.size.toLong())
        out.write(bytes)
    }

    /** `PUT /file`: a chapter the PC downloaded for this phone. Streams to a `.part`, then renames. */
    private fun upload(request: LanSyncProtocol.Request, client: Socket, out: OutputStream) {
        val target = LanSyncUpload.parseTarget(request.query["path"].orEmpty())
        if (target == null) {
            respondJson(out, 400, LanSyncProtocol.Error("path must be downloads/<source>/<manga>/<chapter>.cbz"))
            return
        }
        val length = LanSyncUpload.parseLength(request.header("content-length"))
        if (length == null) {
            respondJson(out, 400, LanSyncProtocol.Error("needs a Content-Length of at most 1 GiB"))
            return
        }
        // A big chapter over Wi-Fi can pause for longer than a request head should
        client.soTimeout = UPLOAD_READ_TIMEOUT_MS
        when (val result = runBlocking { receiver.receive(target, length, client.getInputStream()) }) {
            LanSyncReceiver.Result.Written -> respondJson(out, 200, UploadResult("written"))
            LanSyncReceiver.Result.AlreadyHere -> respondJson(out, 200, UploadResult("kept existing"))
            LanSyncReceiver.Result.UnknownChapter ->
                respondJson(out, 404, LanSyncProtocol.Error("no chapter here by that name"))
            is LanSyncReceiver.Result.BadBody -> respondJson(out, 400, LanSyncProtocol.Error(result.reason))
            is LanSyncReceiver.Result.Failed -> respondJson(out, 500, LanSyncProtocol.Error(result.reason))
        }
    }

    @kotlinx.serialization.Serializable
    private data class UploadResult(val result: String)

    /** Keeps the port the device said it serves on, since the one it connects from is ephemeral. */
    private fun withPort(host: String, previous: String?): String {
        val port = previous?.substringAfterLast(':', "")?.takeIf { it.isNotEmpty() && ':' in previous }
        return if (port != null) "$host:$port" else host
    }

    private fun serve(request: LanSyncProtocol.Request, out: OutputStream, isLinked: Boolean) {
        when (request.path) {
            "/manifest" -> respondJson(out, 200, runBlocking { catalog.manifest(deviceName) })
            "/backup" -> {
                val wantFull = request.query["full"] == "1" && isLinked
                val file = runBlocking { if (wantFull) catalog.fullBackup() else catalog.backup() }
                LanSyncProtocol.writeHead(out, 200, "application/octet-stream", file.length())
                file.inputStream().use { it.copyTo(out) }
            }
            "/extensions" -> respondJson(out, 200, catalog.installedExtensions())
            "/extension-apk" -> {
                val pkg = request.query["pkg"].orEmpty()
                val apk = catalog.extensionApkFile(pkg)
                if (apk == null) {
                    respondJson(out, 404, LanSyncProtocol.Error("extension not installed"))
                    return
                }
                LanSyncProtocol.writeHead(out, 200, "application/vnd.android.package-archive", apk.length())
                apk.inputStream().use { it.copyTo(out) }
            }
            "/file" -> {
                val path = request.query["path"].orEmpty()
                val found = runBlocking { catalog.find(path) }
                if (found == null) {
                    respondJson(out, 404, LanSyncProtocol.Error("not in manifest"))
                    return
                }
                val (file, source) = found
                val contentType = LanSyncProtocol.contentTypeFor(file.path)
                val rangeHeader = request.header("range")
                if (!file.packed && file.size > 0L && rangeHeader != null) {
                    when (val range = LanSyncProtocol.parseByteRange(rangeHeader, file.size)) {
                        is LanSyncProtocol.ByteRange.Slice -> {
                            LanSyncProtocol.writeHead(
                                out,
                                206,
                                contentType,
                                range.length,
                                mapOf(
                                    "Accept-Ranges" to "bytes",
                                    "Content-Range" to "bytes ${range.start}-${range.endInclusive}/${file.size}",
                                ),
                            )
                            catalog.writeRange(source, out, range.start, range.endInclusive)
                        }
                        LanSyncProtocol.ByteRange.Unsatisfiable -> {
                            LanSyncProtocol.writeHead(
                                out,
                                416,
                                "application/octet-stream",
                                0L,
                                mapOf("Content-Range" to "bytes */${file.size}"),
                            )
                        }
                        LanSyncProtocol.ByteRange.None -> {
                            LanSyncProtocol.writeHead(
                                out,
                                200,
                                contentType,
                                file.size,
                                mapOf("Accept-Ranges" to "bytes"),
                            )
                            catalog.write(file, source, out)
                        }
                    }
                } else {
                    LanSyncProtocol.writeHead(
                        out,
                        200,
                        contentType,
                        if (file.packed) null else file.size,
                        if (file.packed) emptyMap() else mapOf("Accept-Ranges" to "bytes"),
                    )
                    catalog.write(file, source, out)
                }
            }
        }
    }

    private inline fun <reified T> respondJson(out: OutputStream, status: Int, body: T) {
        val bytes = json.encodeToString(body).toByteArray()
        LanSyncProtocol.writeHead(out, status, "application/json; charset=utf-8", bytes.size.toLong())
        out.write(bytes)
    }

    private fun advertise(port: Int) {
        val variantSuffix = BuildConfig.TACHIMANA_VARIANT_ID
            .takeIf { it != "release" && it != "custom" }
            ?.let { " ($it)" }
            .orEmpty()
        registerNsdService(port, "$deviceName$variantSuffix", allowCollisionRetry = true)
    }

    private fun registerNsdService(port: Int, name: String, allowCollisionRetry: Boolean) {
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = LanSyncProtocol.SERVICE_TYPE
            setPort(port)
            // So a device lists the peers of its own profile first
            setAttribute("p", links.profileId)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                logcat(LogPriority.INFO) { "LAN sync advertised as ${info.serviceName}" }
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                if (allowCollisionRetry && registration === this) {
                    logcat(LogPriority.INFO) {
                        "LAN sync advertising collision ($errorCode) for $name; retrying with port suffix"
                    }
                    registerNsdService(port, "$name #$port", allowCollisionRetry = false)
                } else {
                    // Still reachable by address, so not worth stopping over
                    logcat(LogPriority.WARN) { "LAN sync advertising failed: $errorCode" }
                }
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        runCatching {
            val nsd = context.getSystemService(NsdManager::class.java)
            registration = listener
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            registration = null
            logcat(LogPriority.WARN, it) { "LAN sync advertising failed" }
        }
    }

    /** IPv4 addresses on the LAN, for typing into the other device when discovery doesn't find it. */
    fun localAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    private companion object {
        const val MAX_CONNECTIONS = 4
        const val READ_TIMEOUT_MS = 30_000
        const val UPLOAD_READ_TIMEOUT_MS = 120_000
        const val DRAIN_TIMEOUT_MS = 2_000
        const val DRAIN_MAX_BYTES = 1024L * 1024
        val AUTHED_ROUTES = setOf("/manifest", "/backup", "/file", "/extensions", "/extension-apk")
        val SYNC_ROUTES = setOf("/changes", "/roles", "/roles/take", "/outbox")
        val KEYED_ROUTES = setOf("/queue", "/queue/claim", "/queue/release", "/downloads/done")
    }
}
