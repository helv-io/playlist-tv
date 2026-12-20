package tv.playlist.app.net

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

class HeaderHttpDataSource private constructor(
    private val shared: SharedHeaders,
    private val userAgent: String,
    private val connectTimeoutMs: Int,
    private val readTimeoutMs: Int,
) : BaseDataSource(true), HttpDataSource {
    class Factory(
        private val userAgent: String,
        private val connectTimeoutMs: Int,
        private val readTimeoutMs: Int,
    ) : HttpDataSource.Factory {
        private val shared = SharedHeaders()

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
            shared.set(defaultRequestProperties)
            return this
        }

        override fun createDataSource(): HttpDataSource =
            HeaderHttpDataSource(shared, userAgent, connectTimeoutMs, readTimeoutMs)
    }

    private val localHeaders = LinkedHashMap<String, String>()
    private var openedHttp: OpenedHttp? = null
    private var input: InputStream? = null
    private var uri: Uri? = null
    private var bytesRemaining: Long = 0
    private var opened = false
    private var responseCode: Int = -1
    private var responseHeaders: Map<String, List<String>> = emptyMap()

    override fun setRequestProperty(name: String, value: String) {
        synchronized(localHeaders) { localHeaders[name] = value }
    }

    override fun clearRequestProperty(name: String) {
        synchronized(localHeaders) { localHeaders.remove(name) }
    }

    override fun clearAllRequestProperties() {
        synchronized(localHeaders) { localHeaders.clear() }
    }

    override fun getResponseCode(): Int = responseCode

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun getUri(): Uri? = uri

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val headers = LinkedHashMap<String, String>()
        headers.putAll(shared.get())
        synchronized(localHeaders) { headers.putAll(localHeaders) }
        headers.putAll(dataSpec.httpRequestHeaders)
        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                ""
            } else {
                (dataSpec.position + dataSpec.length - 1).toString()
            }
            headers["Range"] = "bytes=${dataSpec.position}-$end"
        }
        val method = when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_POST -> "POST"
            DataSpec.HTTP_METHOD_HEAD -> "HEAD"
            else -> "GET"
        }
        try {
            val http = JavaHttp.open(
                HttpRequest(
                    url = dataSpec.uri.toString(),
                    method = method,
                    headers = headers,
                    body = dataSpec.httpBody,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    userAgent = userAgent,
                ),
            )
            openedHttp = http
            responseCode = http.responseCode
            responseHeaders = http.connection.headerFields
                .filterKeys { it != null }
                .mapValues { it.value }
            if (!http.decodedContentEncoding && http.responseCode == 200 && dataSpec.position > 0) {
                skipFully(http.stream, dataSpec.position)
            }
            val reported = http.connection.contentLengthLong
            bytesRemaining = when {
                // Content-Length is the compressed size, which is not how many decoded bytes follow.
                http.decodedContentEncoding -> C.LENGTH_UNSET.toLong()
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                reported >= 0 && http.responseCode == 200 && dataSpec.position > 0 ->
                    (reported - dataSpec.position).coerceAtLeast(0)
                reported >= 0 -> reported
                else -> C.LENGTH_UNSET.toLong()
            }
            input = http.stream
            uri = Uri.parse(http.finalUrl)
            transferStarted(dataSpec)
            opened = true
            return bytesRemaining
        } catch (e: HttpStatusException) {
            closeQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                e.code,
                null,
                null,
                emptyMap(),
                dataSpec,
                ByteArray(0),
            )
        } catch (e: IOException) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val n = try {
            stream.read(buffer, offset, toRead)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                IOException("connection failed"),
                DataSpec.Builder().setUri(uri ?: Uri.EMPTY).build(),
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        if (n == -1) {
            if (bytesRemaining == C.LENGTH_UNSET.toLong() || bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
            throw EOFException()
        }
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= n
        bytesTransferred(n)
        return n
    }

    override fun close() {
        closeQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun closeQuietly() {
        try {
            input?.close()
        } catch (_: IOException) {
        }
        input = null
        openedHttp?.close()
        openedHttp = null
        uri = null
    }

    private fun skipFully(stream: InputStream, bytes: Long) {
        var left = bytes
        val buffer = ByteArray(8192)
        while (left > 0) {
            val n = stream.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (n < 0) throw EOFException()
            left -= n
        }
    }
}

class SharedHeaders {
    private val lock = Any()
    private var map: Map<String, String> = emptyMap()

    fun set(values: Map<String, String>) {
        synchronized(lock) { map = HashMap(values) }
    }

    fun get(): Map<String, String> = synchronized(lock) { HashMap(map) }
}
