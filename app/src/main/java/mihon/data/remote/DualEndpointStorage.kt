package mihon.data.remote

import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/** Active storage endpoint mode (blueprint §3.1 & §3.3). */
enum class EndpointMode(val prefetchAhead: Int, val keepBehind: Int) {
    /** Primary LAN endpoint reachable: full speed, 10-chapter prefetch window. */
    LAN(prefetchAhead = 10, keepBehind = 2),

    /** Remote/Tailscale fallback active: conservative 2-chapter prefetch window. */
    REMOTE(prefetchAhead = 2, keepBehind = 1),

    /** Neither endpoint reachable. */
    OFFLINE(prefetchAhead = 0, keepBehind = 0),
}

/**
 * Dual-endpoint [RemoteStorage] wrapper (blueprint §3.1): probes [primary] (LAN) with a tight
 * 500–800 ms timeout (default 700 ms) and switches silently to [fallback] (Remote/Tailscale) when
 * LAN is unreachable. Pure Kotlin (zero Android imports).
 */
class DualEndpointStorage(
    private val primary: RemoteStorage,
    private val fallbacks: List<RemoteStorage>,
    private val lanProbeTimeoutMs: Long = DEFAULT_LAN_PROBE_TIMEOUT_MS,
) : RemoteStorage {

    constructor(
        primary: RemoteStorage,
        fallback: RemoteStorage?,
        lanProbeTimeoutMs: Long = DEFAULT_LAN_PROBE_TIMEOUT_MS,
    ) : this(primary, listOfNotNull(fallback), lanProbeTimeoutMs)

    @Volatile
    private var activeFallback: RemoteStorage? = fallbacks.firstOrNull()

    private val fallback: RemoteStorage?
        get() = activeFallback ?: fallbacks.firstOrNull()

    private val _mode = AtomicReference(EndpointMode.LAN)

    val activeMode: EndpointMode
        get() = _mode.get()

    override val protocolName: String
        get() = when (activeMode) {
            EndpointMode.REMOTE -> "${fallback?.protocolName ?: primary.protocolName} (Remote)"
            EndpointMode.LAN -> "${primary.protocolName} (LAN)"
            EndpointMode.OFFLINE -> "${primary.protocolName} (Offline)"
        }

    @Volatile
    private var lastLanOkMs: Long = 0L

    private fun lanProbeIsFresh(): Boolean {
        val last = lastLanOkMs
        return last > 0L && (System.currentTimeMillis() - last) < LAN_PROBE_CACHE_TTL_MS
    }

    private fun markLanOk() {
        lastLanOkMs = System.currentTimeMillis()
        _mode.set(EndpointMode.LAN)
    }

    /** Probes primary (LAN) first, then each fallback/external endpoint in priority order, updating [activeMode]. */
    fun reprobe(): EndpointMode {
        if (primary.probe(lanProbeTimeoutMs)) {
            markLanOk()
            return EndpointMode.LAN
        }
        lastLanOkMs = 0L
        val fbTimeout = maxOf(lanProbeTimeoutMs, 2000L)
        for (candidate in fallbacks) {
            if (candidate.probe(fbTimeout)) {
                activeFallback = candidate
                _mode.set(EndpointMode.REMOTE)
                return EndpointMode.REMOTE
            }
        }
        _mode.set(EndpointMode.OFFLINE)
        return EndpointMode.OFFLINE
    }

    private fun <T> withFailoverResult(op: (RemoteStorage) -> Result<T>): Result<T> {
        val currentFb = fallback
        if (activeMode == EndpointMode.REMOTE && currentFb != null) {
            val res = op(currentFb)
            if (res.isSuccess) return res
            // Check if we returned to LAN before trying other fallbacks.
            if (primary.probe(lanProbeTimeoutMs)) {
                markLanOk()
                return op(primary)
            }
            for (candidate in fallbacks) {
                if (candidate === currentFb) continue
                val alt = op(candidate)
                if (alt.isSuccess) {
                    activeFallback = candidate
                    _mode.set(EndpointMode.REMOTE)
                    return alt
                }
            }
            _mode.set(EndpointMode.OFFLINE)
            return res
        }

        val primaryReachable = fallbacks.isEmpty() || lanProbeIsFresh() || primary.probe(lanProbeTimeoutMs)
        if (primaryReachable) {
            val res = op(primary)
            if (res.isSuccess) {
                markLanOk()
                return res
            }
            lastLanOkMs = 0L
            if (fallbacks.isEmpty()) {
                _mode.set(EndpointMode.OFFLINE)
                return res
            }
        } else {
            lastLanOkMs = 0L
        }

        var lastRes: Result<T>? = null
        for (candidate in fallbacks) {
            val fbRes = op(candidate)
            if (fbRes.isSuccess) {
                activeFallback = candidate
                _mode.set(EndpointMode.REMOTE)
                return fbRes
            }
            lastRes = fbRes
        }
        _mode.set(EndpointMode.OFFLINE)
        return lastRes ?: op(primary)
    }

    private fun <T> withFailoverNullable(op: (RemoteStorage) -> T?): T? {
        val currentFb = fallback
        if (activeMode == EndpointMode.REMOTE && currentFb != null) {
            val res = op(currentFb)
            if (res != null) return res
        }
        if (fallbacks.isEmpty() || lanProbeIsFresh() || primary.probe(lanProbeTimeoutMs)) {
            markLanOk()
            return op(primary)
        }
        lastLanOkMs = 0L
        val fbTimeout = maxOf(lanProbeTimeoutMs, 2000L)
        for (candidate in fallbacks) {
            val res = op(candidate)
            if (res != null || candidate.probe(fbTimeout)) {
                activeFallback = candidate
                _mode.set(EndpointMode.REMOTE)
                return res
            }
        }
        _mode.set(EndpointMode.OFFLINE)
        return null
    }

    override fun testConnection(): Result<Unit> = withFailoverResult { it.testConnection() }

    override fun probe(timeoutMs: Long): Boolean = reprobe() != EndpointMode.OFFLINE

    override fun sizeOf(segments: List<String>): Long? = withFailoverNullable { it.sizeOf(segments) }

    override fun list(segments: List<String>): List<RemoteEntry>? = withFailoverNullable { it.list(segments) }

    override fun put(segments: List<String>, length: Long, openStream: () -> InputStream): Result<Unit> =
        withFailoverResult { it.put(segments, length, openStream) }

    override fun get(
        segments: List<String>,
        target: File,
        onProgress: (bytesRead: Long, total: Long) -> Unit,
    ): Result<Unit> = withFailoverResult { it.get(segments, target, onProgress) }

    override fun getRange(
        segments: List<String>,
        start: Long,
        endInclusive: Long,
        maxBytes: Long,
    ): Result<RangeResult> = withFailoverResult { it.getRange(segments, start, endInclusive, maxBytes) }

    override fun delete(segments: List<String>): Result<Unit> = withFailoverResult { it.delete(segments) }

    override fun move(from: List<String>, to: List<String>): Result<Unit> =
        withFailoverResult { it.move(from, to) }

    companion object {
        const val DEFAULT_LAN_PROBE_TIMEOUT_MS = 700L
        const val LAN_PROBE_CACHE_TTL_MS = 10_000L
    }
}
