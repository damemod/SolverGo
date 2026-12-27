package io.github.jackwener.dsh.feature.overview

import io.github.jackwener.dsh.core.session.AuditEntry
import java.util.Locale

/** Positional templates for the read-only suggestion cards. */
internal data class OverviewSuggestionLabels(
    val digestTitle: String,
    val digestDetail: String,
    val digestPrompt: String,
    val frictionTitle: String,
    val frictionDetail: String,
    val frictionPrompt: String,
) {
    companion object {
        val Default = OverviewSuggestionLabels(
            digestTitle = "今日概况",
            digestDetail = "%1\$d 次放行 · %2\$d 次拒绝",
            digestPrompt = "只读总结今天的使用情况与摩擦：放行 %1\$d 次、拒绝 %2\$d 次；给出简要结论，不要修改任何权限或设置。",
            frictionTitle = "分析拒绝：%1\$s",
            frictionDetail = "%1\$d 次审批 · %2\$d 次拒绝",
            frictionPrompt = "只读分析工具 %1\$s 被拒绝的原因（共 %2\$d 次），并建议更精确的授权范围；不要自动修改权限或执行任何操作。",
        )
    }
}

internal data class OverviewSuggestion(val id: String, val title: String, val detail: String, val prompt: String)

private const val MAX_PROMPT_LENGTH = 240
private const val MAX_TOOL_LENGTH = 48

/** Read-only starters from today's audit; nothing here starts a run or changes authorization. */
internal fun overviewSuggestions(audit: List<AuditEntry>, dayStartMs: Long): List<OverviewSuggestion> =
    overviewSuggestions(audit, dayStartMs, OverviewSuggestionLabels.Default)

internal fun overviewSuggestions(
    audit: List<AuditEntry>,
    dayStartMs: Long,
    labels: OverviewSuggestionLabels,
): List<OverviewSuggestion> {
    val today = audit.filter { it.time >= dayStartMs }
    if (today.isEmpty()) return emptyList()
    val (allowed, denied) = dailyDigest(audit, dayStartMs)
    val locale = Locale.getDefault()
    val out = ArrayList<OverviewSuggestion>(2)
    out += OverviewSuggestion(
        id = "digest",
        title = labels.digestTitle,
        detail = format(labels.digestDetail, locale, allowed, denied),
        prompt = bound(format(labels.digestPrompt, locale, allowed, denied)),
    )
    val top = frictionByTool(today).firstOrNull { it.denied > 0 }
    if (top != null && denied > 0) {
        val tool = top.tool.trim().take(MAX_TOOL_LENGTH)
        out += OverviewSuggestion(
            id = "friction:$tool",
            title = format(labels.frictionTitle, locale, tool),
            detail = format(labels.frictionDetail, locale, top.total, top.denied),
            prompt = bound(format(labels.frictionPrompt, locale, tool, top.denied)),
        )
    }
    return out
}

private fun format(template: String, locale: Locale, vararg args: Any): String =
    runCatching { String.format(locale, template, *args) }.getOrDefault(template)

private fun bound(text: String): String = text.trim().take(MAX_PROMPT_LENGTH)
