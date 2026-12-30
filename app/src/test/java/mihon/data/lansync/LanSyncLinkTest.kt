package mihon.data.lansync

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Who gets a link key, and what the key and invite look like on the wire. */
class LanSyncLinkTest {

    private fun body(json: String) = json.toByteArray()

    private val valid = """{"deviceId":"pc-1","deviceName":"Desk","profileId":"p-1","profileName":"Main",""" +
        """"platform":"desktop","port":27193}"""

    @Test
    fun `parses a link request and refuses malformed ones`() {
        val request = LanSyncLink.parseRequest(body(valid))!!
        assertEquals("pc-1", request.deviceId)
        assertEquals("desktop", request.platform)
        assertEquals(27193, request.port)

        // Port is optional, unknown fields are ignored
        val minimal = """{"deviceId":"a","deviceName":"b","profileId":"c","profileName":"d",""" +
            """"platform":"android","x":1}"""
        assertNull(LanSyncLink.parseRequest(body(minimal))!!.port)

        fun request(
            deviceId: String = "a",
            profileName: String? = "d",
            platform: String = "android",
            port: Int? = null,
        ) = buildString {
            append("""{"deviceId":"$deviceId","deviceName":"b","profileId":"c",""")
            profileName?.let { append(""""profileName":"$it",""") }
            port?.let { append(""""port":$it,""") }
            append(""""platform":"$platform"}""")
        }

        listOf(
            "not json",
            request(profileName = null),
            request(deviceId = ""),
            request(platform = "ios"),
            request(port = 70000),
            request(deviceId = "x".repeat(129)),
        ).forEach { assertNull(LanSyncLink.parseRequest(body(it)), it) }
    }

    @Test
    fun `reads exactly the declared body and no more than 4 KiB`() {
        val stream = { (valid + "trailing").byteInputStream() }
        assertEquals(valid, LanSyncLink.readBody(stream(), valid.length.toString())!!.decodeToString())

        assertNull(LanSyncLink.readBody(stream(), null))
        assertNull(LanSyncLink.readBody(stream(), "abc"))
        assertNull(LanSyncLink.readBody(stream(), "4097"))
        // The connection ends before the declared length
        assertNull(LanSyncLink.readBody("short".byteInputStream(), "100"))
    }

    @Test
    fun `keys are 32 random bytes as unpadded base64url`() {
        val key = LanSyncLink.newKey()
        assertEquals(43, key.length)
        assertTrue(key.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertNotEquals(key, LanSyncLink.newKey())
    }

    @Test
    fun `a key replaces the code only for the link it belongs to`() {
        val a = LanSyncLink.Link("pc-a", "A", "p", LanSyncLink.newKey())
        val b = LanSyncLink.Link("pc-b", "B", "p", LanSyncLink.newKey())

        assertEquals(b, LanSyncLink.findByKey(listOf(a, b), b.key))
        assertEquals(a, LanSyncLink.findByKey(listOf(a, b), " ${a.key} "))
        assertNull(LanSyncLink.findByKey(listOf(a, b), LanSyncLink.newKey()))
        assertNull(LanSyncLink.findByKey(listOf(a, b), b.key.dropLast(1)))
        assertNull(LanSyncLink.findByKey(listOf(a, b), ""))
        assertNull(LanSyncLink.findByKey(listOf(a, b), null))
        // Unlinked: the key is gone, so it's unknown
        assertNull(LanSyncLink.findByKey(listOf(a), b.key))
    }

    @Test
    fun `a conflict answer leaves the key out`() {
        val json = Json {
            encodeDefaults = true
            explicitNulls = false
        }
        val conflict = LanSyncLink.LinkResponse("d", "Phone", "p", "Main")

        assertFalse("key" in json.encodeToString(conflict))
        assertTrue("\"key\":\"k\"" in json.encodeToString(conflict.copy(key = "k")))
    }

    @Test
    fun `invites round trip and a bare address is accepted`() {
        val invite = LanSyncLink.Invite("192.168.0.10", 27194, "pc-1", "p-1", "Main & Co", "042137")
        val uri = invite.toUri()

        assertTrue(uri.startsWith("tachimana://link?h=192.168.0.10%3A27194"))
        assertEquals(invite, LanSyncLink.parseInvite(uri))

        assertEquals(
            LanSyncLink.Invite("192.168.0.10", 27193, null, null, null, null),
            LanSyncLink.parseInvite("192.168.0.10"),
        )
        assertEquals(27200, LanSyncLink.parseInvite(" http://pc.local:27200/ ")!!.port)

        listOf("", "tachimana://other?h=x", "tachimana://link?d=no-host", "host:99999", "a b", "user@host").forEach {
            assertNull(LanSyncLink.parseInvite(it), it)
        }
    }

    @Test
    fun `isMigrateHost and isLinkHost match shared and variant hosts only`() {
        assertTrue(LanSyncLink.isMigrateHost("migrate"))
        assertTrue(LanSyncLink.isMigrateHost("migrate-custom"))
        assertTrue(LanSyncLink.isMigrateHost("migrate-temp"))
        assertTrue(LanSyncLink.isMigrateHost("MIGRATE-CUSTOMDEV"))
        assertFalse(LanSyncLink.isMigrateHost("link"))
        assertFalse(LanSyncLink.isMigrateHost("migrated"))
        assertFalse(LanSyncLink.isMigrateHost(""))
        assertFalse(LanSyncLink.isMigrateHost(null))

        assertTrue(LanSyncLink.isLinkHost("link"))
        assertTrue(LanSyncLink.isLinkHost("link-custom"))
        assertTrue(LanSyncLink.isLinkHost("link-temp"))
        assertTrue(LanSyncLink.isLinkHost("LINK-DEV"))
        assertFalse(LanSyncLink.isLinkHost("migrate"))
        assertFalse(LanSyncLink.isLinkHost("linked"))
        assertFalse(LanSyncLink.isLinkHost(""))
        assertFalse(LanSyncLink.isLinkHost(null))
    }

    @Test
    fun `baseUrl brackets IPv6 addresses without double-bracketing`() {
        assertEquals("http://192.168.0.10:27193", LanSyncLink.baseUrl("192.168.0.10", 27193))
        assertEquals("http://127.0.0.1:27194", LanSyncLink.baseUrl("127.0.0.1", 27194))
        assertEquals("http://[::1]:27193", LanSyncLink.baseUrl("::1", 27193))
        assertEquals("http://[::1]:27193", LanSyncLink.baseUrl("[::1]", 27193))
        assertEquals("http://[fe80::1]:27195", LanSyncLink.baseUrl("fe80::1", 27195))
    }

    @Test
    fun `toMigrateUri and parseMigrateInvite handle variant hosts and IPv6`() {
        val ipv4Invite = LanSyncLink.Invite("127.0.0.1", 27194, null, null, null, "123456")
        val customUri = ipv4Invite.toMigrateUri("migrate-custom")
        assertEquals("tachimana://migrate-custom?h=127.0.0.1%3A27194&c=123456", customUri)
        assertEquals(ipv4Invite, LanSyncLink.parseMigrateInvite(customUri))

        val tempUri = ipv4Invite.toMigrateUri("migrate-temp")
        assertTrue(tempUri.startsWith("tachimana://migrate-temp?"))
        assertEquals(ipv4Invite, LanSyncLink.parseMigrateInvite(tempUri))

        val defaultUri = ipv4Invite.toMigrateUri()
        assertTrue(defaultUri.startsWith("tachimana://migrate?"))
        assertEquals(ipv4Invite, LanSyncLink.parseMigrateInvite(defaultUri))

        val ipv6Invite = LanSyncLink.Invite("::1", 27193, null, null, null, "654321")
        val ipv6Uri = ipv6Invite.toMigrateUri("migrate-temp")
        assertEquals("tachimana://migrate-temp?h=%5B%3A%3A1%5D%3A27193&c=654321", ipv6Uri)
        assertEquals(ipv6Invite, LanSyncLink.parseMigrateInvite(ipv6Uri))

        // Link invites also parse via parseMigrateInvite, while non-link/migrate hosts are rejected
        assertEquals(
            LanSyncLink.Invite("192.168.0.5", 27193, null, null, null, "000111"),
            LanSyncLink.parseMigrateInvite("tachimana://link-temp?h=192.168.0.5:27193&c=000111"),
        )
        assertNull(LanSyncLink.parseInvite("tachimana://migrate-custom?h=127.0.0.1:27193&c=123456"))
        assertNull(LanSyncLink.parseMigrateInvite("tachimana://migrated?h=127.0.0.1:27193&c=123456"))
        assertNull(LanSyncLink.parseMigrateInvite("tachimana://other?h=127.0.0.1:27193&c=123456"))
    }

    @Test
    fun `LinkResponse preserves platform when present and omits when null`() {
        val json = Json {
            encodeDefaults = true
            explicitNulls = false
            ignoreUnknownKeys = true
        }
        val androidAnswer = LanSyncLink.LinkResponse(
            deviceId = "phone-1",
            deviceName = "Galaxy",
            profileId = "p-1",
            profileName = "Main",
            key = "k-1",
            platform = LanSyncLink.PLATFORM_ANDROID,
        )
        val encoded = json.encodeToString(androidAnswer)
        assertTrue("\"platform\":\"android\"" in encoded)
        assertEquals(androidAnswer, json.decodeFromString<LanSyncLink.LinkResponse>(encoded))

        val legacyJson =
            """{"deviceId":"pc-1","deviceName":"Desk",""" +
                """"profileId":"p-1","profileName":"Main","key":"k-2"}"""
        assertNull(json.decodeFromString<LanSyncLink.LinkResponse>(legacyJson).platform)
        assertFalse("platform" in json.encodeToString(LanSyncLink.LinkResponse("d", "Phone", "p", "Main")))
    }
}
