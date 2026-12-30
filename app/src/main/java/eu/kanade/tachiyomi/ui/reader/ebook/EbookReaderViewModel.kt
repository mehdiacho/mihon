package eu.kanade.tachiyomi.ui.reader.ebook

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.ebook.ChapterSearchHit
import mihon.core.ebook.EbookDocument
import mihon.core.ebook.EbookException
import mihon.core.ebook.EbookFormat
import mihon.core.ebook.EbookLocator
import mihon.core.ebook.EbookParser
import mihon.core.ebook.EbookSearcher
import mihon.core.ebook.PdfLocator
import mihon.core.ebook.PdfPageRenderer
import mihon.core.ebook.PdfParser
import mihon.core.ebook.TocEntry
import mihon.core.metro.AppCoroutineScope
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.ebook.interactor.DeleteEbookAnnotation
import tachiyomi.domain.ebook.interactor.DeleteEbookBookmark
import tachiyomi.domain.ebook.interactor.GetEbookAnnotations
import tachiyomi.domain.ebook.interactor.GetEbookBookmarks
import tachiyomi.domain.ebook.interactor.UpsertEbookAnnotation
import tachiyomi.domain.ebook.interactor.UpsertEbookBookmark
import tachiyomi.domain.ebook.model.EbookAnnotation
import tachiyomi.domain.ebook.model.EbookBookmark
import tachiyomi.domain.ebook.repository.EbookProgressRepository
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Clock
import kotlin.time.Instant

@AssistedInject
class EbookReaderViewModel(
    @Assisted private val savedState: SavedStateHandle,
    @AppCoroutineScope private val appScope: CoroutineScope,
    private val context: Context,
    private val getManga: GetManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val sourceManager: SourceManager,
    private val chapterResolver: EbookChapterResolver,
    private val ebookProgressRepository: EbookProgressRepository,
    private val getEbookBookmarks: GetEbookBookmarks,
    private val upsertEbookBookmark: UpsertEbookBookmark,
    private val deleteEbookBookmark: DeleteEbookBookmark,
    private val getEbookAnnotations: GetEbookAnnotations,
    private val upsertEbookAnnotation: UpsertEbookAnnotation,
    private val deleteEbookAnnotation: DeleteEbookAnnotation,
    private val upsertHistory: UpsertHistory,
    private val getIncognitoState: GetIncognitoState,
    val readerPreferences: ReaderPreferences,
) : ViewModel() {

    @AssistedFactory
    @ViewModelAssistedFactoryKey(EbookReaderViewModel::class)
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): EbookReaderViewModel {
            return create(extras.createSavedStateHandle())
        }

        fun create(@Assisted savedState: SavedStateHandle): EbookReaderViewModel
    }

    val mangaId: Long = savedState.get<Long>(EXTRA_MANGA_ID) ?: -1L
    val chapterId: Long = savedState.get<Long>(EXTRA_CHAPTER_ID) ?: -1L
    private val initialLocatorRaw: String? = savedState.get<String>(EXTRA_INITIAL_LOCATOR)

    val hasValidArgs: Boolean = mangaId != -1L && chapterId != -1L

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    val fontFamily = readerPreferences.ebookFontFamily.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookFontFamily.get())
    val fontSize = readerPreferences.ebookFontSize.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookFontSize.get())
    val lineHeight = readerPreferences.ebookLineHeight.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookLineHeight.get())
    val margin = readerPreferences.ebookMargin.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookMargin.get())
    val textAlign = readerPreferences.ebookTextAlign.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookTextAlign.get())
    val readerTheme = readerPreferences.ebookTheme.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookTheme.get())
    val paginated = readerPreferences.ebookPaginated.changes()
        .stateIn(viewModelScope, SharingStarted.Eagerly, readerPreferences.ebookPaginated.get())

    private var resolvedBook: EbookChapterResolver.ResolvedBook? = null
    private var pdfRenderer: PdfPageRenderer? = null
    private var pdfBytes: ByteArray? = null
    private val pdfPageCache = object : LruCache<String, Bitmap>(12) {}
    private val pdfLayoutCache = HashMap<Int, PdfPageTextLayout>()
    private var chapterWeights: List<Int> = emptyList()
    private val jumpIdSeq = AtomicLong(1L)

    private var progressSaveJob: Job? = null
    private var readStartTime: Instant? = null
    private var incognitoMode: Boolean = false

    init {
        if (hasValidArgs) {
            loadBook()
            observeStudyData()
        } else {
            mutableState.update { it.copy(isLoading = false, error = "Invalid reader arguments") }
        }
    }

    private fun observeStudyData() {
        getEbookBookmarks.subscribeByChapterId(chapterId)
            .catch { logcat(LogPriority.ERROR, it) { "Failed to observe ebook bookmarks" } }
            .onEach { list -> mutableState.update { it.copy(bookmarks = list) } }
            .launchIn(viewModelScope)

        getEbookAnnotations.subscribeByChapterId(chapterId)
            .catch { logcat(LogPriority.ERROR, it) { "Failed to observe ebook annotations" } }
            .onEach { list -> mutableState.update { it.copy(annotations = list) } }
            .launchIn(viewModelScope)
    }

    private fun loadBook() {
        viewModelScope.launch {
            mutableState.update { it.copy(isLoading = true, error = null) }
            try {
                val manga = withContext(Dispatchers.IO) { getManga.await(mangaId) }
                if (manga == null) {
                    mutableState.update { it.copy(isLoading = false, error = "Book not found") }
                    return@launch
                }
                val chapters = withContext(Dispatchers.IO) { getChaptersByMangaId.await(mangaId) }
                val chapter = chapters.firstOrNull { it.id == chapterId }
                if (chapter == null) {
                    mutableState.update { it.copy(isLoading = false, error = "Chapter not found") }
                    return@launch
                }

                val source = sourceManager.getOrStub(manga.source)
                incognitoMode = getIncognitoState.await(source.id)

                val resolved = withContext(Dispatchers.IO) {
                    chapterResolver.resolve(manga, chapter, source)
                }
                if (resolved == null) {
                    mutableState.update { it.copy(isLoading = false, error = "Book file not found") }
                    return@launch
                }
                resolvedBook = resolved

                if (resolved.format == EbookFormat.PDF) {
                    withContext(Dispatchers.IO) {
                        PdfParser.init(context.applicationContext)
                        val bytes = resolved.readBoundedBytes()
                        pdfBytes = bytes
                        val doc = EbookParser.parse(bytes, EbookFormat.PDF, fallbackTitle = manga.title)
                        val pdfFile = resolved.requireLocalFileForPdf(
                            java.io.File(context.cacheDir, "ebook_pdf"),
                            chapter.id,
                        )
                        val renderer = PdfPageRenderer(pdfFile)
                        pdfRenderer = renderer

                        val initialPdfLoc = initialLocatorRaw?.let { EbookLocatorUtils.parsePdfLocator(it) }
                        val initialEbLoc = initialLocatorRaw?.let { EbookLocatorUtils.parseEbookLocator(it) }
                        val initialPage = (
                            initialPdfLoc?.page
                                ?: initialEbLoc?.page
                                ?: EbookLocatorUtils.initialLocatorForChapter(chapter, isPdf = true)?.page
                                ?: chapter.lastPageRead
                            ).coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))

                        readStartTime = Clock.System.now()
                        mutableState.update {
                            it.copy(
                                isLoading = false,
                                manga = manga,
                                chapter = chapter,
                                document = doc,
                                isPdf = true,
                                pdfPageCount = renderer.pageCount,
                                currentPdfPage = initialPage,
                                pdfHighlightLocator = initialPdfLoc,
                                currentOverallFraction = if (renderer.pageCount <= 1) {
                                    1.0
                                } else {
                                    initialPage.toDouble() / (renderer.pageCount - 1).toDouble()
                                },
                            )
                        }
                    }
                } else {
                    withContext(Dispatchers.IO) {
                        val bytes = resolved.readBoundedBytes()
                        val doc = EbookParser.parse(bytes, resolved.format, fallbackTitle = manga.title)
                        chapterWeights = doc.chapters.map { ch ->
                            ch.plainText.length.coerceAtLeast(1)
                        }

                        val initLoc = initialLocatorRaw?.let { EbookLocatorUtils.parseEbookLocator(it) }
                            ?: EbookLocatorUtils.initialLocatorForChapter(chapter, isPdf = false)
                        val targetSpine = (initLoc?.spineIndex ?: 0)
                            .coerceIn(0, (doc.chapters.size - 1).coerceAtLeast(0))
                        val initialJump = if (initLoc != null) {
                            EbookJumpRequest(
                                id = jumpIdSeq.getAndIncrement(),
                                spineIndex = targetSpine,
                                charOffset = initLoc.charOffset.takeIf { it > 0 },
                                elementId = initLoc.elementId,
                                fraction = if (initLoc.charOffset <= 0 && initLoc.elementId == null) {
                                    initLoc.fraction
                                } else {
                                    null
                                },
                            )
                        } else {
                            null
                        }

                        readStartTime = Clock.System.now()
                        mutableState.update {
                            it.copy(
                                isLoading = false,
                                manga = manga,
                                chapter = chapter,
                                document = doc,
                                isPdf = false,
                                currentSpineIndex = targetSpine,
                                currentElementId = initLoc?.elementId,
                                currentCharOffset = initLoc?.charOffset ?: 0,
                                currentOverallFraction = initLoc?.fraction ?: 0.0,
                                jumpRequest = initialJump,
                            )
                        }
                    }
                }
            } catch (e: EbookException.DrmProtectedException) {
                mutableState.update {
                    it.copy(isLoading = false, error = e.message ?: "DRM-protected books are not supported")
                }
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to open ebook" }
                mutableState.update {
                    it.copy(isLoading = false, error = e.message ?: "Failed to open ebook")
                }
            }
        }
    }

    suspend fun renderPdfPage(pageIndex: Int, targetWidthPx: Int): Bitmap? {
        val renderer = pdfRenderer ?: return null
        if (pageIndex !in 0 until renderer.pageCount) return null
        val clampedWidth = targetWidthPx.coerceIn(256, PdfPageRenderer.MAX_EDGE_PX)
        val key = "${pageIndex}_$clampedWidth"
        pdfPageCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }

        return withContext(Dispatchers.IO) {
            runCatching {
                renderer.renderPage(pageIndex, clampedWidth).also { bmp ->
                    pdfPageCache.put(key, bmp)
                }
            }.onFailure {
                logcat(LogPriority.ERROR, it) { "Failed to render PDF page $pageIndex" }
            }.getOrNull()
        }
    }

    suspend fun getPdfPageWordLayout(pageIndex: Int): PdfPageTextLayout? {
        pdfLayoutCache[pageIndex]?.let { return it }
        val bytes = pdfBytes ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                EbookPdfTextHelper.extractPageWordLayout(bytes, pageIndex).also { layout ->
                    pdfLayoutCache[pageIndex] = layout
                }
            }.getOrNull()
        }
    }

    fun onWebViewProgress(
        spineIndex: Int,
        elementId: String?,
        charOffset: Int,
        chapterFraction: Double,
        page: Int,
        totalPages: Int,
    ) {
        val overall = EbookLocatorUtils.computeOverallFraction(spineIndex, chapterFraction, chapterWeights)
        mutableState.update {
            it.copy(
                currentSpineIndex = spineIndex,
                currentElementId = elementId,
                currentCharOffset = charOffset,
                currentChapterFraction = chapterFraction,
                currentOverallFraction = overall,
                currentSubPage = page,
                totalSubPages = totalPages.coerceAtLeast(1),
            )
        }
        scheduleProgressSave()
    }

    fun onPdfPageChanged(pageIndex: Int, clearHighlight: Boolean = true) {
        val total = state.value.pdfPageCount
        if (total <= 0) return
        val clamped = pageIndex.coerceIn(0, total - 1)
        val frac = if (total <= 1) 1.0 else clamped.toDouble() / (total - 1).toDouble()
        mutableState.update {
            it.copy(
                currentPdfPage = clamped,
                currentOverallFraction = frac,
                pdfHighlightLocator = if (clearHighlight) null else it.pdfHighlightLocator,
                activePdfSelection = null,
            )
        }
        scheduleProgressSave()
    }

    fun onBoundaryTurn(delta: Int) {
        val doc = state.value.document ?: return
        val nextSpine = state.value.currentSpineIndex + delta
        if (nextSpine in doc.chapters.indices) {
            val jump = EbookJumpRequest(
                id = jumpIdSeq.getAndIncrement(),
                spineIndex = nextSpine,
                jumpEnd = delta < 0,
            )
            mutableState.update {
                it.copy(
                    currentSpineIndex = nextSpine,
                    jumpRequest = jump,
                    activeSelection = null,
                )
            }
        }
    }

    fun navigateToSpine(spineIndex: Int, elementId: String? = null) {
        val doc = state.value.document ?: return
        val target = spineIndex.coerceIn(0, (doc.chapters.size - 1).coerceAtLeast(0))
        if (state.value.isPdf) {
            onPdfPageChanged(target)
            return
        }
        val jump = EbookJumpRequest(
            id = jumpIdSeq.getAndIncrement(),
            spineIndex = target,
            elementId = elementId,
        )
        mutableState.update {
            it.copy(
                currentSpineIndex = target,
                jumpRequest = jump,
                dialog = null,
                activeSelection = null,
            )
        }
    }

    fun jumpToTocEntry(entry: TocEntry) {
        val idx = entry.spineIndex ?: return
        if (state.value.isPdf) {
            onPdfPageChanged(idx)
            closeDialog()
        } else {
            navigateToSpine(idx, entry.anchor)
        }
    }

    fun jumpToBookmark(bookmark: EbookBookmark) {
        if (state.value.isPdf) {
            val pdfLoc = EbookLocatorUtils.parsePdfLocator(bookmark.locator)
            val ebLoc = EbookLocatorUtils.parseEbookLocator(bookmark.locator)
            val targetPage = pdfLoc?.page ?: ebLoc?.page ?: ebLoc?.spineIndex ?: 0
            mutableState.update {
                it.copy(
                    pdfHighlightLocator = pdfLoc,
                    dialog = null,
                )
            }
            onPdfPageChanged(targetPage, clearHighlight = false)
            return
        }
        val loc = EbookLocatorUtils.parseEbookLocator(bookmark.locator) ?: return
        val jump = EbookJumpRequest(
            id = jumpIdSeq.getAndIncrement(),
            spineIndex = loc.spineIndex,
            charOffset = loc.charOffset,
            elementId = loc.elementId,
            fraction = loc.fraction,
        )
        mutableState.update {
            it.copy(
                currentSpineIndex = loc.spineIndex,
                jumpRequest = jump,
                dialog = null,
                activeSelection = null,
            )
        }
    }

    fun jumpToAnnotation(annotation: EbookAnnotation) {
        if (state.value.isPdf) {
            val pdfLoc = EbookLocatorUtils.parsePdfLocator(annotation.locatorStart)
            if (pdfLoc != null) {
                mutableState.update {
                    it.copy(
                        pdfHighlightLocator = pdfLoc,
                        dialog = null,
                    )
                }
                onPdfPageChanged(pdfLoc.page, clearHighlight = false)
            }
            return
        }
        val loc = EbookLocatorUtils.parseEbookLocator(annotation.locatorStart) ?: return
        val jump = EbookJumpRequest(
            id = jumpIdSeq.getAndIncrement(),
            spineIndex = loc.spineIndex,
            charOffset = loc.charOffset,
            elementId = loc.elementId,
            fraction = loc.fraction,
        )
        mutableState.update {
            it.copy(
                currentSpineIndex = loc.spineIndex,
                jumpRequest = jump,
                dialog = null,
                activeSelection = null,
            )
        }
    }

    fun jumpToSearchHit(chapterIndex: Int, charOffset: Int, matchLen: Int, queryText: String) {
        val doc = state.value.document ?: return
        if (state.value.isPdf) {
            val bytes = pdfBytes
            viewModelScope.launch {
                val loc = if (bytes != null) {
                    withContext(Dispatchers.IO) {
                        PdfParser.findTextLocators(bytes, chapterIndex, queryText).firstOrNull()
                    }
                } else {
                    null
                }
                mutableState.update {
                    it.copy(
                        pdfHighlightLocator = loc,
                        dialog = null,
                    )
                }
                onPdfPageChanged(chapterIndex, clearHighlight = false)
            }
            return
        }
        val target = chapterIndex.coerceIn(0, (doc.chapters.size - 1).coerceAtLeast(0))
        val jump = EbookJumpRequest(
            id = jumpIdSeq.getAndIncrement(),
            spineIndex = target,
            charOffset = charOffset,
            searchLen = matchLen,
        )
        mutableState.update {
            it.copy(
                currentSpineIndex = target,
                jumpRequest = jump,
                dialog = null,
                activeSelection = null,
            )
        }
    }

    fun jumpToOverallFraction(fraction: Double) {
        val clamped = fraction.coerceIn(0.0, 1.0)
        if (state.value.isPdf) {
            val total = state.value.pdfPageCount
            if (total > 0) {
                val targetPage = kotlin.math.round(clamped * (total - 1)).toInt().coerceIn(0, total - 1)
                onPdfPageChanged(targetPage)
            }
            return
        }
        val doc = state.value.document ?: return
        if (doc.chapters.isEmpty()) return
        val weights = chapterWeights.ifEmpty { List(doc.chapters.size) { 1 } }
        val totalW = weights.sum().toDouble().coerceAtLeast(1.0)
        val targetPos = clamped * totalW
        var acc = 0.0
        var targetSpine = 0
        var localFrac = 0.0
        for (i in weights.indices) {
            val w = weights[i].toDouble().coerceAtLeast(1.0)
            if (acc + w >= targetPos || i == weights.lastIndex) {
                targetSpine = i
                localFrac = ((targetPos - acc) / w).coerceIn(0.0, 1.0)
                break
            }
            acc += w
        }
        val jump = EbookJumpRequest(
            id = jumpIdSeq.getAndIncrement(),
            spineIndex = targetSpine,
            fraction = localFrac,
        )
        mutableState.update {
            it.copy(
                currentSpineIndex = targetSpine,
                jumpRequest = jump,
            )
        }
    }

    // Study Tools: Bookmarks

    fun currentCanonicalLocatorJson(): String {
        val s = state.value
        return if (s.isPdf) {
            val page = s.currentPdfPage
            val excerpt = s.document?.chapters?.getOrNull(page)?.plainText?.take(120).orEmpty()
            EbookLocatorUtils.serializePdfLocator(
                PdfLocator(
                    page = page,
                    quote = excerpt,
                ),
            )
        } else {
            EbookLocatorUtils.serializeEbookLocator(
                EbookLocator(
                    spineIndex = s.currentSpineIndex,
                    elementId = s.currentElementId,
                    charOffset = s.currentCharOffset,
                    fraction = s.currentOverallFraction,
                    page = s.currentSubPage,
                    totalPages = s.totalSubPages,
                ),
            )
        }
    }

    fun toggleCurrentBookmark() {
        val s = state.value
        if (s.manga == null || s.chapter == null) return
        val existing = currentMatchingBookmark()
        viewModelScope.launch(Dispatchers.IO) {
            if (existing != null) {
                deleteEbookBookmark.await(s.chapter.id, existing.locator)
            } else {
                val locatorStr = currentCanonicalLocatorJson()
                val label = EbookLocatorUtils.formatLocatorLabel(locatorStr, s.document, s.isPdf)
                val excerpt = if (s.isPdf) {
                    s.document?.chapters?.getOrNull(s.currentPdfPage)?.plainText?.take(140).orEmpty()
                } else {
                    val ch = s.document?.chapters?.getOrNull(s.currentSpineIndex)?.plainText.orEmpty()
                    val start = s.currentCharOffset.coerceIn(0, ch.length)
                    ch.substring(start, (start + 140).coerceAtMost(ch.length)).trim()
                }
                upsertEbookBookmark.await(
                    mangaId = s.manga.id,
                    chapterId = s.chapter.id,
                    locator = locatorStr,
                    label = label,
                    excerpt = excerpt,
                )
            }
        }
    }

    fun addBookmark(label: String, excerpt: String) {
        val s = state.value
        val manga = s.manga ?: return
        val chapter = s.chapter ?: return
        val locatorStr = currentCanonicalLocatorJson()
        val resolvedLabel = label.trim().ifEmpty {
            EbookLocatorUtils.formatLocatorLabel(locatorStr, s.document, s.isPdf)
        }
        viewModelScope.launch(Dispatchers.IO) {
            upsertEbookBookmark.await(
                mangaId = manga.id,
                chapterId = chapter.id,
                locator = locatorStr,
                label = resolvedLabel,
                excerpt = excerpt.trim(),
            )
        }
    }

    fun deleteBookmark(bookmark: EbookBookmark) {
        viewModelScope.launch(Dispatchers.IO) {
            deleteEbookBookmark.await(bookmark.chapterId, bookmark.locator)
        }
    }

    fun currentMatchingBookmark(): EbookBookmark? {
        val s = state.value
        return if (s.isPdf) {
            s.bookmarks.firstOrNull { bm ->
                !bm.isDeleted && EbookLocatorUtils.parsePdfLocator(bm.locator)?.page == s.currentPdfPage
            }
        } else {
            s.bookmarks.firstOrNull { bm ->
                if (bm.isDeleted) return@firstOrNull false
                val loc = EbookLocatorUtils.parseEbookLocator(bm.locator) ?: return@firstOrNull false
                loc.spineIndex == s.currentSpineIndex &&
                    kotlin.math.abs(loc.charOffset - s.currentCharOffset) <= 32
            }
        }
    }

    // Study Tools: Highlights & Notes

    fun onTextSelected(selection: EbookSelection) {
        mutableState.update { it.copy(activeSelection = selection) }
    }

    fun onSelectionCleared() {
        mutableState.update { it.copy(activeSelection = null) }
    }

    fun onPdfTextSelected(locator: PdfLocator) {
        mutableState.update { it.copy(activePdfSelection = locator) }
    }

    fun clearPdfSelection() {
        mutableState.update { it.copy(activePdfSelection = null) }
    }

    fun createHighlightFromSelection(color: String, note: String = "") {
        val s = state.value
        val manga = s.manga ?: return
        val chapter = s.chapter ?: return
        val now = Clock.System.now()

        val sel = s.activeSelection
        if (sel != null) {
            val startLoc = EbookLocatorUtils.serializeEbookLocator(
                EbookLocator(
                    spineIndex = sel.spineIndex,
                    charOffset = sel.startOffset,
                    fraction = s.currentOverallFraction,
                ),
            )
            val endLoc = EbookLocatorUtils.serializeEbookLocator(
                EbookLocator(
                    spineIndex = sel.spineIndex,
                    charOffset = sel.endOffset,
                    fraction = s.currentOverallFraction,
                ),
            )
            val ann = EbookAnnotation(
                syncUuid = UUID.randomUUID().toString(),
                mangaId = manga.id,
                chapterId = chapter.id,
                locatorStart = startLoc,
                locatorEnd = endLoc,
                selectedText = sel.text,
                note = note.trim(),
                color = color,
                createdAt = now,
                modifiedAt = now,
            )
            mutableState.update { it.copy(activeSelection = null, dialog = null) }
            viewModelScope.launch(Dispatchers.IO) {
                upsertEbookAnnotation.await(ann)
            }
            return
        }

        val pdfSel = s.activePdfSelection ?: return
        val pdfLocJson = EbookLocatorUtils.serializePdfLocator(pdfSel)
        val ann = EbookAnnotation(
            syncUuid = UUID.randomUUID().toString(),
            mangaId = manga.id,
            chapterId = chapter.id,
            locatorStart = pdfLocJson,
            locatorEnd = pdfLocJson,
            selectedText = pdfSel.quote,
            note = note.trim(),
            color = color,
            createdAt = now,
            modifiedAt = now,
        )
        mutableState.update { it.copy(activePdfSelection = null, dialog = null) }
        viewModelScope.launch(Dispatchers.IO) {
            upsertEbookAnnotation.await(ann)
        }
    }

    fun updateAnnotation(annotation: EbookAnnotation, color: String, note: String) {
        val updated = annotation.copy(
            color = color,
            note = note.trim(),
            modifiedAt = Clock.System.now(),
        )
        viewModelScope.launch(Dispatchers.IO) {
            upsertEbookAnnotation.await(updated)
        }
    }

    fun deleteAnnotation(annotation: EbookAnnotation) {
        viewModelScope.launch(Dispatchers.IO) {
            deleteEbookAnnotation.await(annotation.syncUuid)
        }
    }

    fun onAnnotationClicked(syncUuid: String) {
        val ann = state.value.annotations.firstOrNull { it.syncUuid == syncUuid && !it.isDeleted } ?: return
        mutableState.update { it.copy(dialog = EbookDialog.AnnotationEditor(existing = ann)) }
    }

    // Search

    fun updateSearchQuery(query: String) {
        val doc = state.value.document
        val hits = if (doc != null && query.trim().length >= 2) {
            EbookSearcher.search(doc, query)
        } else {
            emptyList()
        }
        mutableState.update { it.copy(searchQuery = query, searchHits = hits) }
    }

    // HUD & Dialogs

    fun toggleMenu() {
        mutableState.update { it.copy(menuVisible = !it.menuVisible) }
    }

    fun setMenuVisible(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    fun openDialog(dialog: EbookDialog) {
        mutableState.update { it.copy(dialog = dialog) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun openNewNoteForCurrentSelection() {
        val s = state.value
        val text = s.activeSelection?.text ?: s.activePdfSelection?.quote ?: return
        mutableState.update {
            it.copy(
                dialog = EbookDialog.AnnotationEditor(
                    existing = null,
                    pendingSelectedText = text,
                ),
            )
        }
    }

    // Typography & Layout Preferences

    fun setFontFamily(family: ReaderPreferences.EbookFontFamily) = readerPreferences.ebookFontFamily.set(family)

    fun setFontSize(size: Int) = readerPreferences.ebookFontSize.set(
        size.coerceIn(ReaderPreferences.EBOOK_FONT_SIZE_MIN, ReaderPreferences.EBOOK_FONT_SIZE_MAX),
    )

    fun setLineHeight(height: Float) {
        val rounded = (kotlin.math.round(height * 10f) / 10f)
            .coerceIn(ReaderPreferences.EBOOK_LINE_HEIGHT_MIN, ReaderPreferences.EBOOK_LINE_HEIGHT_MAX)
        readerPreferences.ebookLineHeight.set(rounded)
    }

    fun setMargin(margin: Int) = readerPreferences.ebookMargin.set(
        margin.coerceIn(ReaderPreferences.EBOOK_MARGIN_MIN, ReaderPreferences.EBOOK_MARGIN_MAX),
    )

    fun setTextAlign(align: ReaderPreferences.EbookTextAlign) = readerPreferences.ebookTextAlign.set(align)

    fun setReaderTheme(theme: ReaderPreferences.EbookTheme) = readerPreferences.ebookTheme.set(theme)

    fun setPaginated(paginated: Boolean) = readerPreferences.ebookPaginated.set(paginated)

    // Progress & History Persistence

    private fun scheduleProgressSave() {
        progressSaveJob?.cancel()
        progressSaveJob = viewModelScope.launch {
            delay(600)
            persistProgressAndHistory(recordHistory = false)
        }
    }

    fun saveProgressAndHistoryNow() {
        progressSaveJob?.cancel()
        appScope.launch(Dispatchers.IO + NonCancellable) {
            persistProgressAndHistory(recordHistory = true)
        }
    }

    private suspend fun persistProgressAndHistory(recordHistory: Boolean) {
        val s = state.value
        val ch = s.chapter ?: return
        if (s.isLoading || s.error != null) return

        val lastPageRead: Int
        val read: Boolean
        val locatorObj = if (s.isPdf) {
            lastPageRead = s.currentPdfPage
            read = s.pdfPageCount > 0 && s.currentPdfPage >= s.pdfPageCount - 1
            EbookLocatorUtils.toJsonObject(
                EbookLocator(
                    spineIndex = s.currentPdfPage,
                    charOffset = 0,
                    fraction = s.currentOverallFraction,
                    page = s.currentPdfPage,
                    totalPages = s.pdfPageCount,
                ),
            )
        } else {
            val permille = EbookLocatorUtils.toPermille(s.currentOverallFraction)
            lastPageRead = permille
            val lastSpine = (s.document?.chapters?.size ?: 1) - 1
            read = (s.currentSpineIndex >= lastSpine && s.currentChapterFraction >= 0.98) || permille >= 9950
            EbookLocatorUtils.toJsonObject(
                EbookLocator(
                    spineIndex = s.currentSpineIndex,
                    elementId = s.currentElementId,
                    charOffset = s.currentCharOffset,
                    fraction = s.currentOverallFraction,
                    page = s.currentSubPage,
                    totalPages = s.totalSubPages,
                ),
            )
        }

        runCatching {
            ebookProgressRepository.updateChapterProgress(
                chapterId = ch.id,
                read = read,
                lastPageRead = lastPageRead,
                locator = locatorObj,
            )
        }.onFailure {
            logcat(LogPriority.ERROR, it) { "Failed to persist ebook progress" }
        }

        if (recordHistory && !incognitoMode) {
            val endTime = Clock.System.now()
            val duration = readStartTime?.let { (endTime - it).inWholeMilliseconds.coerceAtLeast(0L) } ?: 0L
            readStartTime = endTime
            runCatching {
                upsertHistory.await(HistoryUpdate(ch.id, endTime, duration))
            }.onFailure {
                logcat(LogPriority.ERROR, it) { "Failed to upsert ebook reading history" }
            }
        }
    }

    override fun onCleared() {
        saveProgressAndHistoryNow()
        pdfPageCache.evictAll()
        pdfRenderer?.close()
        pdfRenderer = null
        resolvedBook?.close()
        resolvedBook = null
        super.onCleared()
    }

    sealed interface EbookDialog {
        data object Settings : EbookDialog
        data class StudySheet(val initialTab: StudyTab = StudyTab.TOC) : EbookDialog
        data object Search : EbookDialog
        data class AnnotationEditor(
            val existing: EbookAnnotation?,
            val pendingSelectedText: String = "",
        ) : EbookDialog
    }

    enum class StudyTab {
        TOC,
        BOOKMARKS,
        ANNOTATIONS,
    }

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val error: String? = null,
        val manga: Manga? = null,
        val chapter: Chapter? = null,
        val document: EbookDocument? = null,
        val isPdf: Boolean = false,
        val pdfPageCount: Int = 0,
        val currentPdfPage: Int = 0,
        val pdfHighlightLocator: PdfLocator? = null,
        val currentSpineIndex: Int = 0,
        val currentElementId: String? = null,
        val currentCharOffset: Int = 0,
        val currentChapterFraction: Double = 0.0,
        val currentOverallFraction: Double = 0.0,
        val currentSubPage: Int = 0,
        val totalSubPages: Int = 1,
        val jumpRequest: EbookJumpRequest? = null,
        val bookmarks: List<EbookBookmark> = emptyList(),
        val annotations: List<EbookAnnotation> = emptyList(),
        val searchQuery: String = "",
        val searchHits: List<ChapterSearchHit> = emptyList(),
        val menuVisible: Boolean = false,
        val activeSelection: EbookSelection? = null,
        val activePdfSelection: PdfLocator? = null,
        val dialog: EbookDialog? = null,
    )

    companion object {
        const val EXTRA_MANGA_ID = "manga"
        const val EXTRA_CHAPTER_ID = "chapter"
        const val EXTRA_INITIAL_LOCATOR = "ebook_initial_locator"
    }
}
