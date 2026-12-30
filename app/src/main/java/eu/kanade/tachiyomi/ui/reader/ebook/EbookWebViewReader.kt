package eu.kanade.tachiyomi.ui.reader.ebook

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import mihon.core.ebook.EbookDocument
import tachiyomi.domain.ebook.model.EbookAnnotation
import java.io.ByteArrayInputStream

data class EbookSelection(
    val spineIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val text: String,
    val topPx: Float,
    val bottomPx: Float,
)

data class EbookJumpRequest(
    val id: Long,
    val spineIndex: Int,
    val charOffset: Int? = null,
    val elementId: String? = null,
    val fraction: Double? = null,
    val jumpEnd: Boolean = false,
    val searchLen: Int = 0,
)

class EbookWebViewController {
    internal var webView: WebView? = null

    fun turnPage(delta: Int) {
        webView?.evaluateJavascript("window.__tmTurnPage && window.__tmTurnPage($delta);", null)
    }

    fun jumpToLocator(
        charOffset: Int = -1,
        elementId: String? = null,
        fraction: Double = -1.0,
        jumpEnd: Boolean = false,
        searchLen: Int = 0,
    ) {
        val safeId = elementId?.let { "'${it.replace("\\", "\\\\").replace("'", "\\'")}'" } ?: "null"
        webView?.evaluateJavascript(
            "window.__tmJumpToLocator && window.__tmJumpToLocator($charOffset, $safeId, $fraction, $jumpEnd, $searchLen);",
            null,
        )
    }

    fun clearSelection() {
        webView?.evaluateJavascript("window.__tmClearSelection && window.__tmClearSelection();", null)
    }
}

class EbookJsBridge(
    private val mainHandler: Handler,
    private val onProgress: (
        spineIndex: Int,
        elementId: String?,
        charOffset: Int,
        fraction: Double,
        page: Int,
        totalPages: Int,
    ) -> Unit,
    private val onBoundaryTurn: (delta: Int) -> Unit,
    private val onToggleHud: () -> Unit,
    private val onTextSelected: (EbookSelection) -> Unit,
    private val onSelectionCleared: () -> Unit,
    private val onAnnotationClicked: (syncUuid: String) -> Unit,
    private val onNavigateSpine: (spineIndex: Int, fragment: String?) -> Unit,
) {
    @JavascriptInterface
    fun onProgress(
        spineIndex: Int,
        elementId: String?,
        charOffset: Int,
        fraction: Double,
        page: Int,
        totalPages: Int,
    ) {
        mainHandler.post {
            onProgress.invoke(
                spineIndex,
                elementId?.takeIf { it.isNotBlank() },
                charOffset,
                fraction,
                page,
                totalPages,
            )
        }
    }

    @JavascriptInterface
    fun onBoundaryTurn(delta: Int) {
        mainHandler.post { onBoundaryTurn.invoke(delta) }
    }

    @JavascriptInterface
    fun onToggleHud() {
        mainHandler.post { onToggleHud.invoke() }
    }

    @JavascriptInterface
    fun onTextSelected(
        spineIndex: Int,
        startOffset: Int,
        endOffset: Int,
        text: String,
        topPx: Float,
        bottomPx: Float,
    ) {
        mainHandler.post {
            onTextSelected.invoke(
                EbookSelection(
                    spineIndex = spineIndex,
                    startOffset = startOffset,
                    endOffset = endOffset,
                    text = text,
                    topPx = topPx,
                    bottomPx = bottomPx,
                ),
            )
        }
    }

    @JavascriptInterface
    fun onSelectionCleared() {
        mainHandler.post { onSelectionCleared.invoke() }
    }

    @JavascriptInterface
    fun onAnnotationClicked(syncUuid: String) {
        mainHandler.post { onAnnotationClicked.invoke(syncUuid) }
    }

    @JavascriptInterface
    fun onNavigateSpine(spineIndex: Int, fragment: String?) {
        mainHandler.post { onNavigateSpine.invoke(spineIndex, fragment?.takeIf { it.isNotBlank() }) }
    }
}

private class EbookWebView(context: Context) : WebView(context) {
    override fun startActionMode(callback: ActionMode.Callback, type: Int): ActionMode? {
        // Keep selection handles draggable while hiding the overlapping native floating toolbar,
        // because our Compose highlight/note pill replaces it cleanly.
        val wrapped = object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.clear()
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.clear()
                return false
            }

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = false

            override fun onDestroyActionMode(mode: ActionMode) {
                callback.onDestroyActionMode(mode)
            }
        }
        return super.startActionMode(wrapped, type)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EbookWebViewReader(
    document: EbookDocument,
    spineIndex: Int,
    jumpRequest: EbookJumpRequest?,
    annotations: List<EbookAnnotation>,
    fontFamily: ReaderPreferences.EbookFontFamily,
    fontSize: Int,
    lineHeight: Float,
    margin: Int,
    textAlign: ReaderPreferences.EbookTextAlign,
    theme: ReaderPreferences.EbookTheme,
    paginated: Boolean,
    controller: EbookWebViewController,
    onProgress: (
        spineIndex: Int,
        elementId: String?,
        charOffset: Int,
        fraction: Double,
        page: Int,
        totalPages: Int,
    ) -> Unit,
    onBoundaryTurn: (delta: Int) -> Unit,
    onToggleHud: () -> Unit,
    onTextSelected: (EbookSelection) -> Unit,
    onSelectionCleared: () -> Unit,
    onAnnotationClicked: (syncUuid: String) -> Unit,
    onNavigateSpine: (spineIndex: Int, fragment: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestDocument by rememberUpdatedState(document)
    val latestAnnotations by rememberUpdatedState(annotations)
    val latestSpine by rememberUpdatedState(spineIndex)
    val latestJumpRequest by rememberUpdatedState(jumpRequest)
    val latestFontFamily by rememberUpdatedState(fontFamily)
    val latestFontSize by rememberUpdatedState(fontSize)
    val latestLineHeight by rememberUpdatedState(lineHeight)
    val latestMargin by rememberUpdatedState(margin)
    val latestTextAlign by rememberUpdatedState(textAlign)
    val latestTheme by rememberUpdatedState(theme)
    val latestPaginated by rememberUpdatedState(paginated)
    val latestOnProgress by rememberUpdatedState(onProgress)
    val latestOnBoundaryTurn by rememberUpdatedState(onBoundaryTurn)
    val latestOnToggleHud by rememberUpdatedState(onToggleHud)
    val latestOnTextSelected by rememberUpdatedState(onTextSelected)
    val latestOnSelectionCleared by rememberUpdatedState(onSelectionCleared)
    val latestOnAnnotationClicked by rememberUpdatedState(onAnnotationClicked)
    val latestOnNavigateSpine by rememberUpdatedState(onNavigateSpine)

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var loadedSpine by remember { mutableStateOf<Int?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var consumedJumpId by remember { mutableStateOf<Long?>(null) }

    val styleJson = remember(fontFamily, fontSize, lineHeight, margin, textAlign, theme, paginated) {
        EbookWebViewHtml.buildStyleJson(
            fontFamily = fontFamily,
            fontSize = fontSize,
            lineHeight = lineHeight,
            margin = margin,
            textAlign = textAlign,
            theme = theme,
            paginated = paginated,
        )
    }

    val annotationsJson = remember(annotations, spineIndex) {
        EbookWebViewHtml.serializeAnnotationsForChapter(annotations, spineIndex)
    }

    // Apply live style changes without reloading the HTML page.
    LaunchedEffect(styleJson, webViewRef, loadedSpine) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (loadedSpine == spineIndex) {
            wv.evaluateJavascript("window.__tmApplyStyle && window.__tmApplyStyle($styleJson);", null)
        }
    }

    // Apply live annotation highlights without reloading the HTML page.
    LaunchedEffect(annotationsJson, webViewRef, loadedSpine) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (loadedSpine == spineIndex) {
            wv.evaluateJavascript("window.__tmApplyAnnotations && window.__tmApplyAnnotations($annotationsJson);", null)
        }
    }

    // Apply same-chapter jump requests immediately when the page is already loaded.
    LaunchedEffect(jumpRequest, loadedSpine, webViewRef) {
        val req = jumpRequest ?: return@LaunchedEffect
        if (consumedJumpId == req.id) return@LaunchedEffect
        if (loadedSpine == spineIndex && req.spineIndex == spineIndex && webViewRef != null) {
            consumedJumpId = req.id
            controller.jumpToLocator(
                charOffset = req.charOffset ?: -1,
                elementId = req.elementId,
                fraction = req.fraction ?: -1.0,
                jumpEnd = req.jumpEnd,
                searchLen = req.searchLen,
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            controller.webView = null
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("TachiEbook")
                destroy()
            }
            webViewRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            val bridge = EbookJsBridge(
                mainHandler = mainHandler,
                onProgress = { s, el, off, frac, page, total ->
                    latestOnProgress(s, el, off, frac, page, total)
                },
                onBoundaryTurn = { delta -> latestOnBoundaryTurn(delta) },
                onToggleHud = { latestOnToggleHud() },
                onTextSelected = { sel -> latestOnTextSelected(sel) },
                onSelectionCleared = { latestOnSelectionCleared() },
                onAnnotationClicked = { id -> latestOnAnnotationClicked(id) },
                onNavigateSpine = { s, frag -> latestOnNavigateSpine(s, frag) },
            )
            EbookWebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(Color.parseColor(theme.backgroundHex))
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                    blockNetworkLoads = true
                    blockNetworkImage = false
                    loadsImagesAutomatically = true
                    domStorageEnabled = false
                    databaseEnabled = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    setSupportZoom(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                }
                addJavascriptInterface(bridge, "TachiEbook")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView,
                        request: WebResourceRequest,
                    ): WebResourceResponse {
                        val url = request.url
                        val headers = mapOf(
                            "Content-Security-Policy" to EbookWebViewHtml.CSP_HEADER,
                            "X-Content-Type-Options" to "nosniff",
                        )
                        if (!url.scheme.equals("https", ignoreCase = true) ||
                            !url.host.equals(EbookWebViewHtml.VIRTUAL_HOST, ignoreCase = true)
                        ) {
                            return WebResourceResponse(
                                "text/plain",
                                "utf-8",
                                403,
                                "Forbidden",
                                headers,
                                ByteArrayInputStream(ByteArray(0)),
                            )
                        }

                        val path = url.encodedPath.orEmpty()
                        if (path.startsWith("/chapter/")) {
                            val idx = path.removePrefix("/chapter/").removeSuffix(".html").toIntOrNull()
                            val chapter = idx?.let { latestDocument.chapters.getOrNull(it) }
                                ?: return WebResourceResponse(
                                    "text/plain",
                                    "utf-8",
                                    404,
                                    "Not Found",
                                    headers,
                                    ByteArrayInputStream(ByteArray(0)),
                                )
                            val annJson = EbookWebViewHtml.serializeAnnotationsForChapter(
                                latestAnnotations,
                                chapter.index,
                            )
                            val req = latestJumpRequest?.takeIf { it.spineIndex == chapter.index }
                            val html = EbookWebViewHtml.buildChapterDocumentHtml(
                                chapter = chapter,
                                fontFamily = latestFontFamily,
                                fontSize = latestFontSize,
                                lineHeight = latestLineHeight,
                                margin = latestMargin,
                                textAlign = latestTextAlign,
                                theme = latestTheme,
                                paginated = latestPaginated,
                                initialCharOffset = req?.charOffset,
                                initialElementId = req?.elementId,
                                initialFraction = req?.fraction,
                                initialJumpEnd = req?.jumpEnd == true,
                                annotationsJson = annJson,
                            )
                            return WebResourceResponse(
                                "text/html",
                                "utf-8",
                                200,
                                "OK",
                                headers,
                                ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
                            )
                        }

                        if (path.startsWith("/res/")) {
                            val res = EbookWebViewHtml.resolveResource(latestDocument, path)
                            if (res != null) {
                                return WebResourceResponse(
                                    res.mimeType,
                                    null,
                                    200,
                                    "OK",
                                    headers,
                                    ByteArrayInputStream(res.bytes),
                                )
                            }
                        }

                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            404,
                            "Not Found",
                            headers,
                            ByteArrayInputStream(ByteArray(0)),
                        )
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView,
                        request: WebResourceRequest,
                    ): Boolean {
                        val uri: Uri = request.url
                        val fragment = uri.fragment
                        if (fragment != null && fragment.startsWith("spine-")) {
                            val parts = fragment.removePrefix("spine-").split(':', limit = 2)
                            val sIdx = parts[0].toIntOrNull()
                            val frag = parts.getOrNull(1)
                            if (sIdx != null) {
                                latestOnNavigateSpine(sIdx, frag)
                            }
                        }
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        loadedSpine = latestSpine
                        val req = latestJumpRequest?.takeIf { it.spineIndex == latestSpine }
                        if (req != null) {
                            consumedJumpId = req.id
                            if (req.searchLen > 0 && req.charOffset != null && req.charOffset >= 0) {
                                view.evaluateJavascript(
                                    "window.__tmJumpToLocator && window.__tmJumpToLocator(${req.charOffset}, null, -1, false, ${req.searchLen});",
                                    null,
                                )
                            }
                        }
                    }
                }
                controller.webView = this
                webViewRef = this
                loadUrl(EbookWebViewHtml.chapterUrl(spineIndex))
            }
        },
        update = { wv ->
            wv.setBackgroundColor(Color.parseColor(theme.backgroundHex))
            controller.webView = wv
            if (loadedSpine != spineIndex && wv.url != EbookWebViewHtml.chapterUrl(spineIndex)) {
                loadedSpine = null
                wv.loadUrl(EbookWebViewHtml.chapterUrl(spineIndex))
            }
        },
    )
}
