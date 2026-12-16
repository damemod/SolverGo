package io.github.jackwener.dsh.core.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.SessionStore

/**
 * 通知栏上审批卡的「允许这一次 / 拒绝」按钮。
 *
 * 设计边界（与 `NotificationApproval` 配套）：
 *
 *   - 只有读类（`read` / `sensitive`）且非外传的审批才挂这两个按钮；写、危险、外传一律
 *     要求用户回到会话里看卡。按钮没有上下文，只适合后果可逆的那一类。
 *   - Intent 只带 `requestKey` 与决策，**不带工具名、参数、路径、理由**。通知是系统进程
 *     持有并展示的，多带一个字段就多一条从系统侧读回内容的路径。
 *   - `exported=false` + `FLAG_IMMUTABLE` 的 PendingIntent：别的应用既不能伪造，也不能改写。
 *   - 只提供「允许这一次」和「拒绝」，**不提供「本会话始终允许」**——那是一个必须看到
 *     范围才该做的决定。
 *
 * 收到之后走 `SessionStore.answerApproval`，与卡上按钮是同一条路径，所以两者的
 * 语义、审计、并发处理完全一致（审批账本里同样记一条 `scope=card`）。
 */
class ApprovalActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val key = intent.getStringExtra(EXTRA_REQUEST_KEY)?.takeIf { it.isNotEmpty() } ?: return
        val allow = intent.getBooleanExtra(EXTRA_ALLOW, false)
        val store = EntryPointAccessors.fromApplication(context.applicationContext, ApprovalAnswerEntryPoint::class.java).sessionStore()
        // complete() 是同步的，直接在这里完成，不需要 goAsync()。
        // 通知的撤销由 SessionStore.awaitCard 的 finally 负责（它知道会话 id），这里不做：
        // 为了最小权限，这个 Intent 不携带 sessionId。
        store.answerApproval(key, if (allow) ApprovalOutcome.AllowOnce else ApprovalOutcome.Reject)
    }

    companion object {
        const val ACTION = "io.github.jackwener.dsh.APPROVAL_ANSWER"
        const val EXTRA_REQUEST_KEY = "requestKey"
        const val EXTRA_ALLOW = "allow"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ApprovalAnswerEntryPoint {
    fun sessionStore(): SessionStore
}
