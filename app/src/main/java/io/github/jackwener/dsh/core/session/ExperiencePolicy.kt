package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.MemoryEntry
import io.github.jackwener.dsh.core.data.MemoryKind

/**
 * Advisory hints derived from local experience. Never an authority: the only zero-card path is
 * [ApprovedCalls.matches] inside [SessionStore.approve], bound to the exact call and foreground app.
 */
object ExperiencePolicy {
    /** Prior denial reason from memory, shown on the card so the user sees their earlier decision. */
    fun denialHint(memories: List<MemoryEntry>, tool: String, foreground: String?): String? =
        memories.filter { it.source == "user" || it.source == "confirmed" }
            .filter { it.kind == MemoryKind.Episode && it.outcome == "denied" &&
                it.key.startsWith("deny:$tool:") && (foreground == null || it.key.endsWith(":$foreground")) }
            .maxByOrNull { it.updatedAt }?.value
}
