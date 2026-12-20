package tv.playlist.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import tv.playlist.app.m3u.displayUrl
import tv.playlist.app.m3u.isPlaceholderUrl
import tv.playlist.app.m3u.stripUserInfo
import tv.playlist.app.store.Playlist
import java.net.URI
import java.util.Base64

class HeadersTest {
    @Test
    fun parsesOneHeaderPerLineAndRejectsInjection() {
        val headers = parseHeaderBlock("\nAuthorization: Bearer token\nX-Trace: 1\n")
        assertEquals("Bearer token", headers[0].value)
        try {
            parseHeaderBlock("Authorization: Bearer s3cret\r\nX-Evil: yes")
            throw AssertionError("expected rejection")
        } catch (e: IllegalArgumentException) {
            assertEquals("header", e.message)
            assertFalse(e.message!!.contains("s3cret"))
        }
    }

    @Test
    fun basicAuthAndExplicitAuthorization() {
        val expected = "Basic " + Base64.getEncoder().encodeToString("user:s3cret".toByteArray())
        assertEquals(expected, basicCredential("user", "s3cret"))
        val playlist = Playlist(
            id = "default",
            name = "",
            url = "https://iptv.example.com/a.m3u",
            cacheStreams = false,
            username = "user",
            password = "s3cret",
            headers = emptyList(),
        )
        assertEquals(expected, headersFor(playlist)["Authorization"])
        val bearer = playlist.copy(headers = listOf(tv.playlist.app.store.Header("Authorization", "Bearer token")))
        assertEquals("Bearer token", headersFor(bearer)["Authorization"])
    }

    @Test
    fun authorizationStaysOnTheOriginHost() {
        val defaults = mapOf(
            "Authorization" to "Bearer secret",
            "Cookie" to "a=b",
            "User-Agent" to "PlaylistTV/1.0",
        )
        val same = RequestHeaders.forTarget(URI("https://iptv.example.com/live"), "iptv.example.com", defaults)
        assertEquals("Bearer secret", same["Authorization"])
        val other = RequestHeaders.forTarget(URI("https://cdn.example.com/seg"), "iptv.example.com", defaults)
        assertNull(other["Authorization"])
        assertNull(other["Cookie"])
        assertEquals("PlaylistTV/1.0", other["User-Agent"])
        assertFalse(other.values.any { it.contains("secret") })
    }

    @Test
    fun urlUserInfoBecomesBasicAndDoesNotReplaceAnExplicitHeader() {
        val fromUrl = RequestHeaders.forTarget(
            URI("https://user:s3cret@cdn.example.com/a"),
            "iptv.example.com",
            mapOf("Authorization" to "Bearer token"),
        )
        assertEquals(basicCredential("user", "s3cret"), fromUrl["Authorization"])
        assertFalse(fromUrl.values.any { it.contains("token") || it.contains("s3cret") })

        val kept = RequestHeaders.forTarget(
            URI("https://user:s3cret@iptv.example.com/a"),
            "iptv.example.com",
            mapOf("Authorization" to "Bearer token"),
        )
        assertEquals("Bearer token", kept["Authorization"])
    }

    @Test
    fun displayAndStripRemoveUserInfo() {
        val raw = "https://user:s3cret@example.com:8443/live/a.m3u8?token=abc#f"
        assertEquals("https://example.com:8443/live/a.m3u8", displayUrl(raw))
        assertEquals(
            "https://example.com/a%20b?x=1#f",
            stripUserInfo(URI("https://user:s3cret@example.com/a%20b?x=1#f")).toString(),
        )
        assertTruePlaceholder("https://ha.example.com/tv.m3u")
        assertFalse(isPlaceholderUrl("https://home.example.net/tv.m3u"))
    }

    private fun assertTruePlaceholder(url: String) {
        org.junit.Assert.assertTrue(isPlaceholderUrl(url))
    }
}
