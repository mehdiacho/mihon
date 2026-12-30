package mihon.core.ebook

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

object MobiParser {

    private data class ExthData(
        val author: String? = null,
        val description: String? = null,
        val subjects: List<String> = emptyList(),
        val kf8Boundary: Int? = null,
        val coverOffset: Int? = null,
        val updatedTitle: String? = null,
    )

    private data class MobiHeaderInfo(
        val compression: Int,
        val textLength: Int,
        val recordCount: Int,
        val encryptionType: Int,
        val textEncoding: Int,
        val mobiVersion: Int,
        val firstNonBookIndex: Int,
        val fullName: String,
        val firstImageIndex: Int,
        val huffOffset: Int,
        val huffCount: Int,
        val fdstOffset: Int?,
        val extraDataFlags: Int,
        val exth: ExthData,
    )

    fun parse(bytes: ByteArray, expectedFormat: EbookFormat? = null): EbookDocument {
        if (bytes.size.toLong() > EbookLimits.MAX_BOOK_BYTES) {
            throw EbookException.TooLargeException(
                "MOBI exceeds maximum size (${bytes.size} > ${EbookLimits.MAX_BOOK_BYTES})",
            )
        }

        val records = parsePdbRecords(bytes)
        val rec0 = records.firstOrNull()
            ?: throw EbookException.InvalidFormatException("PDB contains no records")

        val primary = parseMobiHeader(rec0)
        if (primary.encryptionType != 0) {
            throw EbookException.DrmProtectedException()
        }

        var activeHeaderIdx = 0
        var active = primary
        var detectedFormat = expectedFormat ?: if (primary.mobiVersion >= 8) {
            EbookFormat.AZW3
        } else {
            EbookFormat.MOBI
        }

        val kf8Boundary = primary.exth.kf8Boundary
        if (kf8Boundary != null && kf8Boundary != -1 && kf8Boundary in records.indices) {
            val kf8Hdr = runCatching { parseMobiHeader(records[kf8Boundary]) }.getOrNull()
            if (kf8Hdr != null) {
                if (kf8Hdr.encryptionType != 0) {
                    throw EbookException.DrmProtectedException()
                }
                activeHeaderIdx = kf8Boundary
                active = kf8Hdr
                detectedFormat = EbookFormat.AZW3
            }
        }

        val textStart = activeHeaderIdx + 1
        val textEnd = (textStart + active.recordCount).coerceAtMost(records.size)

        val huffDecoder = if (active.compression == 17480) {
            HuffCdicDecoder.fromRecords(records, activeHeaderIdx, active.huffOffset, active.huffCount)
        } else {
            null
        }

        val rawTextOut = ByteArrayOutputStream()
        for (idx in textStart until textEnd) {
            val stripped = stripTrailingExtraData(records[idx], active.extraDataFlags)
            val decompressed = when (active.compression) {
                1 -> stripped
                2 -> palmdocDecompress(stripped)
                17480 -> huffDecoder?.decompress(stripped)
                    ?: throw EbookException.InvalidFormatException("Missing HUFF/CDIC tables")
                else -> throw EbookException.InvalidFormatException(
                    "Unsupported MOBI compression: ${active.compression}",
                )
            }
            rawTextOut.write(decompressed)
        }

        var rawText = rawTextOut.toByteArray()
        if (active.textLength in 1 until rawText.size) {
            rawText = rawText.copyOfRange(0, active.textLength)
        }

        val extraFlows = ArrayList<ByteArray>()
        val mainMarkupBytes = if (active.mobiVersion >= 8 && active.fdstOffset != null) {
            val fdstRecIdx = activeHeaderIdx + active.fdstOffset
            val fdstRec = records.getOrNull(fdstRecIdx)
            if (fdstRec != null) {
                val flows = parseFdst(fdstRec, rawText)
                if (flows.isNotEmpty()) {
                    for (i in 1 until flows.size) {
                        extraFlows.add(flows[i])
                    }
                    flows[0]
                } else {
                    rawText
                }
            } else {
                rawText
            }
        } else {
            rawText
        }

        val markup = decodeMobiString(mainMarkupBytes, active.textEncoding)

        val firstImg = listOf(active.firstImageIndex, primary.firstImageIndex)
            .firstOrNull { it in records.indices }
        val resources = LinkedHashMap<String, EbookResource>()
        val imagePathsByRecIndex = HashMap<Int, String>()

        if (firstImg != null) {
            var imgCounter = 1
            for (idx in firstImg until records.size) {
                val rec = records[idx]
                if (isNonImageSentinel(rec)) break
                val mime = HtmlSanitizer.sniffImageMime(rec)
                if (mime != null) {
                    val ext = when (mime) {
                        "image/png" -> "png"
                        "image/jpeg" -> "jpg"
                        "image/gif" -> "gif"
                        "image/webp" -> "webp"
                        else -> "bin"
                    }
                    val relPath = "images/${imgCounter.toString().padStart(4, '0')}.$ext"
                    imagePathsByRecIndex[imgCounter] = relPath
                    resources[relPath] = EbookResource(mime, rec)
                }
                imgCounter++
            }
        }

        extraFlows.forEachIndexed { idx, flow ->
            val flowPath = "flows/flow_${(idx + 1).toString().padStart(4, '0')}.css"
            resources[flowPath] = EbookResource("text/css", flow)
        }

        val coverOffset = active.exth.coverOffset ?: primary.exth.coverOffset
        val coverPath = coverOffset?.let { imagePathsByRecIndex[it + 1] } ?: imagePathsByRecIndex[1]
        val coverRes = coverPath?.let { resources[it] }

        var rewrittenMarkup = markup
        for ((idx, path) in imagePathsByRecIndex) {
            val idx5 = idx.toString().padStart(5, '0')
            val idx4 = idx.toString().padStart(4, '0')
            val idxHex4 = idx.toString(16).uppercase().padStart(4, '0')
            rewrittenMarkup = rewrittenMarkup
                .replace("recindex=\"$idx5\"", "src=\"$path\"")
                .replace("recindex=\"$idx4\"", "src=\"$path\"")
                .replace("kindle:embed:$idx4", path)
                .replace("kindle:embed:$idxHex4", path)
        }

        val rawSections = splitMobiHtmlChapters(rewrittenMarkup)
        if (rawSections.size > EbookLimits.MAX_SPINE_ITEMS) {
            throw EbookException.InvalidFormatException("MOBI chapter count exceeds limit")
        }

        val bookTitle = active.exth.updatedTitle
            ?: primary.exth.updatedTitle
            ?: active.fullName.takeIf { it.isNotEmpty() }
            ?: primary.fullName.takeIf { it.isNotEmpty() }

        val chapters = ArrayList<BookChapter>(rawSections.size)
        val toc = ArrayList<TocEntry>(rawSections.size)
        rawSections.forEachIndexed { idx, secHtml ->
            val sanitized = HtmlSanitizer.sanitizeHtml(secHtml)
            val plain = HtmlSanitizer.htmlToPlainText(sanitized)
            val chTitle = HtmlSanitizer.extractHeadingOrTitle(sanitized)
                ?: if (idx == 0) (bookTitle ?: "Chapter 1") else "Chapter ${idx + 1}"
            chapters.add(BookChapter(idx, chTitle, sanitized, plain))
            toc.add(TocEntry(chTitle, idx, null, emptyList()))
        }

        return EbookDocument(
            metadata = EbookMetadata(
                title = bookTitle,
                author = active.exth.author ?: primary.exth.author,
                description = active.exth.description ?: primary.exth.description,
                subjects = active.exth.subjects.ifEmpty { primary.exth.subjects },
                format = detectedFormat,
                pageCount = null,
                coverBytes = coverRes?.bytes,
                coverMime = coverRes?.mimeType,
            ),
            toc = toc,
            chapters = chapters,
            resources = resources,
        )
    }

    fun stripTrailingExtraData(record: ByteArray, extraDataFlags: Int): ByteArray {
        if (extraDataFlags == 0) return record
        var end = record.size
        for (bit in 1 until 16) {
            if ((extraDataFlags and (1 shl bit)) != 0) {
                val trailSize = readTrailingDataSize(record, end)
                if (trailSize <= 0 || trailSize > end) return ByteArray(0)
                end -= trailSize
            }
        }
        if ((extraDataFlags and 1) != 0 && end > 0) {
            val mbSize = (record[end - 1].toInt() and 0x03) + 1
            if (mbSize <= end) {
                end -= mbSize
            }
        }
        return if (end == record.size) record else record.copyOfRange(0, end)
    }

    private fun readTrailingDataSize(data: ByteArray, end: Int): Int {
        val start = (end - 4).coerceAtLeast(0)
        var num = 0
        for (i in start until end) {
            val b = data[i].toInt() and 0xFF
            if ((b and 0x80) != 0) {
                num = 0
            }
            num = (num shl 7) or (b and 0x7F)
        }
        return num
    }

    fun palmdocDecompress(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size * 2)
        var i = 0
        while (i < data.size) {
            val b = data[i].toInt() and 0xFF
            i++
            when (b) {
                0x00 -> out.write(0)
                in 0x01..0x08 -> {
                    if (i + b > data.size) {
                        throw EbookException.InvalidFormatException("Truncated PalmDOC literal run")
                    }
                    out.write(data, i, b)
                    i += b
                }
                in 0x09..0x7F -> out.write(b)
                in 0x80..0xBF -> {
                    if (i >= data.size) {
                        throw EbookException.InvalidFormatException("Truncated PalmDOC LZ77 pair")
                    }
                    val next = data[i].toInt() and 0xFF
                    i++
                    val pair = (b shl 8) or next
                    val dist = (pair ushr 3) and 0x07FF
                    val len = (pair and 0x07) + 3
                    val current = out.toByteArray()
                    if (dist == 0 || dist > current.size) {
                        throw EbookException.InvalidFormatException("Invalid PalmDOC LZ77 distance")
                    }
                    var pos = current.size - dist
                    for (k in 0 until len) {
                        val byteVal = if (pos < current.size) {
                            current[pos].toInt() and 0xFF
                        } else {
                            // Overlapping copy: read from already appended bytes
                            val snapshot = out.toByteArray()
                            snapshot[snapshot.size - dist].toInt() and 0xFF
                        }
                        out.write(byteVal)
                        pos++
                    }
                }
                else -> {
                    out.write(' '.code)
                    out.write(b xor 0x80)
                }
            }
        }
        return out.toByteArray()
    }

    private fun parsePdbRecords(bytes: ByteArray): List<ByteArray> {
        if (bytes.size < 78) {
            throw EbookException.InvalidFormatException("File shorter than 78-byte PDB header")
        }
        val numRecords = readU16Be(bytes, 76)
        if (numRecords == 0) {
            throw EbookException.InvalidFormatException("PDB contains zero records")
        }
        val tableEnd = 78 + numRecords * 8
        if (bytes.size < tableEnd) {
            throw EbookException.InvalidFormatException("Truncated PDB record table")
        }
        val offsets = IntArray(numRecords)
        for (i in 0 until numRecords) {
            val off = readU32Be(bytes, 78 + i * 8).toInt()
            if (off < 0 || off > bytes.size) {
                throw EbookException.InvalidFormatException("Record offset out of range")
            }
            offsets[i] = off
        }
        val records = ArrayList<ByteArray>(numRecords)
        for (i in 0 until numRecords) {
            val start = offsets[i]
            val end = if (i + 1 < numRecords) offsets[i + 1].coerceAtMost(bytes.size) else bytes.size
            if (end < start) {
                throw EbookException.InvalidFormatException("Non-monotonic PDB record offsets")
            }
            records.add(bytes.copyOfRange(start, end))
        }
        return records
    }

    private fun parseMobiHeader(rec0: ByteArray): MobiHeaderInfo {
        if (rec0.size < 16) {
            throw EbookException.InvalidFormatException("Record 0 shorter than PalmDOC header")
        }
        val compression = readU16Be(rec0, 0)
        val textLength = readU32Be(rec0, 4).toInt()
        val recordCount = readU16Be(rec0, 8)
        val encryptionType = readU16Be(rec0, 12)
        if (encryptionType != 0) {
            throw EbookException.DrmProtectedException()
        }
        if (rec0.size < 20 || rec0.copyOfRange(16, 20).decodeToString() != "MOBI") {
            return MobiHeaderInfo(
                compression = compression,
                textLength = textLength,
                recordCount = recordCount,
                encryptionType = encryptionType,
                textEncoding = 1252,
                mobiVersion = 0,
                firstNonBookIndex = recordCount + 1,
                fullName = "",
                firstImageIndex = -1,
                huffOffset = 0,
                huffCount = 0,
                fdstOffset = null,
                extraDataFlags = 0,
                exth = ExthData(),
            )
        }
        val headerLen = readU32Be(rec0, 20).toInt()
        val textEncoding = readU32Be(rec0, 28).toInt()
        val mobiVersion = readU32Be(rec0, 36).toInt()
        val firstNonBookIndex = readU32Be(rec0, 80).toInt()
        val fullNameOffset = readU32Be(rec0, 84).toInt()
        val fullNameLen = readU32Be(rec0, 88).toInt()
        val firstImageIndex = readU32Be(rec0, 108).toInt()
        val huffOffset = readU32Be(rec0, 112).toInt()
        val huffCount = readU32Be(rec0, 116).toInt()
        val exthFlags = readU32Be(rec0, 128).toInt()

        val fdstOffset = if (headerLen >= 184 && rec0.size >= 196) {
            val raw = readU32Be(rec0, 192).toInt()
            if (raw != 0 && raw != -1) raw else null
        } else {
            null
        }
        val extraDataFlags = if (headerLen >= 228 && rec0.size >= 244) {
            readU16Be(rec0, 242)
        } else {
            0
        }

        val fullName = if (fullNameOffset >= 0 && fullNameLen > 0 && fullNameOffset + fullNameLen <= rec0.size) {
            decodeMobiString(rec0.copyOfRange(fullNameOffset, fullNameOffset + fullNameLen), textEncoding).trim()
        } else {
            ""
        }

        val exth = if ((exthFlags and 0x40) != 0) {
            val exthStart = 16 + headerLen
            if (exthStart < rec0.size) {
                parseExth(rec0.copyOfRange(exthStart, rec0.size), textEncoding)
            } else {
                ExthData()
            }
        } else {
            ExthData()
        }

        return MobiHeaderInfo(
            compression = compression,
            textLength = textLength,
            recordCount = recordCount,
            encryptionType = encryptionType,
            textEncoding = textEncoding,
            mobiVersion = mobiVersion,
            firstNonBookIndex = firstNonBookIndex,
            fullName = fullName,
            firstImageIndex = firstImageIndex,
            huffOffset = huffOffset,
            huffCount = huffCount,
            fdstOffset = fdstOffset,
            extraDataFlags = extraDataFlags,
            exth = exth,
        )
    }

    private fun parseExth(slice: ByteArray, textEncoding: Int): ExthData {
        if (slice.size < 12 || slice.copyOfRange(0, 4).decodeToString() != "EXTH") {
            return ExthData()
        }
        val count = readU32Be(slice, 8).toInt().coerceIn(0, 1024)
        var pos = 12
        val authors = ArrayList<String>()
        val subjects = ArrayList<String>()
        var description: String? = null
        var kf8Boundary: Int? = null
        var coverOffset: Int? = null
        var updatedTitle: String? = null

        for (i in 0 until count) {
            if (pos + 8 > slice.size) break
            val recType = readU32Be(slice, pos).toInt()
            val recLen = readU32Be(slice, pos + 4).toInt()
            if (recLen < 8 || pos + recLen > slice.size) break
            val payload = slice.copyOfRange(pos + 8, pos + recLen)
            when (recType) {
                100 -> decodeMobiString(payload, textEncoding).trim().takeIf { it.isNotEmpty() }?.let(authors::add)
                103 -> if (description == null) {
                    description = decodeMobiString(payload, textEncoding).trim().takeIf { it.isNotEmpty() }
                }
                105 -> decodeMobiString(payload, textEncoding).trim().takeIf { it.isNotEmpty() }?.let(subjects::add)
                121 -> if (payload.size >= 4) kf8Boundary = readU32Be(payload, 0).toInt()
                201 -> if (payload.size >= 4) coverOffset = readU32Be(payload, 0).toInt()
                503 -> updatedTitle = decodeMobiString(payload, textEncoding).trim().takeIf { it.isNotEmpty() }
            }
            pos += recLen
        }

        return ExthData(
            author = authors.takeIf { it.isNotEmpty() }?.joinToString(", "),
            description = description,
            subjects = subjects,
            kf8Boundary = kf8Boundary,
            coverOffset = coverOffset,
            updatedTitle = updatedTitle,
        )
    }

    private fun parseFdst(fdstRec: ByteArray, rawText: ByteArray): List<ByteArray> {
        if (fdstRec.size < 12 || fdstRec.copyOfRange(0, 4).decodeToString() != "FDST") {
            return emptyList()
        }
        val startOff = readU32Be(fdstRec, 4).toInt()
        val numFlows = readU32Be(fdstRec, 8).toInt().coerceIn(0, 1024)
        val flows = ArrayList<ByteArray>(numFlows)
        for (i in 0 until numFlows) {
            val pos = startOff + i * 8
            if (pos + 8 > fdstRec.size) break
            val s = readU32Be(fdstRec, pos).toInt().coerceIn(0, rawText.size)
            val e = readU32Be(fdstRec, pos + 4).toInt().coerceIn(s, rawText.size)
            flows.add(rawText.copyOfRange(s, e))
        }
        return flows
    }

    private fun isNonImageSentinel(rec: ByteArray): Boolean {
        if (rec.size >= 4) {
            val head = rec.copyOfRange(0, 4).decodeToString()
            if (head in setOf("FLIS", "FCIS", "FDST", "INDX", "ENDP")) return true
        }
        if (rec.size == 8 && rec.decodeToString() == "BOUNDARY") return true
        return rec.size == 4 &&
            rec[0] == 0xE9.toByte() &&
            rec[1] == 0x8E.toByte() &&
            rec[2] == '\r'.code.toByte() &&
            rec[3] == '\n'.code.toByte()
    }

    private fun decodeMobiString(bytes: ByteArray, encoding: Int): String {
        return if (encoding == 65001) {
            bytes.toString(Charsets.UTF_8)
        } else {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            try {
                decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            } catch (_: Exception) {
                String(bytes, Charset.forName("windows-1252"))
            }
        }
    }

    private fun splitMobiHtmlChapters(html: String): List<String> {
        val lower = html.lowercase()
        var chunks = splitOnTagStarts(html, lower, "<mbp:pagebreak")
        if (chunks.size <= 1) {
            val h1 = splitOnTagStarts(html, lower, "<h1")
            chunks = if (h1.size > 1) {
                h1
            } else {
                val h2 = splitOnTagStarts(html, lower, "<h2")
                if (h2.size > 1) h2 else chunks
            }
        }
        val out = chunks.filter { HtmlSanitizer.htmlToPlainText(it).isNotEmpty() || it.contains("<img") }
        return if (out.isEmpty()) {
            listOf("<p>${HtmlSanitizer.escapeHtmlText(HtmlSanitizer.collapseAsciiWhitespace(html))}</p>")
        } else {
            out
        }
    }

    private fun splitOnTagStarts(html: String, lower: String, needle: String): List<String> {
        val positions = ArrayList<Int>()
        var from = 0
        while (true) {
            val idx = lower.indexOf(needle, from)
            if (idx < 0) break
            positions.add(idx)
            from = idx + needle.length
        }
        if (positions.isEmpty()) return listOf(html)
        val res = ArrayList<String>()
        if (positions[0] > 0) {
            val prefix = html.substring(0, positions[0])
            if (HtmlSanitizer.htmlToPlainText(prefix).isNotEmpty()) {
                res.add(prefix)
            }
        }
        for (i in positions.indices) {
            val start = positions[i]
            val end = if (i + 1 < positions.size) positions[i + 1] else html.length
            var seg = html.substring(start, end)
            if (needle == "<mbp:pagebreak") {
                val gt = seg.indexOf('>')
                if (gt >= 0) seg = seg.substring(gt + 1)
            }
            if (seg.isNotBlank()) res.add(seg)
        }
        return res
    }

    private class HuffCdicDecoder(
        private val dict1Codelens: IntArray,
        private val dict1Term: BooleanArray,
        private val dict1Maxcodes: LongArray,
        private val mincode: LongArray,
        private val maxcode: LongArray,
        private val entries: List<Pair<ByteArray, Boolean>>,
    ) {
        fun decompress(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(data.size * 2)
            unpack(data, out, 0)
            return out.toByteArray()
        }

        private fun unpack(data: ByteArray, out: ByteArrayOutputStream, depth: Int) {
            if (depth > 32) throw EbookException.InvalidFormatException("HUFF/CDIC recursion limit")
            val totalBits = data.size * 8
            var bitpos = 0
            while (bitpos < totalBits) {
                val x = readU64BeAtBit(data, bitpos)
                val code = (x ushr 32) and 0xFFFF_FFFFL
                val idx = ((code ushr 24) and 0xFFL).toInt()
                var codelen = dict1Codelens[idx]
                val term = dict1Term[idx]
                var maxcodeV = dict1Maxcodes[idx]
                if (!term) {
                    while (codelen < 32 && code < mincode[codelen]) {
                        codelen++
                    }
                    maxcodeV = maxcode[codelen]
                }
                if (codelen == 0) throw EbookException.InvalidFormatException("Invalid HUFF codelen 0")
                bitpos += codelen
                if (bitpos > totalBits) break
                val r = ((maxcodeV - code) ushr (32 - codelen)).toInt()
                if (r !in entries.indices) {
                    throw EbookException.InvalidFormatException("CDIC entry out of range")
                }
                val (slice, flag) = entries[r]
                if (flag) {
                    out.write(slice)
                } else {
                    unpack(slice, out, depth + 1)
                }
            }
        }

        private fun readU64BeAtBit(data: ByteArray, bitpos: Int): Long {
            val bytePos = bitpos / 8
            val bitOff = bitpos % 8
            var hi = 0L
            for (k in 0 until 8) {
                val b = if (bytePos + k < data.size) data[bytePos + k].toLong() and 0xFFL else 0L
                hi = (hi shl 8) or b
            }
            if (bitOff == 0) return hi
            val b8 = if (bytePos + 8 < data.size) data[bytePos + 8].toLong() and 0xFFL else 0L
            return (hi shl bitOff) or (b8 ushr (8 - bitOff))
        }

        companion object {
            fun fromRecords(
                records: List<ByteArray>,
                baseIdx: Int,
                huffOffset: Int,
                huffCount: Int,
            ): HuffCdicDecoder {
                if (huffCount < 2) throw EbookException.InvalidFormatException("Missing CDIC records")
                val huff = records.getOrNull(baseIdx + huffOffset)
                    ?: throw EbookException.InvalidFormatException("HUFF record out of bounds")
                if (huff.size < 24 || huff.copyOfRange(0, 4).decodeToString() != "HUFF") {
                    throw EbookException.InvalidFormatException("Invalid HUFF signature")
                }
                val off1 = readU32Be(huff, 16).toInt()
                val off2 = readU32Be(huff, 20).toInt()
                val dict1Codelens = IntArray(256)
                val dict1Term = BooleanArray(256)
                val dict1Maxcodes = LongArray(256)
                for (i in 0 until 256) {
                    val v = readU32Le(huff, off1 + i * 4)
                    val codelen = (v and 0x1FL).toInt()
                    val term = (v and 0x80L) != 0L
                    val maxcodeVal = v ushr 8
                    dict1Codelens[i] = codelen
                    dict1Term[i] = term
                    dict1Maxcodes[i] = if (codelen in 1..32) {
                        (((maxcodeVal + 1L) shl (32 - codelen)) - 1L) and 0xFFFF_FFFFL
                    } else {
                        0L
                    }
                }
                val mincode = LongArray(33)
                val maxcode = LongArray(33)
                for (codelen in 1..32) {
                    val idx = (codelen - 1) * 2
                    val minV = readU32Le(huff, off2 + idx * 4)
                    val maxV = readU32Le(huff, off2 + (idx + 1) * 4)
                    mincode[codelen] = (minV shl (32 - codelen)) and 0xFFFF_FFFFL
                    maxcode[codelen] = (((maxV + 1L) shl (32 - codelen)) - 1L) and 0xFFFF_FFFFL
                }
                val entries = ArrayList<Pair<ByteArray, Boolean>>()
                for (c in 1 until huffCount) {
                    val cdic = records.getOrNull(baseIdx + huffOffset + c)
                        ?: throw EbookException.InvalidFormatException("CDIC record out of bounds")
                    if (cdic.size < 16 || cdic.copyOfRange(0, 4).decodeToString() != "CDIC") {
                        throw EbookException.InvalidFormatException("Invalid CDIC signature")
                    }
                    val numPhrases = readU32Be(cdic, 8).toInt()
                    val bits = readU32Be(cdic, 12).toInt().coerceAtMost(16)
                    val take = numPhrases.coerceAtMost(1 shl bits)
                    for (i in 0 until take) {
                        if (16 + i * 2 + 2 > cdic.size) break
                        val absOff = 16 + readU16Be(cdic, 16 + i * 2)
                        if (absOff + 2 > cdic.size) break
                        val lenFlag = readU16Be(cdic, absOff)
                        val slen = lenFlag and 0x7FFF
                        val flag = (lenFlag and 0x8000) != 0
                        val end = (absOff + 2 + slen).coerceAtMost(cdic.size)
                        entries.add(cdic.copyOfRange(absOff + 2, end) to flag)
                    }
                }
                return HuffCdicDecoder(dict1Codelens, dict1Term, dict1Maxcodes, mincode, maxcode, entries)
            }
        }
    }

    private fun readU16Be(bytes: ByteArray, off: Int): Int =
        ((bytes[off].toInt() and 0xFF) shl 8) or (bytes[off + 1].toInt() and 0xFF)

    private fun readU32Be(bytes: ByteArray, off: Int): Long =
        ((bytes[off].toLong() and 0xFFL) shl 24) or
            ((bytes[off + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[off + 2].toLong() and 0xFFL) shl 8) or
            (bytes[off + 3].toLong() and 0xFFL)

    private fun readU32Le(bytes: ByteArray, off: Int): Long =
        (bytes[off].toLong() and 0xFFL) or
            ((bytes[off + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[off + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[off + 3].toLong() and 0xFFL) shl 24)
}
