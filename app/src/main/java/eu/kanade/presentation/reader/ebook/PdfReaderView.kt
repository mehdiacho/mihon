package eu.kanade.presentation.reader.ebook

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.ebook.EbookLocatorUtils
import eu.kanade.tachiyomi.ui.reader.ebook.EbookPdfTextHelper
import eu.kanade.tachiyomi.ui.reader.ebook.PdfPageTextLayout
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.launch
import mihon.core.ebook.PdfLocator
import mihon.core.ebook.PdfPageRenderer
import mihon.core.ebook.PdfRect
import tachiyomi.domain.ebook.model.EbookAnnotation
import kotlin.math.roundToInt

@Composable
fun PdfReaderView(
    pageIndex: Int,
    pageCount: Int,
    theme: ReaderPreferences.EbookTheme,
    annotations: List<EbookAnnotation>,
    highlightLocator: PdfLocator?,
    activePdfSelection: PdfLocator?,
    renderPage: suspend (pageIndex: Int, targetWidthPx: Int) -> Bitmap?,
    getPageWordLayout: suspend (pageIndex: Int) -> PdfPageTextLayout?,
    onPageChange: (Int) -> Unit,
    onToggleHud: () -> Unit,
    onPdfTextSelected: (PdfLocator) -> Unit,
    onClearPdfSelection: () -> Unit,
    onAnnotationClicked: (EbookAnnotation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }
    var bitmap by remember(pageIndex) { mutableStateOf<Bitmap?>(null) }
    var isRendering by remember(pageIndex) { mutableStateOf(true) }
    var wordLayout by remember(pageIndex) { mutableStateOf<PdfPageTextLayout?>(null) }
    var selStartWordIdx by remember(pageIndex) { mutableIntStateOf(-1) }
    var selEndWordIdx by remember(pageIndex) { mutableIntStateOf(-1) }

    LaunchedEffect(activePdfSelection) {
        if (activePdfSelection == null) {
            selStartWordIdx = -1
            selEndWordIdx = -1
        }
    }

    val pageAnnotations = remember(annotations, pageIndex) {
        annotations.mapNotNull { ann ->
            if (ann.isDeleted) return@mapNotNull null
            val loc = EbookLocatorUtils.parsePdfLocator(ann.locatorStart) ?: return@mapNotNull null
            if (loc.page != pageIndex || loc.rects.isEmpty()) return@mapNotNull null
            ann to loc.rects
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(android.graphics.Color.parseColor(theme.backgroundHex))),
    ) {
        val viewportW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val viewportH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val requestedWidthPx = remember(viewportW, scale) {
            val factor = if (scale > 1.35f) 2f else 1.25f
            (viewportW * factor).roundToInt().coerceIn(480, PdfPageRenderer.MAX_EDGE_PX)
        }

        LaunchedEffect(pageIndex, requestedWidthPx) {
            isRendering = bitmap == null
            val rendered = renderPage(pageIndex, requestedWidthPx)
            if (rendered != null) {
                bitmap = rendered
            }
            isRendering = false
        }

        val currentBmp = bitmap
        val displayedSize = remember(currentBmp, viewportW, viewportH) {
            if (currentBmp == null || currentBmp.width <= 0 || currentBmp.height <= 0) {
                IntSize(viewportW.roundToInt(), viewportH.roundToInt())
            } else {
                val bmpRatio = currentBmp.width.toFloat() / currentBmp.height.toFloat()
                val vpRatio = viewportW / viewportH
                if (bmpRatio > vpRatio) {
                    val w = viewportW
                    val h = w / bmpRatio
                    IntSize(w.roundToInt(), h.roundToInt())
                } else {
                    val h = viewportH
                    val w = h * bmpRatio
                    IntSize(w.roundToInt(), h.roundToInt())
                }
            }
        }

        fun viewPointToNorm(tap: Offset): Offset? {
            val dw = displayedSize.width.toFloat()
            val dh = displayedSize.height.toFloat()
            if (dw <= 0f || dh <= 0f) return null
            val cx = viewportW * 0.5f
            val cy = viewportH * 0.5f
            val unscaledX = (tap.x - cx - offset.x) / scale + cx
            val unscaledY = (tap.y - cy - offset.y) / scale + cy
            val pageLeft = (viewportW - dw) * 0.5f
            val pageTop = (viewportH - dh) * 0.5f
            val nx = ((unscaledX - pageLeft) / dw).toDouble()
            val ny = ((unscaledY - pageTop) / dh).toDouble()
            if (nx !in 0.0..1.0 || ny !in 0.0..1.0) return null
            return Offset(nx.toFloat(), ny.toFloat())
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(pageIndex, viewportW, viewportH) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        if (nextScale <= 1.01f && zoom < 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else if (nextScale > 1.01f) {
                            scale = nextScale
                            val maxPanX = (viewportW * (nextScale - 1f)) * 0.6f
                            val maxPanY = (viewportH * (nextScale - 1f)) * 0.6f
                            offset = Offset(
                                x = (offset.x + pan.x).coerceIn(-maxPanX, maxPanX),
                                y = (offset.y + pan.y).coerceIn(-maxPanY, maxPanY),
                            )
                        } else {
                            // Page turn on horizontal swipe when unzoomed
                            if (pan.x < -36f && pageIndex < pageCount - 1) {
                                onPageChange(pageIndex + 1)
                            } else if (pan.x > 36f && pageIndex > 0) {
                                onPageChange(pageIndex - 1)
                            }
                        }
                    }
                }
                .pointerInput(pageIndex, pageAnnotations, displayedSize) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (scale > 1.15f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2f
                            }
                        },
                        onLongPress = { tap ->
                            val norm = viewPointToNorm(tap) ?: return@detectTapGestures
                            scope.launch {
                                val layout = wordLayout ?: getPageWordLayout(pageIndex)?.also { wordLayout = it }
                                    ?: return@launch
                                val token = EbookPdfTextHelper.findWordAt(layout, norm.x.toDouble(), norm.y.toDouble())
                                    ?: return@launch
                                val endIdx = (token.index + 2).coerceAtMost(layout.words.lastIndex)
                                selStartWordIdx = token.index
                                selEndWordIdx = endIdx
                                EbookPdfTextHelper.buildLocatorFromWordRange(layout, token.index, endIdx)?.let {
                                    onPdfTextSelected(it)
                                }
                            }
                        },
                        onTap = { tap ->
                            val norm = viewPointToNorm(tap)
                            if (norm != null) {
                                val hitAnn = pageAnnotations.firstOrNull { (_, rects) ->
                                    rects.any { r ->
                                        norm.x >= r.x && norm.x <= r.x + r.w &&
                                            norm.y >= r.y && norm.y <= r.y + r.h
                                    }
                                }?.first
                                if (hitAnn != null) {
                                    onAnnotationClicked(hitAnn)
                                    return@detectTapGestures
                                }
                            }
                            if (activePdfSelection != null) {
                                onClearPdfSelection()
                                return@detectTapGestures
                            }
                            when {
                                tap.x < viewportW * 0.25f && pageIndex > 0 -> onPageChange(pageIndex - 1)
                                tap.x > viewportW * 0.75f && pageIndex < pageCount - 1 -> onPageChange(pageIndex + 1)
                                else -> onToggleHud()
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (currentBmp != null) {
                Box(
                    modifier = Modifier
                        .size(
                            width = with(density) { displayedSize.width.toDp() },
                            height = with(density) { displayedSize.height.toDp() },
                        )
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                ) {
                    Image(
                        bitmap = currentBmp.asImageBitmap(),
                        contentDescription = "Page ${pageIndex + 1}",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        for ((ann, rects) in pageAnnotations) {
                            val fillColor = annotationOverlayColor(ann.color)
                            drawNormalizedRects(rects, fillColor)
                        }
                        highlightLocator?.takeIf { it.page == pageIndex }?.let { loc ->
                            drawNormalizedRects(loc.rects, Color(0x88FFA000))
                        }
                        activePdfSelection?.takeIf { it.page == pageIndex }?.let { sel ->
                            drawNormalizedRects(sel.rects, Color(0x664E8BFF))
                        }
                    }
                }
            } else if (isRendering) {
                CircularProgressIndicator()
            }
        }

        if (activePdfSelection != null && wordLayout != null && selStartWordIdx >= 0) {
            val layout = wordLayout!!
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp)
                    .navigationBarsPadding(),
                shape = RoundedCornerShape(999.dp),
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = selStartWordIdx > 0,
                        onClick = {
                            val nextStart = (selStartWordIdx - 1).coerceAtLeast(0)
                            selStartWordIdx = nextStart
                            EbookPdfTextHelper.buildLocatorFromWordRange(layout, nextStart, selEndWordIdx)?.let {
                                onPdfTextSelected(it)
                            }
                        },
                    ) {
                        Text("< Start")
                    }
                    TextButton(
                        enabled = selEndWordIdx < layout.words.lastIndex,
                        onClick = {
                            val nextEnd = (selEndWordIdx + 1).coerceAtMost(layout.words.lastIndex)
                            selEndWordIdx = nextEnd
                            EbookPdfTextHelper.buildLocatorFromWordRange(layout, selStartWordIdx, nextEnd)?.let {
                                onPdfTextSelected(it)
                            }
                        },
                    ) {
                        Text("End >")
                    }
                    TextButton(
                        onClick = { onClearPdfSelection() },
                    ) {
                        Text("Clear")
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawNormalizedRects(
    rects: List<PdfRect>,
    color: Color,
) {
    for (r in rects) {
        val left = (r.x.toFloat().coerceIn(0f, 1f)) * size.width
        val top = (r.y.toFloat().coerceIn(0f, 1f)) * size.height
        val width = (r.w.toFloat().coerceIn(0f, 1f)) * size.width
        val height = (r.h.toFloat().coerceIn(0f, 1f)) * size.height
        if (width > 0f && height > 0f) {
            drawRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(width, height),
            )
        }
    }
}

fun annotationOverlayColor(colorKey: String): Color {
    return when (colorKey.lowercase()) {
        EbookAnnotation.COLOR_GREEN -> Color(0x6681D492)
        EbookAnnotation.COLOR_BLUE -> Color(0x6680BDFF)
        EbookAnnotation.COLOR_PINK -> Color(0x66F48FB1)
        else -> Color(0x70FFE066)
    }
}

fun annotationSwatchColor(colorKey: String): Color {
    return when (colorKey.lowercase()) {
        EbookAnnotation.COLOR_GREEN -> Color(0xFF4CAF50)
        EbookAnnotation.COLOR_BLUE -> Color(0xFF42A5F5)
        EbookAnnotation.COLOR_PINK -> Color(0xFFEC407A)
        else -> Color(0xFFFFCA28)
    }
}
