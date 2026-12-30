package eu.kanade.presentation.reader.ebook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.ebook.EbookLocatorUtils
import eu.kanade.tachiyomi.ui.reader.ebook.EbookReaderViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import mihon.core.ebook.ChapterSearchHit
import mihon.core.ebook.EbookDocument
import mihon.core.ebook.TocEntry
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun EbookTypographySheet(
    isPdf: Boolean,
    fontFamily: ReaderPreferences.EbookFontFamily,
    fontSize: Int,
    lineHeight: Float,
    margin: Int,
    textAlign: ReaderPreferences.EbookTextAlign,
    readerTheme: ReaderPreferences.EbookTheme,
    paginated: Boolean,
    onFontFamilyChange: (ReaderPreferences.EbookFontFamily) -> Unit,
    onFontSizeChange: (Int) -> Unit,
    onLineHeightChange: (Float) -> Unit,
    onMarginChange: (Int) -> Unit,
    onTextAlignChange: (ReaderPreferences.EbookTextAlign) -> Unit,
    onThemeChange: (ReaderPreferences.EbookTheme) -> Unit,
    onPaginatedChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Display & Typography",
                style = MaterialTheme.typography.titleMedium,
            )

            // Themes
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Theme", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ReaderPreferences.EbookTheme.entries.forEach { theme ->
                        val selected = theme == readerTheme
                        val bg = Color(android.graphics.Color.parseColor(theme.backgroundHex))
                        val fg = Color(android.graphics.Color.parseColor(theme.textHex))
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(
                                    width = if (selected) 2.dp else 1.dp,
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable { onThemeChange(theme) },
                            color = bg,
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = theme.label,
                                    color = fg,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            if (!isPdf) {
                // Layout mode: Paginated vs Scroll
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Layout", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = paginated,
                            onClick = { onPaginatedChange(true) },
                            label = { Text("Paginated") },
                        )
                        FilterChip(
                            selected = !paginated,
                            onClick = { onPaginatedChange(false) },
                            label = { Text("Continuous scroll") },
                        )
                    }
                }

                // Font family
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Font family", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ReaderPreferences.EbookFontFamily.entries.forEach { family ->
                            FilterChip(
                                selected = family == fontFamily,
                                onClick = { onFontFamilyChange(family) },
                                label = { Text(family.label) },
                            )
                        }
                    }
                }

                // Font size
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Font size", style = MaterialTheme.typography.labelLarge)
                        Text("${fontSize}sp", style = MaterialTheme.typography.labelMedium)
                    }
                    val minFontSize = ReaderPreferences.EBOOK_FONT_SIZE_MIN.toFloat()
                    val maxFontSize = ReaderPreferences.EBOOK_FONT_SIZE_MAX.toFloat()
                    Slider(
                        value = fontSize.toFloat(),
                        onValueChange = { onFontSizeChange(it.roundToInt()) },
                        valueRange = minFontSize..maxFontSize,
                        steps = ReaderPreferences.EBOOK_FONT_SIZE_MAX - ReaderPreferences.EBOOK_FONT_SIZE_MIN - 1,
                    )
                }

                // Line height
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Line height", style = MaterialTheme.typography.labelLarge)
                        Text(
                            String.format(Locale.US, "%.1f", lineHeight),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Slider(
                        value = lineHeight,
                        onValueChange = { onLineHeightChange(it) },
                        valueRange = ReaderPreferences.EBOOK_LINE_HEIGHT_MIN..ReaderPreferences.EBOOK_LINE_HEIGHT_MAX,
                        steps = 10,
                    )
                }

                // Margin
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Margin", style = MaterialTheme.typography.labelLarge)
                        Text("${margin}dp", style = MaterialTheme.typography.labelMedium)
                    }
                    val minMargin = ReaderPreferences.EBOOK_MARGIN_MIN.toFloat()
                    val maxMargin = ReaderPreferences.EBOOK_MARGIN_MAX.toFloat()
                    Slider(
                        value = margin.toFloat(),
                        onValueChange = { onMarginChange(((it / 4f).roundToInt() * 4)) },
                        valueRange = minMargin..maxMargin,
                        steps = ((ReaderPreferences.EBOOK_MARGIN_MAX - ReaderPreferences.EBOOK_MARGIN_MIN) / 4) - 1,
                    )
                }

                // Text align
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Alignment", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReaderPreferences.EbookTextAlign.entries.forEach { align ->
                            FilterChip(
                                selected = align == textAlign,
                                onClick = { onTextAlignChange(align) },
                                label = { Text(align.label) },
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private data class FlatTocRow(
    val entry: TocEntry,
    val depth: Int,
)

private fun flattenToc(entries: List<TocEntry>, depth: Int = 0): List<FlatTocRow> {
    val out = ArrayList<FlatTocRow>()
    for (entry in entries) {
        out.add(FlatTocRow(entry, depth))
        if (entry.children.isNotEmpty()) {
            out.addAll(flattenToc(entry.children, depth + 1))
        }
    }
    return out
}

@Composable
fun EbookStudySheet(
    initialTab: EbookReaderViewModel.StudyTab,
    document: EbookDocument?,
    isPdf: Boolean,
    currentSpineOrPage: Int,
    bookmarks: List<EbookBookmark>,
    annotations: List<EbookAnnotation>,
    onTocClick: (TocEntry) -> Unit,
    onAddBookmark: (label: String) -> Unit,
    onBookmarkClick: (EbookBookmark) -> Unit,
    onDeleteBookmark: (EbookBookmark) -> Unit,
    onAnnotationClick: (EbookAnnotation) -> Unit,
    onEditAnnotation: (EbookAnnotation) -> Unit,
    onDeleteAnnotation: (EbookAnnotation) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    val activeBookmarks = remember(bookmarks) { bookmarks.filter { !it.isDeleted } }
    val activeAnnotations = remember(annotations) { annotations.filter { !it.isDeleted } }
    val tocRows = remember(document?.toc) { flattenToc(document?.toc.orEmpty()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 560.dp),
        ) {
            PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
                Tab(
                    selected = selectedTab == EbookReaderViewModel.StudyTab.TOC,
                    onClick = { selectedTab = EbookReaderViewModel.StudyTab.TOC },
                    text = { Text("Contents") },
                )
                Tab(
                    selected = selectedTab == EbookReaderViewModel.StudyTab.BOOKMARKS,
                    onClick = { selectedTab = EbookReaderViewModel.StudyTab.BOOKMARKS },
                    text = { Text("Bookmarks (${activeBookmarks.size})") },
                )
                Tab(
                    selected = selectedTab == EbookReaderViewModel.StudyTab.ANNOTATIONS,
                    onClick = { selectedTab = EbookReaderViewModel.StudyTab.ANNOTATIONS },
                    text = { Text("Notes (${activeAnnotations.size})") },
                )
            }

            when (selectedTab) {
                EbookReaderViewModel.StudyTab.TOC -> {
                    if (tocRows.isEmpty()) {
                        EmptyStudyPlaceholder("No table of contents available")
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(tocRows) { row ->
                                val isCurrent = row.entry.spineIndex == currentSpineOrPage
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = row.entry.spineIndex != null) {
                                            onTocClick(row.entry)
                                        }
                                        .padding(
                                            start = (16 + row.depth.coerceAtMost(5) * 16).dp,
                                            end = 16.dp,
                                            top = 12.dp,
                                            bottom = 12.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = row.entry.title.ifBlank { "Untitled" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isCurrent) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    val spineIdx = row.entry.spineIndex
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
                }

                EbookReaderViewModel.StudyTab.BOOKMARKS -> {
                    var newLabel by remember { mutableStateOf("") }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newLabel,
                            onValueChange = { newLabel = it },
                            placeholder = { Text("Bookmark label (optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                onAddBookmark(newLabel)
                                newLabel = ""
                            },
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.BookmarkAdd,
                                contentDescription = "Add bookmark",
                            )
                        }
                    }
                    if (activeBookmarks.isEmpty()) {
                        EmptyStudyPlaceholder("No bookmarks yet")
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(bottom = 16.dp),
                        ) {
                            items(activeBookmarks, key = { it.locator }) { bm ->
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
                                                EbookLocatorUtils.formatLocatorLabel(bm.locator, document, isPdf)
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
                }

                EbookReaderViewModel.StudyTab.ANNOTATIONS -> {
                    if (activeAnnotations.isEmpty()) {
                        EmptyStudyPlaceholder("No highlights or notes yet. Select text while reading to highlight.")
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(vertical = 8.dp),
                        ) {
                            items(activeAnnotations, key = { it.syncUuid }) { ann ->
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
                                            text = EbookLocatorUtils.formatLocatorLabel(
                                                ann.locatorStart,
                                                document,
                                                isPdf,
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    IconButton(onClick = { onEditAnnotation(ann) }) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Edit,
                                            contentDescription = "Edit note",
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
        }
    }
}

@Composable
fun EbookSearchSheet(
    query: String,
    hits: List<ChapterSearchHit>,
    onQueryChange: (String) -> Unit,
    onHitClick: (chapterIndex: Int, charOffset: Int, matchLen: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 320.dp, max = 560.dp)
                .padding(horizontal = 16.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search inside book…") },
                leadingIcon = {
                    Icon(imageVector = MaterialSymbols.Rounded.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(imageVector = MaterialSymbols.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (query.trim().length < 2) {
                EmptyStudyPlaceholder("Type at least 2 characters to search")
            } else if (hits.isEmpty()) {
                EmptyStudyPlaceholder("No matches found")
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    hits.forEach { group ->
                        item(key = "header_${group.chapterIndex}") {
                            Text(
                                text = "${group.chapterTitle} (${group.matches.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                            )
                        }
                        items(
                            items = group.matches,
                            key = { "${group.chapterIndex}_${it.charOffset}" },
                        ) { match ->
                            val highlightBg = MaterialTheme.colorScheme.primaryContainer
                            val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
                            val annotated = remember(match, highlightBg, highlightFg) {
                                buildAnnotatedString {
                                    val s = match.matchStart.coerceIn(0, match.snippet.length)
                                    val e = (match.matchStart + match.matchLen).coerceIn(s, match.snippet.length)
                                    append(match.snippet.substring(0, s))
                                    withStyle(
                                        SpanStyle(
                                            background = highlightBg,
                                            color = highlightFg,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    ) {
                                        append(match.snippet.substring(s, e))
                                    }
                                    append(match.snippet.substring(e))
                                }
                            }
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onHitClick(group.chapterIndex, match.charOffset, match.matchLen)
                                    }
                                    .padding(vertical = 10.dp),
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EbookAnnotationEditorDialog(
    existing: EbookAnnotation?,
    pendingSelectedText: String,
    onSave: (color: String, note: String) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var selectedColor by remember(existing) {
        mutableStateOf(existing?.color ?: EbookAnnotation.DEFAULT_COLOR)
    }
    var note by remember(existing) {
        mutableStateOf(existing?.note.orEmpty())
    }
    val quote = existing?.selectedText ?: pendingSelectedText

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existing == null) "Highlight & Note" else "Edit Highlight")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "\"$quote\"",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(10.dp),
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    listOf(
                        EbookAnnotation.COLOR_YELLOW,
                        EbookAnnotation.COLOR_GREEN,
                        EbookAnnotation.COLOR_BLUE,
                        EbookAnnotation.COLOR_PINK,
                    ).forEach { c ->
                        val isSel = c == selectedColor
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(annotationSwatchColor(c))
                                .border(
                                    width = if (isSel) 2.5.dp else 1.dp,
                                    color = if (isSel) {
                                        MaterialTheme.colorScheme.onSurface
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                    shape = CircleShape,
                                )
                                .clickable { selectedColor = c },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSel) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = null,
                                    tint = Color.Black,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(selectedColor, note) }) {
                Text("Save")
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            }
        },
    )
}

@Composable
private fun EmptyStudyPlaceholder(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
