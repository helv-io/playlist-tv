package tv.playlist.app.setup

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import tv.playlist.app.grid.GridBudget
import tv.playlist.app.grid.GridInput
import tv.playlist.app.grid.GridStore
import tv.playlist.app.grid.MAX_GRIDS
import tv.playlist.app.grid.gridChannelKey
import tv.playlist.app.grid.gridNumbers
import tv.playlist.app.grid.normalizeGrid
import tv.playlist.app.m3u.M3uParser
import tv.playlist.app.m3u.channelKey
import tv.playlist.app.net.PlaylistClient
import tv.playlist.app.net.formatHeaderBlock
import tv.playlist.app.net.parseHeaderBlock
import tv.playlist.app.store.Playlist
import tv.playlist.app.store.PlaylistStore
import tv.playlist.app.sync.ChannelSync
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SetupServer(context: Context) {
    private val app = context.applicationContext
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val running = AtomicBoolean(true)
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "playlist-setup-io").apply { isDaemon = true }
    }
    private val lock = Any()
    private var channels = listOf<PhoneChannel>()
    private var prefs = loadPrefs()
    @Volatile var port: Int = 0
        private set
    @Volatile var url: String = ""
        private set

    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        val server = ServerSocket(0, 32, InetAddress.getByName("0.0.0.0"))
        socket = server
        port = server.localPort
        publishUrl()
        thread = Thread({
            while (running.get()) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                Thread({ handle(client) }, "playlist-setup-conn").apply { isDaemon = true }.start()
            }
        }, "playlist-setup").apply {
            isDaemon = true
            start()
        }
        io.execute { refreshChannels() }
    }

    fun stop() {
        running.set(false)
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        io.shutdownNow()
    }

    fun refreshAddress() {
        publishUrl()
    }

    private fun publishUrl() {
        val host = lanIpv4() ?: "127.0.0.1"
        url = "http://$host:$port/s/$token/"
    }

    private fun handle(client: java.net.Socket) {
        client.use { socket ->
            socket.soTimeout = 8000
            val remote = socket.inetAddress
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            if (!isLanAddress(remote)) {
                write(output, 403, """{"error":"LAN only"}""", "application/json; charset=utf-8")
                return
            }
            val headerBytes = readHeaders(input) ?: return
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            val request = lines.firstOrNull()?.split(" ") ?: return
            if (request.size < 2) return
            val method = request[0]
            val path = request[1].substringBefore("?")
            val match = Regex("^/s/([0-9a-f]+)(/.*)?$").find(path)
            if (match == null || !tokensMatch(match.groupValues[1], token)) {
                write(output, 401, """{"error":"This setup link has expired"}""", "application/json; charset=utf-8")
                return
            }
            var rest = match.groupValues[2].ifEmpty { "/" }
            if (rest.length > 1 && rest.endsWith("/")) rest = rest.dropLast(1)
            val length = lines.firstNotNullOfOrNull { line ->
                if (line.startsWith("Content-Length:", ignoreCase = true)) line.substringAfter(":").trim().toIntOrNull() else null
            } ?: 0
            if (length > 65536) {
                write(output, 400, """{"error":"That value is too long."}""", "application/json; charset=utf-8")
                return
            }
            val body = if (length > 0) readBytes(input, length).toString(Charsets.UTF_8) else ""
            route(method, rest, body, output)
        }
    }

    private fun route(method: String, path: String, body: String, output: BufferedOutputStream) {
        when {
            method == "GET" && (path == "/" || path == "/index.html") ->
                asset(output, "phone/index.html", "text/html; charset=utf-8")
            method == "GET" && path == "/phone.css" -> asset(output, "phone/phone.css", "text/css; charset=utf-8")
            method == "GET" && path == "/phone.js" -> asset(output, "phone/phone.js", "text/javascript; charset=utf-8")
            method == "GET" && path == "/theme.json" -> asset(output, "theme.json", "application/json; charset=utf-8")
            method == "GET" && path == "/api/state" -> write(output, 200, stateJson(), "application/json; charset=utf-8")
            method == "POST" && path == "/api/hello" -> {
                SetupBridge.toast("Phone connected")
                write(output, 200, stateJson(), "application/json; charset=utf-8")
            }
            method == "POST" && path == "/api/playlist" -> savePlaylist(body, output)
            method == "POST" && path == "/api/delete" -> deletePlaylist(body, output)
            method == "POST" && path == "/api/validate" -> validate(body, output)
            method == "POST" && path == "/api/grid" -> saveGrid(body, output)
            method == "POST" && path == "/api/grid-delete" -> deleteGrid(body, output)
            method == "POST" && path == "/api/channel" -> updateChannel(body, output)
            method == "POST" && path == "/api/remote" -> remote(body, output)
            else -> write(output, 404, """{"error":"Not found"}""", "application/json; charset=utf-8")
        }
    }

    private fun savePlaylist(body: String, output: BufferedOutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            write(output, 400, """{"error":"Could not read that."}""", "application/json; charset=utf-8")
            return
        }
        val store = PlaylistStore(app)
        val existing = json.optString("id").let { if (it.isBlank()) null else store.find(it) }
        val playlist = try {
            playlistFrom(json, existing)
        } catch (e: IllegalArgumentException) {
            write(output, 400, JSONObject().put("error", e.message ?: "Could not save.").toString(), "application/json; charset=utf-8")
            return
        }
        store.save(playlist)
        store.requestManualSync()
        io.execute {
            runCatching { ChannelSync(app).sync(includePlaceholders = true) }
            refreshChannels()
        }
        SetupBridge.toast("Saved from phone")
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    private fun deletePlaylist(body: String, output: BufferedOutputStream) {
        val id = try {
            JSONObject(body).optString("id")
        } catch (_: Exception) {
            ""
        }
        if (id.isBlank()) {
            write(output, 400, """{"error":"Could not save."}""", "application/json; charset=utf-8")
            return
        }
        val store = PlaylistStore(app)
        store.delete(id)
        store.requestManualSync()
        io.execute {
            runCatching { ChannelSync(app).sync(includePlaceholders = true) }
            refreshChannels()
        }
        SetupBridge.toast("Saved from phone")
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    private fun saveGrid(body: String, output: BufferedOutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            write(output, 400, """{"error":"Could not read that."}""", "application/json; charset=utf-8")
            return
        }
        val store = GridStore(app)
        val id = json.optString("id").ifBlank { null }
        val cells = json.optJSONArray("cells")?.let { array -> List(array.length()) { array.optString(it) } }
        val input = GridInput(
            id = id,
            name = if (json.has("name")) json.optString("name") else null,
            layout = if (json.has("layout")) json.optString("layout") else null,
            cells = cells,
        )
        val grid = try {
            normalizeGrid(input, id?.let { store.find(it) }, GridStore.layouts(app)) { randomId() }
        } catch (e: IllegalArgumentException) {
            write(output, 400, JSONObject().put("error", e.message ?: "Could not save.").toString(), "application/json; charset=utf-8")
            return
        }
        if (!store.save(grid)) {
            write(output, 400, JSONObject().put("error", "Delete a grid first. This TV keeps up to $MAX_GRIDS.").toString(), "application/json; charset=utf-8")
            return
        }
        afterGridChange(grid.id)
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    private fun deleteGrid(body: String, output: BufferedOutputStream) {
        val id = try {
            JSONObject(body).optString("id")
        } catch (_: Exception) {
            ""
        }
        if (id.isBlank()) {
            write(output, 400, """{"error":"Could not save."}""", "application/json; charset=utf-8")
            return
        }
        GridStore(app).delete(id)
        afterGridChange(id)
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    private fun afterGridChange(id: String) {
        synchronized(lock) { channels = channels.filterNot { it.grid } + gridChannels(channels.filterNot { it.grid }) }
        io.execute {
            runCatching { ChannelSync(app).sync(includePlaceholders = true) }
            refreshChannels()
        }
        SetupBridge.toast("Saved from phone")
        SetupBridge.command("grid", gridChannelKey(id))
    }

    private fun gridChannels(rows: List<PhoneChannel>): List<PhoneChannel> {
        val grids = GridStore(app).list()
        val numbers = gridNumbers(rows.map { it.number }, grids.size)
        return grids.mapIndexed { index, grid ->
            PhoneChannel(gridChannelKey(grid.id), grid.name, numbers[index], "Grids", hidden = false, favorite = false, grid = true)
        }
    }

    private fun randomId(): String =
        ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun validate(body: String, output: BufferedOutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            write(output, 400, """{"error":"Could not read that."}""", "application/json; charset=utf-8")
            return
        }
        val playlist = try {
            playlistFrom(json, null)
        } catch (e: IllegalArgumentException) {
            write(output, 400, JSONObject().put("error", e.message ?: "Could not read that playlist").toString(), "application/json; charset=utf-8")
            return
        }
        val count = try {
            val text = PlaylistClient().fetchText(playlist)
            M3uParser.parse(text, playlist.url).size
        } catch (e: Exception) {
            write(output, 400, JSONObject().put("error", e.message ?: "Could not read that playlist").toString(), "application/json; charset=utf-8")
            return
        }
        write(output, 200, JSONObject().put("channels", count).toString(), "application/json; charset=utf-8")
    }

    private fun updateChannel(body: String, output: BufferedOutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            write(output, 400, """{"error":"Could not save."}""", "application/json; charset=utf-8")
            return
        }
        val key = json.optString("key")
        if (key.isBlank()) {
            write(output, 400, """{"error":"Could not save."}""", "application/json; charset=utf-8")
            return
        }
        synchronized(lock) {
            var hidden = prefs.hidden.toMutableSet()
            var favorite = prefs.favorite.toMutableSet()
            var order = prefs.order
            if (json.has("hidden")) {
                if (json.optBoolean("hidden")) hidden.add(key) else hidden.remove(key)
            }
            if (json.has("favorite")) {
                if (json.optBoolean("favorite")) favorite.add(key) else favorite.remove(key)
            }
            if (json.optString("move") == "up" || json.optString("move") == "down") {
                val keys = orderedKeys(channels.map { it.key }, order.ifEmpty { channels.map { it.key } })
                order = moveKey(keys, key, if (json.optString("move") == "up") -1 else 1)
            }
            prefs = ChannelPrefsData(order, hidden, favorite)
            savePrefs(prefs)
        }
        SetupBridge.toast("Saved from phone")
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    private fun remote(body: String, output: BufferedOutputStream) {
        val json = try {
            JSONObject(body)
        } catch (_: Exception) {
            write(output, 400, """{"error":"Could not do that."}""", "application/json; charset=utf-8")
            return
        }
        val action = json.optString("action")
        if (action != "up" && action != "down" && action != "play") {
            write(output, 400, """{"error":"Could not do that."}""", "application/json; charset=utf-8")
            return
        }
        SetupBridge.command(action, json.optString("key"))
        write(output, 200, stateJson(), "application/json; charset=utf-8")
    }

    fun refreshChannels() {
        val store = PlaylistStore(app)
        val rows = ArrayList<PhoneChannel>()
        for (playlist in store.list()) {
            val entries = try {
                M3uParser.parse(PlaylistClient().fetchText(playlist), playlist.url)
            } catch (_: Exception) {
                continue
            }
            entries.forEachIndexed { index, entry ->
                rows.add(
                    PhoneChannel(
                        key = channelKey(playlist.id, entry.key),
                        name = entry.name,
                        number = entry.number?.takeIf { it.isNotBlank() } ?: (index + 1).toString(),
                        group = entry.group,
                        hidden = false,
                        favorite = false,
                    ),
                )
            }
        }
        synchronized(lock) { channels = rows + gridChannels(rows) }
    }

    private fun playlistFrom(json: JSONObject, existing: Playlist?): Playlist {
        val url = json.optString("url", existing?.url ?: "").trim()
        if (url.length > 4096) throw IllegalArgumentException("That value is too long.")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw IllegalArgumentException("Playlist URL must start with http:// or https://.")
        }
        val name = if (json.has("name")) json.optString("name").trim() else existing?.name ?: ""
        if (name.length > 80) throw IllegalArgumentException("That value is too long.")
        val user = if (json.has("user")) json.optString("user") else existing?.username ?: ""
        val password = if (json.has("password")) json.optString("password") else existing?.password ?: ""
        if (user.contains('\n') || user.contains('\r') || password.contains('\n') || password.contains('\r')) {
            throw IllegalArgumentException("Username and password cannot contain line breaks.")
        }
        val headers = if (json.has("headers")) {
            try {
                parseHeaderBlock(json.optString("headers"))
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("Headers must be one Name: value per line.")
            }
        } else {
            existing?.headers ?: emptyList()
        }
        return Playlist(
            id = existing?.id ?: json.optString("id").ifBlank { UUID.randomUUID().toString() },
            name = name,
            url = url,
            cacheStreams = if (json.has("cache")) json.optBoolean("cache") else existing?.cacheStreams ?: false,
            username = user,
            password = password,
            showOnHome = if (json.has("showOnHome")) json.optBoolean("showOnHome") else existing?.showOnHome ?: true,
            headers = headers,
            useLastFrame = if (json.has("useLastFrame")) json.optBoolean("useLastFrame") else existing?.useLastFrame ?: true,
        )
    }

    private fun stateJson(): String {
        val store = PlaylistStore(app)
        val playlists = JSONArray()
        for (playlist in store.list()) {
            playlists.put(
                JSONObject()
                    .put("id", playlist.id)
                    .put("name", playlist.name)
                    .put("url", playlist.url)
                    .put("cache", playlist.cacheStreams)
                    .put("user", playlist.username)
                    .put("password", playlist.password)
                    .put("headers", formatHeaderBlock(playlist.headers))
                    .put("showOnHome", playlist.showOnHome)
                    .put("useLastFrame", playlist.useLastFrame),
            )
        }
        val shown: List<PhoneChannel>
        val current = SetupBridge.now
        synchronized(lock) {
            shown = decorateChannels(channels, prefs)
        }
        val channelJson = JSONArray()
        for (row in shown) {
            channelJson.put(
                JSONObject()
                    .put("key", row.key)
                    .put("name", row.name)
                    .put("number", row.number)
                    .put("group", row.group)
                    .put("hidden", row.hidden)
                    .put("favorite", row.favorite)
                    .put("grid", row.grid),
            )
        }
        val now = if (current == null) {
            JSONObject.NULL
        } else {
            JSONObject().put("key", current.key).put("name", current.name).put("number", current.number)
        }
        val grids = JSONArray()
        for (grid in GridStore(app).list()) {
            grids.put(
                JSONObject()
                    .put("id", grid.id)
                    .put("name", grid.name)
                    .put("layout", grid.layout)
                    .put("cells", JSONArray(grid.cells)),
            )
        }
        val root = JSONObject()
            .put("playlists", playlists)
            .put("channels", channelJson)
            .put("grids", grids)
            .put("layouts", JSONObject(GridStore.layoutsJson(app)))
            .put("liveMax", GridBudget.liveMax(app))
            .put("schema", schemaJson())
            .put("theme", JSONObject(app.assets.open("theme.json").bufferedReader().readText()))
        if (current == null) root.put("now", JSONObject.NULL) else root.put("now", now)
        return root.toString()
    }

    fun storedPrefs(): ChannelPrefsData = synchronized(lock) { prefs }

    private fun schemaJson(): JSONArray {
        val root = JSONObject(app.assets.open("settings.json").bufferedReader().readText())
        val fields = root.getJSONArray("playlist")
        val out = JSONArray()
        for (i in 0 until fields.length()) {
            val field = fields.getJSONObject(i)
            val platforms = field.optJSONArray("platforms")
            if (platforms != null) {
                var keep = false
                for (p in 0 until platforms.length()) if (platforms.getString(p) == "android") keep = true
                if (!keep) continue
            }
            out.put(field)
        }
        return out
    }

    private fun loadPrefs(): ChannelPrefsData = readStoredChannelPrefs(app)

    private fun savePrefs(data: ChannelPrefsData) {
        val json = JSONObject()
            .put("order", JSONArray(data.order))
            .put("hidden", JSONArray(data.hidden.toList()))
            .put("favorite", JSONArray(data.favorite.toList()))
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, json.toString()).apply()
    }

    private fun JSONArray?.toList(): List<String> {
        if (this == null) return emptyList()
        return List(length()) { optString(it) }
    }

    private fun asset(output: BufferedOutputStream, name: String, type: String) {
        val bytes = app.assets.open(name).use { it.readBytes() }
        write(output, 200, bytes, type)
    }

    private fun write(output: BufferedOutputStream, status: Int, body: String, type: String) {
        write(output, status, body.toByteArray(Charsets.UTF_8), type)
    }

    private fun write(output: BufferedOutputStream, status: Int, body: ByteArray, type: String) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            else -> "Not Found"
        }
        val header = "HTTP/1.1 $status $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray? {
        val out = ArrayList<Byte>(2048)
        while (out.size < 16384) {
            val value = input.read()
            if (value < 0) return null
            out.add(value.toByte())
            if (out.size >= 4 &&
                out[out.size - 4] == 13.toByte() &&
                out[out.size - 3] == 10.toByte() &&
                out[out.size - 2] == 13.toByte() &&
                out[out.size - 1] == 10.toByte()
            ) {
                return out.toByteArray()
            }
        }
        return null
    }

    private fun readBytes(input: BufferedInputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n < 0) break
            offset += n
        }
        return out
    }

    companion object {
        const val PREFS = "setup"
        const val KEY = "channel_prefs"
    }
}

fun readStoredChannelPrefs(context: Context): ChannelPrefsData {
    val raw = context.getSharedPreferences(SetupServer.PREFS, Context.MODE_PRIVATE).getString(SetupServer.KEY, "") ?: ""
    if (raw.isBlank()) return ChannelPrefsData()
    return try {
        val json = JSONObject(raw)
        fun strings(name: String): List<String> {
            val array = json.optJSONArray(name) ?: return emptyList()
            return List(array.length()) { array.optString(it) }
        }
        ChannelPrefsData(
            order = strings("order"),
            hidden = strings("hidden").toSet(),
            favorite = strings("favorite").toSet(),
        )
    } catch (_: Exception) {
        ChannelPrefsData()
    }
}
