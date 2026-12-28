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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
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

/**
 * Shown on the OLD phone (e.g. Xiaomi): turns on LAN Sync automatically and displays a crisp
 * scannable QR code (`tachimana://link?host=...&port=...&code=...`) so the new phone can migrate
 * everything in one scan.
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
            if (!prefs.enabled.get()) {
                prefs.enabled.set(true)
            }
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
                    "On your new phone, open Mihon and tap \"Migrate from an existing device\", then scan this QR code.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (matrix != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(8.dp),
                    ) {
                        Canvas(modifier = Modifier.size(220.dp)) {
                            // Full 4-module ISO/IEC 18004 quiet zone around the QR matrix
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
                    Text(
                        "Pairing code: ${code.chunked(3).joinToString(" ")}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "${running?.addresses?.joinToString(" · ") ?: ""}:${running?.port ?: ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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
 * Shown on the NEW phone (both during First-Launch Onboarding and in Settings → LAN Sync):
 * Scan the old phone's QR code, pick what to transfer (extensions, downloads, ongoing sync mode),
 * and run a full 1-tap migration over local Wi-Fi.
 */
@Composable
fun MigrateDeviceDialog(
    onDismissRequest: () -> Unit,
    onCompleted: () -> Unit = onDismissRequest,
) {
    val context = LocalContext.current
    val migrator = remember { context.appGraph.deviceMigrator }
    val migState by migrator.state.collectAsStateWithLifecycle()

    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var includeExtensions by remember { mutableStateOf(true) }
    var includeDownloads by remember { mutableStateOf(false) }
    var syncMode by remember { mutableStateOf(DeviceMigrator.SyncModeChoice.BOTH_WAYS) }
    var scanError by remember { mutableStateOf<String?>(null) }

    fun applyInvite(raw: String) {
        val invite = LanSyncLink.parseInvite(raw)
        if (invite == null) {
            scanError = "Not a valid Mihon / TachiMana transfer QR code"
            return
        }
        scanError = null
        address = "${invite.host}:${invite.port}"
        invite.code?.let { code = it }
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
                    migrator.reset()
                    onCompleted()
                },
                title = { Text("Migration complete") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Migrated from ${s.peerName}:")
                        Text("• Library, reading progress, categories, repos & settings restored")
                        if (s.extensionsInstalled > 0 || s.extensionsSkipped > 0 || s.extensionsFailed > 0) {
                            Text(
                                "• Extensions: ${s.extensionsInstalled} installed" +
                                    (if (s.extensionsSkipped > 0) ", ${s.extensionsSkipped} already up to date" else "") +
                                    (if (s.extensionsFailed > 0) ", ${s.extensionsFailed} skipped/failed" else ""),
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
                        migrator.reset()
                        onDismissRequest()
                    },
                ) { Text(stringResource(MR.strings.action_cancel)) }
            },
        )

        DeviceMigrator.State.Idle -> AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text("Migrate from existing device") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "On your old phone, open Settings → LAN Sync → Transfer to a new phone, then scan its QR code.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val options = GmsBarcodeScannerOptions.Builder()
                                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                                .build()
                            GmsBarcodeScanning.getClient(context, options).startScan()
                                .addOnSuccessListener { barcode -> barcode.rawValue?.let(::applyInvite) }
                                .addOnFailureListener { scanError = it.message }
                        },
                    ) { Text("Scan QR code on old phone") }

                    OutlinedTextField(
                        value = address,
                        onValueChange = { text ->
                            if (text.startsWith(LanSyncLink.INVITE_SCHEME, ignoreCase = true)) {
                                applyInvite(text)
                            } else {
                                address = text
                            }
                        },
                        label = { Text("Old phone address") },
                        placeholder = { Text("192.168.0.x:${LanSyncProtocol.DEFAULT_PORT}") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter(Char::isDigit).take(6) },
                        label = { Text("6-digit pairing code") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    scanError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                    Text("What to transfer", style = MaterialTheme.typography.titleSmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeExtensions, onCheckedChange = { includeExtensions = it })
                        Text("Installed extension APKs (auto-installed)", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeDownloads, onCheckedChange = { includeDownloads = it })
                        Text("Downloaded chapters on old phone (skip if using NAS)", style = MaterialTheme.typography.bodyMedium)
                    }

                    Text("After migration", style = MaterialTheme.typography.titleSmall)
                    val modeOptions = listOf(
                        DeviceMigrator.SyncModeChoice.BOTH_WAYS to "Keep both devices in sync",
                        DeviceMigrator.SyncModeChoice.ONE_TIME_UNLINK to "One-time transfer (unlink after)",
                        DeviceMigrator.SyncModeChoice.NEW_LEADS to "This new phone leads",
                        DeviceMigrator.SyncModeChoice.OLD_LEADS to "Old phone leads",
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
                val invite = LanSyncLink.parseInvite(address)
                Button(
                    enabled = invite != null && code.length == 6,
                    onClick = {
                        val target = LanSyncLink.parseInvite(address) ?: return@Button
                        migrator.startMigration(
                            host = target.host,
                            port = target.port,
                            code = code,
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
