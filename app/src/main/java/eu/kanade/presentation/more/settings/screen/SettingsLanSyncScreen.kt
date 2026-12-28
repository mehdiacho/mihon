package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import mihon.app.di.appGraph
import mihon.data.lansync.LanSyncLink
import mihon.data.lansync.LanSyncServer
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsLanSyncScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_lan_sync

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val prefs = remember { context.appGraph.lanSyncPreferences }
        val server = remember { context.appGraph.lanSyncServer }

        val enabled by prefs.enabled.collectAsState()
        val code by prefs.pairCode.collectAsState()
        val state by server.state.collectAsStateWithLifecycle()
        val links = remember { context.appGraph.lanSyncLinks }
        val initialLinks = remember(links) { links.all() }
        val linked by remember { links.changes() }.collectAsStateWithLifecycle(initialLinks)
        val profileName by prefs.profileName.collectAsState()

        val address = when (val current = state) {
            is LanSyncServer.State.Running -> if (current.addresses.isEmpty()) {
                stringResource(MR.strings.pref_lan_sync_no_network, current.port)
            } else {
                current.addresses.joinToString { "$it:${current.port}" }
            }
            is LanSyncServer.State.Failed -> stringResource(MR.strings.pref_lan_sync_failed, current.reason)
            LanSyncServer.State.Off -> stringResource(MR.strings.pref_lan_sync_off)
        }

        return listOf(
            // Primary non-technical pairing & phone-to-phone migration flow right at the top.
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_lan_sync_links),
                preferenceItems = listOf(
                    Preference.PreferenceItem.CustomPreference(
                        title = "Migrate from an existing device",
                    ) {
                        var migrating by rememberSaveable { mutableStateOf(false) }
                        TextPreferenceWidget(
                            title = "Migrate from an existing device",
                            subtitle = "Bring over your library, settings, extension APKs & optional downloads from your old phone",
                            onPreferenceClick = { migrating = true },
                        )
                        if (migrating) {
                            MigrateDeviceDialog(
                                onDismissRequest = { migrating = false },
                            )
                        }
                    },
                    Preference.PreferenceItem.CustomPreference(
                        title = "Transfer to a new phone (Show QR code)",
                    ) {
                        var showingQr by rememberSaveable { mutableStateOf(false) }
                        TextPreferenceWidget(
                            title = "Transfer to a new phone (Show QR code)",
                            subtitle = "Display a QR code on this phone so a new phone can copy everything over Wi-Fi",
                            onPreferenceClick = { showingQr = true },
                        )
                        if (showingQr) {
                            ShowTransferQrDialog(
                                onDismissRequest = { showingQr = false },
                            )
                        }
                    },
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.pref_lan_sync_link_scan),
                    ) {
                        var scanning by remember { mutableStateOf(false) }
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.pref_lan_sync_link_scan),
                            subtitle = "Scan the QR code shown in TachiMana on your PC to pair automatically",
                            onPreferenceClick = { scanning = true },
                        )
                        if (scanning) {
                            LinkComputerDialog(
                                onDismissRequest = { scanning = false },
                                autoScan = true,
                            )
                        }
                    },
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.pref_lan_sync_link_computer),
                    ) {
                        var linking by remember { mutableStateOf(false) }
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.pref_lan_sync_link_computer),
                            subtitle = stringResource(MR.strings.pref_lan_sync_link_computer_summary),
                            onPreferenceClick = { linking = true },
                        )
                        if (linking) LinkComputerDialog(onDismissRequest = { linking = false })
                    },
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.pref_lan_sync_linked_devices),
                    ) {
                        var unlinking by remember { mutableStateOf<LanSyncLink.Link?>(null) }
                        var open by remember { mutableStateOf<LanSyncLink.Link?>(null) }
                        var changing by remember { mutableStateOf<LanSyncLink.Link?>(null) }
                        // The settings wrapper stacks its children, so the rows need their own column
                        Column {
                            if (linked.isEmpty()) {
                                TextPreferenceWidget(
                                    title = stringResource(MR.strings.pref_lan_sync_linked_devices),
                                    subtitle = stringResource(MR.strings.pref_lan_sync_no_links),
                                )
                            }
                            linked.forEach { link ->
                                TextPreferenceWidget(
                                    title = link.peerName,
                                    subtitle = listOfNotNull(link.platform, link.lastAddress, modeLabel(link.mode))
                                        .joinToString(" · "),
                                    onPreferenceClick = { open = link },
                                )
                            }
                        }
                        open?.let { link ->
                            LinkedDeviceDialog(
                                link = link,
                                onDismissRequest = { open = null },
                                onChange = {
                                    open = null
                                    changing = link
                                },
                                onUnlink = {
                                    open = null
                                    unlinking = link
                                },
                            )
                        }
                        changing?.let { link ->
                            SyncSetupDialog(
                                link = link,
                                askStart = true,
                                changing = true,
                                onDismissRequest = { changing = null },
                            )
                        }
                        unlinking?.let { link ->
                            UnlinkDialog(
                                link = link,
                                onDismissRequest = { unlinking = null },
                                onUnlink = {
                                    links.remove(link.peerDeviceId)
                                    unlinking = null
                                },
                            )
                        }
                    },
                    Preference.PreferenceItem.EditTextPreference(
                        preference = prefs.profileName,
                        title = stringResource(MR.strings.pref_lan_sync_profile),
                        subtitle = profileName.ifBlank { links.profileName },
                    ),
                    Preference.PreferenceItem.InfoPreference(
                        title = stringResource(MR.strings.pref_lan_sync_links_info),
                    ),
                ),
            ),
            // Local LAN server & manual 6-digit pairing code (tucked below the primary QR flow).
            Preference.PreferenceItem.SwitchPreference(
                preference = prefs.enabled,
                title = stringResource(MR.strings.pref_lan_sync_enable),
                subtitle = stringResource(MR.strings.pref_lan_sync_enable_summary),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_lan_sync_pairing),
                visible = enabled,
                preferenceItems = listOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_lan_sync_code),
                        subtitle = code.chunked(3).joinToString(" ").ifEmpty { "–" },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_lan_sync_new_code),
                        subtitle = stringResource(MR.strings.pref_lan_sync_new_code_summary),
                        onClick = { prefs.newPairCode() },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_lan_sync_address),
                        subtitle = address,
                    ),
                    Preference.PreferenceItem.InfoPreference(
                        title = stringResource(MR.strings.pref_lan_sync_info),
                    ),
                ),
            ),
        )
    }
}
