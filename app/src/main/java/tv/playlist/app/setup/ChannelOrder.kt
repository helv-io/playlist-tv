package tv.playlist.app.setup

data class PhoneChannel(
    val key: String,
    val name: String,
    val number: String,
    val group: String,
    val hidden: Boolean,
    val favorite: Boolean,
    val grid: Boolean = false,
)

data class ChannelPrefsData(
    val order: List<String> = emptyList(),
    val hidden: Set<String> = emptySet(),
    val favorite: Set<String> = emptySet(),
)

fun orderedKeys(keys: List<String>, order: List<String>): List<String> {
    val rank = HashMap<String, Int>()
    order.forEachIndexed { index, key -> if (key !in rank) rank[key] = index }
    val known = keys.filter { it in rank }.sortedBy { rank.getValue(it) }
    val rest = keys.filter { it !in rank }
    return known + rest
}

fun moveKey(keys: List<String>, key: String, dir: Int): List<String> {
    val list = keys.toMutableList()
    val index = list.indexOf(key)
    val next = index + dir
    if (index < 0 || next !in list.indices) return list
    val swap = list[index]
    list[index] = list[next]
    list[next] = swap
    return list
}

fun decorateChannels(
    rows: List<PhoneChannel>,
    prefs: ChannelPrefsData,
): List<PhoneChannel> {
    val byKey = rows.associateBy { it.key }
    return orderedKeys(rows.map { it.key }, prefs.order).mapNotNull { key ->
        val row = byKey[key] ?: return@mapNotNull null
        row.copy(hidden = key in prefs.hidden, favorite = key in prefs.favorite)
    }
}

fun playbackChannels(rows: List<PhoneChannel>, prefs: ChannelPrefsData): List<PhoneChannel> =
    decorateChannels(rows, prefs).filterNot { it.hidden }
