package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Whether the streaming list is pinned to its tail. One boolean, one rule:
 * content growth pins only while the user has not taken control of the viewport.
 *
 * The older implementation drove `scrollToItem` from a `snapshotFlow` over
 * `isScrollInProgress` / `canScrollForward` and layered clocks, volatile finger
 * flags and detached scroll jobs on top. That was a feedback loop: the pin itself
 * changed the very scroll state used to decide the next pin. Here the pin is driven
 * solely by content revisions via `LazyListState.requestScrollToItem`, and structured
 * concurrency cancels it automatically; no scroll-state feedback, no timers, no job.
 */
internal class TailFollow(
    private val followState: MutableState<Boolean> = mutableStateOf(true),
) {
    val following: Boolean get() = followState.value

    /** A pointer down, drag, timeline pick or search jump: hand the viewport to the user. */
    fun stopFollowing() {
        followState.value = false
    }

    /** Explicit return to bottom, a new turn, or settling at the bottom resumes tail pinning. */
    fun onBackToBottom() {
        followState.value = true
    }

    /** A new user turn or steer resets the viewport takeover without any timers or scroll feedback. */
    fun onNewTurn() {
        followState.value = true
    }

    /** Reaching the bottom manually resumes following; pin itself stays content-revision driven. */
    fun onAtBottom() {
        followState.value = true
    }

    fun onSessionChanged() {
        followState.value = true
    }
}

/** Synchronous hand-off on pointer down, in the Initial pass. */
internal fun Modifier.tailFollowGuard(controller: TailFollow): Modifier =
    pointerInput(controller) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            controller.stopFollowing()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        }
    }
