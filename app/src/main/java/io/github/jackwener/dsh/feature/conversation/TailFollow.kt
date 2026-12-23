package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.positionChange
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
    /** A finger is on the list; pinning waits for it to lift without ending follow. */
    private var held = false

    val following: Boolean get() = followState.value
    /** Whether a content revision may pin now. */
    val canPin: Boolean get() = following && !held

    /** The user actually scrolled away (a drag, timeline pick or search jump): hand the viewport over. */
    fun stopFollowing() {
        followState.value = false
    }

    /** Explicit return to bottom, a new turn, or settling at the bottom resumes tail pinning. */
    fun resumeFollowing() {
        followState.value = true
    }

    internal fun onPointerDown() {
        held = true
    }

    internal fun onPointerUp() {
        held = false
    }
}

/**
 * Whether a vertical drag is a takeover: moving toward older messages (positive y) past touch
 * slop while there is actually content above the viewport. An upward swipe at the bottom and a
 * short tap or jitter do not end following.
 */
internal fun dragsAway(dy: Float, touchSlop: Float, canScrollBackward: Boolean): Boolean =
    dy > touchSlop && canScrollBackward

/**
 * Pause pinning while a finger is down, but end following only when the finger drags the list
 * away from the tail. A tap (tool/thinking rows, links, selection) and an upward swipe at the
 * bottom keep following; the latter has nothing to scroll to. The Initial pass lets us observe
 * the gesture before the list consumes it, without taking the event from children.
 */
internal fun Modifier.tailFollowGuard(controller: TailFollow, listState: LazyListState): Modifier =
    pointerInput(controller, listState) {
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            controller.onPointerDown()
            var dy = 0f
            var tookOver = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    dy += change.positionChange().y
                    // Finger moving down scrolls toward older messages. Only when there is
                    // actually something above the viewport is this a takeover; at the bottom
                    // an upward swipe (negative dy) is an overscroll and keeps following.
                    if (!tookOver && dragsAway(dy, slop, listState.canScrollBackward)) {
                        controller.stopFollowing()
                        tookOver = true
                    }
                    if (event.changes.none { it.pressed }) break
                }
            } finally {
                controller.onPointerUp()
            }
            if (controller.following) {
                // Content may have grown while the finger was down.
                listState.requestScrollToItem(Int.MAX_VALUE / 2, Int.MAX_VALUE / 2)
            }
        }
    }
