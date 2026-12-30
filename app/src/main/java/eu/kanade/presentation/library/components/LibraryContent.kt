package eu.kanade.presentation.library.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import eu.kanade.core.preference.PreferenceMutableState
import eu.kanade.tachiyomi.ui.library.LibraryItem
import eu.kanade.tachiyomi.ui.library.LibraryViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.ebook.model.LibraryMediaFilter
import tachiyomi.domain.library.model.LibraryDisplayMode
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.oneUi9CapsuleSpringSpec
import tachiyomi.presentation.core.components.rememberOneUi9ReducedMotion
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.theme.LocalIsOneUi9
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

@Composable
fun LibraryContent(
    categories: List<Category>,
    searchQuery: String?,
    selection: Set<Long>,
    contentPadding: PaddingValues,
    currentPage: Int,
    hasActiveFilters: Boolean,
    showPageTabs: Boolean,
    onChangeCurrentPage: (Int) -> Unit,
    onClickManga: (Long) -> Unit,
    onContinueReadingClicked: ((LibraryManga) -> Unit)?,
    onToggleSelection: (Category, LibraryManga) -> Unit,
    onToggleRangeSelection: (Category, LibraryManga) -> Unit,
    onRefresh: suspend () -> Boolean,
    onGlobalSearchClicked: () -> Unit,
    getItemCountForCategory: (Category) -> Int?,
    getDisplayMode: (Int) -> PreferenceMutableState<LibraryDisplayMode>,
    getColumnsForOrientation: (Boolean) -> PreferenceMutableState<Int>,
    getItemsForCategory: (Category) -> List<LibraryItem>,
    mediaFilter: LibraryMediaFilter = LibraryMediaFilter.ALL,
    mediaCounts: LibraryViewModel.MediaCounts = LibraryViewModel.MediaCounts(),
    onSelectMediaFilter: (LibraryMediaFilter) -> Unit = {},
) {
    Column(
        modifier = Modifier.padding(
            top = contentPadding.calculateTopPadding(),
            start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
            end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
        ),
    ) {
        LibraryMediaSegmentedBar(
            selectedFilter = mediaFilter,
            counts = mediaCounts,
            onSelectFilter = onSelectMediaFilter,
        )

        if (categories.isEmpty()) {
            val emptyMessage = when {
                !searchQuery.isNullOrEmpty() -> MR.strings.no_results_found
                hasActiveFilters -> MR.strings.error_no_match
                else -> MR.strings.information_no_entries_found
            }
            EmptyScreen(
                stringRes = emptyMessage,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = contentPadding.calculateBottomPadding()),
            )
            return@Column
        }

        val pagerState = rememberPagerState(currentPage.coerceIn(0, categories.lastIndex)) { categories.size }

        val scope = rememberCoroutineScope()
        var isRefreshing by remember(pagerState.currentPage) { mutableStateOf(false) }

        if (showPageTabs && (categories.size > 1 || !categories.first().isSystemCategory)) {
            LaunchedEffect(categories) {
                if (categories.size <= pagerState.currentPage) {
                    pagerState.scrollToPage((categories.size - 1).coerceAtLeast(0))
                }
            }
            LibraryTabs(
                categories = categories,
                pagerState = pagerState,
                getItemCountForCategory = getItemCountForCategory,
                onTabItemClick = {
                    scope.launch {
                        pagerState.animateScrollToPage(it)
                    }
                },
            )
        }

        PullRefresh(
            refreshing = isRefreshing,
            enabled = selection.isEmpty(),
            onRefresh = {
                scope.launch {
                    if (!onRefresh()) return@launch
                    // Fake refresh status but hide it after a second as it's a long running task
                    isRefreshing = true
                    delay(1.seconds)
                    isRefreshing = false
                }
            },
        ) {
            LibraryPager(
                state = pagerState,
                contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()),
                hasActiveFilters = hasActiveFilters,
                selection = selection,
                searchQuery = searchQuery,
                onGlobalSearchClicked = onGlobalSearchClicked,
                getCategoryForPage = { page -> categories[page] },
                getDisplayMode = getDisplayMode,
                getColumnsForOrientation = getColumnsForOrientation,
                getItemsForCategory = getItemsForCategory,
                onClickManga = { category, manga ->
                    if (selection.isNotEmpty()) {
                        onToggleSelection(category, manga)
                    } else {
                        onClickManga(manga.manga.id)
                    }
                },
                onLongClickManga = onToggleRangeSelection,
                onClickContinueReading = onContinueReadingClicked,
            )
        }

        LaunchedEffect(pagerState.currentPage) {
            onChangeCurrentPage(pagerState.currentPage)
        }
    }
}

@Composable
private fun LibraryMediaSegmentedBar(
    selectedFilter: LibraryMediaFilter,
    counts: LibraryViewModel.MediaCounts,
    onSelectFilter: (LibraryMediaFilter) -> Unit,
) {
    val isOneUi9 = LocalIsOneUi9.current
    val density = LocalDensity.current
    val reducedMotion = rememberOneUi9ReducedMotion()
    val animSpec = remember(reducedMotion) { oneUi9CapsuleSpringSpec(reducedMotion) }
    val segmentBounds = remember { mutableStateMapOf<Int, Rect>() }

    val segments = listOf(
        LibraryMediaFilter.ALL to "${stringResource(MR.strings.all)} (${counts.all})",
        LibraryMediaFilter.MANGA to "Manga (${counts.manga})",
        LibraryMediaFilter.BOOKS to "Books (${counts.books})",
    )
    val selectedIndex = segments.indexOfFirst { it.first == selectedFilter }.coerceAtLeast(0)
    val targetRect = segmentBounds[selectedIndex]

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = CircleShape,
        color = if (isOneUi9) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
        ) {
            if (targetRect != null) {
                val indicatorLeftPx by animateFloatAsState(
                    targetValue = targetRect.left,
                    animationSpec = animSpec,
                    label = "mediaSegmentLeft",
                )
                val indicatorTopPx by animateFloatAsState(
                    targetValue = targetRect.top,
                    animationSpec = animSpec,
                    label = "mediaSegmentTop",
                )
                val indicatorWidthPx by animateFloatAsState(
                    targetValue = targetRect.width,
                    animationSpec = animSpec,
                    label = "mediaSegmentWidth",
                )
                val indicatorHeightPx by animateFloatAsState(
                    targetValue = targetRect.height,
                    animationSpec = animSpec,
                    label = "mediaSegmentHeight",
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
                        .background(MaterialTheme.colorScheme.primary),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                segments.forEachIndexed { index, (filter, label) ->
                    val selected = index == selectedIndex
                    val textColor by animateColorAsState(
                        targetValue = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        label = "mediaSegmentTextColor",
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .onGloballyPositioned { coords ->
                                val pos = coords.positionInParent()
                                segmentBounds[index] = Rect(
                                    left = pos.x,
                                    top = pos.y,
                                    right = pos.x + coords.size.width,
                                    bottom = pos.y + coords.size.height,
                                )
                            }
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Tab,
                                onClick = { onSelectFilter(filter) },
                            )
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = textColor,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
