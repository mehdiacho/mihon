package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.oneUi9CapsuleSpringSpec
import tachiyomi.presentation.core.components.rememberOneUi9ReducedMotion
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.theme.LocalIsOneUi9
import kotlin.math.roundToInt

object HomeScreen : Screen() {

    private val librarySearchEvent = Channel<String>()
    private val openTabEvent = Channel<Tab>()
    private val showBottomNavEvent = Channel<Boolean>()

    @Suppress("ConstPropertyName")
    private const val TabFadeDuration = 200

    @Suppress("ConstPropertyName")
    private const val TabNavigatorKey = "HomeTabs"

    private val TABS = listOf(
        LibraryTab,
        UpdatesTab,
        HistoryTab,
        BrowseTab,
        MoreTab,
    )

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        TabNavigator(
            tab = LibraryTab,
            key = TabNavigatorKey,
        ) { tabNavigator ->
            // Provide usable navigator to content screen
            CompositionLocalProvider(LocalNavigator provides navigator) {
                val isOneUi9 = LocalIsOneUi9.current
                val tabletUi = isTabletUi()
                val useFloatingPill = !tabletUi && isOneUi9
                val useOneUi9Rail = tabletUi && isOneUi9
                var showFloatingNav by remember { mutableStateOf(true) }

                val navigationSuiteType = if (tabletUi) {
                    NavigationSuiteType.NavigationRail
                } else {
                    NavigationSuiteType.NavigationBar
                }
                val navigationSuiteState = rememberNavigationSuiteScaffoldState()
                LaunchedEffect(navigationSuiteState, tabletUi, useFloatingPill) {
                    if (tabletUi) navigationSuiteState.show()
                    showBottomNavEvent.receiveAsFlow().collectLatest { show ->
                        showFloatingNav = show
                        if (tabletUi || show) {
                            navigationSuiteState.show()
                        } else {
                            navigationSuiteState.hide()
                        }
                    }
                }

                when {
                    useFloatingPill -> {
                        Scaffold(
                            containerColor = MaterialTheme.colorScheme.background,
                            bottomBar = {
                                AnimatedVisibility(
                                    visible = showFloatingNav,
                                    enter = slideInVertically { it } + fadeIn(),
                                    exit = slideOutVertically { it } + fadeOut(),
                                ) {
                                    OneUi9FloatingNavPill()
                                }
                            },
                        ) { innerPadding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = innerPadding.calculateBottomPadding()),
                            ) {
                                AnimatedContent(
                                    targetState = tabNavigator.current,
                                    transitionSpec = {
                                        materialFadeThroughIn(
                                            initialScale = 1f,
                                            durationMillis = TabFadeDuration,
                                        ) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)
                                    },
                                    label = "tabContent",
                                ) {
                                    tabNavigator.saveableState(key = "currentTab", it) {
                                        it.Content()
                                    }
                                }
                            }
                        }
                    }
                    useOneUi9Rail -> {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                        ) {
                            AnimatedVisibility(
                                visible = showFloatingNav,
                                enter = slideInHorizontally { -it } + fadeIn(),
                                exit = slideOutHorizontally { -it } + fadeOut(),
                            ) {
                                OneUi9NavigationRail()
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            ) {
                                AnimatedContent(
                                    targetState = tabNavigator.current,
                                    transitionSpec = {
                                        materialFadeThroughIn(
                                            initialScale = 1f,
                                            durationMillis = TabFadeDuration,
                                        ) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)
                                    },
                                    label = "tabContent",
                                ) {
                                    tabNavigator.saveableState(key = "currentTab", it) {
                                        it.Content()
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        NavigationSuiteScaffold(
                            navigationSuiteType = navigationSuiteType,
                            state = navigationSuiteState,
                            navigationSuiteColors = NavigationSuiteDefaults.colors(
                                navigationRailContainerColor = MaterialTheme.colorScheme
                                    .surfaceColorAtElevation(3.dp),
                            ),
                            navigationItemVerticalArrangement = Arrangement.Center,
                            navigationItems = {
                                TABS.fastForEach { NavigationSuiteItem(it, navigationSuiteType) }
                            },
                        ) {
                            AnimatedContent(
                                targetState = tabNavigator.current,
                                transitionSpec = {
                                    materialFadeThroughIn(
                                        initialScale = 1f,
                                        durationMillis = TabFadeDuration,
                                    ) togetherWith materialFadeThroughOut(durationMillis = TabFadeDuration)
                                },
                                label = "tabContent",
                            ) {
                                tabNavigator.saveableState(key = "currentTab", it) {
                                    it.Content()
                                }
                            }
                        }
                    }
                }
            }

            val goToLibraryTab = { tabNavigator.current = LibraryTab }

            BackHandler(enabled = tabNavigator.current != LibraryTab, onBack = goToLibraryTab)

            LaunchedEffect(Unit) {
                launch {
                    librarySearchEvent.receiveAsFlow().collectLatest {
                        goToLibraryTab()
                        LibraryTab.search(it)
                    }
                }
                launch {
                    openTabEvent.receiveAsFlow().collectLatest {
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            Tab.Updates -> UpdatesTab
                            Tab.History -> HistoryTab
                            is Tab.Browse -> {
                                if (it.toExtensions) {
                                    BrowseTab.showExtension()
                                }
                                BrowseTab
                            }
                            is Tab.More -> MoreTab
                        }

                        if (it is Tab.Library && it.mangaIdToOpen != null) {
                            navigator.push(MangaScreen(it.mangaIdToOpen))
                        }
                        if (it is Tab.More && it.toDownloads) {
                            navigator.push(DownloadQueueScreen)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OneUi9FloatingNavPill() {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        val reducedMotion = rememberOneUi9ReducedMotion()
        val animSpec = remember(reducedMotion) { oneUi9CapsuleSpringSpec(reducedMotion) }
        val tabBounds = remember { mutableStateMapOf<Int, Rect>() }
        val selectedIndex = TABS.indexOfFirst { tabNavigator.current::class == it::class }.coerceAtLeast(0)
        val targetRect = tabBounds[selectedIndex]

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.94f),
                shadowElevation = 10.dp,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                ) {
                    if (targetRect != null) {
                        val indicatorLeftPx by animateFloatAsState(
                            targetValue = targetRect.left,
                            animationSpec = animSpec,
                            label = "navLeftPx",
                        )
                        val indicatorTopPx by animateFloatAsState(
                            targetValue = targetRect.top,
                            animationSpec = animSpec,
                            label = "navTopPx",
                        )
                        val indicatorWidthPx by animateFloatAsState(
                            targetValue = targetRect.width,
                            animationSpec = animSpec,
                            label = "navWidthPx",
                        )
                        val indicatorHeightPx by animateFloatAsState(
                            targetValue = targetRect.height,
                            animationSpec = animSpec,
                            label = "navHeightPx",
                        )

                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        indicatorLeftPx.roundToInt(),
                                        indicatorTopPx.roundToInt(),
                                    )
                                }
                                .size(
                                    width = with(density) { indicatorWidthPx.toDp() },
                                    height = with(density) { indicatorHeightPx.toDp() },
                                )
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TABS.fastForEachIndexed { index, tab ->
                            val selected = index == selectedIndex
                            val contentColor by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                label = "navPillFg",
                            )
                            val badge = tabBadge(tab)

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .onGloballyPositioned { coords ->
                                        val pos = coords.positionInParent()
                                        tabBounds[index] = Rect(
                                            left = pos.x,
                                            top = pos.y,
                                            right = pos.x + coords.size.width,
                                            bottom = pos.y + coords.size.height,
                                        )
                                    }
                                    .clip(CircleShape)
                                    .clickable(
                                        role = Role.Tab,
                                        onClick = {
                                            if (!selected) {
                                                tabNavigator.current = tab
                                            } else {
                                                scope.launch { tab.onReselect(navigator) }
                                            }
                                        },
                                    )
                                    .padding(vertical = 7.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (badge != null) {
                                        BadgedBox(badge = { badge() }) {
                                            Icon(
                                                painter = tab.options.icon!!,
                                                contentDescription = tab.options.title,
                                                tint = contentColor,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    } else {
                                        Icon(
                                            painter = tab.options.icon!!,
                                            contentDescription = tab.options.title,
                                            tint = contentColor,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Text(
                                        text = tab.options.title,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = contentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OneUi9NavigationRail() {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val density = LocalDensity.current
        val reducedMotion = rememberOneUi9ReducedMotion()
        val animSpec = remember(reducedMotion) { oneUi9CapsuleSpringSpec(reducedMotion) }
        val tabBounds = remember { mutableStateMapOf<Int, Rect>() }
        val selectedIndex = TABS.indexOfFirst { tabNavigator.current::class == it::class }.coerceAtLeast(0)
        val targetRect = tabBounds[selectedIndex]

        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            ),
            modifier = Modifier
                .fillMaxHeight()
                .width(88.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (targetRect != null) {
                        val indicatorLeftPx by animateFloatAsState(
                            targetValue = targetRect.left,
                            animationSpec = animSpec,
                            label = "railLeftPx",
                        )
                        val indicatorTopPx by animateFloatAsState(
                            targetValue = targetRect.top,
                            animationSpec = animSpec,
                            label = "railTopPx",
                        )
                        val indicatorWidthPx by animateFloatAsState(
                            targetValue = targetRect.width,
                            animationSpec = animSpec,
                            label = "railWidthPx",
                        )
                        val indicatorHeightPx by animateFloatAsState(
                            targetValue = targetRect.height,
                            animationSpec = animSpec,
                            label = "railHeightPx",
                        )

                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        indicatorLeftPx.roundToInt(),
                                        indicatorTopPx.roundToInt(),
                                    )
                                }
                                .size(
                                    width = with(density) { indicatorWidthPx.toDp() },
                                    height = with(density) { indicatorHeightPx.toDp() },
                                )
                                .clip(RoundedCornerShape(20.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        )
                    }

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TABS.fastForEachIndexed { index, tab ->
                            val selected = index == selectedIndex
                            val contentColor by animateColorAsState(
                                targetValue = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                label = "railFg",
                            )
                            val badge = tabBadge(tab)

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onGloballyPositioned { coords ->
                                        val pos = coords.positionInParent()
                                        tabBounds[index] = Rect(
                                            left = pos.x,
                                            top = pos.y,
                                            right = pos.x + coords.size.width,
                                            bottom = pos.y + coords.size.height,
                                        )
                                    }
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable(
                                        role = Role.Tab,
                                        onClick = {
                                            if (!selected) {
                                                tabNavigator.current = tab
                                            } else {
                                                scope.launch { tab.onReselect(navigator) }
                                            }
                                        },
                                    )
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    if (badge != null) {
                                        BadgedBox(badge = { badge() }) {
                                            Icon(
                                                painter = tab.options.icon!!,
                                                contentDescription = tab.options.title,
                                                tint = contentColor,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    } else {
                                        Icon(
                                            painter = tab.options.icon!!,
                                            contentDescription = tab.options.title,
                                            tint = contentColor,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                    Text(
                                        text = tab.options.title,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = contentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun NavigationSuiteItem(
        tab: eu.kanade.presentation.util.Tab,
        navigationSuiteType: NavigationSuiteType,
    ) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = tabNavigator.current::class == tab::class
        NavigationSuiteItem(
            navigationSuiteType = navigationSuiteType,
            selected = selected,
            onClick = {
                if (!selected) {
                    tabNavigator.current = tab
                } else {
                    scope.launch { tab.onReselect(navigator) }
                }
            },
            icon = {
                Icon(
                    painter = tab.options.icon!!,
                    contentDescription = tab.options.title,
                )
            },
            label = {
                Text(
                    text = tab.options.title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            badge = tabBadge(tab),
        )
    }

    @Composable
    private fun tabBadge(tab: eu.kanade.presentation.util.Tab): (@Composable () -> Unit)? {
        val context = LocalContext.current
        val count by produceState(initialValue = 0, tab) {
            val graph = context.appGraph
            when (tab) {
                is UpdatesTab -> {
                    combine(
                        graph.libraryPreferences.newShowUpdatesCount.changes(),
                        graph.libraryPreferences.newUpdatesCount.changes(),
                    ) { show, count ->
                        if (show) count else 0
                    }
                        .collectLatest { value = it }
                }

                is BrowseTab -> {
                    graph.sourcePreferences.extensionUpdatesCount.changes()
                        .collectLatest { value = it }
                }

                else -> value = 0
            }
        }
        if (count <= 0) return null
        return {
            Badge {
                val desc = when (tab) {
                    is UpdatesTab -> pluralStringResource(
                        MR.plurals.notification_chapters_generic,
                        count = count,
                        count,
                    )

                    is BrowseTab -> pluralStringResource(
                        MR.plurals.update_check_notification_ext_updates,
                        count = count,
                        count,
                    )

                    else -> null
                }
                Text(
                    text = count.toString(),
                    modifier = Modifier.semantics {
                        if (desc != null) contentDescription = desc
                    },
                )
            }
        }
    }

    suspend fun search(query: String) {
        librarySearchEvent.send(query)
    }

    suspend fun openTab(tab: Tab) {
        openTabEvent.send(tab)
    }

    suspend fun showBottomNav(show: Boolean) {
        showBottomNavEvent.send(show)
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
        data class More(val toDownloads: Boolean) : Tab
    }
}
