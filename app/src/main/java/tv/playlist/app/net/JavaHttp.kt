package tv.playlist.app.net

import tv.playlist.app.m3u.stripUserInfo
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

const val USER_AGENT = "PlaylistTV/1.0"

class HttpStatusException(val code: Int) : IOException("HTTP $code")

class ConnHolder {
    @Volatile var current: HttpURLConnection? = null
    @Volatile var cancelled: Boolean = false

    fun cancel() {
        cancelled = true
        try {
            current?.disconnect()
        } catch (_: Exception) {
        }
    }
}

class HttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 20_000,
    val userAgent: String = USER_AGENT,
)

class OpenedHttp(
    val connection: HttpURLConnection,
    val finalUrl: String,
    val responseCode: Int,
    val contentType: String?,
    val stream: InputStream,
    val decodedContentEncoding: Boolean,
) : AutoCloseable {
    override fun close() {
        try {
            stream.close()
        } catch (_: Exception) {
        }
        try {
            connection.disconnect()
        } catch (_: Exception) {
        }
    }
}

internal data class EncodedBody(val stream: InputStream, val decoded: Boolean)

/** Decode gzip or deflate when Content-Encoding says so. The compressed length is not the body length. */
internal fun openEncodedStream(contentEncoding: String?, raw: InputStream): EncodedBody {
    val token = contentEncoding?.substringBefore(',')?.trim()?.lowercase().orEmpty()
    return when (token) {
        "gzip", "x-gzip" -> EncodedBody(GZIPInputStream(raw), decoded = true)
        "deflate" -> EncodedBody(InflaterInputStream(raw), decoded = true)
        else -> EncodedBody(raw, decoded = false)
    }
}

object JavaHttp {
    fun open(request: HttpRequest, cancel: ConnHolder? = null): OpenedHttp {
        val initial = try {
            URI(request.url.trim())
        } catch (_: URISyntaxException) {
            throw IOException("connection failed")
        }
        if (initial.scheme == null || initial.host == null) throw IOException("connection failed")
        val origin = initial.host
        val baseHeaders = LinkedHashMap(request.headers)
        if (baseHeaders.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
            baseHeaders["User-Agent"] = request.userAgent
        }
        var current = initial
        var method = request.method
        var body = request.body
        var redirects = 0
        while (redirects <= 10) {
            if (cancel?.cancelled == true) throw IOException("cancelled")
            val headers = RequestHeaders.forTarget(current, origin, baseHeaders)
            val clean = stripUserInfo(current)
            val connection = (clean.toURL().openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = request.connectTimeoutMs
                readTimeout = request.readTimeoutMs
                useCaches = false
                requestMethod = method
            }
            cancel?.current = connection
            for ((name, value) in headers) {
                connection.setRequestProperty(name, value)
            }
            if (headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                connection.setRequestProperty("Accept-Encoding", "gzip, deflate")
            }
            if (body != null && method == "POST") {
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }
            val code = try {
                connection.responseCode
            } catch (_: SocketTimeoutException) {
                connection.disconnect()
                throw IOException("timeout")
            } catch (_: IOException) {
                connection.disconnect()
                if (cancel?.cancelled == true) throw IOException("cancelled")
                throw IOException("connection failed")
            }
            if (code in 300..399 && code != 304) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw HttpStatusException(code)
                current = try {
                    current.resolve(location)
                } catch (_: Exception) {
                    throw IOException("connection failed")
                }
                if (code == 303 || (code == 302 && method == "POST")) {
                    method = "GET"
                    body = null
                }
                redirects++
                continue
            }
            if (code !in 200..299) {
                connection.disconnect()
                throw HttpStatusException(code)
            }
            val encoded = try {
                // Origins sometimes gzip even after Accept-Encoding: identity. Always honor Content-Encoding.
                openEncodedStream(
                    connection.getHeaderField("Content-Encoding") ?: connection.contentEncoding,
                    connection.inputStream,
                )
            } catch (_: IOException) {
                connection.disconnect()
                throw IOException("connection failed")
            }
            return OpenedHttp(
                connection,
                current.toString(),
                code,
                connection.contentType,
                encoded.stream,
                encoded.decoded,
            )
        }
        throw IOException("connection failed")
    }
}

fun readLimited(input: InputStream, max: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        total += n
        if (total > max) return null
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

fun charsetOf(contentType: String?): Charset {
    if (contentType == null) return Charsets.UTF_8
    for (part in contentType.split(';').drop(1)) {
        val trimmed = part.trim()
        if (trimmed.startsWith("charset=", ignoreCase = true)) {
            val name = trimmed.substringAfter('=').trim().trim('"')
            return try {
                Charset.forName(name)
            } catch (_: Exception) {
                Charsets.UTF_8
            }
        }
    }
    return Charsets.UTF_8
}
