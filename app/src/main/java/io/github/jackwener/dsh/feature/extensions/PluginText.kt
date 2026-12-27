package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.session.InvisibleText

/**
 * Plugin metadata is third-party text rendered in the app UI. Display copies strip invisible control
 * code points (bidirectional overrides, zero-width controls, tag characters) so the user sees what
 * the metadata actually says; the raw engine/plugin data is never modified.
 */
internal object PluginText {
    fun clean(s: String): String = InvisibleText.strip(s)
    fun hasHidden(s: String?): Boolean = !s.isNullOrEmpty() && InvisibleText.hasInvisible(s)

    fun hasHidden(plugin: ExtPlugin): Boolean =
        hasHidden(plugin.name) ||
            plugin.title?.values?.values?.any(::hasHidden) == true ||
            plugin.description?.values?.values?.any(::hasHidden) == true ||
            plugin.tools.any(::hasHidden) || plugin.skills.any(::hasHidden) || plugin.commands.any(::hasHidden)

    fun hasHidden(entry: MarketEntry): Boolean =
        hasHidden(entry.name) || entry.title?.values?.values?.any(::hasHidden) == true ||
            entry.description?.values?.values?.any(::hasHidden) == true

    fun hasHidden(title: String?, description: String?, tools: List<String>, commands: List<String>): Boolean =
        hasHidden(title) || hasHidden(description) || tools.any(::hasHidden) || commands.any(::hasHidden)
}
