package tv.playlist.app.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.playlist.app.store.Header
import tv.playlist.app.store.Playlist
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger

class PlaylistClientTest {
    @Test(timeout = 8000)
    fun sendsBasicAuthAndHidesItFromErrors() {
        val captured = ArrayList<String>()
        val server = serve { request, port ->
            captured.add(request.raw)
            if (request.line.startsWith("GET /a ")) {
                "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/b\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            } else {
                http(401, "no")
            }
        }
        server.use {
            try {
                PlaylistClient().fetchText(playlist(it.port, "s3cret", Header("X-Test", "yes")))
                throw AssertionError("expected failure")
            } catch (e: PlaylistFetchException) {
                assertEquals("Could not download the playlist (HTTP 401)", e.message)
                assertFalse(e.message!!.contains("s3cret"))
                assertFalse(e.message!!.contains("yes"))
            }
        }
        assertEquals(2, captured.size)
        assertTrue(captured.all { it.contains("Authorization: ${basicCredential("user", "s3cret")}") })
        assertTrue(captured.all { it.contains("X-Test: yes") })
        assertTrue(captured.none { it.contains("s3cret") && !it.contains("Authorization:") })
    }

    @Test(timeout = 8000)
    fun downloadsThePlaylistBody() {
        val server = serve { _, _ ->
            val body = "#EXTM3U\n#EXTINF:-1 tvg-id=\"a\",A\nhttp://example.com/a\n"
            http(200, body)
        }
        server.use {
            val text = PlaylistClient().fetchText(playlist(it.port, "pw"))
            assertTrue(text.contains("tvg-id=\"a\""))
        }
    }

    private fun playlist(port: Int, password: String, vararg extra: Header) = Playlist(
        id = "default",
        name = "Home",
        url = "http://127.0.0.1:$port/a",
        cacheStreams = false,
        username = "user",
        password = password,
        headers = extra.toList(),
    )

    private fun http(code: Int, body: String): String {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = if (code == 200) "OK" else "Error"
        return "HTTP/1.1 $code $reason\r\nContent-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n$body"
    }

    private fun serve(handler: (Request, Int) -> String): TestServer = TestServer(handler)

    private class Request(val line: String, val raw: String)

    private class TestServer(handler: (Request, Int) -> String) : AutoCloseable {
        private val server = ServerSocket()
        val port: Int
        private val thread: Thread
        private val hits = AtomicInteger()

        init {
            server.bind(InetSocketAddress("127.0.0.1", 0))
            port = server.localPort
            thread = Thread {
                server.use {
                    while (!it.isClosed && hits.get() < 4) {
                        val socket = try {
                            it.accept()
                        } catch (_: Exception) {
                            break
                        }
                        socket.use { client ->
                            hits.incrementAndGet()
                            client.soTimeout = 2000
                            val raw = readHeaders(client.getInputStream())
                            val line = raw.lineSequence().firstOrNull().orEmpty()
                            val response = handler(Request(line, raw), port)
                            client.getOutputStream().write(response.toByteArray(Charsets.ISO_8859_1))
                            client.getOutputStream().flush()
                        }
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
            val reader = BufferedReader(InputStreamReader(input, Charsets.ISO_8859_1))
            val out = StringBuilder()
            while (true) {
                val line = reader.readLine() ?: break
                out.append(line).append('\n')
                if (line.isEmpty()) break
            }
            return out.toString()
        }
    }
}
