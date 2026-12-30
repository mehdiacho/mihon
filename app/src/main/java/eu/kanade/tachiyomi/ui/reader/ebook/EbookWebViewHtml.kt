package eu.kanade.tachiyomi.ui.reader.ebook

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mihon.core.ebook.BookChapter
import mihon.core.ebook.EbookDocument
import mihon.core.ebook.EbookResource
import mihon.core.ebook.HtmlSanitizer
import tachiyomi.domain.ebook.model.EbookAnnotation

object EbookWebViewHtml {

    const val VIRTUAL_HOST = "appassets.androidplatform.net"
    const val VIRTUAL_ORIGIN = "https://$VIRTUAL_HOST"
    const val CSP_HEADER = "default-src 'self' 'unsafe-inline' data:; img-src 'self' data: blob:"

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Serializable
    data class JsAnnotation(
        val syncUuid: String,
        val startOffset: Int,
        val endOffset: Int,
        val color: String,
    )

    fun chapterUrl(spineIndex: Int): String = "$VIRTUAL_ORIGIN/chapter/$spineIndex.html"

    fun resolveResource(document: EbookDocument, rawPath: String): EbookResource? {
        val cleaned = rawPath.removePrefix("/").removePrefix("res/").substringBefore('?').substringBefore('#')
        val decoded = runCatching { java.net.URLDecoder.decode(cleaned, "UTF-8") }.getOrDefault(cleaned)
        val normalized = normalizeUrlPath(decoded) ?: return null
        document.resources[normalized]?.let { return it }
        return document.resources.entries.firstOrNull { (k, _) ->
            k.equals(normalized, ignoreCase = true)
        }?.value
    }

    /**
     * Resolves relative segments (`a/b/../c` -> `a/c`) while rejecting any escape above root
     * or NUL/Windows drive paths.
     */
    fun normalizeUrlPath(raw: String): String? {
        if (raw.contains('\u0000')) return null
        val replaced = raw.replace('\\', '/')
        if (replaced.startsWith('/')) return null
        if (replaced.length >= 2 && replaced[1] == ':' && replaced[0].isLetter()) return null
        val stack = ArrayDeque<String>()
        for (seg in replaced.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                if (stack.isEmpty()) return null
                stack.removeLast()
            } else {
                stack.addLast(seg)
            }
        }
        return if (stack.isEmpty()) null else stack.joinToString("/")
    }

    fun buildStyleJson(
        fontFamily: ReaderPreferences.EbookFontFamily,
        fontSize: Int,
        lineHeight: Float,
        margin: Int,
        textAlign: ReaderPreferences.EbookTextAlign,
        theme: ReaderPreferences.EbookTheme,
        paginated: Boolean,
    ): String {
        val clampedSize = fontSize.coerceIn(
            ReaderPreferences.EBOOK_FONT_SIZE_MIN,
            ReaderPreferences.EBOOK_FONT_SIZE_MAX,
        )
        val clampedLh = lineHeight.coerceIn(
            ReaderPreferences.EBOOK_LINE_HEIGHT_MIN,
            ReaderPreferences.EBOOK_LINE_HEIGHT_MAX,
        )
        val clampedMargin = margin.coerceIn(
            ReaderPreferences.EBOOK_MARGIN_MIN,
            ReaderPreferences.EBOOK_MARGIN_MAX,
        )
        return buildString {
            append('{')
            append("\"fontFamily\":").append(json.encodeToString(fontFamily.cssFamily)).append(',')
            append("\"fontSize\":").append(clampedSize).append(',')
            append("\"lineHeight\":").append(String.format(java.util.Locale.US, "%.1f", clampedLh)).append(',')
            append("\"margin\":").append(clampedMargin).append(',')
            append("\"textAlign\":").append(json.encodeToString(textAlign.cssValue)).append(',')
            append("\"bg\":").append(json.encodeToString(theme.backgroundHex)).append(',')
            append("\"fg\":").append(json.encodeToString(theme.textHex)).append(',')
            append("\"link\":").append(json.encodeToString(theme.linkHex)).append(',')
            append("\"paginated\":").append(paginated)
            append('}')
        }
    }

    fun serializeAnnotationsForChapter(
        annotations: List<EbookAnnotation>,
        spineIndex: Int,
    ): String {
        val list = annotations.mapNotNull { ann ->
            if (ann.isDeleted) return@mapNotNull null
            val startLoc = EbookLocatorUtils.parseEbookLocator(ann.locatorStart) ?: return@mapNotNull null
            if (startLoc.spineIndex != spineIndex) return@mapNotNull null
            val endLoc = EbookLocatorUtils.parseEbookLocator(ann.locatorEnd)
            val endOffset = if (endLoc != null && endLoc.spineIndex == spineIndex) {
                endLoc.charOffset
            } else {
                startLoc.charOffset + ann.selectedText.length
            }
            if (endOffset <= startLoc.charOffset) return@mapNotNull null
            JsAnnotation(
                syncUuid = ann.syncUuid,
                startOffset = startLoc.charOffset,
                endOffset = endOffset,
                color = ann.color,
            )
        }
        return json.encodeToString(list)
    }

    fun buildChapterDocumentHtml(
        chapter: BookChapter,
        fontFamily: ReaderPreferences.EbookFontFamily,
        fontSize: Int,
        lineHeight: Float,
        margin: Int,
        textAlign: ReaderPreferences.EbookTextAlign,
        theme: ReaderPreferences.EbookTheme,
        paginated: Boolean,
        initialCharOffset: Int?,
        initialElementId: String?,
        initialFraction: Double?,
        initialJumpEnd: Boolean,
        annotationsJson: String,
    ): String {
        // Rewrite relative resource URLs to /res/<path> so WebView resolves them against VIRTUAL_ORIGIN/res/.
        val rewrittenBody = rewriteResourceUrlsForVirtualOrigin(chapter.html)
        val initialStyle = buildStyleJson(
            fontFamily = fontFamily,
            fontSize = fontSize,
            lineHeight = lineHeight,
            margin = margin,
            textAlign = textAlign,
            theme = theme,
            paginated = paginated,
        )
        val safeElementId = json.encodeToString(initialElementId)
        val safeCharOffset = initialCharOffset ?: -1
        val safeFraction = initialFraction ?: -1.0

        return """
            <!DOCTYPE html>
            <html>
            <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
            <meta http-equiv="Content-Security-Policy" content="$CSP_HEADER" />
            <style id="tm-ebook-theme">
            :root {
                --tm-bg: ${theme.backgroundHex};
                --tm-fg: ${theme.textHex};
                --tm-link: ${theme.linkHex};
                --tm-font: ${fontFamily.cssFamily};
                --tm-size: ${fontSize}px;
                --tm-lh: ${String.format(java.util.Locale.US, "%.1f", lineHeight)};
                --tm-margin: ${margin}px;
                --tm-align: ${textAlign.cssValue};
            }
            html, body {
                margin: 0;
                padding: 0;
                background: var(--tm-bg);
                color: var(--tm-fg);
                font-family: var(--tm-font);
                font-size: var(--tm-size);
                line-height: var(--tm-lh);
                text-align: var(--tm-align);
                -webkit-text-size-adjust: 100%;
                word-wrap: break-word;
                overflow-wrap: break-word;
            }
            body.paginated {
                width: 100vw;
                height: 100vh;
                overflow: hidden;
            }
            body.scroll {
                height: auto;
                overflow-x: hidden;
                overflow-y: auto;
            }
            #reader-viewport {
                width: 100%;
            }
            body.paginated #reader-viewport {
                width: 100vw;
                height: 100vh;
                overflow: hidden;
            }
            body.paginated #reader-content {
                box-sizing: border-box;
                height: 100vh;
                padding: 20px var(--tm-margin);
                column-width: calc(100vw - (var(--tm-margin) * 2));
                column-gap: calc(var(--tm-margin) * 2);
                column-fill: auto;
                width: 100vw;
            }
            body.scroll #reader-content {
                box-sizing: border-box;
                padding: 20px var(--tm-margin) 72px var(--tm-margin);
                width: 100%;
            }
            #reader-content a { color: var(--tm-link); }
            #reader-content img, #reader-content svg {
                max-width: 100% !important;
                height: auto !important;
                break-inside: avoid;
                page-break-inside: avoid;
            }
            body.paginated #reader-content img, body.paginated #reader-content svg {
                max-height: calc(100vh - 56px) !important;
                object-fit: contain;
            }
            #reader-content h1, #reader-content h2, #reader-content h3, #reader-content h4 {
                break-after: avoid;
                page-break-after: avoid;
            }
            #reader-content p, #reader-content li, #reader-content blockquote, #reader-content pre {
                orphans: 2;
                widows: 2;
            }
            #reader-content .fb2-epigraph {
                font-style: italic;
                margin: 0.8em 1.2em;
                opacity: 0.9;
            }
            #reader-content .fb2-poem {
                margin: 1em 1.5em;
                font-style: italic;
            }
            #reader-content .fb2-cite {
                margin: 1em 1.5em;
                border-left: 3px solid var(--tm-link);
                padding-left: 0.8em;
            }
            mark[data-ann-id] {
                border-radius: 3px;
                padding: 0 1px;
                color: inherit;
            }
            mark[data-ann-id][data-color="yellow"] { background-color: rgba(255, 224, 102, 0.45); }
            mark[data-ann-id][data-color="green"] { background-color: rgba(129, 212, 146, 0.42); }
            mark[data-ann-id][data-color="blue"] { background-color: rgba(128, 189, 255, 0.42); }
            mark[data-ann-id][data-color="pink"] { background-color: rgba(244, 143, 177, 0.42); }
            mark[data-search-hit] {
                background-color: rgba(255, 160, 0, 0.55);
                color: inherit;
                border-radius: 3px;
            }
            </style>
            </head>
            <body class="${if (paginated) "paginated" else "scroll"}">
            <div id="reader-viewport">
                <div id="reader-content">$rewrittenBody</div>
            </div>
            <script>
            (function() {
                var SPINE_INDEX = ${chapter.index};
                var initialStyle = $initialStyle;
                var initialAnnotations = $annotationsJson;
                var initialCharOffset = $safeCharOffset;
                var initialElementId = $safeElementId;
                var initialFraction = $safeFraction;
                var initialJumpEnd = $initialJumpEnd;

                var BLOCK_TAGS = {
                    P:1, DIV:1, H1:1, H2:1, H3:1, H4:1, H5:1, H6:1, LI:1, BLOCKQUOTE:1,
                    BR:1, HR:1, TR:1, TD:1, TH:1, SECTION:1, ARTICLE:1, HEADER:1, FOOTER:1,
                    FIGURE:1, FIGCAPTION:1, PRE:1
                };
                var SKIP_TAGS = { SCRIPT:1, STYLE:1 };

                var currentPage = 0;
                var totalPages = 1;
                var isPaginated = !!initialStyle.paginated;
                var touchStartX = 0;
                var touchStartY = 0;
                var touchStartTime = 0;
                var touchMoved = false;
                var suppressNextClick = false;
                var progressTimer = null;

                function isAsciiWs(ch) {
                    return ch === ' ' || ch === '\t' || ch === '\n' || ch === '\r' || ch === '\f';
                }

                // Builds normalized text stream and (node, offset) <-> charOffset mappings,
                // ignoring/flattening any <mark data-ann-id="..."> wrappers identically across platforms.
                function buildNormalizedIndex() {
                    var root = document.getElementById('reader-content');
                    var normChars = [];
                    var charPositions = []; // index -> { node, offset }
                    var nodeMaps = new Map(); // TextNode -> Array<Int> (length node.length + 1)
                    var inWs = true;
                    var pendingBlockSpace = false;

                    function walk(node) {
                        if (!node) return;
                        if (node.nodeType === Node.TEXT_NODE) {
                            var data = node.data || '';
                            var offsets = new Array(data.length + 1);
                            for (var i = 0; i < data.length; i++) {
                                var ch = data.charAt(i);
                                if (isAsciiWs(ch)) {
                                    if (!inWs && normChars.length > 0) {
                                        offsets[i] = normChars.length;
                                        normChars.push(' ');
                                        charPositions.push({ node: node, offset: i });
                                        inWs = true;
                                        pendingBlockSpace = false;
                                    } else {
                                        offsets[i] = normChars.length;
                                    }
                                } else {
                                    if (pendingBlockSpace && !inWs && normChars.length > 0) {
                                        normChars.push(' ');
                                        charPositions.push({ node: node, offset: i });
                                    }
                                    pendingBlockSpace = false;
                                    inWs = false;
                                    var pos = normChars.length;
                                    offsets[i] = pos;
                                    normChars.push(ch);
                                    charPositions.push({ node: node, offset: i });
                                }
                            }
                            offsets[data.length] = normChars.length;
                            nodeMaps.set(node, offsets);
                            return;
                        }
                        if (node.nodeType !== Node.ELEMENT_NODE) return;
                        var tag = (node.tagName || '').toUpperCase();
                        if (SKIP_TAGS[tag]) return;
                        var isMark = tag === 'MARK' && (node.hasAttribute('data-ann-id') || node.hasAttribute('data-search-hit'));
                        var isBlock = !isMark && !!BLOCK_TAGS[tag];
                        if (isBlock && normChars.length > 0 && !inWs) {
                            pendingBlockSpace = true;
                        }
                        var child = node.firstChild;
                        while (child) {
                            walk(child);
                            child = child.nextSibling;
                        }
                        if (isBlock && normChars.length > 0 && !inWs) {
                            pendingBlockSpace = true;
                        }
                    }

                    walk(root);
                    if (normChars.length > 0 && normChars[normChars.length - 1] === ' ') {
                        normChars.pop();
                        charPositions.pop();
                    }
                    return {
                        text: normChars.join(''),
                        length: normChars.length,
                        charPositions: charPositions,
                        nodeMaps: nodeMaps
                    };
                }

                function offsetForPoint(index, node, offset) {
                    if (!node) return 0;
                    if (node.nodeType === Node.TEXT_NODE) {
                        var map = index.nodeMaps.get(node);
                        if (map && map.length > 0) {
                            var clamped = Math.max(0, Math.min(offset, map.length - 1));
                            return Math.min(index.length, map[clamped]);
                        }
                    }
                    // Fallback: walk to first text descendant or previous text node
                    var walker = document.createTreeWalker(document.getElementById('reader-content'), NodeFilter.SHOW_TEXT, null, false);
                    var cur;
                    var lastSeen = 0;
                    while ((cur = walker.nextNode())) {
                        var cmp = node.compareDocumentPosition(cur);
                        var m = index.nodeMaps.get(cur);
                        if (!m) continue;
                        if (cmp & NodePositionFollowingSafe()) {
                            return Math.min(index.length, m[0]);
                        }
                        lastSeen = m[m.length - 1];
                    }
                    return Math.min(index.length, lastSeen);
                }

                function NodePositionFollowingSafe() {
                    return Node.DOCUMENT_POSITION_FOLLOWING;
                }

                function pointForOffset(index, targetOffset) {
                    if (index.charPositions.length === 0) return null;
                    var clamped = Math.max(0, Math.min(targetOffset, index.charPositions.length));
                    if (clamped >= index.charPositions.length) {
                        var last = index.charPositions[index.charPositions.length - 1];
                        return { node: last.node, offset: last.node.data.length };
                    }
                    return index.charPositions[clamped];
                }

                function unwrapMarks(attrName) {
                    var root = document.getElementById('reader-content');
                    if (!root) return;
                    var marks = root.querySelectorAll('mark[' + attrName + ']');
                    for (var i = 0; i < marks.length; i++) {
                        var mark = marks[i];
                        var parent = mark.parentNode;
                        if (!parent) continue;
                        while (mark.firstChild) {
                            parent.insertBefore(mark.firstChild, mark);
                        }
                        parent.removeChild(mark);
                        parent.normalize();
                    }
                }

                function wrapNormalizedRange(startOffset, endOffset, attrName, attrVal, colorVal) {
                    if (endOffset <= startOffset) return null;
                    var index = buildNormalizedIndex();
                    var root = document.getElementById('reader-content');
                    var startPt = pointForOffset(index, startOffset);
                    var endPt = pointForOffset(index, endOffset);
                    if (!startPt || !endPt) return null;

                    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
                    var slices = [];
                    var cur;
                    var inside = false;
                    while ((cur = walker.nextNode())) {
                        if (cur === startPt.node) inside = true;
                        if (inside) {
                            var s = (cur === startPt.node) ? startPt.offset : 0;
                            var e = (cur === endPt.node) ? endPt.offset : cur.data.length;
                            if (e > s && cur.data.slice(s, e).length > 0) {
                                slices.push({ node: cur, start: s, end: e });
                            }
                        }
                        if (cur === endPt.node) break;
                    }
                    var firstMark = null;
                    for (var i = 0; i < slices.length; i++) {
                        var sl = slices[i];
                        var textNode = sl.node;
                        if (sl.end < textNode.data.length) {
                            textNode.splitText(sl.end);
                        }
                        var targetNode = sl.start > 0 ? textNode.splitText(sl.start) : textNode;
                        var mark = document.createElement('mark');
                        mark.setAttribute(attrName, attrVal);
                        if (colorVal) mark.setAttribute('data-color', colorVal);
                        targetNode.parentNode.insertBefore(mark, targetNode);
                        mark.appendChild(targetNode);
                        if (!firstMark) firstMark = mark;
                    }
                    return firstMark;
                }

                window.__tmApplyAnnotations = function(annotations) {
                    unwrapMarks('data-ann-id');
                    if (!annotations || !annotations.length) return;
                    for (var i = 0; i < annotations.length; i++) {
                        var ann = annotations[i];
                        wrapNormalizedRange(ann.startOffset, ann.endOffset, 'data-ann-id', ann.syncUuid, ann.color || 'yellow');
                    }
                };

                window.__tmClearSearchHighlight = function() {
                    unwrapMarks('data-search-hit');
                };

                function layoutStats() {
                    var vp = document.getElementById('reader-viewport');
                    var content = document.getElementById('reader-content');
                    if (isPaginated) {
                        var w = Math.max(1, vp.clientWidth || window.innerWidth);
                        var sw = Math.max(w, content.scrollWidth);
                        totalPages = Math.max(1, Math.round(sw / w));
                        currentPage = Math.max(0, Math.min(totalPages - 1, currentPage));
                        vp.scrollLeft = currentPage * w;
                    } else {
                        totalPages = 1;
                        currentPage = 0;
                    }
                }

                function computeCurrentVisibleOffset() {
                    var index = buildNormalizedIndex();
                    var root = document.getElementById('reader-content');
                    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
                    var cur;
                    var vw = window.innerWidth || 1;
                    var vh = window.innerHeight || 1;
                    while ((cur = walker.nextNode())) {
                        if (!cur.data || !cur.data.trim()) continue;
                        var r = document.createRange();
                        r.selectNodeContents(cur);
                        var rects = r.getClientRects();
                        for (var i = 0; i < rects.length; i++) {
                            var rect = rects[i];
                            if (rect.width === 0 && rect.height === 0) continue;
                            if (isPaginated) {
                                if (rect.right > 4 && rect.left < vw - 4) {
                                    var m = index.nodeMaps.get(cur);
                                    return {
                                        offset: m ? m[0] : 0,
                                        elementId: findNearestId(cur)
                                    };
                                }
                            } else {
                                if (rect.bottom > 4 && rect.top < vh) {
                                    var m2 = index.nodeMaps.get(cur);
                                    return {
                                        offset: m2 ? m2[0] : 0,
                                        elementId: findNearestId(cur)
                                    };
                                }
                            }
                        }
                    }
                    return { offset: 0, elementId: null };
                }

                function findNearestId(node) {
                    var el = node.nodeType === Node.ELEMENT_NODE ? node : node.parentElement;
                    while (el && el.id !== 'reader-content') {
                        if (el.id) return el.id;
                        el = el.parentElement;
                    }
                    return null;
                }

                function reportProgress() {
                    var vis = computeCurrentVisibleOffset();
                    var frac = 0;
                    if (isPaginated) {
                        frac = totalPages <= 1 ? 1.0 : (currentPage / (totalPages - 1));
                    } else {
                        var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                        frac = maxScroll <= 0 ? 1.0 : Math.max(0, Math.min(1, window.scrollY / maxScroll));
                    }
                    if (window.TachiEbook && window.TachiEbook.onProgress) {
                        window.TachiEbook.onProgress(
                            SPINE_INDEX,
                            vis.elementId || '',
                            vis.offset,
                            frac,
                            currentPage,
                            totalPages
                        );
                    }
                }

                function scheduleProgress() {
                    if (progressTimer) clearTimeout(progressTimer);
                    progressTimer = setTimeout(reportProgress, 120);
                }

                window.__tmSetPage = function(pageIdx) {
                    if (!isPaginated) return;
                    layoutStats();
                    if (pageIdx < 0) {
                        if (window.TachiEbook && window.TachiEbook.onBoundaryTurn) {
                            window.TachiEbook.onBoundaryTurn(-1);
                        }
                        return;
                    }
                    if (pageIdx >= totalPages) {
                        if (window.TachiEbook && window.TachiEbook.onBoundaryTurn) {
                            window.TachiEbook.onBoundaryTurn(1);
                        }
                        return;
                    }
                    currentPage = pageIdx;
                    var vp = document.getElementById('reader-viewport');
                    vp.scrollLeft = currentPage * Math.max(1, vp.clientWidth || window.innerWidth);
                    reportProgress();
                };

                window.__tmTurnPage = function(delta) {
                    if (isPaginated) {
                        window.__tmSetPage(currentPage + delta);
                    } else {
                        var step = Math.round((window.innerHeight || 600) * 0.85) * delta;
                        window.scrollBy({ top: step, behavior: 'smooth' });
                        scheduleProgress();
                    }
                };

                function scrollToElement(el) {
                    if (!el) return;
                    if (isPaginated) {
                        var vp = document.getElementById('reader-viewport');
                        var w = Math.max(1, vp.clientWidth || window.innerWidth);
                        var rect = el.getBoundingClientRect();
                        var absLeft = vp.scrollLeft + rect.left;
                        var targetPage = Math.max(0, Math.floor(absLeft / w));
                        window.__tmSetPage(targetPage);
                    } else {
                        el.scrollIntoView({ block: 'start' });
                        scheduleProgress();
                    }
                }

                window.__tmJumpToLocator = function(charOffset, elementId, fraction, jumpEnd, searchLen) {
                    layoutStats();
                    unwrapMarks('data-search-hit');
                    if (searchLen && searchLen > 0 && charOffset >= 0) {
                        var hitMark = wrapNormalizedRange(charOffset, charOffset + searchLen, 'data-search-hit', '1', null);
                        if (hitMark) {
                            scrollToElement(hitMark);
                            return;
                        }
                    }
                    if (elementId) {
                        var targetEl = document.getElementById(elementId);
                        if (targetEl) {
                            scrollToElement(targetEl);
                            return;
                        }
                    }
                    if (charOffset >= 0) {
                        var index = buildNormalizedIndex();
                        var pt = pointForOffset(index, charOffset);
                        if (pt && pt.node) {
                            var r = document.createRange();
                            r.setStart(pt.node, pt.offset);
                            r.setEnd(pt.node, Math.min(pt.node.data.length, pt.offset + 1));
                            var rect = r.getBoundingClientRect();
                            if (isPaginated) {
                                var vp = document.getElementById('reader-viewport');
                                var w = Math.max(1, vp.clientWidth || window.innerWidth);
                                var absLeft = vp.scrollLeft + rect.left;
                                window.__tmSetPage(Math.max(0, Math.floor(absLeft / w)));
                            } else {
                                window.scrollTo(0, Math.max(0, window.scrollY + rect.top - 48));
                                scheduleProgress();
                            }
                            return;
                        }
                    }
                    if (jumpEnd) {
                        if (isPaginated) {
                            window.__tmSetPage(totalPages - 1);
                        } else {
                            window.scrollTo(0, Math.max(0, document.documentElement.scrollHeight - window.innerHeight));
                            scheduleProgress();
                        }
                        return;
                    }
                    if (fraction >= 0) {
                        if (isPaginated) {
                            var p = Math.round(Math.max(0, Math.min(1, fraction)) * Math.max(0, totalPages - 1));
                            window.__tmSetPage(p);
                        } else {
                            var maxScroll = Math.max(0, document.documentElement.scrollHeight - window.innerHeight);
                            window.scrollTo(0, Math.round(Math.max(0, Math.min(1, fraction)) * maxScroll));
                            scheduleProgress();
                        }
                    }
                };

                window.__tmApplyStyle = function(style) {
                    var vis = computeCurrentVisibleOffset();
                    var rootStyle = document.documentElement.style;
                    rootStyle.setProperty('--tm-bg', style.bg);
                    rootStyle.setProperty('--tm-fg', style.fg);
                    rootStyle.setProperty('--tm-link', style.link);
                    rootStyle.setProperty('--tm-font', style.fontFamily);
                    rootStyle.setProperty('--tm-size', style.fontSize + 'px');
                    rootStyle.setProperty('--tm-lh', String(style.lineHeight));
                    rootStyle.setProperty('--tm-margin', style.margin + 'px');
                    rootStyle.setProperty('--tm-align', style.textAlign);
                    isPaginated = !!style.paginated;
                    document.body.className = isPaginated ? 'paginated' : 'scroll';
                    setTimeout(function() {
                        layoutStats();
                        window.__tmJumpToLocator(vis.offset, vis.elementId, -1, false, 0);
                    }, 30);
                };

                window.__tmClearSelection = function() {
                    var sel = window.getSelection();
                    if (sel) sel.removeAllRanges();
                };

                function notifySelection() {
                    var sel = window.getSelection();
                    if (!sel || sel.rangeCount === 0 || sel.isCollapsed) {
                        if (window.TachiEbook && window.TachiEbook.onSelectionCleared) {
                            window.TachiEbook.onSelectionCleared();
                        }
                        return;
                    }
                    var range = sel.getRangeAt(0);
                    var rawText = sel.toString();
                    var collapsed = rawText.replace(/[ \t\r\n\f]+/g, ' ').trim();
                    if (!collapsed) {
                        if (window.TachiEbook && window.TachiEbook.onSelectionCleared) {
                            window.TachiEbook.onSelectionCleared();
                        }
                        return;
                    }
                    var index = buildNormalizedIndex();
                    var startOff = offsetForPoint(index, range.startContainer, range.startOffset);
                    var endOff = offsetForPoint(index, range.endContainer, range.endOffset);
                    if (endOff <= startOff) {
                        endOff = startOff + collapsed.length;
                    }
                    var rect = range.getBoundingClientRect();
                    if (window.TachiEbook && window.TachiEbook.onTextSelected) {
                        window.TachiEbook.onTextSelected(
                            SPINE_INDEX,
                            startOff,
                            endOff,
                            collapsed,
                            rect.top,
                            rect.bottom
                        );
                    }
                }

                document.addEventListener('selectionchange', function() {
                    setTimeout(notifySelection, 60);
                });

                document.addEventListener('touchstart', function(e) {
                    if (e.touches && e.touches.length === 1) {
                        touchStartX = e.touches[0].clientX;
                        touchStartY = e.touches[0].clientY;
                        touchStartTime = Date.now();
                        touchMoved = false;
                    }
                }, { passive: true });

                document.addEventListener('touchmove', function(e) {
                    if (e.touches && e.touches.length === 1) {
                        var dx = Math.abs(e.touches[0].clientX - touchStartX);
                        var dy = Math.abs(e.touches[0].clientY - touchStartY);
                        if (dx > 14 || dy > 14) touchMoved = true;
                    }
                }, { passive: true });

                document.addEventListener('touchend', function(e) {
                    if (!e.changedTouches || e.changedTouches.length !== 1) return;
                    var dx = e.changedTouches[0].clientX - touchStartX;
                    var dy = e.changedTouches[0].clientY - touchStartY;
                    var dt = Date.now() - touchStartTime;
                    var sel = window.getSelection();
                    if (sel && !sel.isCollapsed && sel.toString().trim().length > 0) {
                        return;
                    }
                    if (isPaginated && dt < 600 && Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.4) {
                        suppressNextClick = true;
                        if (dx < 0) window.__tmTurnPage(1);
                        else window.__tmTurnPage(-1);
                    }
                }, { passive: true });

                document.addEventListener('click', function(e) {
                    if (suppressNextClick) {
                        suppressNextClick = false;
                        return;
                    }
                    var sel = window.getSelection();
                    if (sel && !sel.isCollapsed && sel.toString().trim().length > 0) {
                        return;
                    }
                    var target = e.target;
                    while (target && target !== document.body) {
                        if (target.tagName === 'MARK' && target.hasAttribute('data-ann-id')) {
                            e.preventDefault();
                            e.stopPropagation();
                            if (window.TachiEbook && window.TachiEbook.onAnnotationClicked) {
                                window.TachiEbook.onAnnotationClicked(target.getAttribute('data-ann-id'));
                            }
                            return;
                        }
                        if (target.tagName === 'A' && target.getAttribute('href')) {
                            var href = target.getAttribute('href');
                            e.preventDefault();
                            if (href.indexOf('#spine-') === 0) {
                                var rest = href.slice(7);
                                var parts = rest.split(':');
                                var sIdx = parseInt(parts[0], 10);
                                var frag = parts.length > 1 ? parts[1] : '';
                                if (!isNaN(sIdx) && window.TachiEbook && window.TachiEbook.onNavigateSpine) {
                                    window.TachiEbook.onNavigateSpine(sIdx, frag);
                                }
                            } else if (href.charAt(0) === '#') {
                                var anchorId = href.slice(1);
                                scrollToElement(document.getElementById(anchorId));
                            }
                            return;
                        }
                        target = target.parentElement;
                    }
                    var x = e.clientX || 0;
                    var w = window.innerWidth || 1;
                    if (isPaginated) {
                        if (x < w * 0.25) {
                            window.__tmTurnPage(-1);
                        } else if (x > w * 0.75) {
                            window.__tmTurnPage(1);
                        } else if (window.TachiEbook && window.TachiEbook.onToggleHud) {
                            window.TachiEbook.onToggleHud();
                        }
                    } else {
                        if (window.TachiEbook && window.TachiEbook.onToggleHud) {
                            window.TachiEbook.onToggleHud();
                        }
                    }
                });

                window.addEventListener('scroll', function() {
                    if (!isPaginated) scheduleProgress();
                }, { passive: true });

                window.addEventListener('resize', function() {
                    var vis = computeCurrentVisibleOffset();
                    layoutStats();
                    window.__tmJumpToLocator(vis.offset, vis.elementId, -1, false, 0);
                });

                function init() {
                    window.__tmApplyAnnotations(initialAnnotations);
                    layoutStats();
                    if (initialCharOffset >= 0 || initialElementId || initialFraction >= 0 || initialJumpEnd) {
                        window.__tmJumpToLocator(initialCharOffset, initialElementId, initialFraction, initialJumpEnd, 0);
                    } else {
                        reportProgress();
                    }
                }

                if (document.readyState === 'complete') {
                    init();
                } else {
                    window.addEventListener('load', init);
                }
            })();
            </script>
            </body>
            </html>
        """.trimIndent()
    }

    internal fun rewriteResourceUrlsForVirtualOrigin(html: String): String {
        return HtmlSanitizer.sanitizeHtml(html) { tagLower, url ->
            val trimmed = url.trim()
            if (trimmed.isEmpty() ||
                trimmed.startsWith("#") ||
                trimmed.startsWith("data:", ignoreCase = true) ||
                trimmed.startsWith("mailto:", ignoreCase = true)
            ) {
                trimmed
            } else if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                // External network URLs are blocked by CSP & shouldInterceptRequest; strip remote src on images.
                if (tagLower == "img" || tagLower == "image" || tagLower == "link") "" else trimmed
            } else {
                val norm = normalizeUrlPath(trimmed.substringBefore('#').substringBefore('?'))
                if (norm != null) {
                    "$VIRTUAL_ORIGIN/res/$norm"
                } else {
                    trimmed
                }
            }
        }
    }
}
