package mihon.core.ebook

import android.content.Context
import android.content.res.AssetManager
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EbookParsersTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun initPdfBoxAssets() {
            val loader = EbookParsersTest::class.java.classLoader!!
            val assetManager = mockk<AssetManager>()
            every { assetManager.open(any()) } answers {
                val path = firstArg<String>()
                loader.getResourceAsStream(path)
                    ?: throw java.io.FileNotFoundException("Missing asset on test classpath: $path")
            }
            val context = mockk<Context>()
            every { context.applicationContext } returns context
            every { context.assets } returns assetManager
            PdfParser.init(context)
        }
    }

    @TempDir
    lateinit var tempDir: File

    private fun fixturesDir(): File {
        val candidates = listOf(
            File("../../TachiMana/tests/fixtures/ebooks"),
            File("../TachiMana/tests/fixtures/ebooks"),
            File("X:/Projects/TachiMana/tests/fixtures/ebooks"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate TachiMana/tests/fixtures/ebooks from ${File(".").absolutePath}")
    }

    @Test
    fun `parses sample epub fixture`() {
        val file = File(fixturesDir(), "sample.epub")
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.EPUB
        doc.metadata.title shouldBe "The Clockwork Archive"
        doc.metadata.author shouldBe "Elena Vance"
        doc.metadata.description.orEmpty() shouldContain "archival science"
        doc.metadata.subjects shouldBe listOf("Fiction", "Mystery")
        doc.metadata.coverMime shouldBe "image/png"
        (doc.metadata.coverBytes?.isNotEmpty() == true) shouldBe true

        doc.chapters shouldHaveSize 3
        doc.chapters[0].html shouldContain "OEBPS/images/diagram.png"
        doc.chapters[0].plainText shouldContain "brass astrolabe and vellum folio"
        doc.resources.containsKey("OEBPS/images/diagram.png") shouldBe true
        doc.resources.containsKey("OEBPS/styles/book.css") shouldBe true

        doc.toc shouldHaveSize 3
        doc.toc[0].title shouldBe "Chapter 1: The Vault"
        doc.toc[0].spineIndex shouldBe 0
        doc.toc[0].children shouldHaveSize 1
        doc.toc[0].children[0].title shouldBe "1.1 The Brass Key"
        doc.toc[0].children[0].anchor shouldBe "brass-key"

        EbookParser.classifyEpub(file) shouldBe EbookClassification.EBOOK

        val hits = EbookSearcher.search(doc, "astrolabe")
        hits shouldHaveSize 1
        hits[0].chapterIndex shouldBe 0
        hits[0].matches.isNotEmpty() shouldBe true
    }

    @Test
    fun `parses sample pdf fixture with outlines and text bounds`() {
        val file = File(fixturesDir(), "sample.pdf")
        val bytes = file.readBytes()
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.PDF
        doc.metadata.title shouldBe "The Clockwork Archive PDF"
        doc.metadata.author shouldBe "Elena Vance"
        doc.metadata.subjects shouldBe listOf("Archival Science")
        doc.metadata.pageCount shouldBe 3

        doc.toc shouldHaveSize 3
        doc.toc[0].title shouldBe "Chapter 1: First Folio"
        doc.toc[0].spineIndex shouldBe 0
        doc.toc[1].spineIndex shouldBe 1
        doc.toc[2].spineIndex shouldBe 2

        doc.chapters shouldHaveSize 3
        doc.chapters[0].plainText shouldContain "brass astrolabe"
        doc.chapters[1].plainText shouldContain "hidden cipher"
        doc.chapters[2].plainText shouldContain "provenance"

        val hits = EbookSearcher.search(doc, "cipher")
        hits shouldHaveSize 1
        hits[0].chapterIndex shouldBe 1

        val locators = PdfParser.findTextLocators(bytes, pageIndex = 0, query = "brass astrolabe")
        locators shouldHaveSize 1
        val loc = locators[0]
        loc.page shouldBe 0
        loc.quote.lowercase() shouldBe "brass astrolabe"
        loc.rects.isNotEmpty() shouldBe true
        loc.rects.forEach { rect ->
            (rect.x in 0.0..1.0) shouldBe true
            (rect.y in 0.0..1.0) shouldBe true
            (rect.w > 0.0 && rect.w <= 1.0) shouldBe true
            (rect.h > 0.0 && rect.h <= 1.0) shouldBe true
        }
    }

    @Test
    fun `parses sample fb2 and fb2 zip`() {
        val file = File(fixturesDir(), "sample.fb2")
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.FB2
        doc.metadata.title shouldBe "The Clockwork Archive FB2"
        doc.metadata.author shouldBe "Elena Vance"
        doc.metadata.subjects shouldBe listOf("sf_history")
        doc.metadata.description.orEmpty() shouldContain "FictionBook sample"
        doc.metadata.coverMime shouldBe "image/png"
        (doc.metadata.coverBytes?.isNotEmpty() == true) shouldBe true
        doc.resources.containsKey("cover.png") shouldBe true

        doc.chapters shouldHaveSize 3
        doc.toc shouldHaveSize 3
        doc.chapters[0].html shouldContain "fb2-epigraph"
        doc.chapters[1].html shouldContain "fb2-poem"
        doc.chapters[1].html shouldContain "fb2-cite"
        doc.chapters[1].plainText shouldContain "Wheels within wheels turn slow"

        val hits = EbookSearcher.search(doc, "escapement")
        hits shouldHaveSize 1
        hits[0].chapterIndex shouldBe 1

        // Also test .fb2.zip
        val zipFile = File(tempDir, "book.fb2.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("sample.fb2"))
            zos.write(file.readBytes())
            zos.closeEntry()
        }
        val zippedDoc = EbookParser.parse(zipFile)
        zippedDoc.metadata.title shouldBe doc.metadata.title
        zippedDoc.chapters shouldHaveSize 3
    }

    @Test
    fun `parses sample mobi fixture with lz77 and extra_data_flags`() {
        val file = File(fixturesDir(), "sample.mobi")
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.MOBI
        doc.metadata.title shouldBe "The Clockwork Archive MOBI"
        doc.metadata.author shouldBe "Elena Vance"
        doc.metadata.subjects shouldBe listOf("Fiction")
        doc.metadata.coverMime shouldBe "image/png"
        (doc.metadata.coverBytes?.isNotEmpty() == true) shouldBe true
        doc.resources.containsKey("images/0001.png") shouldBe true

        doc.chapters shouldHaveSize 3
        doc.chapters[0].html shouldContain "images/0001.png"
        doc.chapters[0].plainText shouldContain "vernier scale"
        doc.chapters[1].plainText shouldContain "arriving from Prague"
        doc.chapters[2].plainText shouldContain "ticked steadily"

        val hits = EbookSearcher.search(doc, "Prague")
        hits shouldHaveSize 1
        hits[0].chapterIndex shouldBe 1
    }

    @Test
    fun `parses sample azw3 combo kf8 fixture with exth 121 and fdst`() {
        val file = File(fixturesDir(), "sample.azw3")
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.AZW3
        doc.metadata.title shouldBe "The Clockwork Archive AZW3"
        doc.metadata.author shouldBe "Elena Vance"
        doc.metadata.subjects shouldBe listOf("Science Fiction")
        (doc.metadata.coverBytes?.isNotEmpty() == true) shouldBe true
        doc.resources.containsKey("images/0001.png") shouldBe true
        doc.resources.containsKey("flows/flow_0001.css") shouldBe true

        doc.chapters shouldHaveSize 3
        doc.chapters[0].html shouldContain "images/0001.png"
        doc.chapters[0].plainText shouldContain "calibrated brass rule"
        doc.chapters[1].plainText shouldContain "Foundry artisans"
        doc.chapters[2].plainText shouldContain "northern meridian stone"

        EbookSearcher.search(doc, "Fallback MOBI6").shouldBeEmpty()
        val hits = EbookSearcher.search(doc, "Foundry")
        hits shouldHaveSize 1
        hits[0].chapterIndex shouldBe 1
    }

    @Test
    fun `parses sample txt fixture and utf16 boms`() {
        val file = File(fixturesDir(), "sample.txt")
        val doc = EbookParser.parse(file)

        doc.metadata.format shouldBe EbookFormat.TXT
        doc.metadata.title shouldBe "The Clockwork Archive TXT"
        doc.metadata.author shouldBe "Elena Vance"
        doc.chapters shouldHaveSize 3
        doc.toc shouldHaveSize 3
        doc.chapters[1].plainText shouldContain "glass lantern slides"

        val hits = EbookSearcher.search(doc, "lantern")
        hits shouldHaveSize 2

        val txtBody = "Chapter 1: Dawn\n\nMorning light arrived.\n"
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + txtBody.toByteArray(Charsets.UTF_16LE)
        val leDoc = EbookParser.parse(utf16Le, EbookFormat.TXT, "Fallback")
        leDoc.chapters shouldHaveSize 1
        leDoc.chapters[0].plainText shouldContain "Morning light arrived"

        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + txtBody.toByteArray(Charsets.UTF_16BE)
        val beDoc = EbookParser.parse(utf16Be, EbookFormat.TXT, "Fallback")
        beDoc.chapters shouldHaveSize 1
        beDoc.chapters[0].plainText shouldContain "Morning light arrived"
    }

    @Test
    fun `classifies comic epub vs reflowable epub`() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="content.opf" media-type="application/epub+zip"/></rootfiles></container>"""
                    .toByteArray(),
            )
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("content.opf"))
            zos.write(
                """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Comic EPUB</dc:title></metadata><manifest><item id="p1" href="p1.xhtml" media-type="application/xhtml+xml"/><item id="p2" href="p2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="p1"/><itemref idref="p2"/></spine></package>"""
                    .toByteArray(),
            )
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("p1.xhtml"))
            zos.write("""<html><body><img src="01.jpg"/></body></html>""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("p2.xhtml"))
            zos.write("""<html><body><img src="02.jpg"/></body></html>""".toByteArray())
            zos.closeEntry()
        }

        EbookParser.classifyEpub(baos.toByteArray()) shouldBe EbookClassification.MANGA
    }

    @Test
    fun `sanitizes dangerous html and rejects zip slip`() {
        val dirty = "<html><body><script>alert(1)</script>" +
            "<iframe src=\"https://evil.test\"></iframe>" +
            "<p onclick=\"evil()\">Hello <a href=\"javascript:alert(2)\">World</a>" +
            "<img src=\"data:image/png;base64,AAAA\" onerror=\"bad()\"/></p>" +
            "<meta http-equiv=\"refresh\" content=\"0;url=http://evil\"/></body></html>"
        val clean = HtmlSanitizer.sanitizeHtml(dirty)
        clean shouldNotContain "<script"
        clean shouldNotContain "<iframe"
        clean shouldNotContain "onclick"
        clean shouldNotContain "onerror"
        clean shouldNotContain "javascript:"
        clean shouldNotContain "refresh"
        clean shouldContain "data:image/png;base64,AAAA"
        HtmlSanitizer.htmlToPlainText(clean) shouldBe "Hello World"

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("../evil.xhtml"))
            zos.write("<html/>".toByteArray())
            zos.closeEntry()
        }
        shouldThrow<EbookException.UnsafePathException> {
            EbookParser.parse(baos.toByteArray(), EbookFormat.EPUB)
        }
    }

    @Test
    fun `rejects drm protected epub mobi and pdf`() {
        val epubBaos = ByteArrayOutputStream()
        ZipOutputStream(epubBaos).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/encryption.xml"))
            zos.write("<encryption/>".toByteArray())
            zos.closeEntry()
        }
        val epubErr = shouldThrow<EbookException.DrmProtectedException> {
            EbookParser.parse(epubBaos.toByteArray(), EbookFormat.EPUB)
        }
        epubErr.message shouldBe "DRM-protected books are not supported"

        val mobiBytes = File(fixturesDir(), "sample.mobi").readBytes()
        val rec0Off = ((mobiBytes[78].toInt() and 0xFF) shl 24) or
            ((mobiBytes[79].toInt() and 0xFF) shl 16) or
            ((mobiBytes[80].toInt() and 0xFF) shl 8) or
            (mobiBytes[81].toInt() and 0xFF)
        mobiBytes[rec0Off + 12] = 0x00
        mobiBytes[rec0Off + 13] = 0x02
        shouldThrow<EbookException.DrmProtectedException> {
            EbookParser.parse(mobiBytes, EbookFormat.MOBI)
        }

        val encryptedPdfBaos = ByteArrayOutputStream()
        PDDocument().use { pdf ->
            pdf.addPage(PDPage())
            pdf.protect(StandardProtectionPolicy("owner123", "user123", AccessPermission()))
            pdf.save(encryptedPdfBaos)
        }
        shouldThrow<EbookException.DrmProtectedException> {
            EbookParser.parse(encryptedPdfBaos.toByteArray(), EbookFormat.PDF)
        }
    }

    @Test
    fun `strips extra_data_flags and serializes locators`() {
        val rec = "Hello".toByteArray() +
            byteArrayOf(0xAA.toByte(), 0x01) +
            byteArrayOf(0x11, 0x22, 0x33, 0x84.toByte())
        val stripped = MobiParser.stripTrailingExtraData(rec, 0x0003)
        stripped.decodeToString() shouldBe "Hello"

        val compressed = byteArrayOf('A'.code.toByte(), ('W'.code xor 0x80).toByte(), 0x02, 0x01, 0x02)
        val decompressed = MobiParser.palmdocDecompress(compressed)
        decompressed shouldBe byteArrayOf('A'.code.toByte(), ' '.code.toByte(), 'W'.code.toByte(), 0x01, 0x02)

        val loc = EbookLocator(
            spineIndex = 3,
            elementId = "p_42",
            charOffset = 184,
            fraction = 0.4215,
            page = 112,
            totalPages = 266,
        )
        val json = EbookSearcher.serializeEbookLocator(loc)
        json shouldContain "\"spineIndex\":3"
        json shouldContain "\"elementId\":\"p_42\""
        EbookSearcher.deserializeEbookLocator(json) shouldBe loc

        val pdfLoc = PdfLocator(
            page = 12,
            quote = "exact selected text",
            prefix = "before",
            suffix = "after",
            occ = 0,
            rects = listOf(PdfRect(0.12, 0.34, 0.65, 0.025)),
        )
        val pdfJson = EbookSearcher.serializePdfLocator(pdfLoc)
        EbookSearcher.deserializePdfLocator(pdfJson) shouldBe pdfLoc
    }
}
