package io.github.jackwener.dsh.core.capability.tools

/**
 * SAF 授权卡一次请求的生命周期状态（纯逻辑、可 JVM 单测），与路径映射完全独立。
 * 系统目录选择器可能先回调 null/空结果，再回调用户真正选中的 tree URI；卡片不能在
 * 第一次空回调时被当成已拒绝或已处理，否则会残留到用户第二次选择，或从不成功的路径重试。
 * 只有显式拒绝（[GrantDecision.Declined]）或拿到可覆盖目标的真实 uri 才终结。
 */
enum class GrantDecision { Pending, Declined, Granted }

object SafGrantCallback {
    /**
     * @param uri 这次 ActivityResult 带来的 tree URI（null = 空/取消回调）
     * @param explicitDecline true = 用户点了卡片上的「拒绝」按钮
     * @param selectedCoversTarget 路径映射得到真实目录且覆盖本次目标时为 true
     */
    fun decide(uri: Any?, explicitDecline: Boolean, selectedCoversTarget: Boolean): GrantDecision = when {
        explicitDecline -> GrantDecision.Declined
        uri == null -> GrantDecision.Pending
        selectedCoversTarget -> GrantDecision.Granted
        // 用户选了一个不覆盖目标的目录：不终结也不扩大权限，留在卡上让用户重新选，
        // 绝不把未覆盖结果当成成功然后由工具重试再弹一次。
        else -> GrantDecision.Pending
    }
}

