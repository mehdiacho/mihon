package eu.kanade.presentation.more.settings.screen

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.data.lansync.DeviceMigrator
import mihon.data.lansync.LanSyncLink
import mihon.data.lansync.LanSyncMigrationService
import mihon.data.lansync.LanSyncProtocol
import mihon.data.lansync.LanSyncServer
import mihon.data.lansync.MigrateNfcSession
import mihon.data.lansync.QrCodeMatrix
import mihon.data.lansync.WifiDirectTransfer
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import kotlin.math.roundToInt

private val SmartSwitchCardShape = RoundedCornerShape(24.dp)
private val SmartSwitchHeroShape = RoundedCornerShape(28.dp)
private val SmartSwitchEmerald = Color(0xFF34D399)

private data class SiblingVariant(
    val packageName: String,
    val label: String,
    val migrateHost: String,
)

private val KNOWN_SIBLING_VARIANTS = listOf(
    SiblingVariant("app.mihon.custom", "Mihon Custom", "migrate-custom"),
    SiblingVariant("app.mihon.temp", "Mihon Temp", "migrate-temp"),
    SiblingVariant("app.mihon.customdev", "Mihon Custom Dev", "migrate-customdev"),
    SiblingVariant("app.mihon", "Mihon", "migrate"),
    SiblingVariant("app.mihon.debug", "Mihon Preview", "migrate-debug"),
)

private fun detectInstalledSiblings(context: Context): List<SiblingVariant> {
    val pm = context.packageManager
    val selfPkg = context.packageName
    return KNOWN_SIBLING_VARIANTS.filter { sibling ->
        if (sibling.packageName == selfPkg) return@filter false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(sibling.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(sibling.packageName, 0)
            }
        }.isSuccess
    }
}

@Composable
private fun SmartSwitchFullScreenDialog(
    dismissable: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (dismissable) onDismissRequest() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = dismissable,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun SmartSwitchGroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SmartSwitchCardShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun QrCodeCard(matrix: QrCodeMatrix.Matrix) {
    Surface(
        shape = SmartSwitchHeroShape,
        color = Color.White,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
    ) {
        Box(modifier = Modifier.padding(14.dp)) {
            Canvas(modifier = Modifier.size(224.dp)) {
                val quiet = 4
                val total = matrix.size + quiet * 2
                val cell = size.width / total.toFloat()
                for (y in 0 until matrix.size) {
                    for (x in 0 until matrix.size) {
                        if (matrix[x, y]) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                                size = Size(cell + 0.5f, cell + 0.5f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartSwitchProgressRing(
    fraction: Float,
    stepLabel: String,
    modifier: Modifier = Modifier,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = fraction.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 350),
        label = "smartSwitchRing",
    )
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val progressColor = MaterialTheme.colorScheme.primary
    val percent = (animatedProgress * 100f).roundToInt()

    Box(
        modifier = modifier.size(216.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 14.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)
            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
            drawArc(
                color = progressColor,
                startAngle = -90f,
                sweepAngle = (animatedProgress * 360f).coerceAtLeast(6f),
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 24.dp),
        ) {
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stepLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

/**
 * Shown on the OLD phone when the user opens Settings → LAN Sync → Transfer to a new phone
 * (fallback if they prefer scanning from the new phone).
 */
@Composable
fun ShowTransferQrDialog(onDismissRequest: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.appGraph.lanSyncPreferences }
    val server = remember { context.appGraph.lanSyncServer }
    val state by server.state.collectAsStateWithLifecycle()
    val code by prefs.pairCode.collectAsState()

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            if (!prefs.enabled.get()) prefs.enabled.set(true)
            server.start()
        }
    }

    val running = state as? LanSyncServer.State.Running
    val primaryHost = running?.addresses?.firstOrNull()
    val inviteUri = remember(primaryHost, running?.port, code) {
        if (primaryHost != null && running != null && code.length == 6) {
            LanSyncLink.Invite(
                host = primaryHost,
                port = running.port,
                deviceId = null,
                profileId = null,
                profileName = null,
                code = code,
            ).toUri()
        } else {
            null
        }
    }
    val matrix = remember(inviteUri) {
        inviteUri?.let { runCatching { QrCodeMatrix.encode(it) }.getOrNull() }
    }

    SmartSwitchFullScreenDialog(
        dismissable = true,
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                text = "Transfer to a new phone",
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Or even easier: tap \"Migrate from an existing device\" on your new phone " +
                    "and scan its QR code with this phone's Camera app.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (matrix != null) {
                QrCodeCard(matrix)
                Spacer(modifier = Modifier.height(20.dp))
                Text(
                    text = "Keep this screen open until the transfer finishes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            } else {
                Text(
                    text = "Connect both phones to the same Wi-Fi network…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = onDismissRequest,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text(stringResource(MR.strings.action_ok), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/**
 * Shown AUTOMATICALLY on the OLD phone when the user scans the NEW phone's QR code with the
 * normal Android Camera app (`tachimana://migrate?h=...&c=...`).
 * Starts the local transfer server in the background and notifies the new phone immediately.
 */
@Composable
fun SendMigrationOfferDialog(
    inviteUri: String,
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.appGraph.lanSyncPreferences }
    val server = remember { context.appGraph.lanSyncServer }
    val migrator = remember { context.appGraph.deviceMigrator }

    var status by remember { mutableStateOf("Connecting to your new phone…") }
    var connected by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            WifiDirectTransfer.disconnectFromGroup()
        }
    }

    LaunchedEffect(inviteUri) {
        val invite = LanSyncLink.parseMigrateInvite(inviteUri)
        if (invite == null || invite.code.isNullOrBlank()) {
            error = "Invalid transfer QR code"
            return@LaunchedEffect
        }
        val wdSsid = invite.wifiDirectSsid
        val wdPass = invite.wifiDirectPass
        if (!wdSsid.isNullOrBlank() && !wdPass.isNullOrBlank()) {
            status = "Joining Wi-Fi Direct ($wdSsid)…"
            val joined = WifiDirectTransfer.connectToGroup(context, wdSsid, wdPass)
            if (joined.isFailure) {
                error = joined.exceptionOrNull()?.message ?: "Could not join Wi-Fi Direct"
                return@LaunchedEffect
            }
            status = "Connecting to your new phone over Wi-Fi Direct…"
        }
        val isLoopbackInvite = invite.host == "127.0.0.1" ||
            invite.host == "::1" ||
            invite.host.equals("localhost", ignoreCase = true)
        val sent = withContext(Dispatchers.IO) {
            if (!prefs.enabled.get()) prefs.enabled.set(true)
            server.start()
            val running = server.state.value as? LanSyncServer.State.Running
            val myHost = if (isLoopbackInvite) {
                "127.0.0.1"
            } else {
                running?.addresses?.firstOrNull()
            }
            val myCode = prefs.currentPairCode()
            if (running == null || myHost == null) {
                Result.failure(IllegalStateException("Connect this phone to the same Wi-Fi network as your new phone."))
            } else {
                withContext(Dispatchers.Main) {
                    LanSyncMigrationService.start(context)
                }
                migrator.sendOfferToNewPhone(
                    newPhoneHost = invite.host,
                    newPhonePort = invite.port,
                    newPhoneCode = invite.code,
                    offer = DeviceMigrator.MigrateOffer(
                        deviceName = server.deviceName,
                        host = myHost,
                        port = running.port,
                        code = myCode,
                    ),
                )
            }
        }
        sent.onSuccess {
            connected = true
            status = "Connected! Confirm the transfer on your new phone and keep this screen open until it finishes."
        }.onFailure { err ->
            LanSyncMigrationService.stop(context)
            error = err.message ?: "Could not reach your new phone on Wi-Fi"
        }
    }

    SmartSwitchFullScreenDialog(
        dismissable = true,
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.height(36.dp))
            Text(
                text = when {
                    error != null -> "Couldn't connect"
                    connected -> "Ready to send"
                    else -> "Connecting…"
                },
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (error != null) {
                SmartSwitchGroupedCard {
                    Text(
                        text = error!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                    )
                }
            } else {
                if (connected) {
                    Box(
                        modifier = Modifier
                            .size(84.dp)
                            .clip(CircleShape)
                            .background(SmartSwitchEmerald.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "✓",
                            style = MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Bold),
                            color = SmartSwitchEmerald,
                        )
                    }
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(64.dp),
                        strokeWidth = 5.dp,
                    )
                }
                Spacer(modifier = Modifier.height(24.dp))
                SmartSwitchGroupedCard {
                    Text(
                        text = status,
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = {
                    if (!connected) {
                        LanSyncMigrationService.stop(context)
                    }
                    onDismissRequest()
                },
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text(
                    text = if (connected) "Done" else stringResource(MR.strings.action_cancel),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
        }
    }
}

/**
 * Full-screen Samsung Smart Switch–style Migration Wizard shown on the NEW phone (Onboarding & Settings):
 * 1. Displays a clean full-screen QR code (`tachimana://migrate?h=...&c=...`) — no IPs or pairing codes shown.
 * 2. When scanned with the old phone's Camera app, transitions to "[Old Phone] wants to connect"
 *    with grouped One UI 9 squircle cards and a full-width "Connect & Transfer" pill CTA.
 * 3. Runs the migration in an app-scoped coroutine with a full-screen animated circular progress ring.
 * 4. Finishes on a calm full-screen "All set!" summary.
 */
@Composable
fun MigrateDeviceDialog(
    onDismissRequest: () -> Unit,
    onCompleted: () -> Unit = onDismissRequest,
) {
    val context = LocalContext.current
    val prefs = remember { context.appGraph.lanSyncPreferences }
    val server = remember { context.appGraph.lanSyncServer }
    val migrator = remember { context.appGraph.deviceMigrator }

    val serverState by server.state.collectAsStateWithLifecycle()
    val code by prefs.pairCode.collectAsState()
    val migState by migrator.state.collectAsStateWithLifecycle()
    val incomingOffer by migrator.incomingOffer.collectAsStateWithLifecycle()

    var includeExtensions by rememberSaveable { mutableStateOf(true) }
    var includeDownloads by rememberSaveable { mutableStateOf(false) }
    var syncMode by rememberSaveable { mutableStateOf(DeviceMigrator.SyncModeChoice.BOTH_WAYS) }
    var manualMode by rememberSaveable { mutableStateOf(false) }
    var manualAddress by rememberSaveable { mutableStateOf("") }
    var manualCode by rememberSaveable { mutableStateOf("") }
    var selectedSourceKey by rememberSaveable { mutableStateOf("this") }
    var useWifiDirect by rememberSaveable { mutableStateOf(false) }
    val wifiDirectState by WifiDirectTransfer.groupState.collectAsStateWithLifecycle()
    val selectedMigrateHost = when (selectedSourceKey) {
        "custom" -> "migrate-custom"
        "temp" -> "migrate-temp"
        "standard" -> "migrate"
        else -> BuildConfig.TACHIMANA_MIGRATE_HOST
    }
    val installedSiblings = remember(context) { detectInstalledSiblings(context) }
    val scope = rememberCoroutineScope()

    val wifiDirectPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.all { it }) {
            useWifiDirect = true
            scope.launch { WifiDirectTransfer.startGroup(context) }
        } else {
            context.toast("Nearby Wi-Fi permission is needed for Wi-Fi Direct")
        }
    }

    val toggleWifiDirect: (Boolean) -> Unit = { enable ->
        if (!enable) {
            useWifiDirect = false
            WifiDirectTransfer.stopGroup()
        } else {
            val requiredPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            val granted = requiredPerms.all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
            if (granted) {
                useWifiDirect = true
                scope.launch { WifiDirectTransfer.startGroup(context) }
            } else {
                wifiDirectPermLauncher.launch(requiredPerms)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            MigrateNfcSession.activeInviteUri = null
            WifiDirectTransfer.stopGroup()
        }
    }

    // Start local receiver on IO thread so the old phone can hand off immediately after scanning
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            if (!prefs.enabled.get()) prefs.enabled.set(true)
            server.start()
        }
    }

    val running = serverState as? LanSyncServer.State.Running
    val wdReady = wifiDirectState as? WifiDirectTransfer.GroupState.Ready
    val primaryHost = if (useWifiDirect && wdReady != null) {
        wdReady.host
    } else {
        running?.addresses?.firstOrNull()
    }
    val migrateQrUri = remember(primaryHost, running?.port, code, selectedMigrateHost, useWifiDirect, wdReady) {
        if (primaryHost != null && running != null && code.length == 6) {
            LanSyncLink.Invite(
                host = primaryHost,
                port = running.port,
                deviceId = null,
                profileId = null,
                profileName = null,
                code = code,
                wifiDirectSsid = if (useWifiDirect) wdReady?.ssid else null,
                wifiDirectPass = if (useWifiDirect) wdReady?.passphrase else null,
            ).toMigrateUri(selectedMigrateHost)
        } else {
            null
        }
    }
    LaunchedEffect(migrateQrUri, migState, incomingOffer) {
        MigrateNfcSession.activeInviteUri = if (migState == DeviceMigrator.State.Idle && incomingOffer == null) {
            migrateQrUri
        } else {
            null
        }
    }
    val qrMatrix = remember(migrateQrUri) {
        migrateQrUri?.let { runCatching { QrCodeMatrix.encode(it) }.getOrNull() }
    }

    when (val current = migState) {
        is DeviceMigrator.State.Running -> SmartSwitchFullScreenDialog(
            dismissable = false,
            onDismissRequest = {},
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(32.dp))
                Text(
                    text = "Transferring data",
                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Keep both phones awake on the same Wi-Fi network.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.weight(1f))
                SmartSwitchProgressRing(
                    fraction = current.fraction,
                    stepLabel = current.step,
                )
                Spacer(modifier = Modifier.height(28.dp))
                SmartSwitchGroupedCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = current.detail,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = "Extensions install first so your library restores cleanly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
            }
        }

        is DeviceMigrator.State.Completed -> {
            val s = current.summary
            val finish = {
                migrator.clearIncomingOffer()
                migrator.reset()
                onCompleted()
            }
            SmartSwitchFullScreenDialog(
                dismissable = true,
                onDismissRequest = finish,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(36.dp))
                    Box(
                        modifier = Modifier
                            .size(88.dp)
                            .clip(CircleShape)
                            .background(SmartSwitchEmerald.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "✓",
                            style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Bold),
                            color = SmartSwitchEmerald,
                        )
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = "All set!",
                        style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Transferred from ${s.peerName}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(24.dp))
                    SmartSwitchGroupedCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SummaryBullet("Library, reading progress, categories, repos & settings restored")
                            if (s.extensionsInstalled > 0 || s.extensionsSkipped > 0 || s.extensionsFailed > 0) {
                                SummaryBullet(
                                    "Extensions: ${s.extensionsInstalled} installed" +
                                        (if (s.extensionsSkipped > 0) ", ${s.extensionsSkipped} up to date" else "") +
                                        (if (s.extensionsFailed > 0) ", ${s.extensionsFailed} skipped" else ""),
                                )
                            }
                            if (s.downloadsCopied > 0 || s.downloadsSkipped > 0) {
                                SummaryBullet(
                                    "Downloads: ${s.downloadsCopied} chapters copied (${s.downloadsSkipped} skipped)",
                                )
                            }
                            SummaryBullet(
                                when (s.syncMode) {
                                    DeviceMigrator.SyncModeChoice.BOTH_WAYS -> "Devices stay in sync both ways"
                                    DeviceMigrator.SyncModeChoice.OLD_LEADS -> "${s.peerName} leads, this phone follows"
                                    DeviceMigrator.SyncModeChoice.NEW_LEADS -> "This phone leads, ${s.peerName} follows"
                                    DeviceMigrator.SyncModeChoice.ONE_TIME_UNLINK ->
                                        "One-time transfer (devices unlinked)"
                                },
                            )
                        }
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Button(
                        onClick = finish,
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp),
                    ) {
                        Text("Open Library", style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }

        is DeviceMigrator.State.Failed -> SmartSwitchFullScreenDialog(
            dismissable = true,
            onDismissRequest = {
                migrator.reset()
                onDismissRequest()
            },
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.height(36.dp))
                Text(
                    text = "Transfer interrupted",
                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.weight(1f))
                SmartSwitchGroupedCard {
                    Text(
                        text = current.reason,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = { migrator.reset() },
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text("Try again", style = MaterialTheme.typography.titleSmall)
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        migrator.clearIncomingOffer()
                        migrator.reset()
                        onDismissRequest()
                    },
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            }
        }

        DeviceMigrator.State.Idle -> {
            val offer = incomingOffer
            if (offer != null && !manualMode) {
                // Step 2 (Smart Switch): Old phone scanned our QR! Full-screen Select Data wizard.
                SmartSwitchFullScreenDialog(
                    dismissable = true,
                    onDismissRequest = {
                        migrator.clearIncomingOffer()
                        onDismissRequest()
                    },
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "${offer.deviceName} wants to connect",
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                            Text(
                                text = "Your library, reading progress, categories, extension stores & " +
                                    "settings transfer automatically.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            Text(
                                text = "Select data to transfer",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            SmartSwitchGroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = includeExtensions, onCheckedChange = { includeExtensions = it })
                                    Column(modifier = Modifier.padding(start = 8.dp)) {
                                        Text("Installed extension APKs", style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "Auto-installed before library restore",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = includeDownloads, onCheckedChange = { includeDownloads = it })
                                    Column(modifier = Modifier.padding(start = 8.dp)) {
                                        Text("Downloaded chapters", style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "Skip if your library streams from NAS",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            Text(
                                text = "After transfer",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            val modeOptions = listOf(
                                DeviceMigrator.SyncModeChoice.BOTH_WAYS to "Keep both devices in sync",
                                DeviceMigrator.SyncModeChoice.ONE_TIME_UNLINK to "One-time transfer (unlink after)",
                                DeviceMigrator.SyncModeChoice.NEW_LEADS to "This new phone leads",
                                DeviceMigrator.SyncModeChoice.OLD_LEADS to "${offer.deviceName} leads",
                            )
                            SmartSwitchGroupedCard {
                                modeOptions.forEachIndexed { idx, (choice, label) ->
                                    if (idx > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 16.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .selectable(
                                                selected = syncMode == choice,
                                                onClick = { syncMode = choice },
                                                role = Role.RadioButton,
                                            )
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = syncMode == choice, onClick = null)
                                        Text(
                                            text = label,
                                            modifier = Modifier.padding(start = 10.dp),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = {
                                migrator.startMigration(
                                    host = offer.host,
                                    port = offer.port,
                                    code = offer.code,
                                    options = DeviceMigrator.Options(
                                        includeExtensions = includeExtensions,
                                        includeDownloads = includeDownloads,
                                        syncMode = syncMode,
                                    ),
                                )
                            },
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Text("Connect & Transfer", style = MaterialTheme.typography.titleSmall)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                migrator.clearIncomingOffer()
                                onDismissRequest()
                            },
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                        ) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    }
                }
            } else if (!manualMode) {
                // Step 1 (Smart Switch): Full-screen QR code + same-device transfer on the new phone!
                SmartSwitchFullScreenDialog(
                    dismissable = true,
                    onDismissRequest = onDismissRequest,
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Bring your library over",
                                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                                textAlign = TextAlign.Center,
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Scan this QR code with your old phone's Camera, or tap the backs of both phones together.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )

                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                FilterChip(
                                    selected = !useWifiDirect,
                                    onClick = { toggleWifiDirect(false) },
                                    label = { Text("Same Wi-Fi") },
                                    shape = CircleShape,
                                )
                                FilterChip(
                                    selected = useWifiDirect,
                                    onClick = { toggleWifiDirect(true) },
                                    label = { Text("Wi-Fi Direct (Faster)") },
                                    shape = CircleShape,
                                )
                            }
                            if (useWifiDirect) {
                                val wdStatus = when (val ws = wifiDirectState) {
                                    WifiDirectTransfer.GroupState.Starting -> "Starting direct 5 GHz link…"
                                    is WifiDirectTransfer.GroupState.Ready -> "Direct link ready (${ws.ssid})"
                                    is WifiDirectTransfer.GroupState.Error -> ws.message
                                    WifiDirectTransfer.GroupState.Idle -> null
                                }
                                if (wdStatus != null) {
                                    Text(
                                        text = wdStatus,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (wifiDirectState is WifiDirectTransfer.GroupState.Error) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }

                            if (installedSiblings.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(16.dp))
                                SmartSwitchGroupedCard {
                                    installedSiblings.forEachIndexed { idx, sibling ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(horizontal = 16.dp),
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                            )
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    scope.launch {
                                                        val bound = withContext(Dispatchers.IO) {
                                                            if (!prefs.enabled.get()) prefs.enabled.set(true)
                                                            server.start()
                                                            val r = server.state.value as? LanSyncServer.State.Running
                                                            val c = prefs.currentPairCode()
                                                            if (r != null && c.length == 6) r to c else null
                                                        }
                                                        if (bound == null) {
                                                            context.toast("Could not start local transfer server")
                                                            return@launch
                                                        }
                                                        val (boundRunning, pairCode) = bound
                                                        val uri = LanSyncLink.Invite(
                                                            host = "127.0.0.1",
                                                            port = boundRunning.port,
                                                            deviceId = null,
                                                            profileId = null,
                                                            profileName = null,
                                                            code = pairCode,
                                                        ).toMigrateUri(sibling.migrateHost)
                                                        val launchIntent = Intent(Intent.ACTION_VIEW, uri.toUri())
                                                            .setPackage(sibling.packageName)
                                                        runCatching { context.startActivity(launchIntent) }
                                                            .onFailure {
                                                                context.toast("Could not open ${sibling.label}")
                                                            }
                                                    }
                                                }
                                                .padding(horizontal = 18.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .padding(end = 12.dp),
                                            ) {
                                                Text(
                                                    text = "Transfer from ${sibling.label} on this phone",
                                                    style = MaterialTheme.typography.titleSmall.copy(
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                )
                                                Text(
                                                    text = "1-tap same-device transfer (works offline)",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.primary,
                                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                            ) {
                                                Text(
                                                    text = "Open",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            if (qrMatrix != null) {
                                SourceAppSelectorRow(
                                    selectedKey = selectedSourceKey,
                                    onSelect = { selectedSourceKey = it },
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                QrCodeCard(qrMatrix)
                                Spacer(modifier = Modifier.height(14.dp))
                                // Google Passkey-style NFC tap-to-pair banner alongside the QR code
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                    ),
                                ) {
                                    Text(
                                        text = "Or tap phones together (NFC ready)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    ),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Text(
                                            text = "Waiting for your old phone…",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else {
                                SmartSwitchGroupedCard {
                                    Text(
                                        text = "Connect this phone to the same Wi-Fi network as your old phone…",
                                        style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(24.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                        TextButton(onClick = { manualMode = true }) {
                            Text("Manual setup")
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = onDismissRequest,
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                        ) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    }
                }
            } else {
                // Quiet manual fallback (still styled in One UI 9 full-screen)
                SmartSwitchFullScreenDialog(
                    dismissable = true,
                    onDismissRequest = onDismissRequest,
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Spacer(modifier = Modifier.height(20.dp))
                        Text(
                            text = "Manual setup",
                            style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Enter the address and 6-digit code shown on your old phone.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(24.dp))
                        SmartSwitchGroupedCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                OutlinedTextField(
                                    value = manualAddress,
                                    onValueChange = { manualAddress = it },
                                    label = { Text("Old phone address") },
                                    placeholder = { Text("192.168.0.x:${LanSyncProtocol.DEFAULT_PORT}") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = manualCode,
                                    onValueChange = { manualCode = it.filter(Char::isDigit).take(6) },
                                    label = { Text("6-digit code") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                    singleLine = true,
                                    shape = RoundedCornerShape(16.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        TextButton(
                            onClick = { manualMode = false },
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) {
                            Text("Back to QR code")
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        val target = LanSyncLink.parseMigrateInvite(manualAddress)
                        Button(
                            enabled = target != null && manualCode.length == 6,
                            onClick = {
                                val t = LanSyncLink.parseMigrateInvite(manualAddress) ?: return@Button
                                migrator.startMigration(
                                    host = t.host,
                                    port = t.port,
                                    code = manualCode,
                                    options = DeviceMigrator.Options(
                                        includeExtensions = includeExtensions,
                                        includeDownloads = includeDownloads,
                                        syncMode = syncMode,
                                    ),
                                )
                            },
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp),
                        ) {
                            Text("Start transfer", style = MaterialTheme.typography.titleSmall)
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onDismissRequest,
                            shape = CircleShape,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                        ) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceAppSelectorRow(
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    val options = remember {
        listOf(
            "this" to "This variant",
            "custom" to "Custom",
            "temp" to "Temp",
            "standard" to "Standard",
        )
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Source app",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { (key, label) ->
                val selected = selectedKey == key
                Surface(
                    shape = CircleShape,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    contentColor = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    border = BorderStroke(
                        1.dp,
                        if (selected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        },
                    ),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { onSelect(key) },
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryBullet(text: String) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "•",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = SmartSwitchEmerald,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
