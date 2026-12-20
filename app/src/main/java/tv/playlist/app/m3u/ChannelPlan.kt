package tv.playlist.app.m3u

const val CHANNEL_KEY_SEPARATOR = "\u001f"

fun channelKey(playlistId: String, entryKey: String): String =
    playlistId + CHANNEL_KEY_SEPARATOR + entryKey

fun playlistIdOf(channelKey: String): String? {
    val index = channelKey.indexOf(CHANNEL_KEY_SEPARATOR)
    if (index <= 0) return null
    return channelKey.substring(0, index)
}

fun entryKeyOf(channelKey: String): String? {
    val index = channelKey.indexOf(CHANNEL_KEY_SEPARATOR)
    if (index < 0 || index >= channelKey.lastIndex) return null
    return channelKey.substring(index + 1)
}

/**
 * Full `playlistId + entry` keys pass through. A bare tvg-id or entry name, as in
 * `playlisttv://channel/front-porch`, is matched against the synced channels.
 */
fun resolvePlayableKey(raw: String, channelKeys: List<String>): String {
    if (playlistIdOf(raw) != null && entryKeyOf(raw) != null) return raw
    val id = raw.trim()
    if (id.isEmpty()) return raw
    val exact = channelKeys.firstOrNull { entryKeyOf(it) == id }
    if (exact != null) return exact
    return channelKeys.firstOrNull { entryKeyOf(it)?.equals(id, ignoreCase = true) == true } ?: raw
}

data class PlannedChannel(
    val playlistId: String,
    val entryKey: String,
    val channelKey: String,
    val displayName: String,
    val displayNumber: String,
    val group: String,
    val logoUrl: String?,
)

data class ExistingChannel(
    val rowId: Long,
    val channelKey: String,
    val displayName: String,
    val displayNumber: String,
    val group: String,
)

data class ChannelUpdate(val rowId: Long, val channel: PlannedChannel)

data class ChannelDiff(
    val inserts: List<PlannedChannel>,
    val updates: List<ChannelUpdate>,
    val deletes: List<ExistingChannel>,
    val unchanged: List<Pair<Long, PlannedChannel>>,
)

data class ChannelPartition(
    val sync: Map<String, List<ExistingChannel>>,
    val delete: List<ExistingChannel>,
)

fun assignNumbers(declared: List<String?>): List<String> {
    val used = HashSet<String>()
    val out = ArrayList<String>(declared.size)
    for (raw in declared) {
        val wanted = raw?.trim()?.takeIf { it.isNotEmpty() }
        val number = if (wanted != null && used.add(wanted)) {
            wanted
        } else {
            var n = 1
            while (!used.add(n.toString())) n++
            n.toString()
        }
        out += number
    }
    return out
}

fun planPlaylist(playlistId: String, entries: List<M3uEntry>): List<PlannedChannel> {
    val numbers = assignNumbers(entries.map { it.number })
    return entries.mapIndexed { index, entry ->
        PlannedChannel(
            playlistId = playlistId,
            entryKey = entry.key,
            channelKey = channelKey(playlistId, entry.key),
            displayName = entry.name,
            displayNumber = numbers[index],
            group = entry.group,
            logoUrl = entry.logo,
        )
    }
}

fun diffChannels(existing: List<ExistingChannel>, desired: List<PlannedChannel>): ChannelDiff {
    val deletes = mutableListOf<ExistingChannel>()
    val canonical = HashMap<String, ExistingChannel>()
    for ((key, rows) in existing.groupBy { it.channelKey }) {
        val sorted = rows.sortedBy { it.rowId }
        canonical[key] = sorted.first()
        deletes += sorted.drop(1)
    }
    val inserts = mutableListOf<PlannedChannel>()
    val updates = mutableListOf<ChannelUpdate>()
    val unchanged = mutableListOf<Pair<Long, PlannedChannel>>()
    val desiredKeys = desired.mapTo(HashSet()) { it.channelKey }
    for (channel in desired) {
        val row = canonical[channel.channelKey]
        when {
            row == null -> inserts += channel
            row.displayName != channel.displayName ||
                row.displayNumber != channel.displayNumber ||
                row.group != channel.group -> updates += ChannelUpdate(row.rowId, channel)
            else -> unchanged += row.rowId to channel
        }
    }
    for ((key, row) in canonical) {
        if (key !in desiredKeys) deletes += row
    }
    return ChannelDiff(inserts, updates, deletes, unchanged)
}

/**
 * Channels whose playlist failed or was skipped stay out of both lists.
 * Channels for a playlist that is no longer configured are deleted.
 */
fun partitionChannels(
    existing: List<ExistingChannel>,
    syncPlaylistIds: Set<String>,
    leavePlaylistIds: Set<String>,
): ChannelPartition {
    val sync = LinkedHashMap<String, MutableList<ExistingChannel>>()
    // A playlist with no rows yet must still be applied, or the first sync inserts nothing.
    for (id in syncPlaylistIds) {
        if (id !in leavePlaylistIds) sync.getOrPut(id) { mutableListOf() }
    }
    val delete = mutableListOf<ExistingChannel>()
    for (row in existing) {
        val playlistId = playlistIdOf(row.channelKey)
        when {
            playlistId == null -> delete += row
            playlistId in leavePlaylistIds -> Unit
            playlistId in syncPlaylistIds -> sync.getOrPut(playlistId) { mutableListOf() }.add(row)
            else -> delete += row
        }
    }
    return ChannelPartition(sync, delete)
}

fun compareDisplayNumbers(a: String, b: String): Int {
    val aParts = a.split('.')
    val bParts = b.split('.')
    val count = maxOf(aParts.size, bParts.size)
    for (i in 0 until count) {
        val left = aParts.getOrElse(i) { "0" }
        val right = bParts.getOrElse(i) { "0" }
        val ai = left.toIntOrNull()
        val bi = right.toIntOrNull()
        val compared = if (ai != null && bi != null) ai.compareTo(bi) else left.compareTo(right)
        if (compared != 0) return compared
    }
    return a.compareTo(b)
}
