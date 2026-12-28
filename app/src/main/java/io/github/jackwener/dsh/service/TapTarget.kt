package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.session.RowStatus

/**
 * Where a tap on the floating ball or its status capsule goes: always the compact quick panel.
 * Bringing MainActivity to the front from outside the app covers the screen the user was reading,
 * which is exactly the occlusion this overlay is meant to avoid; [sessionId] opens that exact
 * conversation inside the panel (QuickActivity handles EXTRA_SESSION), never a new conversation.
 */
data class TapTarget(val sessionId: String? = null)

object TapTargets {
    /**
     * A plain ball tap: the conversation that waits for the user, else the running one (the one the
     * capsule follows, [focused]), so a tap during a background run never starts a new conversation;
     * null = the plain summon, which continues the recent panel conversation (PanelSession.reopen, #83).
     */
    fun ball(status: Map<String, RowStatus>, focused: String?): TapTarget =
        TapTarget(AgentStatus.focus(status, focused))

    /** The capsule speaks for [sessionId] (running, waiting, or just ended): a tap opens exactly that one. */
    fun capsule(sessionId: String): TapTarget = TapTarget(sessionId)

    /** The ongoing "engine running" / floating-ball notification: the conversation that needs the user or runs; null = just the app. */
    fun running(status: Map<String, RowStatus>): String? = AgentStatus.focus(status, null)
}
