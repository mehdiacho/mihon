package mihon.data.lansync

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import java.nio.charset.StandardCharsets

/**
 * Holds the currently active Smart Switch invite URI while the migration QR/NFC screen is open.
 * When null, [MigrateNfcHceService] responds with File Not Found (0x6A82) so it never interferes
 * with normal NFC usage (Google Wallet, Samsung Pay, transit cards, etc.).
 */
object MigrateNfcSession {
    @Volatile
    var activeInviteUri: String? = null
}

/**
 * Pure-Kotlin NFC Forum Type 4 Tag Operation 2.0 + custom AID APDU processor.
 *
 * Allows any unlocked Android phone to tap the back of the new phone and read the exact
 * `tachimana://migrate-...` NDEF URI record directly via the OS NFC reader — no app needs
 * to be open on the old phone.
 */
internal class Type4NdefProcessor(
    private val inviteProvider: () -> String?,
) {
    private enum class SelectedFile { NONE, CC, NDEF }

    private var selectedFile = SelectedFile.NONE
    private var cachedUri: String? = null
    private var cachedNdefFile: ByteArray = ByteArray(0)

    fun processCommandApdu(commandApdu: ByteArray): ByteArray {
        val uri = inviteProvider() ?: run {
            selectedFile = SelectedFile.NONE
            return SW_FILE_NOT_FOUND
        }

        // 1. Custom direct AID select (F0 + "TACHIMANA"): returns raw UTF-8 URI + 90 00
        if (matchesSelectAid(commandApdu, CUSTOM_AID)) {
            selectedFile = SelectedFile.NONE
            return uri.toByteArray(StandardCharsets.UTF_8) + SW_OK
        }

        // 2. Standard NFC Forum Type 4 Tag Application select (D2 76 00 00 85 01 01)
        if (matchesSelectAid(commandApdu, NDEF_TAG_APP_AID)) {
            selectedFile = SelectedFile.NONE
            ensureNdefBuilt(uri)
            return SW_OK
        }

        // 3. SELECT FILE (00 A4 00 0C 02 <fidHi> <fidLo>)
        if (commandApdu.size >= 7 &&
            commandApdu[0] == 0x00.toByte() &&
            commandApdu[1] == 0xA4.toByte() &&
            commandApdu[2] == 0x00.toByte() &&
            commandApdu[3] == 0x0C.toByte() &&
            commandApdu[4] == 0x02.toByte()
        ) {
            val fidHi = commandApdu[5].toInt() and 0xFF
            val fidLo = commandApdu[6].toInt() and 0xFF
            return when {
                fidHi == 0xE1 && fidLo == 0x03 -> {
                    selectedFile = SelectedFile.CC
                    SW_OK
                }
                fidHi == 0xE1 && fidLo == 0x04 -> {
                    selectedFile = SelectedFile.NDEF
                    ensureNdefBuilt(uri)
                    SW_OK
                }
                else -> {
                    selectedFile = SelectedFile.NONE
                    SW_FILE_NOT_FOUND
                }
            }
        }

        // 4. READ BINARY (00 B0 <offsetHi> <offsetLo> <le>)
        if (commandApdu.size >= 5 &&
            commandApdu[0] == 0x00.toByte() &&
            commandApdu[1] == 0xB0.toByte()
        ) {
            val offset = ((commandApdu[2].toInt() and 0xFF) shl 8) or (commandApdu[3].toInt() and 0xFF)
            val leRaw = commandApdu[4].toInt() and 0xFF
            val length = if (leRaw == 0) 256 else leRaw
            val source = when (selectedFile) {
                SelectedFile.CC -> CAPABILITY_CONTAINER
                SelectedFile.NDEF -> {
                    ensureNdefBuilt(uri)
                    cachedNdefFile
                }
                SelectedFile.NONE -> return SW_FILE_NOT_FOUND
            }
            if (offset > source.size) return SW_WRONG_PARAMS
            val end = minOf(offset + length, source.size)
            return source.copyOfRange(offset, end) + SW_OK
        }

        return SW_INS_NOT_SUPPORTED
    }

    fun reset() {
        selectedFile = SelectedFile.NONE
    }

    private fun ensureNdefBuilt(uri: String) {
        if (cachedUri == uri && cachedNdefFile.isNotEmpty()) return
        cachedUri = uri
        cachedNdefFile = buildType4NdefUriFile(uri)
    }

    private fun matchesSelectAid(apdu: ByteArray, aid: ByteArray): Boolean {
        if (apdu.size < 5 + aid.size) return false
        if (apdu[0] != 0x00.toByte() || apdu[1] != 0xA4.toByte() || apdu[2] != 0x04.toByte() || apdu[3] != 0x00.toByte()) {
            return false
        }
        val lc = apdu[4].toInt() and 0xFF
        if (lc != aid.size) return false
        for (i in aid.indices) {
            if (apdu[5 + i] != aid[i]) return false
        }
        return true
    }

    companion object {
        // NFC Forum Type 4 Tag NDEF Application AID: D2 76 00 00 85 01 01
        val NDEF_TAG_APP_AID = byteArrayOf(
            0xD2.toByte(),
            0x76,
            0x00,
            0x00,
            0x85.toByte(),
            0x01,
            0x01,
        )

        // Custom TachiMana AID: F0 + "TACHIMANA"
        val CUSTOM_AID = byteArrayOf(
            0xF0.toByte(),
            0x54,
            0x41,
            0x43,
            0x48,
            0x49,
            0x4D,
            0x41,
            0x4E,
            0x41,
        )

        // Standard 15-byte Capability Container (NDEF Mapping v2.0, 2 KiB max NDEF file, read-only)
        val CAPABILITY_CONTAINER = byteArrayOf(
            0x00,
            0x0F, // CCLEN = 15
            0x20, // Mapping Version 2.0
            0x00,
            0xF0.toByte(), // MLe = 240 bytes
            0x00,
            0x34, // MLc = 52 bytes
            0x04,
            0x06, // NDEF File Control TLV (Tag=04, Len=06)
            0xE1.toByte(),
            0x04, // File ID = E104
            0x08,
            0x00, // Max NDEF size = 2048 bytes
            0x00, // Read access = unrestricted
            0xFF.toByte(), // Write access = read-only
        )

        val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
        val SW_FILE_NOT_FOUND = byteArrayOf(0x6A.toByte(), 0x82.toByte())
        val SW_WRONG_PARAMS = byteArrayOf(0x6B.toByte(), 0x00)
        val SW_INS_NOT_SUPPORTED = byteArrayOf(0x6D.toByte(), 0x00)

        /**
         * Encodes [uri] as an NFC Forum Type 4 NDEF file:
         * `[2-byte NLEN][NDEF Well-Known URI Record ('U', prefixCode=0x00, uri UTF-8)]`.
         */
        fun buildType4NdefUriFile(uri: String): ByteArray {
            val uriBytes = uri.toByteArray(StandardCharsets.UTF_8)
            val payload = ByteArray(1 + uriBytes.size)
            payload[0] = 0x00 // No URI abbreviation prefix (preserves full custom scheme `tachimana://...`)
            System.arraycopy(uriBytes, 0, payload, 1, uriBytes.size)

            val shortRecord = payload.size <= 255
            val headerFlags: Byte = if (shortRecord) 0xD1.toByte() else 0xC1.toByte() // MB|ME|(SR)|TNF_WELL_KNOWN
            val record = if (shortRecord) {
                ByteArray(4 + payload.size).apply {
                    this[0] = headerFlags
                    this[1] = 0x01 // Type length = 1 ('U')
                    this[2] = payload.size.toByte()
                    this[3] = 'U'.code.toByte()
                    System.arraycopy(payload, 0, this, 4, payload.size)
                }
            } else {
                val len = payload.size
                ByteArray(7 + len).apply {
                    this[0] = headerFlags
                    this[1] = 0x01
                    this[2] = ((len ushr 24) and 0xFF).toByte()
                    this[3] = ((len ushr 16) and 0xFF).toByte()
                    this[4] = ((len ushr 8) and 0xFF).toByte()
                    this[5] = (len and 0xFF).toByte()
                    this[6] = 'U'.code.toByte()
                    System.arraycopy(payload, 0, this, 7, len)
                }
            }

            val nlen = record.size
            return ByteArray(2 + nlen).apply {
                this[0] = ((nlen ushr 8) and 0xFF).toByte()
                this[1] = (nlen and 0xFF).toByte()
                System.arraycopy(record, 0, this, 2, nlen)
            }
        }
    }
}

class MigrateNfcHceService : HostApduService() {
    private val processor = Type4NdefProcessor { MigrateNfcSession.activeInviteUri }

    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        if (commandApdu == null || commandApdu.isEmpty()) return Type4NdefProcessor.SW_WRONG_PARAMS
        return processor.processCommandApdu(commandApdu)
    }

    override fun onDeactivated(reason: Int) {
        processor.reset()
    }
}
