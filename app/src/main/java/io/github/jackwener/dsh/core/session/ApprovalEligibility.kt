package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 审批范围收窄的确定性纯函数：以下两类调用不得合并弹卡、不得进会话授权，也不得由默认 Full 档免审：
 * - 裸坐标屏幕动作：目标只能由屏幕像素确定，审批时无法验证命中哪个控件或哪段文本；
 * - 高后果 `adb_op` 操作：与专用危险工具（如 setting_put）同等后果，不能因走结构化通道而降级为免审。
 */
object ApprovalEligibility {
    private val COORDINATE_KEYS = setOf("x", "y", "x1", "y1", "x2", "y2")
    private val ONCE_ADB_OPS = setOf(
        "SETTINGS_PUT", "PM_ENABLE", "PM_DISABLE", "AM_START", "AM_FORCE_STOP", "APP_OPS_SET",
    )

    fun requiresOnce(tool: String, argsJson: String?): Boolean {
        if (argsJson.isNullOrBlank()) return false
        val obj = runCatching { RpcJson.parseToJsonElement(argsJson) as? JsonObject }.getOrNull() ?: return false
        if (tool.startsWith("screen_")) {
            return obj.keys.any { it in COORDINATE_KEYS && !obj[it].toString().equals("null", ignoreCase = true) }
        }
        if (tool == "adb_op") {
            return (obj["op"] as? JsonPrimitive)?.contentOrNull in ONCE_ADB_OPS
        }
        return false
    }
}
