package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.CommandCatalog
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 审批范围收窄的确定性纯函数：以下调用不得合并弹卡、不得进会话授权，也不得由默认 Full 档免审：
 * - 裸坐标屏幕动作：目标只能由屏幕像素确定，审批时无法验证命中哪个控件或哪段文本；
 * - 高后果 `adb_op` 操作：与专用危险工具（如 setting_put）同等后果，不能因走结构化通道而降级为免审。
 *
 * 另外，任何没有确定性只读接口核对前提的非 read 工具（`preflightVerifiable=false`）也按
 * 逐次确认处理；会话级「全能力」开关是 shell 通道按权限档执行的唯一例外，见 [canDelegate]。
 */
object ApprovalEligibility {
    private val COORDINATE_KEYS = setOf("x", "y", "x1", "y1", "x2", "y2")
    /**
     * 裸坐标屏幕动作与高后果 `adb_op` 操作：必须逐次决定，不进预设免审、不合并弹卡、不发放会话授权。
     * 参数无法解析时 fail-closed（视为逐次确认），不能因为“看不懂参数”就降级为可授权。
     * `adb_op` 的操作名按 [CommandCatalog] 的大小写规则归一化，防止 `settings_put` 绕过。
     */
    fun requiresOnce(tool: String, argsJson: String?): Boolean {
        val scoped = tool.startsWith("screen_") || tool == "adb_op"
        if (!scoped) return false
        if (argsJson.isNullOrBlank()) return true
        val obj = runCatching { RpcJson.parseToJsonElement(argsJson) as? JsonObject }.getOrNull() ?: return true
        if (tool.startsWith("screen_")) {
            return obj.keys.any { it in COORDINATE_KEYS && !obj[it].toString().equals("null", ignoreCase = true) }
        }
        val rawOp = (obj["op"] as? JsonPrimitive)?.contentOrNull ?: return true
        val op = CommandCatalog.op(rawOp) ?: return true
        return op.highImpact || op.once
    }

    /**
     * Effective risk of one call: an `adb_op` operation is read-only (or destructive) according to
     * the catalog entry, not the tool's static write classification. Unknown/unparsable ops keep
     * the descriptor's risk (fail closed).
     */
    fun effectiveRisk(tool: String, argsJson: String?, base: Risk): Risk {
        if (tool != "adb_op") return base
        val obj = argsJson?.let { runCatching { RpcJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return base
        val rawOp = (obj["op"] as? JsonPrimitive)?.contentOrNull ?: return base
        val op = CommandCatalog.op(rawOp) ?: return base
        return when {
            op.dangerous -> Risk.dangerous
            op.readOnly -> Risk.read
            else -> base
        }
    }

    /** Non-read tools without a deterministic read interface cannot be pre-verified. */
    fun isUnverifiable(preflightVerifiable: Boolean, risk: Risk): Boolean =
        risk != Risk.read && !preflightVerifiable

    /**
     * Whether a call may receive a persistent grant (session grant / "始终允许") or be merged with an
     * identical pending call. Deliberately stricter than the preset fast path:
     * - never for dangerous / untrusted-since-user / unprojectable semantics / unverifiable tools;
     * - never for free-form shell tools (`finality_sink=false` / [UNRESTRICTED_TOOLS]);
     * - never when the call is once-only (bare coordinates, high-impact `adb_op`).
     */
    fun canDelegate(
        tool: String,
        argsJson: String?,
        risk: Risk,
        finalitySink: Boolean,
        unrestricted: Boolean,
        untrusted: Boolean,
        semanticOk: Boolean,
        preflightVerifiable: Boolean,
    ): Boolean {
        if (risk == Risk.dangerous || untrusted || !semanticOk) return false
        if (!finalitySink || unrestricted) return false
        if (isUnverifiable(preflightVerifiable, risk)) return false
        if (argsJson.isNullOrBlank()) return false
        // A structured adb_op is only delegable when the exact (op, args) pair is valid in the
        // canonical nested shape: a flat call has no approval-unit scope, and an invalid call must
        // never buy an "always allow" grant before failing at execution.
        if (tool == "adb_op") {
            val obj = runCatching { RpcJson.parseToJsonElement(argsJson) as? JsonObject }.getOrNull() ?: return false
            if (!CommandCatalog.isNestedArgs(obj)) return false
            val rawOp = (obj["op"] as? JsonPrimitive)?.contentOrNull ?: return false
            val params = CommandCatalog.callArgs(obj) ?: return false
            if (runCatching { CommandCatalog.build(rawOp, params) }.isFailure) return false
        }
        return !requiresOnce(tool, argsJson)
    }

    /** Tools that are free-form shell channels: never delegated, only a per-call card or explicit opt-in. */
    val UNRESTRICTED_TOOLS = setOf(
        "bash", "pwsh", "terminal_send", "terminal_open",
        "adb_shell", "termux_run",
    )
}
