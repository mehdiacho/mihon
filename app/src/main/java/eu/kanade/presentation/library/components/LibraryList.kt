package eu.kanade.presentation.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.OneUi9InsetDivider
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.LocalIsOneUi9
import tachiyomi.presentation.core.util.plus
import tachiyomi.presentation.core.util.selectedBackground
import tachiyomi.domain.manga.model.MangaCover as MangaCoverModel

@Composable
internal fun LibraryList(
    items: List<LibraryItem>,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    onClick: (LibraryManga) -> Unit,
    onLongClick: (LibraryManga) -> Unit,
    onClickContinueReading: ((LibraryManga) -> Unit)?,
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    val isOneUi9 = LocalIsOneUi9.current

    FastScrollLazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding + PaddingValues(vertical = 8.dp),
    ) {
        item {
            if (!searchQuery.isNullOrEmpty()) {
                GlobalSearchItem(
                    modifier = Modifier.fillMaxWidth(),
                    searchQuery = searchQuery,
                    onClick = onGlobalSearchClicked,
                )
            }
        }

        if (isOneUi9) {
            itemsIndexed(
                items = items,
                key = { _, it -> it.libraryManga.id },
                contentType = { _, _ -> "library_oneui9_list_item" },
            ) { index, libraryItem ->
                val isFirst = index == 0
                val isLast = index == items.lastIndex
                val cardShape = RoundedCornerShape(
                    topStart = if (isFirst) 24.dp else 0.dp,
                    topEnd = if (isFirst) 24.dp else 0.dp,
                    bottomStart = if (isLast) 24.dp else 0.dp,
                    bottomEnd = if (isLast) 24.dp else 0.dp,
                )
                val manga = libraryItem.libraryManga.manga
                val canContinue = onClickContinueReading != null &&
                    (libraryItem.unreadCount > 0 || (libraryItem.isEbook && libraryItem.libraryManga.totalChapters > 0))
                val cardBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(cardShape)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .oneUi9GroupItemBorder(
                            isFirst = isFirst,
                            isLast = isLast,
                            color = cardBorderColor,
                            cornerRadius = 24.dp,
                        ),
                ) {
                    if (!isFirst) {
                        OneUi9InsetDivider()
                    }
                    OneUi9LibraryListRow(
                        libraryItem = libraryItem,
                        isSelected = manga.id in selection,
                        onClick = { onClick(libraryItem.libraryManga) },
                        onLongClick = { onLongClick(libraryItem.libraryManga) },
                        onClickContinueReading = if (canContinue) {
                            { onClickContinueReading(libraryItem.libraryManga) }
                        } else {
                            null
                        },
                    )
                }
            }
        } else {
            items(
                items = items,
                contentType = { "library_list_item" },
            ) { libraryItem ->
                val manga = libraryItem.libraryManga.manga
                val canContinue = onClickContinueReading != null &&
                    (libraryItem.unreadCount > 0 || (libraryItem.isEbook && libraryItem.libraryManga.totalChapters > 0))
                MangaListItem(
                    isSelected = manga.id in selection,
                    blurCover = libraryItem.blurCover,
                    title = manga.title,
                    coverData = MangaCoverModel(
                        mangaId = manga.id,
                        sourceId = manga.source,
                        isMangaFavorite = manga.favorite,
                        url = manga.thumbnailUrl,
                        lastModified = manga.coverLastModified,
                    ),
                    badge = {
                        if (libraryItem.isEbook) {
                            EbookFormatBadge(format = libraryItem.ebookFormat)
                            if (libraryItem.ebookProgressPercent > 0) {
                                EbookProgressBadge(progressPercent = libraryItem.ebookProgressPercent)
                            }
                        } else {
                            DownloadsBadge(count = libraryItem.badges.downloadCount)
                            RemoteBadge(count = libraryItem.badges.remoteCount)
                            DeviceBadge(count = libraryItem.badges.deviceCount)
                            UnreadBadge(count = libraryItem.badges.unreadCount)
                        }
                        LanguageBadge(
                            isLocal = libraryItem.badges.isLocal,
                            sourceLanguage = libraryItem.badges.sourceLanguage,
                        )
                    },
                    onLongClick = { onLongClick(libraryItem.libraryManga) },
                    onClick = { onClick(libraryItem.libraryManga) },
                    onClickContinueReading = if (canContinue) {
                        { onClickContinueReading(libraryItem.libraryManga) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun OneUi9LibraryListRow(
    libraryItem: LibraryItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickContinueReading: (() -> Unit)?,
) {
    val manga = libraryItem.libraryManga.manga
    val subtitle = if (libraryItem.isEbook) {
        val formatLabel = libraryItem.ebookFormat?.uppercase()?.takeIf { it.isNotBlank() } ?: "EBOOK"
        val progressLabel = libraryItem.ebookProgressPercent.takeIf { it > 0 }?.let { "$it%" }
        listOfNotNull(
            manga.author?.takeIf { it.isNotBlank() },
            formatLabel,
            progressLabel ?: "Unread",
        ).joinToString(" · ")
    } else {
        val unreadPart = if (libraryItem.unreadCount > 0) {
            "${libraryItem.unreadCount} unread"
        } else {
            "Up to date"
        }
        val downloadedPart = libraryItem.badges.downloadCount.takeIf { it > 0 }?.let { "$it downloaded" }
        listOfNotNull(unreadPart, downloadedPart).joinToString(" · ")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectedBackground(isSelected)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(width = 40.dp, height = 56.dp),
            contentAlignment = Alignment.Center,
        ) {
            MangaCover.Book(
                modifier = Modifier
                    .width(40.dp)
                    .height(56.dp)
                    .alpha(if (isSelected) 0.76f else 1f)
                    .privacyBlur(libraryItem.blurCover),
                data = MangaCoverModel(
                    mangaId = manga.id,
                    sourceId = manga.source,
                    isMangaFavorite = manga.favorite,
                    url = manga.thumbnailUrl,
                    lastModified = manga.coverLastModified,
                ),
                shape = RoundedCornerShape(8.dp),
            )
            if (libraryItem.blurCover) {
                BlurredCoverMark(Modifier.size(18.dp))
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(
                text = manga.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }

        if (onClickContinueReading != null) {
            Surface(
                onClick = onClickContinueReading,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                contentColor = MaterialTheme.colorScheme.primary,
            ) {
                Text(
                    text = stringResource(MR.strings.action_resume),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private fun Modifier.oneUi9GroupItemBorder(
    isFirst: Boolean,
    isLast: Boolean,
    color: Color,
    cornerRadius: Dp,
    strokeWidth: Dp = 1.dp,
): Modifier = drawWithContent {
    drawContent()
    val strokePx = strokeWidth.toPx()
    val half = strokePx / 2f
    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) / 2f)
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = strokePx)

    drawLine(
        color = color,
        start = Offset(half, if (isFirst) r else 0f),
        end = Offset(half, if (isLast) h - r else h),
        strokeWidth = strokePx,
    )
    drawLine(
        color = color,
        start = Offset(w - half, if (isFirst) r else 0f),
        end = Offset(w - half, if (isLast) h - r else h),
        strokeWidth = strokePx,
    )
    if (isFirst) {
        drawArc(
            color = color,
            startAngle = 180f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(half, half),
            size = Size((r - half) * 2f, (r - half) * 2f),
            style = stroke,
        )
        drawLine(
            color = color,
            start = Offset(r, half),
            end = Offset(w - r, half),
            strokeWidth = strokePx,
        )
        drawArc(
            color = color,
            startAngle = 270f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(w - r * 2f + half, half),
            size = Size((r - half) * 2f, (r - half) * 2f),
            style = stroke,
        )
    }
    if (isLast) {
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(w - r * 2f + half, h - r * 2f + half),
            size = Size((r - half) * 2f, (r - half) * 2f),
            style = stroke,
        )
        drawLine(
            color = color,
            start = Offset(r, h - half),
            end = Offset(w - r, h - half),
            strokeWidth = strokePx,
        )
        drawArc(
            color = color,
            startAngle = 90f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(half, h - r * 2f + half),
            size = Size((r - half) * 2f, (r - half) * 2f),
            style = stroke,
        )
    }
}
