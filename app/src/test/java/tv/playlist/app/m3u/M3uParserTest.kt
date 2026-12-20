package tv.playlist.app.m3u

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {
    private val playlist = "https://ha.example.com/tv/cameras.m3u"

    @Test
    fun parsesHomeAssistantSample() {
        val entries = M3uParser.parse(resource("home-assistant.m3u"), playlist)
        assertEquals(listOf("front-door", "driveway"), entries.map { it.key })
        assertEquals("Front door", entries[0].name)
        assertEquals("Cameras", entries[0].group)
        assertEquals("1", entries[0].number)
        assertEquals("https://ha.example.com/local/front.png", entries[0].logo)
        assertTrue(entries[0].url.contains("/api/hls/TOKEN/"))
        assertTrue(entries[1].url.contains("camera_proxy_stream"))
        assertEquals(StreamKind.HLS, StreamKind.detect(entries[0].url))
        assertEquals(StreamKind.MJPEG, StreamKind.detect(entries[1].url))
    }

    @Test
    fun lookupFollowsTvgIdWhenTheStreamUrlRotates() {
        val first = M3uParser.parse(resource("home-assistant.m3u"), playlist)
        val rotated = M3uParser.parse(resource("home-assistant-rotated.m3u"), playlist)
        val original = first.findByKey("front-door")
        val updated = rotated.findByKey("front-door")
        assertEquals("front-door", original?.key)
        assertEquals("front-door", updated?.key)
        assertTrue(original!!.url.contains("TOKEN/"))
        assertTrue(updated!!.url.contains("TOKEN2/"))
        assertFalse(original.url == updated.url)
        assertNull(rotated.findByKey("missing"))
    }

    @Test
    fun parsesIptvAndRtspSample() {
        val entries = M3uParser.parse(resource("iptv.m3u"), "https://iptv.example.com/lists/channels.m3u")
        assertEquals(listOf("yard", "news", "dash", "clip"), entries.map { it.key })
        assertEquals(StreamKind.RTSP, StreamKind.detect(entries[0].url))
        assertEquals(StreamKind.HLS, StreamKind.detect(entries[1].url))
        assertEquals(StreamKind.DASH, StreamKind.detect(entries[2].url))
        assertEquals(StreamKind.PROGRESSIVE, StreamKind.detect(entries[3].url))
        assertEquals(listOf("10", "20", "1", "2"), assignNumbers(entries.map { it.number }))
    }

    @Test
    fun fallsBackToTheNameWhenTvgIdIsMissing() {
        val text = """
            #EXTM3U
            #EXTINF:-1,Front door
            https://cams.example.com/TOKEN1/index.m3u8
        """.trimIndent()
        val rotated = """
            #EXTM3U
            #EXTINF:-1,Front door
            https://cams.example.com/TOKEN2/index.m3u8
        """.trimIndent()
        val first = M3uParser.parse(text, null).findByKey("Front door")
        val second = M3uParser.parse(rotated, null).findByKey("Front door")
        assertEquals("https://cams.example.com/TOKEN1/index.m3u8", first?.url)
        assertEquals("https://cams.example.com/TOKEN2/index.m3u8", second?.url)
    }

    @Test
    fun duplicateNamesStayStableAcrossUrlChanges() {
        val text = """
            #EXTM3U
            #EXTINF:-1,Door
            https://cams.example.com/a
            #EXTINF:-1,Door
            https://cams.example.com/b
        """.trimIndent()
        val rotated = """
            #EXTM3U
            #EXTINF:-1,Door
            https://cams.example.com/a2
            #EXTINF:-1,Door
            https://cams.example.com/b2
        """.trimIndent()
        assertEquals(listOf("Door", "Door#2"), M3uParser.parse(text, null).map { it.key })
        val again = M3uParser.parse(rotated, null)
        assertEquals("https://cams.example.com/b2", again.findByKey("Door#2")?.url)
    }

    @Test
    fun hashesTheUrlWhenNameAndIdAreMissing() {
        val text = "#EXTM3U\n#EXTINF:-1,\nhttps://cams.example.com/a\n"
        val other = "#EXTM3U\n#EXTINF:-1,\nhttps://cams.example.com/b\n"
        val entry = M3uParser.parse(text, null).single()
        assertEquals("Channel", entry.name)
        assertTrue(entry.key.startsWith("u"))
        assertEquals(16, entry.key.removePrefix("u").length)
        assertEquals(entry.key, M3uParser.parse(text, null).single().key)
        assertFalse(entry.key == M3uParser.parse(other, null).single().key)
    }

    @Test
    fun readsQuotedAttributesAndExtGrp() {
        val text = """
            #EXTM3U
            #EXTGRP:News
            #EXTINF:-1 tvg-id='world' group-title="News, International",World
            https://iptv.example.com/world.m3u8
            #EXTINF:-1 tvg-id="local",Local
            https://iptv.example.com/local.m3u8
        """.trimIndent()
        val entries = M3uParser.parse("\uFEFF" + text.replace("\n", "\r\n"), null)
        assertEquals("News, International", entries[0].group)
        assertEquals("world", entries[0].key)
        assertEquals("News", entries[1].group)
    }

    @Test
    fun resolvesRelativeUrlsAndSkipsUnsupportedSchemes() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="skip",Skip
            rtp://example.com/live
            #EXTINF:-1 tvg-id="rel" tvg-logo="logos/a.png",Relative
            live/a.m3u8
        """.trimIndent()
        val entries = M3uParser.parse(text, "https://iptv.example.com/lists/channels.m3u")
        assertEquals(1, entries.size)
        assertEquals("https://iptv.example.com/lists/live/a.m3u8", entries[0].url)
        assertEquals("https://iptv.example.com/lists/logos/a.png", entries[0].logo)
    }

    @Test
    fun contentTypeDetection() {
        assertEquals(StreamKind.HLS, StreamKind.detectContentType("application/vnd.apple.mpegurl"))
        assertEquals(StreamKind.DASH, StreamKind.detectContentType("application/dash+xml; charset=utf-8"))
        assertEquals(StreamKind.MJPEG, StreamKind.detectContentType("multipart/x-mixed-replace; boundary=frame"))
        assertEquals(StreamKind.PROGRESSIVE, StreamKind.detectContentType("video/mp4"))
        assertEquals(StreamKind.UNKNOWN, StreamKind.detect("https://cams.example.com/live/stream"))
        assertEquals(StreamKind.RTSP, StreamKind.detect("rtsps://rtsp.example.com/yard"))
    }

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResource("samples/$name")!!.readText()
}
