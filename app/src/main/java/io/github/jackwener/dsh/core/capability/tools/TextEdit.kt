package io.github.jackwener.dsh.core.capability.tools

/** Result of an exact literal replacement in a text file. */
internal sealed interface EditOutcome {
    data class Replaced(val text: String, val count: Int) : EditOutcome
    object NotFound : EditOutcome
    data class Ambiguous(val count: Int) : EditOutcome
}

/** Pure, literal (non-regex) text replacement used by file_write's edit mode. */
internal object TextEdit {
    fun replaceExact(text: String, old: String, new: String, all: Boolean): EditOutcome {
        require(old.isNotEmpty()) { "old must not be empty" }
        var count = 0
        var from = 0
        while (true) {
            val i = text.indexOf(old, from)
            if (i < 0) break
            count++
            from = i + old.length
        }
        if (count == 0) return EditOutcome.NotFound
        if (count > 1 && !all) return EditOutcome.Ambiguous(count)
        val updated = if (all) {
            text.replace(old, new)
        } else {
            val i = text.indexOf(old)
            text.substring(0, i) + new + text.substring(i + old.length)
        }
        return EditOutcome.Replaced(updated, count)
    }
}
