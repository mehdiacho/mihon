package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.data.lansync.DeviceMigrator
import mihon.data.lansync.LanSyncLink
import mihon.data.lansync.LanSyncProtocol
import mihon.data.lansync.LanSyncServer
import mihon.data.lansync.QrCodeMatrix
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
private fun QrCodeCard(matrix: QrCodeMatrix.Matrix) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(8.dp),
    ) {
        Canvas(modifier = Modifier.size(220.dp)) {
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

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Transfer to a new phone") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Or even easier: tap \"Migrate from an existing device\" on your new phone and scan its QR code with this phone's Camera app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (matrix != null) {
                    QrCodeCard(matrix)
                    Text(
                        "Keep this screen open until the transfer finishes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Connect both phones to the same Wi-Fi network…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_ok)) }
        },
    )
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

    LaunchedEffect(inviteUri) {
        val normalized = inviteUri.replaceFirst("tachimana://migrate", "tachimana://link", ignoreCase = true)
        val invite = LanSyncLink.parseInvite(normalized)
        if (invite == null || invite.code.isNullOrBlank()) {
            error = "Invalid transfer QR code"
            return@LaunchedEffect
        }
        val sent = withContext(Dispatchers.IO) {
            if (!prefs.enabled.get()) prefs.enabled.set(true)
            server.start()
            val running = server.state.value as? LanSyncServer.State.Running
            val myHost = running?.addresses?.firstOrNull()
            val myCode = prefs.currentPairCode()
            if (running == null || myHost == null) {
                Result.failure(IllegalStateException("Connect this phone to the same Wi-Fi network as your new phone."))
            } else {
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
            error = err.message ?: "Could not reach your new phone on Wi-Fi"
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(if (connected) "Ready to transfer" else "Connecting…") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (error != null) {
                    Text(error!!, color = MaterialTheme.colorScheme.error)
                } else {
                    if (!connected) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    }
                    Text(status, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) { Text(if (connected) "Done" else stringResource(MR.strings.action_cancel)) }
        },
    )
}

/**
 * Samsung Smart Switch–style Migration Wizard shown on the NEW phone (Onboarding & Settings):
 * 1. Displays a clean QR code (`tachimana://migrate?h=...&c=...`) — no IPs or pairing codes shown!
 * 2. When the user scans it with their old phone's Camera app, instantly transitions to
 *    "[Old Phone] wants to connect" with clean transfer options & "Connect & Transfer".
 * 3. Runs the migration in an app-scoped coroutine with live progress.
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

    // Start local receiver on IO thread so the old phone can hand off immediately after scanning
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            if (!prefs.enabled.get()) prefs.enabled.set(true)
            server.start()
        }
    }

    val running = serverState as? LanSyncServer.State.Running
    val primaryHost = running?.addresses?.firstOrNull()
    val migrateQrUri = remember(primaryHost, running?.port, code) {
        if (primaryHost != null && running != null && code.length == 6) {
            LanSyncLink.Invite(
                host = primaryHost,
                port = running.port,
                deviceId = null,
                profileId = null,
                profileName = null,
                code = code,
            ).toUri().replaceFirst("tachimana://link", "tachimana://migrate")
        } else {
            null
        }
    }
    val qrMatrix = remember(migrateQrUri) {
        migrateQrUri?.let { runCatching { QrCodeMatrix.encode(it) }.getOrNull() }
    }

    when (val current = migState) {
        is DeviceMigrator.State.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text(current.step) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinearProgressIndicator(
                        progress = { current.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(current.detail, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Keep both phones awake on Wi-Fi until migration finishes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {},
        )

        is DeviceMigrator.State.Completed -> {
            val s = current.summary
            AlertDialog(
                onDismissRequest = {
                    migrator.clearIncomingOffer()
                    migrator.reset()
                    onCompleted()
                },
                title = { Text("Migration complete") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Transferred from ${s.peerName}:")
                        Text("• Library, reading progress, categories, repos & settings restored")
                        if (s.extensionsInstalled > 0 || s.extensionsSkipped > 0 || s.extensionsFailed > 0) {
                            Text(
                                "• Extensions: ${s.extensionsInstalled} installed" +
                                    (if (s.extensionsSkipped > 0) ", ${s.extensionsSkipped} already up to date" else "") +
                                    (if (s.extensionsFailed > 0) ", ${s.extensionsFailed} skipped" else ""),
                            )
                        }
                        if (s.downloadsCopied > 0 || s.downloadsSkipped > 0) {
                            Text("• Downloads: ${s.downloadsCopied} chapters copied (${s.downloadsSkipped} skipped)")
                        }
                        Text(
                            when (s.syncMode) {
                                DeviceMigrator.SyncModeChoice.BOTH_WAYS -> "• Devices stay in sync both ways"
                                DeviceMigrator.SyncModeChoice.OLD_LEADS -> "• ${s.peerName} leads, this phone follows"
                                DeviceMigrator.SyncModeChoice.NEW_LEADS -> "• This phone leads, ${s.peerName} follows"
                                DeviceMigrator.SyncModeChoice.ONE_TIME_UNLINK -> "• One-time transfer (devices unlinked)"
                            },
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            migrator.clearIncomingOffer()
                            migrator.reset()
                            onCompleted()
                        },
                    ) { Text("Done") }
                },
            )
        }

        is DeviceMigrator.State.Failed -> AlertDialog(
            onDismissRequest = {
                migrator.reset()
                onDismissRequest()
            },
            title = { Text("Migration failed") },
            text = { Text(current.reason) },
            confirmButton = {
                TextButton(onClick = { migrator.reset() }) { Text("Try again") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        migrator.clearIncomingOffer()
                        migrator.reset()
                        onDismissRequest()
                    },
                ) { Text(stringResource(MR.strings.action_cancel)) }
            },
        )

        DeviceMigrator.State.Idle -> {
            val offer = incomingOffer
            if (offer != null && !manualMode) {
                // Step 2 (Smart Switch): Old phone scanned our QR! Clean Connect & Transfer wizard.
                AlertDialog(
                    onDismissRequest = {
                        migrator.clearIncomingOffer()
                        onDismissRequest()
                    },
                    title = { Text("${offer.deviceName} wants to connect") },
                    text = {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "Your library, reading progress, categories, extension stores & settings will transfer automatically.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text("Also transfer", style = MaterialTheme.typography.titleSmall)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = includeExtensions, onCheckedChange = { includeExtensions = it })
                                Text("Installed extension APKs (auto-installed)", style = MaterialTheme.typography.bodyMedium)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = includeDownloads, onCheckedChange = { includeDownloads = it })
                                Text("Downloaded chapters (skip if using NAS)", style = MaterialTheme.typography.bodyMedium)
                            }

                            Text("After transfer", style = MaterialTheme.typography.titleSmall)
                            val modeOptions = listOf(
                                DeviceMigrator.SyncModeChoice.BOTH_WAYS to "Keep both devices in sync",
                                DeviceMigrator.SyncModeChoice.ONE_TIME_UNLINK to "One-time transfer (unlink after)",
                                DeviceMigrator.SyncModeChoice.NEW_LEADS to "This new phone leads",
                                DeviceMigrator.SyncModeChoice.OLD_LEADS to "${offer.deviceName} leads",
                            )
                            modeOptions.forEach { (choice, label) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectable(
                                            selected = syncMode == choice,
                                            onClick = { syncMode = choice },
                                            role = Role.RadioButton,
                                        )
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = syncMode == choice, onClick = null)
                                    Text(label, modifier = Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    },
                    confirmButton = {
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
                        ) { Text("Connect & Transfer") }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = {
                                migrator.clearIncomingOffer()
                                onDismissRequest()
                            },
                        ) { Text(stringResource(MR.strings.action_cancel)) }
                    },
                )
            } else if (!manualMode) {
                // Step 1 (Smart Switch): New phone displays the QR code! No IPs or pairing codes exposed.
                AlertDialog(
                    onDismissRequest = onDismissRequest,
                    title = { Text("Bring your library over") },
                    text = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                "Open the Camera app on your old phone and scan this QR code.",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                            if (qrMatrix != null) {
                                QrCodeCard(qrMatrix)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Text(
                                        "Waiting for your old phone…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                Text(
                                    "Connect this phone to the same Wi-Fi network as your old phone…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { manualMode = true }) {
                                Text("Manual setup")
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_cancel)) }
                    },
                )
            } else {
                // Quiet manual fallback
                AlertDialog(
                    onDismissRequest = onDismissRequest,
                    title = { Text("Manual migration") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualAddress,
                                onValueChange = { manualAddress = it },
                                label = { Text("Old phone address") },
                                placeholder = { Text("192.168.0.x:${LanSyncProtocol.DEFAULT_PORT}") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = manualCode,
                                onValueChange = { manualCode = it.filter(Char::isDigit).take(6) },
                                label = { Text("6-digit code") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            TextButton(onClick = { manualMode = false }) {
                                Text("Back to QR code")
                            }
                        }
                    },
                    confirmButton = {
                        val target = LanSyncLink.parseInvite(manualAddress)
                        Button(
                            enabled = target != null && manualCode.length == 6,
                            onClick = {
                                val t = LanSyncLink.parseInvite(manualAddress) ?: return@Button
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
                        ) { Text("Start migration") }
                    },
                    dismissButton = {
                        OutlinedButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_cancel)) }
                    },
                )
            }
        }
    }
}
