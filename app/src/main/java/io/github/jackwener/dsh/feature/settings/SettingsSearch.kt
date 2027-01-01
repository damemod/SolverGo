package io.github.jackwener.dsh.feature.settings

/** Localised settings search over rendered labels. */
object SettingsSearch {
    fun matches(label: String, query: String): Boolean {
        val q = query.trim()
        return q.isEmpty() || label.contains(q, ignoreCase = true)
    }

    fun <T> filterGroups(
        groups: List<Pair<Int, List<T>>>,
        labelOf: (T) -> String,
        query: String,
    ): List<Pair<Int, List<T>>> = groups.mapNotNull { (title, items) ->
        val found = items.filter { matches(labelOf(it), query) }
        if (found.isEmpty()) null else title to found
    }

    /** Nested rows match on their own label, their description, or extra keywords (comma-separated, localised). */
    fun filterEntries(entries: List<SettingsEntry>, labelOf: (Int) -> String, query: String): List<SettingsEntry> =
        entries.filter { e ->
            matches(labelOf(e.title), query) || e.desc?.let { matches(labelOf(it), query) } == true
                || e.keywords?.let { matches(labelOf(it), query) } == true
        }
}
