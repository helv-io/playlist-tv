package tv.playlist.app.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class PlaylistCodecTest {
    @Test
    fun roundTripsSecretsAndUnicode() {
        val playlist = Playlist(
            id = "8f0e2a1b-7c44-4d1e-9a10-0b6e5d4c3a21",
            name = "Entrée",
            url = "https://user:p%40ss@iptv.example.com/a.m3u",
            cacheStreams = true,
            username = "alice",
            password = "a b+c%",
            headers = listOf(Header("Authorization", "Bearer tok n"), Header("X-Empty", "")),
        )
        val encoded = PlaylistCodec.encode(listOf(playlist))
        val decoded = PlaylistCodec.decode(encoded).single()
        assertEquals(playlist, decoded)
        assertFalse(encoded.contains("Bearer tok n"))
        assertFalse(encoded.contains("a b+c%"))
    }

    @Test
    fun emptyCredentialsStayEmpty() {
        val playlist = Playlist(
            id = "default",
            name = "",
            url = "https://iptv.example.com/a.m3u",
            cacheStreams = false,
            username = "",
            password = "",
            headers = emptyList(),
        )
        assertEquals(playlist, PlaylistCodec.decode(PlaylistCodec.encode(listOf(playlist))).single())
    }

    @Test
    fun version1DefaultsToShowingOnHome() {
        val text = "v1\np default  https%3A%2F%2Fiptv.example.com%2Fa.m3u 0   0\n"
        val decoded = PlaylistCodec.decode(text).single()
        assertEquals("https://iptv.example.com/a.m3u", decoded.url)
        assertEquals(true, decoded.showOnHome)
        assertEquals(true, decoded.useLastFrame)
    }

    @Test
    fun version1WithCarriageReturnsAndBearerHeaderStillLoads() {
        fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
        val url = "https://iptv.example.com/live/a.m3u?token=a+b/c="
        val token = "Bearer a+b/c="
        val text = "v1\r\n" +
            "p 03f3eef6-1cba-4c1e-81a0-ad035474e50d ${enc("Cameras")} ${enc(url)} 0 ${enc("")} ${enc("")} 1\r\n" +
            "h ${enc("Authorization")} ${enc(token)}\r\n"
        val decoded = PlaylistCodec.decode(text).single()
        assertEquals(url, decoded.url)
        assertEquals("Cameras", decoded.name)
        assertEquals("03f3eef6-1cba-4c1e-81a0-ad035474e50d", decoded.id)
        assertEquals(token, decoded.headers.single().value)
        assertEquals("Authorization", decoded.headers.single().name)
        assertTrue(decoded.showOnHome)
        assertTrue(decoded.useLastFrame)
    }

    @Test
    fun version2DefaultsLastFrameOn() {
        val text = "v2\np default Home https%3A%2F%2Fiptv.example.com%2Fa.m3u 0   1 0\n"
        val decoded = PlaylistCodec.decode(text).single()
        assertEquals("Home", decoded.name)
        assertTrue(decoded.showOnHome)
        assertTrue(decoded.useLastFrame)
        assertEquals(0, decoded.headers.size)
    }

    @Test
    fun showOnHomeRoundTripsOff() {
        val playlist = Playlist(
            id = "default",
            name = "Home",
            url = "https://iptv.example.com/a.m3u",
            cacheStreams = false,
            username = "",
            password = "",
            showOnHome = false,
            headers = emptyList(),
        )
        assertEquals(false, PlaylistCodec.decode(PlaylistCodec.encode(listOf(playlist))).single().showOnHome)
    }

    @Test
    fun lastFrameRoundTripsOff() {
        val playlist = Playlist(
            id = "default",
            name = "Home",
            url = "https://iptv.example.com/a.m3u",
            cacheStreams = false,
            username = "",
            password = "",
            useLastFrame = false,
            headers = emptyList(),
        )
        val encoded = PlaylistCodec.encode(listOf(playlist))
        assertTrue(encoded.startsWith("v3\n"))
        assertFalse(PlaylistCodec.decode(encoded).single().useLastFrame)
    }

    @Test
    fun trailingWhitespaceFromPreferencesStillLoads() {
        val text = "v3\n" +
            "p a769d3aa-e007-4b89-ad7d-a177ad1a8dfb Test " +
            "http%3A%2F%2F10.0.2.2%3A8765%2Fchannels.m3u 0   1 1 0\n" +
            "    "
        val decoded = PlaylistCodec.decode(text).single()
        assertEquals("http://10.0.2.2:8765/channels.m3u", decoded.url)
        assertEquals("Test", decoded.name)
        assertTrue(decoded.useLastFrame)
        assertTrue(decoded.showOnHome)
    }

    @Test
    fun corruptInputDoesNotEchoTheBody() {
        try {
            PlaylistCodec.decode("password=s3cret")
        } catch (e: IllegalArgumentException) {
            assertEquals("playlist store is corrupt", e.message)
            assertFalse(e.message!!.contains("s3cret"))
            return
        }
        throw AssertionError("expected corrupt store")
    }
}
