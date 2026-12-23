package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject

/**
 * 审批范围收窄的确定性纯函数：裸坐标屏幕动作的目标只能由屏幕像素确定，无法在审批时验证它命中哪个
 * 控件或哪段文本，因此同一坐标的重复调用不得合并为一次用户决策，也不得进入会话授权。
 */
object ApprovalEligibility {
    private val COORDINATE_KEYS = setOf("x", "y", "x1", "y1", "x2", "y2")

    fun requiresOnce(tool: String, argsJson: String?): Boolean {
        if (!tool.startsWith("screen_") || argsJson.isNullOrBlank()) return false
        val obj = runCatching { RpcJson.parseToJsonElement(argsJson) as? JsonObject }.getOrNull() ?: return false
        return obj.keys.any { it in COORDINATE_KEYS && !obj[it].toString().equals("null", ignoreCase = true) }
    }
}
