package tv.playlist.app.home

data class PreviewEntry(
    val entryKey: String,
    val title: String,
    val number: String,
    val group: String,
    val logoUrl: String?,
)

data class StoredPreviewProgram(val programId: Long, val entryKey: String)

data class PreviewProgramDiff(
    val insert: List<PreviewEntry>,
    val update: List<Pair<Long, PreviewEntry>>,
    val delete: List<Long>,
)

fun diffPreviewPrograms(
    existing: List<StoredPreviewProgram>,
    desired: List<PreviewEntry>,
): PreviewProgramDiff {
    val delete = mutableListOf<Long>()
    val canonical = HashMap<String, StoredPreviewProgram>()
    for ((key, rows) in existing.groupBy { it.entryKey }) {
        val sorted = rows.sortedBy { it.programId }
        canonical[key] = sorted.first()
        delete += sorted.drop(1).map { it.programId }
    }
    val insert = mutableListOf<PreviewEntry>()
    val update = mutableListOf<Pair<Long, PreviewEntry>>()
    val desiredKeys = desired.mapTo(HashSet()) { it.entryKey }
    for (entry in desired) {
        val row = canonical[entry.entryKey]
        if (row == null) insert += entry else update += row.programId to entry
    }
    for ((key, row) in canonical) {
        if (key !in desiredKeys) delete += row.programId
    }
    return PreviewProgramDiff(insert, update, delete)
}
