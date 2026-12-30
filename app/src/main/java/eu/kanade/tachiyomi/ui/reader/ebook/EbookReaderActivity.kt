package eu.kanade.tachiyomi.ui.reader.ebook

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import eu.kanade.presentation.reader.ebook.EbookAnnotationEditorDialog
import eu.kanade.presentation.reader.ebook.EbookReaderHud
import eu.kanade.presentation.reader.ebook.EbookSearchSheet
import eu.kanade.presentation.reader.ebook.EbookStudySheet
import eu.kanade.presentation.reader.ebook.EbookTypographySheet
import eu.kanade.presentation.reader.ebook.PdfReaderView
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import android.view.KeyEvent as AndroidKeyEvent

open class EbookReaderActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }
    val viewModel by viewModels<EbookReaderViewModel> { graph.viewModelFactory }

    private val readerPreferences by lazy { graph.readerPreferences }
    private val basePreferences by lazy { graph.basePreferences }
    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }
    private val webViewController = EbookWebViewController()

    override fun onCreate(savedInstanceState: Bundle?) {
        registerSecureActivity(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                R.anim.shared_axis_x_push_enter,
                R.anim.shared_axis_x_push_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_push_enter, R.anim.shared_axis_x_push_exit)
        }

        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        if (!viewModel.hasValidArgs) {
            finish()
            return
        }

        NotificationReceiver.dismissNotification(
            this,
            viewModel.mangaId.hashCode(),
            Notifications.ID_NEW_CHAPTERS,
        )

        basePreferences.incognitoMode.changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        setComposeContent {
            val state by viewModel.state.collectAsState()
            val fontFamily by viewModel.fontFamily.collectAsState()
            val fontSize by viewModel.fontSize.collectAsState()
            val lineHeight by viewModel.lineHeight.collectAsState()
            val margin by viewModel.margin.collectAsState()
            val textAlign by viewModel.textAlign.collectAsState()
            val readerTheme by viewModel.readerTheme.collectAsState()
            val paginated by viewModel.paginated.collectAsState()

            val fullscreen by readerPreferences.fullscreen.collectAsState()
            val keepScreenOn by readerPreferences.keepScreenOn.collectAsState()
            val showPageNumber by readerPreferences.showPageNumber.collectAsState()

            LaunchedEffect(state.menuVisible, fullscreen) {
                updateSystemBars(state.menuVisible, fullscreen)
            }

            val bgColor = remember(readerTheme) {
                Color(android.graphics.Color.parseColor(readerTheme.backgroundHex))
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bgColor)
                    .then(if (keepScreenOn) Modifier.keepScreenOn() else Modifier),
            ) {
                when {
                    state.isLoading -> {
                        LoadingScreen()
                    }
                    state.error != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = state.error.orEmpty(),
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onBackground,
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(onClick = { finish() }) {
                                Text("Close")
                            }
                        }
                    }
                    state.document != null -> {
                        val doc = state.document!!
                        if (state.isPdf) {
                            PdfReaderView(
                                pageIndex = state.currentPdfPage,
                                pageCount = state.pdfPageCount,
                                theme = readerTheme,
                                annotations = state.annotations,
                                highlightLocator = state.pdfHighlightLocator,
                                activePdfSelection = state.activePdfSelection,
                                renderPage = viewModel::renderPdfPage,
                                getPageWordLayout = viewModel::getPdfPageWordLayout,
                                onPageChange = { viewModel.onPdfPageChanged(it) },
                                onToggleHud = { viewModel.toggleMenu() },
                                onPdfTextSelected = viewModel::onPdfTextSelected,
                                onClearPdfSelection = viewModel::clearPdfSelection,
                                onAnnotationClicked = { ann ->
                                    viewModel.openDialog(
                                        EbookReaderViewModel.EbookDialog.AnnotationEditor(existing = ann),
                                    )
                                },
                            )
                        } else {
                            EbookWebViewReader(
                                document = doc,
                                spineIndex = state.currentSpineIndex,
                                jumpRequest = state.jumpRequest,
                                annotations = state.annotations,
                                fontFamily = fontFamily,
                                fontSize = fontSize,
                                lineHeight = lineHeight,
                                margin = margin,
                                textAlign = textAlign,
                                theme = readerTheme,
                                paginated = paginated,
                                controller = webViewController,
                                onProgress = viewModel::onWebViewProgress,
                                onBoundaryTurn = viewModel::onBoundaryTurn,
                                onToggleHud = viewModel::toggleMenu,
                                onTextSelected = viewModel::onTextSelected,
                                onSelectionCleared = viewModel::onSelectionCleared,
                                onAnnotationClicked = viewModel::onAnnotationClicked,
                                onNavigateSpine = { sIdx, frag -> viewModel.navigateToSpine(sIdx, frag) },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }

                        val isBookmarkedHere = remember(
                            state.bookmarks,
                            state.currentSpineIndex,
                            state.currentCharOffset,
                            state.currentPdfPage,
                            state.isPdf,
                        ) {
                            viewModel.currentMatchingBookmark() != null
                        }

                        EbookReaderHud(
                            state = state,
                            isBookmarkedHere = isBookmarkedHere,
                            showPageNumber = showPageNumber,
                            onNavigateUp = { finish() },
                            onOpenSearch = {
                                viewModel.openDialog(EbookReaderViewModel.EbookDialog.Search)
                            },
                            onToggleBookmark = { viewModel.toggleCurrentBookmark() },
                            onOpenStudySheet = { tab ->
                                viewModel.openDialog(EbookReaderViewModel.EbookDialog.StudySheet(tab))
                            },
                            onOpenTypography = {
                                viewModel.openDialog(EbookReaderViewModel.EbookDialog.Settings)
                            },
                            onScrubFraction = { frac -> viewModel.jumpToOverallFraction(frac) },
                            onPrevChapterOrPage = {
                                if (state.isPdf) {
                                    viewModel.onPdfPageChanged(state.currentPdfPage - 1)
                                } else {
                                    viewModel.navigateToSpine(state.currentSpineIndex - 1)
                                }
                            },
                            onNextChapterOrPage = {
                                if (state.isPdf) {
                                    viewModel.onPdfPageChanged(state.currentPdfPage + 1)
                                } else {
                                    viewModel.navigateToSpine(state.currentSpineIndex + 1)
                                }
                            },
                            onHighlightColor = { color ->
                                viewModel.createHighlightFromSelection(color)
                                webViewController.clearSelection()
                            },
                            onAddNoteForSelection = {
                                viewModel.openNewNoteForCurrentSelection()
                            },
                            onCopySelection = {
                                val text = state.activeSelection?.text ?: state.activePdfSelection?.quote
                                if (!text.isNullOrBlank()) {
                                    copyToClipboard("selection", text)
                                }
                                webViewController.clearSelection()
                                viewModel.onSelectionCleared()
                                viewModel.clearPdfSelection()
                            },
                            onClearSelection = {
                                webViewController.clearSelection()
                                viewModel.onSelectionCleared()
                                viewModel.clearPdfSelection()
                            },
                        )

                        when (val dialog = state.dialog) {
                            EbookReaderViewModel.EbookDialog.Settings -> {
                                EbookTypographySheet(
                                    isPdf = state.isPdf,
                                    fontFamily = fontFamily,
                                    fontSize = fontSize,
                                    lineHeight = lineHeight,
                                    margin = margin,
                                    textAlign = textAlign,
                                    readerTheme = readerTheme,
                                    paginated = paginated,
                                    onFontFamilyChange = viewModel::setFontFamily,
                                    onFontSizeChange = viewModel::setFontSize,
                                    onLineHeightChange = viewModel::setLineHeight,
                                    onMarginChange = viewModel::setMargin,
                                    onTextAlignChange = viewModel::setTextAlign,
                                    onThemeChange = viewModel::setReaderTheme,
                                    onPaginatedChange = viewModel::setPaginated,
                                    onDismiss = viewModel::closeDialog,
                                )
                            }
                            is EbookReaderViewModel.EbookDialog.StudySheet -> {
                                EbookStudySheet(
                                    initialTab = dialog.initialTab,
                                    document = doc,
                                    isPdf = state.isPdf,
                                    currentSpineOrPage = if (state.isPdf) {
                                        state.currentPdfPage
                                    } else {
                                        state.currentSpineIndex
                                    },
                                    bookmarks = state.bookmarks,
                                    annotations = state.annotations,
                                    onTocClick = { entry -> viewModel.jumpToTocEntry(entry) },
                                    onAddBookmark = { label -> viewModel.addBookmark(label, "") },
                                    onBookmarkClick = { bm -> viewModel.jumpToBookmark(bm) },
                                    onDeleteBookmark = { bm -> viewModel.deleteBookmark(bm) },
                                    onAnnotationClick = { ann -> viewModel.jumpToAnnotation(ann) },
                                    onEditAnnotation = { ann ->
                                        viewModel.openDialog(
                                            EbookReaderViewModel.EbookDialog.AnnotationEditor(existing = ann),
                                        )
                                    },
                                    onDeleteAnnotation = { ann -> viewModel.deleteAnnotation(ann) },
                                    onDismiss = viewModel::closeDialog,
                                )
                            }
                            EbookReaderViewModel.EbookDialog.Search -> {
                                EbookSearchSheet(
                                    query = state.searchQuery,
                                    hits = state.searchHits,
                                    onQueryChange = viewModel::updateSearchQuery,
                                    onHitClick = { chIdx, offset, len ->
                                        viewModel.jumpToSearchHit(chIdx, offset, len, state.searchQuery)
                                    },
                                    onDismiss = viewModel::closeDialog,
                                )
                            }
                            is EbookReaderViewModel.EbookDialog.AnnotationEditor -> {
                                EbookAnnotationEditorDialog(
                                    existing = dialog.existing,
                                    pendingSelectedText = dialog.pendingSelectedText,
                                    onSave = { color, note ->
                                        if (dialog.existing != null) {
                                            viewModel.updateAnnotation(dialog.existing, color, note)
                                            viewModel.closeDialog()
                                        } else {
                                            viewModel.createHighlightFromSelection(color, note)
                                            webViewController.clearSelection()
                                        }
                                    },
                                    onDelete = dialog.existing?.let { existing ->
                                        {
                                            viewModel.deleteAnnotation(existing)
                                            viewModel.closeDialog()
                                        }
                                    },
                                    onDismiss = viewModel::closeDialog,
                                )
                            }
                            null -> {}
                        }
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        viewModel.saveProgressAndHistoryNow()
    }

    override fun dispatchKeyEvent(event: AndroidKeyEvent): Boolean {
        val state = viewModel.state.value
        val volumeKeysEnabled = readerPreferences.readWithVolumeKeys.get()
        val volumeInverted = readerPreferences.readWithVolumeKeysInverted.get()
        if (event.action == AndroidKeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                AndroidKeyEvent.KEYCODE_VOLUME_UP -> if (volumeKeysEnabled) {
                    turnPage(if (volumeInverted) 1 else -1)
                    return true
                }
                AndroidKeyEvent.KEYCODE_VOLUME_DOWN -> if (volumeKeysEnabled) {
                    turnPage(if (volumeInverted) -1 else 1)
                    return true
                }
                AndroidKeyEvent.KEYCODE_DPAD_LEFT, AndroidKeyEvent.KEYCODE_PAGE_UP -> {
                    turnPage(-1)
                    return true
                }
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                AndroidKeyEvent.KEYCODE_PAGE_DOWN,
                AndroidKeyEvent.KEYCODE_SPACE,
                -> {
                    turnPage(1)
                    return true
                }
            }
        } else if (event.action == AndroidKeyEvent.ACTION_UP && volumeKeysEnabled &&
            (event.keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP || event.keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN)
        ) {
            return true
        }
        return if (state.dialog == null) super.dispatchKeyEvent(event) else super.dispatchKeyEvent(event)
    }

    private fun turnPage(delta: Int) {
        val state = viewModel.state.value
        if (state.isPdf) {
            viewModel.onPdfPageChanged(state.currentPdfPage + delta)
        } else {
            webViewController.turnPage(delta)
        }
    }

    private fun updateSystemBars(menuVisible: Boolean, fullscreen: Boolean) {
        if (!fullscreen || menuVisible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun finish() {
        viewModel.saveProgressAndHistoryNow()
        super.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                R.anim.shared_axis_x_pop_enter,
                R.anim.shared_axis_x_pop_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_pop_enter, R.anim.shared_axis_x_pop_exit)
        }
    }

    companion object {
        fun newIntent(
            context: Context,
            mangaId: Long,
            chapterId: Long,
            initialLocatorJson: String? = null,
        ): Intent {
            return Intent(context, EbookReaderActivity::class.java).apply {
                putExtra(EbookReaderViewModel.EXTRA_MANGA_ID, mangaId)
                putExtra(EbookReaderViewModel.EXTRA_CHAPTER_ID, chapterId)
                if (!initialLocatorJson.isNullOrBlank()) {
                    putExtra(EbookReaderViewModel.EXTRA_INITIAL_LOCATOR, initialLocatorJson)
                }
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }
}
