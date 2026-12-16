package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P1′-SEC 批次2：审批账本的事件形状。
 *
 * 设计源 `01-治理与规章/审批与安全机制整体设计-20261216.md:124` 要求本地只增日志，记录时间、
 * 会话、工具、风险、outward、授权模式、范围、结果与执行点判定结果，**本地存储、不上传**。
 *
 * 落点是既有的 [SessionStore.appendLocal]（`SessionStore.kt:674`）：负序号只增、随会话持久化、
 * 无需新建表。事件类型 [TYPE] 沿用 `app/` 命名空间下的 app/audit 事件。
 *
 * 两条硬约束（写成纯函数以便单测，见 `ApprovalAuditTest`）：
 *
 * 1. **不写参数原文、不写模型给出的理由原文**。账本只记判定元数据——一次审批里模型的
 *    `reason` 与 `arguments` 都可能含密钥、隐私路径或用户数据，记进去等于二次泄露。
 * 2. **每次判定恰好一条**。判定前不预写、回答后不追加，避免"一次弹卡两条"污染计数。
 *
 * `scope` 说明这条调用是怎么被允许的，取值：
 *   - `unattended`   无人值守规则命中/未命中（不看 preset）
 *   - `preset`       由三档权限模式直接放行或拒绝
 *   - `session-grant` 命中本会话的"始终允许"
 *   - `card`         弹卡后由用户选择
 *
 * `result` 取值：`allowed-once` / `allow-session` / `rejected`。
 */
object ApprovalAudit {
    /** 事件类型；与 `app/error`、`app/notice` 等同属 `app/` 本地事件命名空间。 */
    const val TYPE = "app/audit"

    /** 判定发生在审批层（不是执行点）。执行点判定若接入，另记 `stage = "execute"`。 */
    const val STAGE_APPROVE = "approve"

    const val SCOPE_UNATTENDED = "unattended"
    const val SCOPE_PRESET = "preset"
    const val SCOPE_SESSION_GRANT = "session-grant"
    const val SCOPE_CARD = "card"

    const val RESULT_ALLOWED_ONCE = "allowed-once"
    const val RESULT_ALLOW_SESSION = "allow-session"
    const val RESULT_REJECTED = "rejected"

    /**
     * 构造一条账本记录的数据体。
     *
     * @param tool 工具名（模型可见的那一个）
     * @param scope 见类注释
     * @param result 见类注释
     * @param preset 判定生效时的权限模式 id；无人值守传 "rule"
     * @param risk 风险等级名；无人值守路径不分类，传 null
     * @param outward 是否外传；无人值守路径不判定，传 null
     * @param callId 引擎给的调用 id，用于事后与执行侧记录关联；缺省时省略该字段
     */
    fun record(
        tool: String,
        scope: String,
        result: String,
        preset: String,
        risk: String? = null,
        outward: Boolean? = null,
        callId: String? = null,
    ): JsonObject = buildJsonObject {
        put("tool", tool)
        put("scope", scope)
        put("result", result)
        put("preset", preset)
        if (risk != null) put("risk", risk)
        if (outward != null) put("outward", outward)
        put("stage", STAGE_APPROVE)
        if (callId != null) put("callId", callId)
    }
}
