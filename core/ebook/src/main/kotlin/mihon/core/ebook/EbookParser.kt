package mihon.core.ebook

import java.io.File

object EbookParser {

    fun parse(file: File): EbookDocument {
        val format = EbookFormat.fromExtension(file.name)
            ?: throw EbookException.UnsupportedFormatException(file.name)
        val size = file.length()
        if (size > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "Book file exceeds maximum allowed size ($size > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }
        val bytes = file.readBytes()
        val stem = file.nameWithoutExtension.removeSuffix(".fb2")
        return parse(bytes, format, fallbackTitle = stem)
    }

    fun parse(bytes: ByteArray, format: EbookFormat, fallbackTitle: String? = null): EbookDocument {
        return when (format) {
            EbookFormat.EPUB -> EpubParser.parse(bytes)
            EbookFormat.PDF -> PdfParser.parse(bytes, fallbackTitle)
            EbookFormat.FB2 -> Fb2Parser.parse(bytes)
            EbookFormat.MOBI -> MobiParser.parse(bytes, EbookFormat.MOBI)
            EbookFormat.AZW3 -> MobiParser.parse(bytes, EbookFormat.AZW3)
            EbookFormat.TXT -> TxtParser.parse(bytes, fallbackTitle)
        }
    }

    fun classifyEpub(file: File): EbookClassification {
        return EpubParser.classify(file.readBytes())
    }

    fun classifyEpub(bytes: ByteArray): EbookClassification {
        return EpubParser.classify(bytes)
    }
}
