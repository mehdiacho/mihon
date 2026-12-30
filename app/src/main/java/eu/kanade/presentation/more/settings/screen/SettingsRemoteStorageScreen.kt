package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.data.remote.EvictionTiming
import mihon.data.remote.ManualDownloadKeep
import mihon.data.remote.MirrorExistingDownloads
import mihon.data.remote.RedownloadSource
import mihon.data.remote.RemoteHealth
import mihon.data.remote.RemoteIndexSweep
import mihon.data.remote.RemoteMaintenance
import mihon.data.remote.RemoteRole
import mihon.data.remote.RemoteStoragePreferences
import mihon.data.remote.formatBytes
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsRemoteStorageScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_remote_storage

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        val prefs = remember { context.appGraph.remoteStoragePreferences }
        val clientProvider = remember { context.appGraph.remoteClientProvider }
        val health = remember { context.appGraph.remoteHealth }
        val mirror = remember { context.appGraph.remoteMirror }
        val migrator = remember { context.appGraph.mirrorExistingDownloads }
        val sweep = remember { context.appGraph.remoteIndexSweep }
        val maintenance = remember { context.appGraph.remoteMaintenance }

        val enabled by prefs.enabled.collectAsState()
        val host by prefs.host.collectAsState()
        val port by prefs.port.collectAsState()
        val useHttps by prefs.useHttps.collectAsState()
        val folder by prefs.folder.collectAsState()
        val fallbackHost by prefs.fallbackHost.collectAsState()
        val fallbackPort by prefs.fallbackPort.collectAsState()
        val fallbackUseHttps by prefs.fallbackUseHttps.collectAsState()
        val fallbackFolder by prefs.fallbackFolder.collectAsState()
        val extraEndpointsRaw by prefs.extraEndpointsJson.collectAsState()
        val extraEndpoints = remember(extraEndpointsRaw) { prefs.extraEndpoints() }
        val username by prefs.username.collectAsState()
        val password by prefs.password.collectAsState()
        val cacheSizeMb by prefs.cacheSizeMb.collectAsState()
        val evicts by prefs.evictAfterUpload.collectAsState()
        val evictWhen by prefs.evictWhen.collectAsState()
        val evictAfterDays by prefs.evictAfterDays.collectAsState()

        val status by health.status.collectAsStateWithLifecycle()
        val pending by mirror.pendingUploads.collectAsStateWithLifecycle()
        val migrationState by migrator.state.collectAsStateWithLifecycle()
        val sweepState by sweep.state.collectAsStateWithLifecycle()
        val reclaimState by maintenance.state.collectAsStateWithLifecycle()
        val uploadError by mirror.lastUploadError.collectAsStateWithLifecycle()

        // Check as soon as the screen is opened rather than waiting out the
        // poll interval; arriving here usually means something is wrong.
        LaunchedEffect(
            enabled,
            host,
            port,
            useHttps,
            folder,
            fallbackHost,
            fallbackPort,
            fallbackUseHttps,
            fallbackFolder,
            extraEndpointsRaw,
        ) {
            if (enabled && (host.isNotBlank() || fallbackHost.isNotBlank())) {
                health.check()
                // Opening this screen is usually a reaction to something not
                // having happened, so nudge a queue that may be stalled.
                mirror.retryPendingUploads()
            }
        }

        return listOf(
            Preference.PreferenceItem.SwitchPreference(
                preference = prefs.enabled,
                title = stringResource(MR.strings.pref_remote_storage_enable),
                subtitle = stringResource(MR.strings.pref_remote_storage_enable_summary),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_remote_storage_connection),
                visible = enabled,
                preferenceItems = listOf(
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.host,
                        title = stringResource(MR.strings.pref_remote_storage_host),
                        subtitle = host.ifEmpty { stringResource(MR.strings.pref_remote_storage_url_hint) },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.port,
                        title = stringResource(MR.strings.pref_remote_storage_port),
                        subtitle = port.ifEmpty { stringResource(MR.strings.pref_remote_storage_port_default) },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = prefs.useHttps,
                        title = stringResource(MR.strings.pref_remote_storage_https),
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.fallbackHost,
                        title = "Remote / Tailscale fallback host",
                        subtitle = fallbackHost.ifEmpty { "Optional — used automatically when away from home Wi-Fi" },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.fallbackPort,
                        title = "Fallback port",
                        subtitle = fallbackPort.ifEmpty { "Default (443 or 80)" },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = prefs.fallbackUseHttps,
                        title = "Use HTTPS for fallback endpoint",
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.fallbackFolder,
                        title = "Fallback folder",
                        subtitle = fallbackFolder.ifEmpty { "Same as primary folder" },
                    ),
                    Preference.PreferenceItem.CustomPreference(
                        title = "Additional addresses",
                    ) {
                        var showDialog by remember { mutableStateOf(false) }
                        TextPreferenceWidget(
                            title = "Additional addresses",
                            subtitle = if (extraEndpoints.isEmpty()) {
                                "Add extra LAN, Tailscale, or external addresses (auto-failover in order)"
                            } else {
                                extraEndpoints.joinToString(" · ") { ep ->
                                    ep.label.ifBlank { ep.host }
                                }
                            },
                            onPreferenceClick = { showDialog = true },
                        )
                        if (showDialog) {
                            ExtraEndpointsDialog(
                                endpoints = extraEndpoints,
                                onAdd = { ep -> prefs.setExtraEndpoints(extraEndpoints + ep) },
                                onRemove = { idx ->
                                    prefs.setExtraEndpoints(extraEndpoints.filterIndexed { i, _ -> i != idx })
                                },
                                onDismissRequest = { showDialog = false },
                            )
                        }
                    },
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.username,
                        title = stringResource(MR.strings.pref_remote_storage_username),
                        subtitle = username.ifEmpty { stringResource(MR.strings.pref_remote_storage_url_hint) },
                    ),
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.password,
                        title = stringResource(MR.strings.pref_remote_storage_password),
                        // Never render the value: this subtitle sits in plain sight
                        // on the settings list, and the default is "%s".
                        subtitle = if (password.isEmpty()) {
                            stringResource(MR.strings.pref_remote_storage_password_unset)
                        } else {
                            stringResource(MR.strings.pref_remote_storage_password_set)
                        },
                    ),
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.restore_nas_password_title),
                    ) {
                        // Left by a restore whose backup carried the password sealed under a passphrase
                        val followUp = remember { context.appGraph.restoreFollowUp }
                        var pendingCheck by remember { mutableStateOf(0) }
                        val sealedWaiting = remember(password, pendingCheck) { followUp.hasPendingNasPassword() }
                        var asking by remember { mutableStateOf(false) }

                        if (sealedWaiting) {
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.restore_nas_password_title),
                                subtitle = stringResource(MR.strings.restore_nas_password_text),
                                onPreferenceClick = { asking = true },
                            )
                        }
                        if (asking) {
                            UnlockNasPasswordDialog(
                                onDismissRequest = { asking = false },
                                onDiscard = {
                                    followUp.discardNasPassword()
                                    asking = false
                                    pendingCheck++
                                },
                                onUnlock = { passphrase ->
                                    scope.launch {
                                        val unlocked = withContext(Dispatchers.Default) {
                                            followUp.unlockNasPassword(passphrase)
                                        }
                                        if (unlocked) {
                                            asking = false
                                            pendingCheck++
                                            context.toast(MR.strings.restore_nas_password_done)
                                        } else {
                                            context.toast(MR.strings.restore_nas_password_wrong)
                                        }
                                    }
                                },
                            )
                        }
                    },
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.pref_remote_storage_folder),
                    ) {
                        // A row rather than an EditTextPreference: the useful
                        // question is which of the folders up there this is,
                        // and only the server can answer that.
                        var picking by remember { mutableStateOf(false) }

                        TextPreferenceWidget(
                            title = stringResource(MR.strings.pref_remote_storage_folder),
                            subtitle = folder.ifEmpty { stringResource(MR.strings.pref_remote_storage_folder_root) },
                            onPreferenceClick = {
                                if (host.isBlank()) {
                                    context.toast(MR.strings.pref_remote_storage_folder_no_host)
                                } else {
                                    picking = true
                                }
                            },
                        )

                        if (picking) {
                            RemoteFolderPickerDialog(
                                client = remember(host, port, useHttps, username, password) {
                                    clientProvider.buildServerRoot()
                                },
                                initialPath = folder,
                                onConfirm = {
                                    prefs.folder.set(it)
                                    picking = false
                                },
                                onDismissRequest = { picking = false },
                            )
                        }
                    },
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_remote_storage_test),
                        subtitle = statusLabel(status),
                        widget = { StatusDot(status) },
                        onClick = {
                            if (host.isBlank()) {
                                context.toast(MR.strings.pref_remote_storage_test_no_url)
                                return@TextPreference
                            }
                            context.toast(MR.strings.pref_remote_storage_testing)
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    val client = clientProvider.build(prefs.collectionUrl(), username, password)
                                    client?.testConnection()
                                        ?: Result.failure(IllegalStateException("Invalid server address"))
                                }
                                // Keep the dot honest about what was just observed,
                                // rather than leaving it stale until the next poll.
                                health.check()
                                result.fold(
                                    onSuccess = {
                                        context.toast(MR.strings.pref_remote_storage_test_success)
                                    },
                                    onFailure = { error ->
                                        context.toast(
                                            context.stringResource(
                                                MR.strings.pref_remote_storage_test_failure,
                                                error.message ?: error::class.simpleName.orEmpty(),
                                            ),
                                        )
                                    },
                                )
                            }
                        },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_remote_storage_behaviour),
                visible = enabled,
                preferenceItems = listOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.role,
                        entries = persistentRoleEntries(),
                        title = stringResource(MR.strings.pref_remote_storage_role),
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.redownloadFrom,
                        entries = redownloadEntries(),
                        title = stringResource(MR.strings.pref_remote_storage_redownload),
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.manualDownloadKeep,
                        entries = manualKeepEntries(),
                        title = stringResource(MR.strings.pref_remote_storage_manual_keep),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_remote_storage_local),
                visible = enabled,
                preferenceItems = listOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = prefs.onlyOverWifi,
                        title = stringResource(MR.strings.pref_remote_storage_wifi_only),
                        subtitle = stringResource(MR.strings.pref_remote_storage_wifi_only_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = prefs.evictAfterUpload,
                        title = stringResource(MR.strings.pref_remote_storage_evict),
                        subtitle = stringResource(MR.strings.pref_remote_storage_evict_summary),
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = prefs.evictWhen,
                        entries = evictionEntries(),
                        title = stringResource(MR.strings.pref_remote_storage_evict_when),
                        visible = evicts,
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = prefs.evictAfterDays,
                        valueRange = 1..90,
                        title = stringResource(MR.strings.pref_remote_storage_evict_days),
                        subtitle = pluralStringResource(
                            MR.plurals.pref_remote_storage_evict_days_summary,
                            evictAfterDays,
                            evictAfterDays,
                        ),
                        // Only means anything for the grace-period policy, and
                        // a slider that changes nothing is worse than no slider.
                        visible = evicts && evictWhen == EvictionTiming.AFTER_DAYS,
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = prefs.readAheadChapters,
                        valueRange = 0..5,
                        title = stringResource(MR.strings.pref_remote_storage_read_ahead),
                        subtitle = stringResource(MR.strings.pref_remote_storage_read_ahead_summary),
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = prefs.cacheSizeMb,
                        valueRange = 256..8192,
                        steps = 30,
                        title = stringResource(MR.strings.pref_remote_storage_cache_size),
                        subtitle = stringResource(MR.strings.pref_remote_storage_cache_size_summary, cacheSizeMb),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_remote_storage_migrate),
                visible = enabled,
                preferenceItems = listOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_remote_storage_sweep),
                        subtitle = sweepSubtitle(sweepState),
                        onClick = { scope.launch { sweep.run() } },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_remote_storage_mirror_existing),
                        subtitle = migrationSubtitle(migrationState),
                        onClick = { scope.launch { migrator.run() } },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_remote_storage_reclaim),
                        subtitle = reclaimSubtitle(reclaimState),
                        onClick = { scope.launch { maintenance.reclaimNow() } },
                    ),
                ),
            ),
        ) + pendingUploadsInfo(pending, uploadError)
    }

    /**
     * Only shown when there is something to say. A row reading "0 waiting" is
     * noise on every visit.
     */
    @Composable
    private fun pendingUploadsInfo(pending: Int, error: String?): List<Preference> = buildList {
        if (pending > 0) {
            add(
                Preference.PreferenceItem.InfoPreference(
                    stringResource(MR.strings.pref_remote_storage_pending, pending),
                ),
            )
        }
        // A queue that never goes down is the symptom; the server's reason for
        // refusing is the thing worth reading, and it was only in logcat.
        if (error != null) {
            add(
                Preference.PreferenceItem.InfoPreference(
                    stringResource(MR.strings.pref_remote_storage_upload_error, error),
                ),
            )
        }
    }

    @Composable
    private fun sweepSubtitle(state: RemoteIndexSweep.State): String = when (state) {
        is RemoteIndexSweep.State.Idle ->
            stringResource(MR.strings.pref_remote_storage_sweep_summary)
        is RemoteIndexSweep.State.Running -> stringResource(
            MR.strings.pref_remote_storage_sweep_running,
            state.done,
            state.total,
            state.chapters,
        )
        is RemoteIndexSweep.State.Done -> if (state.unreachable > 0) {
            stringResource(
                MR.strings.pref_remote_storage_sweep_done_unreachable,
                state.chapters,
                state.series,
                state.unreachable,
            )
        } else {
            stringResource(MR.strings.pref_remote_storage_sweep_done, state.chapters, state.series)
        }
    }

    @Composable
    private fun reclaimSubtitle(state: RemoteMaintenance.State): String = when (state) {
        is RemoteMaintenance.State.Idle ->
            stringResource(MR.strings.pref_remote_storage_reclaim_summary)
        is RemoteMaintenance.State.Running ->
            stringResource(
                MR.strings.pref_remote_storage_reclaim_running,
                formatBytes(state.freedBytes),
                state.evicted,
            )
        is RemoteMaintenance.State.Done ->
            if (state.evicted == 0) {
                stringResource(MR.strings.pref_remote_storage_reclaim_none)
            } else {
                stringResource(
                    MR.strings.pref_remote_storage_reclaim_done,
                    formatBytes(state.freedBytes),
                    state.evicted,
                )
            }
    }

    @Composable
    private fun migrationSubtitle(state: MirrorExistingDownloads.State): String = when (state) {
        is MirrorExistingDownloads.State.Idle ->
            stringResource(MR.strings.pref_remote_storage_mirror_existing_summary)
        is MirrorExistingDownloads.State.Scanning ->
            stringResource(MR.strings.pref_remote_storage_mirror_existing_scanning, state.found)
        is MirrorExistingDownloads.State.Running ->
            stringResource(
                MR.strings.pref_remote_storage_mirror_existing_running,
                state.uploaded + state.skipped + state.failed,
                state.total,
                state.current,
            )
        is MirrorExistingDownloads.State.Done ->
            if (state.freedBytes > 0L) {
                stringResource(
                    MR.strings.pref_remote_storage_mirror_existing_done_freed,
                    state.uploaded,
                    state.skipped,
                    state.failed,
                    formatBytes(state.freedBytes),
                )
            } else {
                stringResource(
                    MR.strings.pref_remote_storage_mirror_existing_done,
                    state.uploaded,
                    state.skipped,
                    state.failed,
                )
            }
    }

    @Composable
    private fun statusLabel(status: RemoteHealth.Status): String = when (status) {
        RemoteHealth.Status.UNKNOWN -> stringResource(MR.strings.pref_remote_storage_status_unknown)
        RemoteHealth.Status.OK -> stringResource(MR.strings.pref_remote_storage_status_ok)
        RemoteHealth.Status.DEGRADED -> stringResource(MR.strings.pref_remote_storage_status_degraded)
        RemoteHealth.Status.FAILED -> stringResource(MR.strings.pref_remote_storage_status_failed)
    }

    @Composable
    private fun persistentRoleEntries() = mapOf(
        RemoteRole.ARCHIVE to stringResource(MR.strings.pref_remote_storage_role_archive),
        RemoteRole.MIRROR to stringResource(MR.strings.pref_remote_storage_role_mirror),
    )

    @Composable
    private fun evictionEntries() = mapOf(
        EvictionTiming.AFTER_UPLOAD to stringResource(MR.strings.pref_remote_storage_evict_when_upload),
        EvictionTiming.AFTER_READING to stringResource(MR.strings.pref_remote_storage_evict_when_read),
        EvictionTiming.AFTER_DAYS to stringResource(MR.strings.pref_remote_storage_evict_when_days),
    )

    @Composable
    private fun manualKeepEntries() = mapOf(
        ManualDownloadKeep.CHAPTER to stringResource(MR.strings.pref_remote_storage_manual_keep_chapter),
        ManualDownloadKeep.SERIES to stringResource(MR.strings.pref_remote_storage_manual_keep_series),
        ManualDownloadKeep.NONE to stringResource(MR.strings.pref_remote_storage_manual_keep_none),
    )

    @Composable
    private fun redownloadEntries() = mapOf(
        RedownloadSource.REMOTE to stringResource(MR.strings.pref_remote_storage_redownload_remote),
        RedownloadSource.SOURCE to stringResource(MR.strings.pref_remote_storage_redownload_source),
    )
}

/**
 * Green / amber / red, plus grey for "nothing known yet". Grey matters: a dot
 * that is green before anything has been checked is worse than no dot.
 */
@Composable
private fun StatusDot(status: RemoteHealth.Status) {
    val color = when (status) {
        RemoteHealth.Status.UNKNOWN -> Color(0xFF9E9E9E)
        RemoteHealth.Status.OK -> Color(0xFF4CAF50)
        RemoteHealth.Status.DEGRADED -> Color(0xFFFF9800)
        RemoteHealth.Status.FAILED -> Color(0xFFF44336)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Text carries the meaning for anyone who cannot distinguish the
        // colours; the dot is the at-a-glance version, not the only version.
        Text(text = "", fontSize = 0.sp)
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .size(12.dp)
                .background(color, CircleShape),
        )
    }
}

@Composable
private fun UnlockNasPasswordDialog(
    onDismissRequest: () -> Unit,
    onDiscard: () -> Unit,
    onUnlock: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(MR.strings.restore_nas_password_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(MR.strings.restore_nas_password_text))
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text(stringResource(MR.strings.backup_nas_passphrase)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = passphrase.isNotEmpty(), onClick = { onUnlock(passphrase) }) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) {
                Text(stringResource(MR.strings.restore_nas_password_discard))
            }
        },
    )
}

@Composable
private fun ExtraEndpointsDialog(
    endpoints: List<RemoteStoragePreferences.ExtraEndpoint>,
    onAdd: (RemoteStoragePreferences.ExtraEndpoint) -> Unit,
    onRemove: (Int) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var label by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var folder by remember { mutableStateOf("") }
    var useHttps by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Additional NAS addresses") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Tried automatically in order whenever the primary address isn't reachable (e.g. Tailscale, external domain).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (endpoints.isNotEmpty()) {
                    endpoints.forEachIndexed { idx, ep ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ep.label.ifBlank { ep.host },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "${if (ep.useHttps) "https" else "http"}://${ep.host}" +
                                        (if (ep.port.isNotBlank()) ":${ep.port}" else "") +
                                        (if (ep.folder.isNotBlank()) "/${ep.folder}" else ""),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onRemove(idx) }) {
                                Text("Remove")
                            }
                        }
                    }
                    HorizontalDivider()
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (e.g. Tailscale, External)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Host / IP") },
                    placeholder = { Text("100.x.x.x or nas.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    label = { Text("Port (optional)") },
                    placeholder = { Text("25601 or 443") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text("Folder (optional, defaults to primary)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Use HTTPS", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = useHttps, onCheckedChange = { useHttps = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = host.trim().isNotEmpty(),
                onClick = {
                    onAdd(
                        RemoteStoragePreferences.ExtraEndpoint(
                            label = label.trim(),
                            host = host.trim(),
                            port = port.trim(),
                            useHttps = useHttps,
                            folder = folder.trim(),
                        ),
                    )
                    label = ""
                    host = ""
                    port = ""
                    folder = ""
                },
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text("Done")
            }
        },
    )
}
