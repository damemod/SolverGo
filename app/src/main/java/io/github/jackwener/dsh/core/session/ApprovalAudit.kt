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
 *   - `intent-grant` 命中/发放"本任务内允许同类"授权（显式点卡才发放，回合结束即失效）
 *   - `session-grant` 命中本会话的"始终允许"
 *   - `approved-call` 命中已批准固化的一次固定调用（工具 + 双摘要）
 *   - `card`         弹卡后由用户选择
 *
 * `result` 取值：`allowed-once` / `allow-session` / `allow-intent` / `rejected`。
 *
 * `source` 说明谁提出了这次调用（审批记录）：
 *   - `engine`       引擎会话里的模型（preset / session-grant / card 分支）
 *   - `rule-agent`   自动化规则触发的 Agent 会话
 *   - `rule-steps`   自动化规则的 Steps 直调（不经审批层，只有执行记录）
 */
object ApprovalAudit {
    /** 事件类型；与 `app/error`、`app/notice` 等同属 `app/` 本地事件命名空间。 */
    const val TYPE = "app/audit"

    /** 判定发生在审批层（不是执行点）。执行点记录是 `stage = "execute"`。 */
    const val STAGE_APPROVE = "approve"

    /** 判定发生在执行点（[io.github.jackwener.dsh.core.capability.CapabilityHub.invoke]）。 */
    const val STAGE_EXECUTE = "execute"

    /** 执行点结果：工具确实跑完且成功 / 工具报错、被策略拒绝或超时未完成。 */
    const val EXEC_OK = "ok"
    const val EXEC_ERROR = "error"
    const val EXEC_DENIED = "denied"

    const val SCOPE_UNATTENDED = "unattended"
    const val SCOPE_PRESET = "preset"
    const val SCOPE_SESSION_GRANT = "session-grant"
    const val SCOPE_INTENT_GRANT = "intent-grant"
    const val SCOPE_APPROVED_CALL = "approved-call"
    const val SCOPE_CARD = "card"

    /** 执行点记录（`stage = "execute"`）：没有审批层判定，只记工具是否真正做成。 */
    const val SCOPE_EXECUTION = "execution"

    const val RESULT_ALLOWED_ONCE = "allowed-once"
    const val RESULT_ALLOW_SESSION = "allow-session"
    const val RESULT_ALLOW_INTENT = "allow-intent"
    const val RESULT_REJECTED = "rejected"

    const val SOURCE_ENGINE = "engine"
    const val SOURCE_RULE_AGENT = "rule-agent"
    const val SOURCE_RULE_STEPS = "rule-steps"
    /** App-initiated user-selected action (F-19 plan table): the user's checklist is the consent. */
    const val SOURCE_APP = "app"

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
     * @param stage [STAGE_APPROVE] 或 [STAGE_EXECUTE]；旧事件没有该字段，投影按审批处理
     * @param source 谁提出的调用，见 [SOURCE_ENGINE] / [SOURCE_RULE_AGENT] / [SOURCE_RULE_STEPS]；缺省时省略
     * @param ruleId 无人值守调用的规则 id；缺省时省略（旧事件的 preset 只有字面量 "rule"）
     * @param argsDigest 引擎审批请求携带的参数摘要（仅摘要，不记参数原文）；缺省时省略
     * @param displayedIntentDigest 审批卡实际展示的语义投影摘要（C5 双绑定）；缺省时省略
     * @param bindingMethod 双绑定的生成方式（如 intent-projection+argsDigest）；缺省时省略
     * @param finalitySink 判定时生效的 finality_sink 值（已扣除 unrestricted）；缺省时省略
     * @param channel 执行通道（app/screen/shell/file/browser/network/rule）；缺省时省略
     * @param effectCode 执行点效果验证码（preflight_failed / premise_changed / effect_unverified /
     *                   setting_ignored_by_rom）；缺省时省略
     */
    fun record(
        tool: String,
        scope: String,
        result: String,
        preset: String,
        risk: String? = null,
        outward: Boolean? = null,
        callId: String? = null,
        stage: String = STAGE_APPROVE,
        source: String? = null,
        ruleId: String? = null,
        argsDigest: String? = null,
        displayedIntentDigest: String? = null,
        bindingMethod: String? = null,
        finalitySink: Boolean? = null,
        channel: String? = null,
        effectCode: String? = null,
        /** Decision-time state snapshot (not derivable from the tool descriptor alone). */
        untrusted: Boolean? = null,
        unrestricted: Boolean? = null,
        fullCapability: Boolean? = null,
        contentSource: String? = null,
        rejectReason: String? = null,
        /** Bundle digest of a task-scoped grant (tools + resource hashed, never the path). */
        intentDigest: String? = null,
    ): JsonObject = buildJsonObject {
        put("tool", tool)
        put("scope", scope)
        put("result", result)
        put("preset", preset)
        if (risk != null) put("risk", risk)
        if (outward != null) put("outward", outward)
        put("stage", stage)
        if (callId != null) put("callId", callId)
        if (source != null) put("source", source)
        if (ruleId != null) put("ruleId", ruleId)
        if (argsDigest != null) put("argsDigest", argsDigest)
        if (displayedIntentDigest != null) put("displayedIntentDigest", displayedIntentDigest)
        if (bindingMethod != null) put("bindingMethod", bindingMethod)
        if (finalitySink != null) put("finalitySink", finalitySink)
        if (channel != null) put("channel", channel)
        if (effectCode != null) put("effectCode", effectCode)
        if (untrusted != null) put("untrusted", untrusted)
        if (unrestricted != null) put("unrestricted", unrestricted)
        if (fullCapability != null) put("fullCapability", fullCapability)
        if (contentSource != null) put("contentSource", contentSource)
        if (rejectReason != null) put("rejectReason", rejectReason)
        if (intentDigest != null) put("intentDigest", intentDigest)
    }
}
