package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.core.graphics.ColorUtils
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ChromeReaderMode
import mihon.icons.materialsymbols.rounded.CloudUpload
import mihon.icons.materialsymbols.rounded.Code
import mihon.icons.materialsymbols.rounded.CollectionsBookmark
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Palette
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.Security
import mihon.icons.materialsymbols.rounded.Share
import mihon.icons.materialsymbols.rounded.Storage
import mihon.icons.materialsymbols.rounded.Sync
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.OneUi9GroupedCard
import tachiyomi.presentation.core.components.OneUi9InsetDivider
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.LocalIsOneUi9
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

object SettingsMainScreen : Screen() {

    @Composable
    override fun Content() {
        Content(twoPane = false)
    }

    @Composable
    private fun getPalerSurface(): Color {
        val surface = MaterialTheme.colorScheme.surface
        val dark = isSystemInDarkTheme()
        return remember(surface, dark) {
            val arr = FloatArray(3)
            ColorUtils.colorToHSL(surface.toArgb(), arr)
            arr[2] = if (dark) {
                arr[2] - 0.05f
            } else {
                arr[2] + 0.02f
            }.coerceIn(0f, 1f)
            Color.hsl(arr[0], arr[1], arr[2])
        }
    }

    @Composable
    fun Content(twoPane: Boolean) {
        val navigator = LocalNavigator.currentOrThrow
        val backPress = LocalBackPress.currentOrThrow
        val isOneUi9 = LocalIsOneUi9.current
        val containerColor = if (twoPane) getPalerSurface() else MaterialTheme.colorScheme.surface
        val topBarState = rememberTopAppBarState()
        val scrollBehavior = if (isOneUi9 && !twoPane) {
            TopAppBarDefaults.exitUntilCollapsedScrollBehavior(topBarState)
        } else {
            TopAppBarDefaults.pinnedScrollBehavior(topBarState)
        }

        Scaffold(
            topBarScrollBehavior = scrollBehavior,
            topBar = { behavior ->
                AppBar(
                    title = stringResource(MR.strings.label_settings),
                    navigateUp = backPress::invoke,
                    actions = {
                        AppBarActions(
                            listOf(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_search),
                                    icon = MaterialSymbols.Rounded.Search,
                                    onClick = { navigator.navigate(SettingsSearchScreen(), twoPane) },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = behavior,
                    useOneUi9CollapsibleHeader = isOneUi9 && !twoPane,
                )
            },
            containerColor = containerColor,
            content = { contentPadding ->
                val state = rememberLazyListState()
                val indexSelected = if (twoPane) {
                    val activeScreenClass = navigator.items.first()::class
                    if (isOneUi9) {
                        itemGroups.indexOfFirst { group ->
                            group.any { it.screen::class == activeScreenClass }
                        }.also { groupIdx ->
                            if (groupIdx >= 0) {
                                LaunchedEffect(Unit) {
                                    state.animateScrollToItem(groupIdx)
                                    if (groupIdx > 0) {
                                        topBarState.contentOffset = topBarState.heightOffsetLimit
                                    }
                                }
                            }
                        }
                    } else {
                        items.indexOfFirst { it.screen::class == activeScreenClass }
                            .also {
                                LaunchedEffect(Unit) {
                                    state.animateScrollToItem(it)
                                    if (it > 0) {
                                        // Lift scroll
                                        topBarState.contentOffset = topBarState.heightOffsetLimit
                                    }
                                }
                            }
                    }
                } else {
                    null
                }

                LazyColumn(
                    state = state,
                    contentPadding = contentPadding,
                ) {
                    if (isOneUi9) {
                        itemGroups.fastForEachIndexed { groupIdx, group ->
                            item(key = "group_$groupIdx") {
                                if (groupIdx == 0) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                }
                                OneUi9GroupedCard(
                                    horizontalMargin = if (twoPane) 8.dp else 16.dp,
                                ) {
                                    group.fastForEachIndexed { itemIdx, item ->
                                        if (itemIdx > 0) {
                                            OneUi9InsetDivider()
                                        }
                                        val selected = twoPane &&
                                            navigator.items.first()::class == item.screen::class
                                        var modifier: Modifier = Modifier
                                        var contentColor = LocalContentColor.current
                                        if (twoPane && selected) {
                                            modifier = Modifier.background(
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                            )
                                            contentColor = MaterialTheme.colorScheme.primary
                                        }
                                        CompositionLocalProvider(LocalContentColor provides contentColor) {
                                            TextPreferenceWidget(
                                                modifier = modifier,
                                                title = stringResource(item.titleRes),
                                                subtitle = item.formatSubtitle(),
                                                icon = item.icon,
                                                onPreferenceClick = { navigator.navigate(item.screen, twoPane) },
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = items,
                            key = { _, item -> item.hashCode() },
                        ) { index, item ->
                            val selected = indexSelected == index
                            var modifier: Modifier = Modifier
                            var contentColor = LocalContentColor.current
                            if (twoPane) {
                                modifier = Modifier
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(24.dp))
                                    .then(
                                        if (selected) {
                                            Modifier.background(MaterialTheme.colorScheme.surfaceVariant)
                                        } else {
                                            Modifier
                                        },
                                    )
                                if (selected) {
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            }
                            CompositionLocalProvider(LocalContentColor provides contentColor) {
                                TextPreferenceWidget(
                                    modifier = modifier,
                                    title = stringResource(item.titleRes),
                                    subtitle = item.formatSubtitle(),
                                    icon = item.icon,
                                    onPreferenceClick = { navigator.navigate(item.screen, twoPane) },
                                )
                            }
                        }
                    }
                }
            },
        )
    }

    private fun Navigator.navigate(screen: VoyagerScreen, twoPane: Boolean) {
        if (twoPane) replaceAll(screen) else push(screen)
    }

    private data class Item(
        val titleRes: StringResource,
        val subtitleRes: StringResource? = null,
        val formatSubtitle: @Composable () -> String? = { subtitleRes?.let { stringResource(it) } },
        val icon: ImageVector,
        val screen: VoyagerScreen,
    )

    private val itemGroups = listOf(
        listOf(
            Item(
                titleRes = MR.strings.pref_category_appearance,
                subtitleRes = MR.strings.pref_appearance_summary,
                icon = MaterialSymbols.Rounded.Palette,
                screen = SettingsAppearanceScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_library,
                subtitleRes = MR.strings.pref_library_summary,
                icon = MaterialSymbols.Rounded.CollectionsBookmark,
                screen = SettingsLibraryScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_reader,
                subtitleRes = MR.strings.pref_reader_summary,
                icon = MaterialSymbols.AutoMirroredRounded.ChromeReaderMode,
                screen = SettingsReaderScreen,
            ),
        ),
        listOf(
            Item(
                titleRes = MR.strings.pref_category_downloads,
                subtitleRes = MR.strings.pref_downloads_summary,
                icon = MaterialSymbols.Rounded.Download,
                screen = SettingsDownloadScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_remote_storage,
                subtitleRes = MR.strings.pref_remote_storage_summary,
                icon = MaterialSymbols.Rounded.CloudUpload,
                screen = SettingsRemoteStorageScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_lan_sync,
                subtitleRes = MR.strings.pref_lan_sync_summary,
                icon = MaterialSymbols.Rounded.Share,
                screen = SettingsLanSyncScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_tracking,
                subtitleRes = MR.strings.pref_tracking_summary,
                icon = MaterialSymbols.Rounded.Sync,
                screen = SettingsTrackingScreen,
            ),
        ),
        listOf(
            Item(
                titleRes = MR.strings.browse,
                subtitleRes = MR.strings.pref_browse_summary,
                icon = MaterialSymbols.Rounded.Explore,
                screen = SettingsBrowseScreen,
            ),
            Item(
                titleRes = MR.strings.label_data_storage,
                subtitleRes = MR.strings.pref_backup_summary,
                icon = MaterialSymbols.Rounded.Storage,
                screen = SettingsDataScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_security,
                subtitleRes = MR.strings.pref_security_summary,
                icon = MaterialSymbols.Rounded.Security,
                screen = SettingsSecurityScreen,
            ),
        ),
        listOf(
            Item(
                titleRes = MR.strings.pref_category_advanced,
                subtitleRes = MR.strings.pref_advanced_summary,
                icon = MaterialSymbols.Rounded.Code,
                screen = SettingsAdvancedScreen,
            ),
            Item(
                titleRes = MR.strings.pref_category_about,
                formatSubtitle = {
                    "${stringResource(MR.strings.app_name)} ${AboutScreen.getVersionName(withBuildDate = false)}"
                },
                icon = MaterialSymbols.Rounded.Info,
                screen = AboutScreen,
            ),
        ),
    )

    private val items = itemGroups.flatten()
}
