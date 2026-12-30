package mihon.data.lansync

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.resume

/**
 * Manages a direct 5 GHz peer-to-peer Wi-Fi Direct group for faster, router-free Smart Switch
 * transfers between two Android phones.
 *
 * - Receiver (new phone): calls [startGroup] -> exposes ephemeral SSID, passphrase, and group-owner IP
 *   (`192.168.49.1`), which are embedded into both the QR code and NFC tap URI.
 * - Sender (old phone): calls [connectToGroup] on Android 10+ via [WifiNetworkSpecifier], binding
 *   to the peer-to-peer network for the duration of the transfer.
 */
object WifiDirectTransfer {

    private const val GROUP_OWNER_FALLBACK_IP = "192.168.49.1"

    sealed interface GroupState {
        data object Idle : GroupState
        data object Starting : GroupState
        data class Ready(
            val ssid: String,
            val passphrase: String,
            val host: String,
        ) : GroupState

        data class Error(val message: String) : GroupState
    }

    private val _groupState = MutableStateFlow<GroupState>(GroupState.Idle)
    val groupState: StateFlow<GroupState> = _groupState.asStateFlow()

    @Volatile
    private var activeManager: WifiP2pManager? = null

    @Volatile
    private var activeChannel: WifiP2pManager.Channel? = null

    @Volatile
    private var activeNetworkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeConnectivityManager: ConnectivityManager? = null

    @SuppressLint("MissingPermission")
    suspend fun startGroup(context: Context): GroupState {
        stopGroup()
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: return setError("Wi-Fi Direct is not supported on this device.")
        val channel = manager.initialize(appContext, Looper.getMainLooper(), null)
            ?: return setError("Could not initialize Wi-Fi Direct.")

        activeManager = manager
        activeChannel = channel
        _groupState.value = GroupState.Starting

        val created = suspendCancellableCoroutine<Result<Unit>> { cont ->
            try {
                manager.createGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {
                            if (cont.isActive) cont.resume(Result.success(Unit))
                        }

                        override fun onFailure(reason: Int) {
                            if (cont.isActive) {
                                cont.resume(Result.failure(IllegalStateException(reasonMessage(reason))))
                            }
                        }
                    },
                )
            } catch (e: SecurityException) {
                if (cont.isActive) {
                    cont.resume(Result.failure(IllegalStateException("Grant Nearby Wi-Fi Devices permission to use Wi-Fi Direct.")))
                }
            } catch (t: Throwable) {
                if (cont.isActive) cont.resume(Result.failure(t))
            }
        }

        if (created.isFailure) {
            stopGroup()
            return setError(created.exceptionOrNull()?.message ?: "Could not start Wi-Fi Direct group.")
        }

        // Poll briefly for group info (SSID + passphrase become available a few hundred ms after createGroup).
        repeat(15) {
            val info = requestGroupInfo(manager, channel)
            if (info != null && !info.networkName.isNullOrBlank() && !info.passphrase.isNullOrBlank()) {
                val ip = requestConnectionIp(manager, channel) ?: GROUP_OWNER_FALLBACK_IP
                val ready = GroupState.Ready(
                    ssid = info.networkName,
                    passphrase = info.passphrase,
                    host = ip,
                )
                _groupState.value = ready
                return ready
            }
            delay(250)
        }

        stopGroup()
        return setError("Timed out starting Wi-Fi Direct. Try Same Wi-Fi instead.")
    }

    @SuppressLint("MissingPermission")
    fun stopGroup() {
        val manager = activeManager
        val channel = activeChannel
        activeManager = null
        activeChannel = null
        if (manager != null && channel != null) {
            runCatching {
                manager.removeGroup(
                    channel,
                    object : WifiP2pManager.ActionListener {
                        override fun onSuccess() {}
                        override fun onFailure(reason: Int) {}
                    },
                )
            }
        }
        _groupState.value = GroupState.Idle
    }

    /**
     * Connects the sender (old phone) to the receiver's Wi-Fi Direct group on Android 10+
     * and binds the process network so HTTP traffic reaches `192.168.49.1` directly.
     */
    suspend fun connectToGroup(
        context: Context,
        ssid: String,
        passphrase: String,
        timeoutMs: Long = 25_000L,
    ): Result<Unit> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return Result.failure(IllegalStateException("Wi-Fi Direct auto-connect requires Android 10 or newer."))
        }
        disconnectFromGroup()
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return Result.failure(IllegalStateException("ConnectivityManager unavailable"))

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(passphrase)
            .build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Result<Network>> { cont ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        cm.bindProcessToNetwork(network)
                        if (cont.isActive) cont.resume(Result.success(network))
                    }

                    override fun onUnavailable() {
                        if (cont.isActive) {
                            cont.resume(Result.failure(IllegalStateException("Wi-Fi Direct connection was declined or unavailable.")))
                        }
                    }

                    override fun onLost(network: Network) {
                        cm.bindProcessToNetwork(null)
                    }
                }
                activeConnectivityManager = cm
                activeNetworkCallback = callback
                try {
                    cm.requestNetwork(request, callback)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resume(Result.failure(t))
                }
                cont.invokeOnCancellation {
                    disconnectFromGroup()
                }
            }
        }

        return when {
            result == null -> {
                disconnectFromGroup()
                Result.failure(IllegalStateException("Timed out connecting to Wi-Fi Direct network."))
            }
            result.isSuccess -> Result.success(Unit)
            else -> {
                disconnectFromGroup()
                Result.failure(result.exceptionOrNull() ?: IllegalStateException("Wi-Fi Direct connection failed."))
            }
        }
    }

    fun disconnectFromGroup() {
        val cm = activeConnectivityManager
        val cb = activeNetworkCallback
        activeConnectivityManager = null
        activeNetworkCallback = null
        if (cm != null) {
            runCatching { cm.bindProcessToNetwork(null) }
            if (cb != null) {
                runCatching { cm.unregisterNetworkCallback(cb) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestGroupInfo(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ) = withTimeoutOrNull(2_000L) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.requestGroupInfo(channel) { group ->
                    if (cont.isActive) cont.resume(group)
                }
            } catch (t: Throwable) {
                logcat(LogPriority.WARN, t) { "requestGroupInfo failed" }
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestConnectionIp(
        manager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
    ): String? = withTimeoutOrNull(2_000L) {
        suspendCancellableCoroutine { cont ->
            try {
                manager.requestConnectionInfo(channel) { info ->
                    if (cont.isActive) cont.resume(info?.groupOwnerAddress?.hostAddress)
                }
            } catch (_: Throwable) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun setError(msg: String): GroupState.Error {
        val err = GroupState.Error(msg)
        _groupState.value = err
        return err
    }

    private fun reasonMessage(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Wi-Fi Direct is unsupported on this device."
        WifiP2pManager.BUSY -> "Wi-Fi Direct is busy — turn Wi-Fi off/on or try again."
        else -> "Could not start Wi-Fi Direct (code $reason). Make sure Wi-Fi is on."
    }
}
