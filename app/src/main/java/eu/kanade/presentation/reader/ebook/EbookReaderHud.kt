package eu.kanade.presentation.reader.ebook

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.ebook.EbookReaderViewModel
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.automirroredrounded.FormatListBulleted
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.EditNote
import mihon.icons.materialsymbols.rounded.Palette
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.SkipNext
import mihon.icons.materialsymbols.rounded.SkipPrevious
import mihon.icons.materialsymbols.roundedfilled.Bookmark
import tachiyomi.domain.ebook.model.EbookAnnotation
import kotlin.math.roundToInt

@Composable
fun EbookReaderHud(
    state: EbookReaderViewModel.State,
    isBookmarkedHere: Boolean,
    showPageNumber: Boolean,
    onNavigateUp: () -> Unit,
    onOpenSearch: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenStudySheet: (EbookReaderViewModel.StudyTab) -> Unit,
    onOpenTypography: () -> Unit,
    onScrubFraction: (Double) -> Unit,
    onPrevChapterOrPage: () -> Unit,
    onNextChapterOrPage: () -> Unit,
    onHighlightColor: (String) -> Unit,
    onAddNoteForSelection: () -> Unit,
    onCopySelection: () -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeBookTitle = state.document?.metadata?.title
        ?: state.manga?.title
        ?: ""
    val chapterTitle = if (state.isPdf) {
        state.document?.toc?.lastOrNull { (it.spineIndex ?: Int.MAX_VALUE) <= state.currentPdfPage }?.title
            ?: "Page ${state.currentPdfPage + 1} of ${state.pdfPageCount}"
    } else {
        state.document?.chapters?.getOrNull(state.currentSpineIndex)?.title.orEmpty()
    }
    val pct = (state.currentOverallFraction.coerceIn(0.0, 1.0) * 100.0).roundToInt()

    Box(modifier = modifier.fillMaxSize()) {
        // Subtle footer indicator when HUD is hidden
        if (!state.menuVisible && showPageNumber) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 8.dp),
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            ) {
                val footerText = if (state.isPdf) {
                    "${state.currentPdfPage + 1} / ${state.pdfPageCount} · $pct%"
                } else {
                    val chCount = state.document?.chapters?.size ?: 1
                    "Ch ${state.currentSpineIndex + 1}/$chCount · ${state.currentSubPage + 1}/${state.totalSubPages} · $pct%"
                }
                Text(
                    text = footerText,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        // Top HUD bar
        AnimatedVisibility(
            visible = state.menuVisible,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceColorAtElevationCompat(),
                tonalElevation = 4.dp,
                shadowElevation = 4.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                    ) {
                        Text(
                            text = activeBookTitle,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (chapterTitle.isNotBlank()) {
                            Text(
                                text = chapterTitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = onOpenSearch) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Search,
                            contentDescription = "Search",
                        )
                    }
                    IconButton(onClick = onToggleBookmark) {
                        Icon(
                            imageVector = if (isBookmarkedHere) {
                                MaterialSymbols.RoundedFilled.Bookmark
                            } else {
                                MaterialSymbols.Rounded.BookmarkAdd
                            },
                            tint = if (isBookmarkedHere) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            contentDescription = "Bookmark",
                        )
                    }
                    IconButton(onClick = { onOpenStudySheet(EbookReaderViewModel.StudyTab.TOC) }) {
                        Icon(
                            imageVector = MaterialSymbols.AutoMirroredRounded.FormatListBulleted,
                            contentDescription = "Contents and study tools",
                        )
                    }
                    IconButton(onClick = onOpenTypography) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Palette,
                            contentDescription = "Display settings",
                        )
                    }
                }
            }
        }

        // Bottom HUD bar
        AnimatedVisibility(
            visible = state.menuVisible,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceColorAtElevationCompat(),
                tonalElevation = 4.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    var scrubPos by remember(state.currentOverallFraction) {
                        mutableFloatStateOf(state.currentOverallFraction.toFloat().coerceIn(0f, 1f))
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onPrevChapterOrPage) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.SkipPrevious,
                                contentDescription = "Previous",
                            )
                        }
                        Slider(
                            value = scrubPos,
                            onValueChange = { scrubPos = it },
                            onValueChangeFinished = { onScrubFraction(scrubPos.toDouble()) },
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onNextChapterOrPage) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.SkipNext,
                                contentDescription = "Next",
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val progressText = if (state.isPdf) {
                            "Page ${state.currentPdfPage + 1} / ${state.pdfPageCount} ($pct%)"
                        } else {
                            val chCount = state.document?.chapters?.size ?: 1
                            "Ch ${state.currentSpineIndex + 1}/$chCount · $pct%"
                        }
                        Text(
                            text = progressText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val bmCount = state.bookmarks.count { !it.isDeleted }
                            val annCount = state.annotations.count { !it.isDeleted }
                            AssistChip(
                                onClick = { onOpenStudySheet(EbookReaderViewModel.StudyTab.TOC) },
                                label = { Text("ToC") },
                            )
                            AssistChip(
                                onClick = { onOpenStudySheet(EbookReaderViewModel.StudyTab.BOOKMARKS) },
                                label = { Text("Bookmarks ($bmCount)") },
                            )
                            AssistChip(
                                onClick = { onOpenStudySheet(EbookReaderViewModel.StudyTab.ANNOTATIONS) },
                                label = { Text("Notes ($annCount)") },
                            )
                        }
                    }
                }
            }
        }

        // Floating Highlight & Note pill when text is selected
        val hasSelection = state.activeSelection != null || state.activePdfSelection != null
        AnimatedVisibility(
            visible = hasSelection,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (state.menuVisible) 120.dp else 24.dp, start = 16.dp, end = 16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                tonalElevation = 8.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(
                        EbookAnnotation.COLOR_YELLOW,
                        EbookAnnotation.COLOR_GREEN,
                        EbookAnnotation.COLOR_BLUE,
                        EbookAnnotation.COLOR_PINK,
                    ).forEach { colorKey ->
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(annotationSwatchColor(colorKey))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .clickable { onHighlightColor(colorKey) },
                        )
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                    TextButton(onClick = onAddNoteForSelection) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.EditNote,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Note")
                    }
                    IconButton(onClick = onCopySelection, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.ContentCopy,
                            contentDescription = "Copy",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onClearSelection, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = "Close",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.material3.ColorScheme.surfaceColorAtElevationCompat(): Color =
    surfaceContainerHigh.copy(alpha = 0.96f)
