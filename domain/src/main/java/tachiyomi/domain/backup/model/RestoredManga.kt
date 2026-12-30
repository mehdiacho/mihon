package tachiyomi.domain.backup.model

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import kotlin.time.Instant

data class RestoredManga(
    val manga: Manga,
    val chapters: List<Chapter>,
    val categoryIds: List<Long>,
    val history: List<RestoredHistory>,
    val tracks: List<Track>,
    val excludedScanlators: List<String>,
    val ebookBookmarks: Map<String, List<EbookBookmark>> = emptyMap(),
    val ebookAnnotations: Map<String, List<EbookAnnotation>> = emptyMap(),
)

data class RestoredHistory(
    val chapterUrl: String,
    val readAt: Instant?,
    val readDuration: Long,
)
