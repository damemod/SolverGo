package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.capability.ScreenPrivacy

/**
 * Read-only snapshot of device state that the user can selectively attach to a prompt.
 * Pure Kotlin (no Android imports) so the serializer and privacy policy are JVM-testable;
 * the caller supplies the values from UsageStats/AppTools, network/Wi-Fi state, SafRootsStore,
 * `notification_list` and device time.
 */
data class StatusBundle(
    val time: String? = null,
    val foreground: String? = null,
    val network: String? = null,
    val safRoots: List<String> = emptyList(),
    val notifications: List<String> = emptyList(),
) {
    enum class Field(val label: String) {
        TIME("时间"),
        FOREGROUND("前台"),
        NETWORK("网络"),
        SAF_ROOTS("SAF 根"),
        NOTIFICATIONS("最近通知摘要"),
    }

    /**
     * Compact model-facing text block. Only [selected] fields are emitted; blank values are omitted.
     * Returns "" when nothing remains. Notification summaries always pass through [redact],
     * which defaults to `ScreenPrivacy`'s built-in mask plus its configured regex rules.
     */
    fun serialize(
        selected: Set<Field> = Field.entries.toSet(),
        redact: (String) -> String = redactor(),
    ): String {
        fun section(field: Field, values: List<String>): Pair<Field, List<String>>? =
            values.map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { field to it }

        val sections = listOfNotNull(
            if (Field.TIME in selected) section(Field.TIME, listOfNotNull(time)) else null,
            if (Field.FOREGROUND in selected) section(Field.FOREGROUND, listOfNotNull(foreground)) else null,
            if (Field.NETWORK in selected) section(Field.NETWORK, listOfNotNull(network)) else null,
            if (Field.SAF_ROOTS in selected) section(Field.SAF_ROOTS, safRoots) else null,
            if (Field.NOTIFICATIONS in selected) section(Field.NOTIFICATIONS, notifications.map(redact)) else null,
        )
        if (sections.isEmpty()) return ""
        return buildString {
            appendLine("状态包 · " + sections.joinToString(" / ") { it.first.label })
            sections.forEach { (field, values) ->
                if (field == Field.NOTIFICATIONS) {
                    appendLine("${field.label}:")
                    values.forEach { appendLine("- $it") }
                } else {
                    appendLine("${field.label}: ${values.joinToString(", ")}")
                }
            }
        }.trimEnd()
    }

    companion object {
        /** Applies ScreenPrivacy's built-in mask and user regex rules to a single text fragment. */
        fun redactor(patterns: Collection<String> = emptyList()): (String) -> String = { raw ->
            ScreenPrivacy.redact(raw, ScreenPrivacy.compile(patterns)) ?: ""
        }
    }
}
