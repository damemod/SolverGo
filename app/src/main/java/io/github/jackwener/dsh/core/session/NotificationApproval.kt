package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk

/**
 * 通知栏快捷批准的门槛：哪一类审批卡允许在通知上出现「允许 / 拒绝」按钮。
 *
 * 设计取舍（这条不是性能优化，是安全边界）：
 *
 * 通知正文已带 [ApprovalIntent.notificationPreview]（工具名 + 语义摘要：命令、路径、金额等）。
 * 只有当这个预览完整（未截断）、意图解析可信、且工具前提可只读预验证时，通知上的按钮才和卡片
 * 看到同一份「要做什么」的判断依据；否则仍必须打开卡片核对原文。
 *
 * 因此：
 *   - `read` / `sensitive` / `write`（非外发、可逆或可改回）可以快捷批准：通知已给出完整语义摘要，
 *     不必为了点「允许」把整个应用拉到前台遮蔽当前屏幕；
 *   - `dangerous` 不行：不可逆（删除、发消息、改系统设置），必须看卡；
 *   - `onceOnly` 不行：坐标点击、高影响 `adb` 操作由参数判定为逐条确认，通知上看不到控件或命令全文；
 *   - `outward`（数据离开本机）不行：与 risk 无关，只要外传就必须看卡；
 *   - 语义不可信、前提不可预验证或摘要被截断时不行：预览不足以支撑判断。
 *
 * 纯函数，无 Android 依赖，JVM 可测（见 `NotificationApprovalTest`）。
 */
object NotificationApproval {

    /**
     * 这张卡能不能在通知上给快捷按钮。
     *
     * @param risk 工具的风险等级
     * @param outward 是否把数据送离本机或送给别的 App（[SessionStore.isOutward]）
     * @param preflightVerifiable 是否有只读接口核对前提（[ApprovalEligibility]）
     * @param intentConfident 语义投影是否可信
     * @param previewTruncated 通知摘要是否被截断（看不到完整目标时不能一键放行）
     * @param onceOnly 这一调用按参数要求单条逐次确认（坐标点击、高影响 adb 操作）：必须看卡
     */
    fun allowsQuickAnswer(
        tool: String,
        risk: Risk,
        outward: Boolean,
        preflightVerifiable: Boolean,
        intentConfident: Boolean,
        previewTruncated: Boolean,
        onceOnly: Boolean = false,
    ): Boolean = !tool.startsWith("screen_") && !outward && !onceOnly && risk != Risk.dangerous &&
        preflightVerifiable && intentConfident && !previewTruncated

    /**
     * 快捷按钮给出的结论。通知上只提供「允许这一次」和「拒绝」——不提供
     * 「本会话始终允许」，因为那是一个需要看到范围才该做的决定。
     */
    enum class QuickAnswer { AllowOnce, Reject }
}
