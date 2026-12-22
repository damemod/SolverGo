package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyListState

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
 *
 * A bottom over-scroll (the elastic "q弹" stretch) is not a takeover: the pointer guard
 * pauses pinning while the finger is down and lets the stretch rebound settle, then
 * resumes following. Dragging away from the bottom or tapping a row does hand control
 * to the user until they explicitly return to the bottom.
 */
internal class TailFollow(
    private val followState: MutableState<Boolean> = mutableStateOf(true),
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    val following: Boolean get() = followState.value

    private var interacting by mutableStateOf(false)
    private var startedAtBottom = false
    private var dragged = false
    /** Short rebound settle window after a bottom over-scroll; no pin fights the elastic stretch. */
    private var settleUntil = 0L

    /** Snapshot-observable pin decision: content revisions never scroll under an active finger. */
    val canPin: Boolean get() = following && !interacting && now() >= settleUntil

    fun onPointerDown(atBottom: Boolean) {
        interacting = true
        startedAtBottom = atBottom
        dragged = false
    }

    fun onPointerMove() {
        dragged = true
    }

    fun onPointerUp(atBottom: Boolean) {
        interacting = false
        if (startedAtBottom && dragged && atBottom) {
            // Elastic bottom over-scroll: keep following, pause until the rebound settles.
            settleUntil = now() + REBOUND_SETTLE_MS
        } else {
            // A tap (expand a row) or a drag that left the bottom hands the viewport to the user.
            followState.value = false
        }
    }

    /** A pointer down, drag, timeline pick or search jump: hand the viewport to the user. */
    fun stopFollowing() {
        followState.value = false
        settleUntil = 0L
    }

    /** Only an explicit action resumes tail pinning; settling at the bottom never does. */
    fun onBackToBottom() {
        followState.value = true
        settleUntil = 0L
    }

    fun onSessionChanged() {
        followState.value = true
        settleUntil = 0L
    }

    companion object {
        /** Android over-scroll rebound is typically 200–400 ms; long enough to let q弹 finish. */
        const val REBOUND_SETTLE_MS = 400L
    }
}

/** Synchronous hand-off on pointer down, in the Initial pass. */
internal fun Modifier.tailFollowGuard(controller: TailFollow, listState: LazyListState, touchSlop: Float = 8f): Modifier =
    pointerInput(controller, listState) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            controller.onPointerDown(atBottom = !listState.canScrollForward)
            val start = down.position
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val p = event.changes.firstOrNull()?.position
                if (start != null && p != null && (p - start).getDistance() > touchSlop) controller.onPointerMove()
            } while (event.changes.any { it.pressed })
            controller.onPointerUp(atBottom = !listState.canScrollForward)
        }
    }
