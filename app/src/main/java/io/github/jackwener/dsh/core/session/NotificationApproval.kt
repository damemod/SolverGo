package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk

/**
 * 通知栏快捷批准的门槛：哪一类审批卡允许在通知上出现「允许 / 拒绝」按钮。
 *
 * 设计取舍（这条不是性能优化，是安全边界）：
 *
 * 通知栏上的按钮**没有上下文**——用户看不到命令原文、目标路径、金额、外发对象，
 * 只能看到一个工具名。带完整上下文的授权入口是会话里的审批卡；通知只适合
 * 「拒绝的代价低、允许的后果可逆」的那一类。
 *
 * 因此：
 *   - `read` / `sensitive`（读取类）可以快捷批准：读本身不改变设备状态，错了也能重来；
 *   - `write` 不行：写会改文件或设置，没有上下文时不该一键放行；
 *   - `dangerous` 不行：不可逆（删除、发消息、改系统设置），必须看卡；
 *   - `outward`（数据离开本机）不行：与 risk 无关，只要外传就必须看卡。
 *
 * 纯函数，无 Android 依赖，JVM 可测（见 `NotificationApprovalTest`）。
 */
object NotificationApproval {

    /**
     * 这张卡能不能在通知上给快捷按钮。
     *
     * @param risk 工具的风险等级
     * @param outward 是否把数据送离本机或送给别的 App（[SessionStore.isOutward]）
     */
    fun allowsQuickAnswer(risk: Risk, outward: Boolean): Boolean =
        !outward && (risk == Risk.read || risk == Risk.sensitive)

    /**
     * 快捷按钮给出的结论。通知上只提供「允许这一次」和「拒绝」——不提供
     * 「本会话始终允许」，因为那是一个需要看到范围才该做的决定。
     */
    enum class QuickAnswer { AllowOnce, Reject }
}
