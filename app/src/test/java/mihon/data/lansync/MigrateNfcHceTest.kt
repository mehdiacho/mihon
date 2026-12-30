package mihon.data.lansync

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class MigrateNfcHceTest {

    @Test
    fun `returns file not found when no migration session is active`() {
        val proc = Type4NdefProcessor { null }
        val selectType4 = byteArrayOf(
            0x00,
            0xA4.toByte(),
            0x04,
            0x00,
            0x07,
            0xD2.toByte(),
            0x76,
            0x00,
            0x00,
            0x85.toByte(),
            0x01,
            0x01,
            0x00,
        )
        assertArrayEquals(Type4NdefProcessor.SW_FILE_NOT_FOUND, proc.processCommandApdu(selectType4))
    }

    @Test
    fun `type 4 ndef exchange yields exact invite uri`() {
        val uri = "tachimana://migrate-custom?h=192.168.49.1&c=123456&ws=DIRECT-TM&wp=pass1234"
        val proc = Type4NdefProcessor { uri }

        val selectApp = byteArrayOf(
            0x00,
            0xA4.toByte(),
            0x04,
            0x00,
            0x07,
            0xD2.toByte(),
            0x76,
            0x00,
            0x00,
            0x85.toByte(),
            0x01,
            0x01,
            0x00,
        )
        assertArrayEquals(Type4NdefProcessor.SW_OK, proc.processCommandApdu(selectApp))

        val selectCc = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x03)
        assertArrayEquals(Type4NdefProcessor.SW_OK, proc.processCommandApdu(selectCc))

        val readCc = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00, 0x0F)
        val ccResp = proc.processCommandApdu(readCc)
        assertEquals(17, ccResp.size) // 15 bytes CC + 90 00

        val selectNdef = byteArrayOf(0x00, 0xA4.toByte(), 0x00, 0x0C, 0x02, 0xE1.toByte(), 0x04)
        assertArrayEquals(Type4NdefProcessor.SW_OK, proc.processCommandApdu(selectNdef))

        val readLen = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x00, 0x02)
        val lenResp = proc.processCommandApdu(readLen)
        val ndefLen = ((lenResp[0].toInt() and 0xFF) shl 8) or (lenResp[1].toInt() and 0xFF)

        val readBody = byteArrayOf(0x00, 0xB0.toByte(), 0x00, 0x02, ndefLen.toByte())
        val bodyResp = proc.processCommandApdu(readBody)
        assertEquals(0x90.toByte(), bodyResp[bodyResp.size - 2])
        assertEquals(0x00.toByte(), bodyResp[bodyResp.size - 1])

        // Short NDEF URI record: [D1][01][payloadLen]['U'][0x00][uri UTF-8]
        val extracted = String(bodyResp, 5, ndefLen - 5, StandardCharsets.UTF_8)
        assertEquals(uri, extracted)
    }

    @Test
    fun `custom aid returns raw utf8 invite uri`() {
        val uri = "tachimana://migrate-temp?h=192.168.0.15&c=654321"
        val proc = Type4NdefProcessor { uri }
        val apdu = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, Type4NdefProcessor.CUSTOM_AID.size.toByte()) +
            Type4NdefProcessor.CUSTOM_AID
        val resp = proc.processCommandApdu(apdu)
        val extracted = String(resp, 0, resp.size - 2, StandardCharsets.UTF_8)
        assertEquals(uri, extracted)
    }
}
