package eu.kanade.tachiyomi.ui.reader.ebook

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import mihon.core.ebook.BookChapter
import mihon.core.ebook.EbookDocument
import mihon.core.ebook.EbookFormat
import mihon.core.ebook.EbookLocator
import mihon.core.ebook.EbookMetadata
import mihon.core.ebook.EbookResource
import mihon.core.ebook.EbookSearcher
import mihon.core.ebook.HtmlSanitizer
import mihon.core.ebook.PdfLocator
import mihon.core.ebook.PdfRect
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.ebook.model.EbookAnnotation
import kotlin.time.Instant

class EbookReaderTest {

    @Test
    fun `permille and overall fraction conversions are bounded and accurate`() {
        assertEquals(0, EbookLocatorUtils.toPermille(-0.5))
        assertEquals(4215, EbookLocatorUtils.toPermille(0.4215))
        assertEquals(10_000, EbookLocatorUtils.toPermille(1.4))
        assertEquals(0.4215, EbookLocatorUtils.fromPermille(4215), 1e-6)

        val weights = listOf(100, 300, 100)
        assertEquals(0.0, EbookLocatorUtils.computeOverallFraction(0, 0.0, weights), 1e-6)
        assertEquals(0.5, EbookLocatorUtils.computeOverallFraction(1, 0.5, weights), 1e-6)
        assertEquals(1.0, EbookLocatorUtils.computeOverallFraction(2, 1.0, weights), 1e-6)
    }

    @Test
    fun `ebook and pdf locators round trip via json and chapter memo`() {
        val loc = EbookLocator(
            spineIndex = 3,
            elementId = "p_42",
            charOffset = 184,
            fraction = 0.4215,
            page = 112,
            totalPages = 266,
        )
        val obj = EbookLocatorUtils.toJsonObject(loc)
        assertEquals(loc, EbookLocatorUtils.fromJsonObject(obj))

        val chapter = Chapter.create().copy(
            lastPageRead = 4215,
            memo = buildJsonObject { put("ebookLocator", obj) },
        )
        assertEquals(loc, EbookLocatorUtils.initialLocatorForChapter(chapter, isPdf = false))

        val fallbackChapter = Chapter.create().copy(
            lastPageRead = 4215,
            memo = JsonObject(emptyMap()),
        )
        val fallback = EbookLocatorUtils.initialLocatorForChapter(fallbackChapter, isPdf = false)!!
        assertEquals(0, fallback.spineIndex)
        assertEquals(0.4215, fallback.fraction, 1e-4)

        val pdfChapter = Chapter.create().copy(lastPageRead = 12, memo = JsonObject(emptyMap()))
        val pdfInit = EbookLocatorUtils.initialLocatorForChapter(pdfChapter, isPdf = true)!!
        assertEquals(12, pdfInit.page)

        val pdfLoc = PdfLocator(
            page = 12,
            quote = "exact selected text",
            prefix = "up to 24 chars before",
            suffix = "up to 24 chars after",
            occ = 1,
            rects = listOf(PdfRect(0.12, 0.34, 0.65, 0.025)),
        )
        val pdfJsonStr = EbookLocatorUtils.serializePdfLocator(pdfLoc)
        assertEquals(pdfLoc, EbookLocatorUtils.parsePdfLocator(pdfJsonStr))
    }

    @Test
    fun `webview csp and resource resolution enforce strict zero-network sandbox`() {
        assertEquals(
            "default-src 'self' 'unsafe-inline' data:; img-src 'self' data: blob:",
            EbookWebViewHtml.CSP_HEADER,
        )

        assertEquals(
            "OEBPS/images/diagram.png",
            EbookWebViewHtml.normalizeUrlPath("OEBPS/styles/../images/diagram.png"),
        )
        assertNull(EbookWebViewHtml.normalizeUrlPath("../escape.png"))
        assertNull(EbookWebViewHtml.normalizeUrlPath("/etc/passwd"))
        assertNull(EbookWebViewHtml.normalizeUrlPath("C:/Windows/win.ini"))
        assertNull(EbookWebViewHtml.normalizeUrlPath("a\u0000b"))

        val doc = EbookDocument(
            metadata = EbookMetadata("Test", "Author", null, emptyList(), EbookFormat.EPUB),
            toc = emptyList(),
            chapters = listOf(
                BookChapter(
                    index = 0,
                    title = "Ch 1",
                    html = "<p>Hello world</p><img src=\"OEBPS/images/diagram.png\"/>" +
                        "<img src=\"https://evil.test/track.png\"/>",
                    plainText = "Hello world",
                ),
            ),
            resources = mapOf(
                "OEBPS/images/diagram.png" to EbookResource("image/png", byteArrayOf(1, 2, 3)),
            ),
        )

        assertNotNull(EbookWebViewHtml.resolveResource(doc, "/res/OEBPS/images/diagram.png"))
        assertNotNull(EbookWebViewHtml.resolveResource(doc, "res/OEBPS/styles/../images/diagram.png"))
        assertNull(EbookWebViewHtml.resolveResource(doc, "/res/../../secret.txt"))
        assertNull(EbookWebViewHtml.resolveResource(doc, "/res/missing.png"))

        val html = EbookWebViewHtml.buildChapterDocumentHtml(
            chapter = doc.chapters[0],
            fontFamily = ReaderPreferences.EbookFontFamily.LITERATA,
            fontSize = 20,
            lineHeight = 1.6f,
            margin = 24,
            textAlign = ReaderPreferences.EbookTextAlign.JUSTIFY,
            theme = ReaderPreferences.EbookTheme.SEPIA,
            paginated = true,
            initialCharOffset = 6,
            initialElementId = null,
            initialFraction = null,
            initialJumpEnd = false,
            annotationsJson = "[]",
        )
        assertTrue(html.contains(EbookWebViewHtml.CSP_HEADER))
        assertTrue(html.contains("${EbookWebViewHtml.VIRTUAL_ORIGIN}/res/OEBPS/images/diagram.png"))
        assertFalse(html.contains("https://evil.test/track.png"))
    }

    @Test
    fun `normalized charOffset ignores mark wrappers identically to htmlToPlainText`() {
        val originalHtml = "<p>Hello   <em>brave\n\tnew</em>   world!</p><p>Second\r\nparagraph.</p>"
        val markedHtml =
            "<p>Hello   <mark data-ann-id=\"a1\" data-color=\"yellow\"><em>brave\n\tnew</em></mark>   world!</p>" +
                "<p><mark data-ann-id=\"a2\" data-color=\"green\">Second</mark>\r\nparagraph.</p>"

        val plainOriginal = HtmlSanitizer.htmlToPlainText(originalHtml)
        val plainMarked = flattenIgnoringMarks(markedHtml)
        assertEquals(plainOriginal, plainMarked)
        assertEquals("Hello brave new world! Second paragraph.", plainMarked)

        val worldOffsetOriginal = plainOriginal.indexOf("world!")
        val worldOffsetMarked = plainMarked.indexOf("world!")
        assertEquals(worldOffsetOriginal, worldOffsetMarked)
    }

    @Test
    fun `annotation serialization filters deleted items and matches spine index`() {
        val now = Instant.fromEpochMilliseconds(1_000_000L)
        val s0 = EbookLocatorUtils.serializeEbookLocator(EbookLocator(0, null, 10, 0.1))
        val e0 = EbookLocatorUtils.serializeEbookLocator(EbookLocator(0, null, 18, 0.1))
        val s1 = EbookLocatorUtils.serializeEbookLocator(EbookLocator(1, null, 5, 0.5))
        val e1 = EbookLocatorUtils.serializeEbookLocator(EbookLocator(1, null, 12, 0.5))
        val list = listOf(
            EbookAnnotation(1, "u1", 1, 1, s0, e0, "selected", "", "yellow", now, now, null),
            EbookAnnotation(2, "u2", 1, 1, s0, e0, "deleted", "", "pink", now, now, now),
            EbookAnnotation(3, "u3", 1, 1, s1, e1, "otherch", "", "blue", now, now, null),
        )
        val ch0Json = EbookWebViewHtml.serializeAnnotationsForChapter(list, spineIndex = 0)
        assertTrue(ch0Json.contains("u1"))
        assertFalse(ch0Json.contains("u2"))
        assertFalse(ch0Json.contains("u3"))
    }

    @Test
    fun `pdf word layout builds normalized locator with rects and occ`() {
        val words = listOf(
            PdfWordToken(0, "The", PdfRect(0.10, 0.10, 0.05, 0.02)),
            PdfWordToken(1, "clock", PdfRect(0.16, 0.10, 0.07, 0.02)),
            PdfWordToken(2, "struck", PdfRect(0.24, 0.10, 0.08, 0.02)),
            PdfWordToken(3, "and", PdfRect(0.33, 0.10, 0.05, 0.02)),
            PdfWordToken(4, "the", PdfRect(0.39, 0.10, 0.05, 0.02)),
            PdfWordToken(5, "clock", PdfRect(0.45, 0.10, 0.07, 0.02)),
            PdfWordToken(6, "stopped", PdfRect(0.10, 0.14, 0.10, 0.02)),
        )
        val layout = PdfPageTextLayout(
            pageIndex = 4,
            words = words,
            fullNormalizedText = words.joinToString(" ") { it.text },
        )
        val hit = EbookPdfTextHelper.findWordAt(layout, 0.47, 0.11)
        assertEquals(5, hit?.index)

        val loc = EbookPdfTextHelper.buildLocatorFromWordRange(layout, 5, 6)!!
        assertEquals(4, loc.page)
        assertEquals("clock stopped", loc.quote)
        assertEquals(0, loc.occ)
        assertEquals(2, loc.rects.size)

        val secondClock = EbookPdfTextHelper.buildLocatorFromWordRange(layout, 5, 5)!!
        assertEquals(1, secondClock.occ)
    }

    @Test
    fun `reader preferences store ebook typography and layout settings`() {
        val prefs = ReaderPreferences(InMemoryPreferenceStore())
        assertEquals(ReaderPreferences.EbookFontFamily.SANS, prefs.ebookFontFamily.get())
        assertEquals(18, prefs.ebookFontSize.get())
        assertEquals(1.5f, prefs.ebookLineHeight.get())
        assertEquals(20, prefs.ebookMargin.get())
        assertEquals(ReaderPreferences.EbookTextAlign.START, prefs.ebookTextAlign.get())
        assertEquals(ReaderPreferences.EbookTheme.LIGHT, prefs.ebookTheme.get())
        assertTrue(prefs.ebookPaginated.get())

        prefs.ebookFontFamily.set(ReaderPreferences.EbookFontFamily.LITERATA)
        prefs.ebookFontSize.set(24)
        prefs.ebookLineHeight.set(1.8f)
        prefs.ebookMargin.set(32)
        prefs.ebookTextAlign.set(ReaderPreferences.EbookTextAlign.JUSTIFY)
        prefs.ebookTheme.set(ReaderPreferences.EbookTheme.OLED)
        prefs.ebookPaginated.set(false)

        assertEquals(ReaderPreferences.EbookFontFamily.LITERATA, prefs.ebookFontFamily.get())
        assertEquals(24, prefs.ebookFontSize.get())
        assertEquals(1.8f, prefs.ebookLineHeight.get())
        assertEquals(32, prefs.ebookMargin.get())
        assertEquals(ReaderPreferences.EbookTextAlign.JUSTIFY, prefs.ebookTextAlign.get())
        assertEquals(ReaderPreferences.EbookTheme.OLED, prefs.ebookTheme.get())
        assertFalse(prefs.ebookPaginated.get())
    }

    @Test
    fun `in book search produces grouped chapter hits with accurate offsets`() {
        val ch0Html = "<p>The astrolabe rested on velvet.</p>"
        val ch1Html = "<p>No match here.</p>"
        val ch2Html = "<p>Another brass astrolabe gleamed.</p>"
        val doc = EbookDocument(
            metadata = EbookMetadata("Search Test", null, null, emptyList(), EbookFormat.TXT),
            toc = emptyList(),
            chapters = listOf(
                BookChapter(0, "One", ch0Html, HtmlSanitizer.htmlToPlainText(ch0Html)),
                BookChapter(1, "Two", ch1Html, HtmlSanitizer.htmlToPlainText(ch1Html)),
                BookChapter(2, "Three", ch2Html, HtmlSanitizer.htmlToPlainText(ch2Html)),
            ),
            resources = emptyMap(),
        )
        val hits = EbookSearcher.search(doc, "astrolabe")
        assertEquals(2, hits.size)
        assertEquals(0, hits[0].chapterIndex)
        assertEquals(4, hits[0].matches[0].charOffset)
        assertEquals(2, hits[1].chapterIndex)
        assertEquals(14, hits[1].matches[0].charOffset)
    }

    private fun flattenIgnoringMarks(html: String): String {
        val doc = Jsoup.parse(html)
        val blockTags = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote",
            "br", "hr", "tr", "td", "th", "section", "article", "header", "footer",
            "figure", "figcaption", "pre",
        )
        val out = StringBuilder()
        var inWs = true
        var pendingBlockSpace = false
        fun walk(node: Node) {
            when (node) {
                is TextNode -> {
                    val data = node.wholeText
                    for (ch in data) {
                        val ws = ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'
                        if (ws) {
                            if (!inWs && out.isNotEmpty()) {
                                out.append(' ')
                                inWs = true
                                pendingBlockSpace = false
                            }
                        } else {
                            if (pendingBlockSpace && !inWs && out.isNotEmpty()) {
                                out.append(' ')
                            }
                            pendingBlockSpace = false
                            inWs = false
                            out.append(ch)
                        }
                    }
                }
                is Element -> {
                    val tag = node.tagName().lowercase()
                    if (tag == "script" || tag == "style") return
                    val isMark = tag == "mark" && node.hasAttr("data-ann-id")
                    val isBlock = !isMark && tag in blockTags
                    if (isBlock && out.isNotEmpty() && !inWs) {
                        pendingBlockSpace = true
                    }
                    for (child in node.childNodes()) {
                        walk(child)
                    }
                    if (isBlock && out.isNotEmpty() && !inWs) {
                        pendingBlockSpace = true
                    }
                }
            }
        }
        walk(doc.body())
        return out.toString().trimEnd(' ')
    }
}
