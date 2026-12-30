package eu.kanade.presentation.manga.components

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.MangaScreenItem
import eu.kanade.presentation.reader.ebook.annotationSwatchColor
import eu.kanade.tachiyomi.ui.reader.ebook.EbookLocatorUtils
import mihon.core.ebook.TocEntry
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.manga.model.Manga

enum class BookDetailTab {
    CHAPTERS,
    TOC,
    BOOKMARKS,
    ANNOTATIONS,
}

data class BookFlatTocItem(
    val id: String,
    val entry: TocEntry,
    val depth: Int,
)

fun flattenBookToc(entries: List<TocEntry>, prefix: String = "", depth: Int = 0): List<BookFlatTocItem> {
    val out = ArrayList<BookFlatTocItem>()
    entries.forEachIndexed { idx, entry ->
        val key = "$prefix$idx"
        out.add(BookFlatTocItem(key, entry, depth))
        if (entry.children.isNotEmpty()) {
            out.addAll(flattenBookToc(entry.children, "${key}_", depth + 1))
        }
    }
    return out
}

@Composable
fun BookDetailMetadataCard(
    manga: Manga,
    fileSizeBytes: Long?,
    progressPercent: Int,
    hasStarted: Boolean,
    hasReadableChapters: Boolean,
    onContinueReading: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val formatLabel = manga.ebookFormat?.uppercase()?.takeIf { it.isNotBlank() } ?: "EBOOK"
    val sizeLabel = fileSizeBytes?.takeIf { it > 0L }?.let { Formatter.formatShortFileSize(context, it) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = formatLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (sizeLabel != null) {
                        Text(
                            text = sizeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = if (progressPercent > 0) "$progressPercent% read" else "Unread",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            LinearProgressIndicator(
                progress = { (progressPercent.coerceIn(0, 100) / 100f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
            )

            if (hasReadableChapters) {
                Button(
                    onClick = onContinueReading,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (hasStarted) "Continue Reading" else "Start Reading")
                }
            }
        }
    }
}

@Composable
fun BookDetailTabRow(
    selectedTab: BookDetailTab,
    onTabSelected: (BookDetailTab) -> Unit,
    chapterCount: Int,
    tocCount: Int,
    bookmarkCount: Int,
    annotationCount: Int,
    modifier: Modifier = Modifier,
) {
    PrimaryScrollableTabRow(
        selectedTabIndex = selectedTab.ordinal,
        edgePadding = 16.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Tab(
            selected = selectedTab == BookDetailTab.CHAPTERS,
            onClick = { onTabSelected(BookDetailTab.CHAPTERS) },
            text = { Text("Files ($chapterCount)") },
        )
        Tab(
            selected = selectedTab == BookDetailTab.TOC,
            onClick = { onTabSelected(BookDetailTab.TOC) },
            text = { Text("Contents ($tocCount)") },
        )
        Tab(
            selected = selectedTab == BookDetailTab.BOOKMARKS,
            onClick = { onTabSelected(BookDetailTab.BOOKMARKS) },
            text = { Text("Bookmarks ($bookmarkCount)") },
        )
        Tab(
            selected = selectedTab == BookDetailTab.ANNOTATIONS,
            onClick = { onTabSelected(BookDetailTab.ANNOTATIONS) },
            text = { Text("Highlights & Notes ($annotationCount)") },
        )
    }
}

fun LazyListScope.bookStudyItems(
    selectedTab: BookDetailTab,
    toc: List<BookFlatTocItem>,
    bookmarks: List<EbookBookmark>,
    annotations: List<EbookAnnotation>,
    isPdf: Boolean,
    onTocClick: (TocEntry) -> Unit,
    onBookmarkClick: (EbookBookmark) -> Unit,
    onDeleteBookmark: (EbookBookmark) -> Unit,
    onAnnotationClick: (EbookAnnotation) -> Unit,
    onDeleteAnnotation: (EbookAnnotation) -> Unit,
) {
    when (selectedTab) {
        BookDetailTab.CHAPTERS -> Unit
        BookDetailTab.TOC -> {
            if (toc.isEmpty()) {
                item(key = "book-toc-empty", contentType = MangaScreenItem.BOOK_STUDY_ROW) {
                    BookStudyEmptyMessage("No table of contents entries found")
                }
            } else {
                items(
                    items = toc,
                    key = { "book-toc-${it.id}" },
                    contentType = { MangaScreenItem.BOOK_STUDY_ROW },
                ) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = item.entry.spineIndex != null) {
                                onTocClick(item.entry)
                            }
                            .padding(
                                start = (16 + item.depth.coerceAtMost(5) * 16).dp,
                                end = 16.dp,
                                top = 12.dp,
                                bottom = 12.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.entry.title.ifBlank { "Untitled" },
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        val spineIdx = item.entry.spineIndex
                        if (isPdf && spineIdx != null) {
                            Text(
                                text = "p. ${spineIdx + 1}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        BookDetailTab.BOOKMARKS -> {
            if (bookmarks.isEmpty()) {
                item(key = "book-bm-empty", contentType = MangaScreenItem.BOOK_STUDY_ROW) {
                    BookStudyEmptyMessage("No bookmarks saved yet")
                }
            } else {
                items(
                    items = bookmarks,
                    key = { "book-bm-${it.chapterId}-${it.locator}" },
                    contentType = { MangaScreenItem.BOOK_STUDY_ROW },
                ) { bm ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onBookmarkClick(bm) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bm.label.ifBlank {
                                    EbookLocatorUtils.formatLocatorLabel(bm.locator, null, isPdf)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            if (bm.excerpt.isNotBlank()) {
                                Text(
                                    text = bm.excerpt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(onClick = { onDeleteBookmark(bm) }) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Delete,
                                contentDescription = "Delete bookmark",
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
        BookDetailTab.ANNOTATIONS -> {
            if (annotations.isEmpty()) {
                item(key = "book-ann-empty", contentType = MangaScreenItem.BOOK_STUDY_ROW) {
                    BookStudyEmptyMessage("No highlights or notes yet")
                }
            } else {
                items(
                    items = annotations,
                    key = { "book-ann-${it.syncUuid}" },
                    contentType = { MangaScreenItem.BOOK_STUDY_ROW },
                ) { ann ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onAnnotationClick(ann) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 4.dp)
                                .size(12.dp)
                                .clip(CircleShape)
                                .background(annotationSwatchColor(ann.color)),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "\"${ann.selectedText}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (ann.note.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = ann.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = EbookLocatorUtils.formatLocatorLabel(ann.locatorStart, null, isPdf),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onDeleteAnnotation(ann) }) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Delete,
                                contentDescription = "Delete highlight",
                            )
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }
}

@Composable
private fun BookStudyEmptyMessage(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
