package mihon.data.lansync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QrCodeMatrixTest {

    @Test
    fun `encodes LanSyncLink Invite URI into valid QR matrix and round-trips parseInvite`() {
        val invite = LanSyncLink.Invite(
            host = "192.168.0.10",
            port = 27193,
            deviceId = null,
            profileId = null,
            profileName = null,
            code = "123456",
        )
        val uri = invite.toUri()
        val parsed = LanSyncLink.parseInvite(uri)
        assertNotNull(parsed)
        assertEquals("192.168.0.10", parsed!!.host)
        assertEquals(27193, parsed.port)
        assertEquals("123456", parsed.code)

        val matrix = QrCodeMatrix.encode(uri)
        assertTrue(matrix.size in 21..57)
        assertEquals(matrix.size * matrix.size, matrix.modules.size)

        // Top-left, top-right, bottom-left 7x7 finder center modules are dark
        assertTrue(matrix[3, 3])
        assertTrue(matrix[matrix.size - 4, 3])
        assertTrue(matrix[3, matrix.size - 4])

        // Fixed dark module at (8, size - 8)
        assertTrue(matrix[8, matrix.size - 8])
    }
}
