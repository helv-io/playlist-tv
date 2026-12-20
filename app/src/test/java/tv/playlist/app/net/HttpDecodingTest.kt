package tv.playlist.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.playlist.app.m3u.M3uParser
import tv.playlist.app.store.Playlist
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

class HttpDecodingTest {
    @Test
    fun gzipEncodedM3u8IsDecodedBeforeParse() {
        val manifest = """
            #EXTM3U
            #EXTINF:-1 tvg-id="door",Door
            https://cdn.example.com/live/master.m3u8
        """.trimIndent() + "\n"
        val gzipped = ByteArrayOutputStream().use { out ->
            GZIPOutputStream(out).use { it.write(manifest.toByteArray(Charsets.UTF_8)) }
            out.toByteArray()
        }
        val direct = openEncodedStream("gzip", ByteArrayInputStream(gzipped))
        assertTrue(direct.decoded)
        assertEquals("door", M3uParser.parse(direct.stream.readBytes().toString(Charsets.UTF_8), null).single().key)

        var request = ""
        val server = BinaryServer { raw, _ ->
            request = raw
            http(200, gzipped, "application/vnd.apple.mpegurl", "gzip")
        }
        val text = server.use {
            PlaylistClient().fetchText(
                Playlist(
                    id = "default",
                    name = "Home",
                    url = "http://127.0.0.1:${it.port}/master.m3u8",
                    cacheStreams = false,
                    username = "",
                    password = "",
                    headers = emptyList(),
                ),
            )
        }
        assertTrue(request.contains("Accept-Encoding: gzip, deflate"))
        assertFalse(request.contains("Accept-Encoding: identity"))
        assertFalse(text.contains('\u001f'))
        assertEquals(
            "https://cdn.example.com/live/master.m3u8",
            M3uParser.parse(text, null).single().url,
        )
    }

    @Test
    fun deflateBodyIsDecoded() {
        val manifest = "#EXTM3U\n#EXTINF:-1 tvg-id=\"yard\",Yard\nhttps://cdn.example.com/yard.m3u8\n"
        val deflated = ByteArrayOutputStream().use { out ->
            DeflaterOutputStream(out).use { it.write(manifest.toByteArray(Charsets.UTF_8)) }
            out.toByteArray()
        }
        val body = openEncodedStream("deflate", ByteArrayInputStream(deflated))
        assertTrue(body.decoded)
        assertEquals("yard", M3uParser.parse(body.stream.readBytes().toString(Charsets.UTF_8), null).single().key)
        val plain = openEncodedStream(null, ByteArrayInputStream(manifest.toByteArray()))
        assertFalse(plain.decoded)
    }

    private fun http(code: Int, body: ByteArray, contentType: String, encoding: String?): ByteArray {
        val head = buildString {
            append("HTTP/1.1 $code OK\r\n")
            append("Content-Type: $contentType\r\n")
            if (encoding != null) append("Content-Encoding: $encoding\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        return head + body
    }

    private class BinaryServer(
        private val handler: (request: String, port: Int) -> ByteArray,
    ) : AutoCloseable {
        private val server = ServerSocket()
        val port: Int
        private val thread: Thread

        init {
            server.bind(InetSocketAddress("127.0.0.1", 0))
            port = server.localPort
            thread = Thread {
                server.use {
                    val socket = try {
                        it.accept()
                    } catch (_: Exception) {
                        return@Thread
                    }
                    socket.use { client ->
                        client.soTimeout = 2000
                        val request = readHeaders(client.getInputStream())
                        client.getOutputStream().write(handler(request, port))
                        client.getOutputStream().flush()
                    }
                }
            }
            thread.isDaemon = true
            thread.start()
        }

        override fun close() {
            try {
                server.close()
            } catch (_: Exception) {
            }
            thread.join(1000)
        }

        private fun readHeaders(input: java.io.InputStream): String {
            val out = StringBuilder()
            val line = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) break
                if (b == '\n'.code) {
                    val text = line.toString(Charsets.ISO_8859_1.name()).trimEnd('\r')
                    line.reset()
                    out.append(text).append('\n')
                    if (text.isEmpty()) break
                } else {
                    line.write(b)
                }
            }
            return out.toString()
        }
    }
}
