package tv.playlist.app.update

/**
 * Minimal semantic version parsing and comparison for release tags.
 * Accepts an optional leading "v", 1 to 3 numeric parts, and an optional
 * pre-release suffix ("-rc1", "-beta.2") or build metadata ("+7").
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        compareValues(major, other.major).let { if (it != 0) return it }
        compareValues(minor, other.minor).let { if (it != 0) return it }
        compareValues(patch, other.patch).let { if (it != 0) return it }
        // A release is newer than any of its pre-releases: 1.3.0 > 1.3.0-rc1.
        if (preRelease.isEmpty() && other.preRelease.isNotEmpty()) return 1
        if (preRelease.isNotEmpty() && other.preRelease.isEmpty()) return -1
        for (i in 0 until minOf(preRelease.size, other.preRelease.size)) {
            val a = preRelease[i]
            val b = other.preRelease[i]
            val an = a.toIntOrNull()
            val bn = b.toIntOrNull()
            val c = when {
                an != null && bn != null -> an.compareTo(bn)
                an != null -> -1
                bn != null -> 1
                else -> a.compareTo(b)
            }
            if (c != 0) return c
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    companion object {
        private val PATTERN = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

        fun parse(raw: String?): SemVer? {
            val text = raw?.trim().orEmpty()
            val m = PATTERN.matchEntire(text) ?: return null
            val pre = m.groupValues[4].takeIf { it.isNotEmpty() }?.split('.') ?: emptyList()
            return SemVer(
                m.groupValues[1].toIntOrNull() ?: return null,
                m.groupValues[2].ifEmpty { "0" }.toIntOrNull() ?: return null,
                m.groupValues[3].ifEmpty { "0" }.toIntOrNull() ?: return null,
                pre,
            )
        }

        /** True when [candidate] is a valid version strictly newer than [current]. */
        fun isNewer(candidate: String?, current: String?): Boolean {
            val a = parse(candidate) ?: return false
            val b = parse(current) ?: return false
            return a > b
        }
    }
}
