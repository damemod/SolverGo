package io.github.jackwener.dsh.feature.settings

/** Localised settings search (Mika's index idea, without a parallel keyword table). */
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
}
