package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import eu.kanade.tachiyomi.ui.library.LibraryItem
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.presentation.core.theme.LocalIsOneUi9

@Composable
internal fun LibraryComfortableGrid(
    items: List<LibraryItem>,
    columns: Int,
    contentPadding: PaddingValues,
    selection: Set<Long>,
    onClick: (LibraryManga) -> Unit,
    onLongClick: (LibraryManga) -> Unit,
    onClickContinueReading: ((LibraryManga) -> Unit)?,
    searchQuery: String?,
    onGlobalSearchClicked: () -> Unit,
) {
    val isOneUi9 = LocalIsOneUi9.current
    LazyLibraryGrid(
        modifier = Modifier.fillMaxSize(),
        columns = columns,
        contentPadding = contentPadding,
    ) {
        globalSearchItem(searchQuery, onGlobalSearchClicked)

        items(
            items = items,
            contentType = { "library_comfortable_grid_item" },
        ) { libraryItem ->
            val manga = libraryItem.libraryManga.manga
            val canContinue = onClickContinueReading != null &&
                (libraryItem.unreadCount > 0 || (libraryItem.isEbook && libraryItem.libraryManga.totalChapters > 0))
            MangaComfortableGridItem(
                isSelected = manga.id in selection,
                blurCover = libraryItem.blurCover,
                title = manga.title,
                subtitle = manga.author?.takeIf { libraryItem.isEbook && it.isNotBlank() },
                progressPercent = libraryItem.ebookProgressPercent.takeIf { libraryItem.isEbook && it > 0 },
                coverData = MangaCover(
                    mangaId = manga.id,
                    sourceId = manga.source,
                    isMangaFavorite = manga.favorite,
                    url = manga.thumbnailUrl,
                    lastModified = manga.coverLastModified,
                ),
                coverBadgeStart = {
                    if (libraryItem.isEbook) {
                        EbookFormatBadge(format = libraryItem.ebookFormat)
                        if (libraryItem.ebookProgressPercent > 0) {
                            EbookProgressBadge(progressPercent = libraryItem.ebookProgressPercent)
                        }
                    } else if (isOneUi9) {
                        UnreadBadge(count = libraryItem.badges.unreadCount)
                        RemoteBadge(count = libraryItem.badges.remoteCount)
                        DeviceBadge(count = libraryItem.badges.deviceCount)
                    } else {
                        DownloadsBadge(count = libraryItem.badges.downloadCount)
                        RemoteBadge(count = libraryItem.badges.remoteCount)
                        DeviceBadge(count = libraryItem.badges.deviceCount)
                        UnreadBadge(count = libraryItem.badges.unreadCount)
                    }
                },
                coverBadgeEnd = {
                    if (libraryItem.isEbook) {
                        if (isOneUi9) {
                            if (libraryItem.isLocal || libraryItem.badges.downloadCount > 0 ||
                                libraryItem.badges.remoteCount > 0
                            ) {
                                OneUi9DownloadedDot()
                            }
                        } else {
                            LanguageBadge(
                                isLocal = libraryItem.badges.isLocal,
                                sourceLanguage = libraryItem.badges.sourceLanguage,
                            )
                        }
                    } else if (isOneUi9) {
                        if (libraryItem.badges.downloadCount > 0 || libraryItem.badges.remoteCount > 0 ||
                            libraryItem.badges.deviceCount > 0
                        ) {
                            OneUi9DownloadedDot()
                        }
                        if (libraryItem.badges.isLocal || libraryItem.badges.sourceLanguage.isNotEmpty()) {
                            LanguageBadge(
                                isLocal = libraryItem.badges.isLocal,
                                sourceLanguage = libraryItem.badges.sourceLanguage,
                            )
                        }
                    } else {
                        LanguageBadge(
                            isLocal = libraryItem.badges.isLocal,
                            sourceLanguage = libraryItem.badges.sourceLanguage,
                        )
                    }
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
