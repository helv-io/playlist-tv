package tv.playlist.app.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

class SetupCoreTest {
    @Test
    fun lanAddresses() {
        assertTrue(isLanAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(isLanAddress(InetAddress.getByName("192.168.1.20")))
        assertTrue(isLanAddress(InetAddress.getByName("10.1.2.3")))
        assertTrue(isLanAddress(InetAddress.getByName("172.16.5.5")))
        assertFalse(isLanAddress(InetAddress.getByName("172.32.0.1")))
        assertFalse(isLanAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun tokenCompareDoesNotStopEarly() {
        assertTrue(tokensMatch("ab".repeat(16), "ab".repeat(16)))
        assertFalse(tokensMatch("ab".repeat(16), "ab".repeat(15) + "ac"))
        assertFalse(tokensMatch("short", "shorter"))
    }

    @Test
    fun everySettingIsOnThePhone() {
        val text = File("../shared/settings.json").readText()
        val keys = listOf("url", "name", "cache", "user", "password", "headers", "showOnHome", "useLastFrame")
        for (key in keys) {
            assertTrue(text.contains("\"key\": \"$key\""))
        }
        assertFalse(text.contains("\"phone\": false"))
        val theme = File("../shared/theme.json").readText()
        assertTrue(theme.contains("#9040F0"))
        assertFalse(theme.contains("#E8A317"))
        val colors = File("src/main/res/values/colors.xml").readText()
        assertTrue(colors.contains("#9040F0"))
        assertFalse(colors.contains("#E8A317"))
    }

    @Test
    fun channelOrderSkipsHiddenAndKeepsDirection() {
        val rows = listOf(
            PhoneChannel("a", "A", "1", "", false, false),
            PhoneChannel("b", "B", "2", "", false, false),
            PhoneChannel("c", "C", "3", "", false, false),
        )
        val moved = moveKey(orderedKeys(rows.map { it.key }, emptyList()), "b", -1)
        assertEquals(listOf("b", "a", "c"), moved)
        val prefs = ChannelPrefsData(order = moved, hidden = setOf("a"), favorite = setOf("c"))
        assertEquals(listOf("b", "c"), playbackChannels(rows, prefs).map { it.key })
        val shown = decorateChannels(rows, prefs)
        assertTrue(shown.first { it.key == "a" }.hidden)
        assertTrue(shown.first { it.key == "c" }.favorite)
    }

    @Test
    fun qrMatchesTheSharedEncoder() {
        // Fingerprints from shared/qr.js for the same byte-mode construction.
        assertEquals("21:0:f248a496", fingerprint("hello"))
        val url = "http://192.168.1.20:43210/s/" + "ab".repeat(16) + "/"
        assertEquals("33:2:ea43805f", fingerprint(url))
    }

    private fun fingerprint(text: String): String {
        val code = QrCode.matrix(text)
        var hash = 0
        for (row in code.modules) for (cell in row) hash = hash * 33 + cell
        return "${code.size}:${code.mask}:${Integer.toHexString(hash)}"
    }
}
