package tv.playlist.app.m3u

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayLinksTest {
    @Test
    fun roundTripsChannelKeys() {
        val key = "home" + CHANNEL_KEY_SEPARATOR + "front-door"
        val link = PlayLinks.encode(key)
        assertEquals(key, PlayLinks.decode(link))
    }

    @Test
    fun bareTvgIdResolvesToTheSyncedChannel() {
        val porch = channelKey("home", "front-porch")
        val garage = channelKey("home", "garage")
        val keys = listOf(porch, garage)
        assertEquals(porch, resolvePlayableKey("front-porch", keys))
        assertEquals(porch, resolvePlayableKey("Front-Porch", keys))
        assertEquals(porch, resolvePlayableKey(porch, keys))
        assertEquals("missing", resolvePlayableKey("missing", keys))
    }

    @Test
    fun rejectsOtherLinks() {
        assertNull(PlayLinks.decode(null))
        assertNull(PlayLinks.decode("https://example.com/channel/a"))
        assertNull(PlayLinks.decode("playlisttv://channel/"))
    }
}
