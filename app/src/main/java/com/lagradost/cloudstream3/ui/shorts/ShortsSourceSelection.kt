package com.lagradost.cloudstream3.ui.shorts

/**
 * Resolves the feed source setting.
 *
 * An empty explicit selection means all available sources; archived sources are always excluded.
 * Keeping this policy in one pure helper prevents the UI, saved-feed restore and search workers
 * from interpreting the same preference differently.
 */
internal object ShortsSourceSelection {
    fun resolve(
        available: Collection<String>,
        selected: Collection<String>,
        archived: Collection<String>,
    ): List<String> {
        val selectedSet = selected.toSet()
        val archivedSet = archived.toSet()
        return available.asSequence()
            .distinct()
            .filter { it !in archivedSet && (selectedSet.isEmpty() || it in selectedSet) }
            .toList()
    }

    fun allows(
        source: String,
        selected: Collection<String>,
        archived: Collection<String>,
    ): Boolean =
        source !in archived && (selected.isEmpty() || source in selected)
}
