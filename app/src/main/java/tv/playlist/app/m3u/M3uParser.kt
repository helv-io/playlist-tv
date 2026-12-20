package tv.playlist.app.m3u

data class M3uEntry(
    val key: String,
    val name: String,
    val group: String,
    val logo: String?,
    val number: String?,
    val url: String,
)

fun List<M3uEntry>.findByKey(key: String): M3uEntry? = firstOrNull { it.key == key }

object M3uParser {
    private val attributes = Regex(
        """([A-Za-z0-9-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""",
    )

    fun parse(text: String, playlistUrl: String?): List<M3uEntry> {
        val used = HashSet<String>()
        val out = ArrayList<M3uEntry>()
        var pending: RawExtInf? = null
        var stickyGroup: String? = null
        for (rawLine in text.removePrefix("\uFEFF").split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTGRP:", ignoreCase = true)) {
                stickyGroup = line.substringAfter(':').trim().ifBlank { null }
                continue
            }
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                pending = parseExtInf(line)
                continue
            }
            if (line.startsWith("#")) continue
            val ext = pending ?: continue
            pending = null
            val url = resolveUrl(playlistUrl, line) ?: continue
            val explicit = ext.name.ifBlank { ext.tvgName }
            val baseKey = when {
                ext.tvgId.isNotEmpty() -> ext.tvgId
                explicit.isNotEmpty() -> explicit
                else -> "u" + sha256Hex(url).take(16)
            }
            val key = uniqueKey(baseKey, used)
            val group = ext.group.ifBlank { stickyGroup.orEmpty() }
            out += M3uEntry(
                key = key,
                name = explicit.ifBlank { ext.tvgId.ifBlank { "Channel" } },
                group = group,
                logo = ext.logo?.let { resolveUrl(playlistUrl, it) },
                number = ext.number,
                url = url,
            )
        }
        return out
    }

    private fun uniqueKey(base: String, used: MutableSet<String>): String {
        val bounded = boundKey(base)
        if (used.add(bounded)) return bounded
        var n = 2
        while (true) {
            val candidate = boundKey("$base#$n")
            if (used.add(candidate)) return candidate
            n++
        }
    }

    private fun boundKey(key: String): String {
        if (key.length <= 240) return key
        return key.take(80) + "#" + sha256Hex(key).take(16)
    }

    private fun parseExtInf(line: String): RawExtInf {
        val body = line.substringAfter(':')
        val (meta, displayName) = splitExtInf(body)
        val space = meta.indexOfFirst { it.isWhitespace() }
        val attrText = if (space < 0) "" else meta.substring(space + 1)
        val attrs = LinkedHashMap<String, String>()
        for (match in attributes.findAll(attrText)) {
            val key = match.groupValues[1].lowercase()
            val value = when {
                match.groups[2] != null -> match.groups[2]!!.value
                match.groups[3] != null -> match.groups[3]!!.value
                match.groups[4] != null -> match.groups[4]!!.value
                else -> ""
            }
            attrs[key] = value.trim()
        }
        return RawExtInf(
            tvgId = attrs["tvg-id"].orEmpty(),
            tvgName = attrs["tvg-name"].orEmpty(),
            name = displayName,
            group = attrs["group-title"].orEmpty(),
            logo = attrs["tvg-logo"]?.takeIf { it.isNotEmpty() },
            number = attrs["tvg-chno"]?.takeIf { it.isNotEmpty() },
        )
    }

    private fun splitExtInf(body: String): Pair<String, String> {
        var quote: Char? = null
        for (i in body.indices) {
            val c = body[i]
            if (quote != null) {
                if (c == quote) quote = null
            } else {
                when (c) {
                    '"', '\'' -> quote = c
                    ',' -> return body.substring(0, i).trim() to body.substring(i + 1).trim()
                }
            }
        }
        return body.trim() to ""
    }

    private data class RawExtInf(
        val tvgId: String,
        val tvgName: String,
        val name: String,
        val group: String,
        val logo: String?,
        val number: String?,
    )
}
