package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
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
 */
internal class TailFollow(
    private val followState: MutableState<Boolean> = mutableStateOf(true),
) {
    val following: Boolean get() = followState.value

    /** A pointer down, drag, timeline pick or search jump: hand the viewport to the user. */
    fun stopFollowing() {
        followState.value = false
    }

    /** Only an explicit action resumes tail pinning; settling at the bottom never does. */
    fun onBackToBottom() {
        followState.value = true
    }

    fun onSessionChanged() {
        followState.value = true
    }
}

/**
 * Synchronous hand-off on pointer down, in the Initial pass. [onOverScroll] reports an active
 * downward over-scroll drag from the bottom, so the live preview can pause remeasurement while
 * the elastic stretch animates without disabling the overscroll effect itself.
 */
internal fun Modifier.tailFollowGuard(
    controller: TailFollow,
    listState: LazyListState? = null,
    touchSlop: Float = 8f,
    onOverScroll: (Boolean) -> Unit = {},
): Modifier =
    pointerInput(controller, listState) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            controller.stopFollowing()
            val startedAtBottom = listState != null && !listState.canScrollForward
            var overScrolling = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (startedAtBottom && !overScrolling) {
                    val p = event.changes.firstOrNull()?.position
                    if (p != null && p.y - down.position.y > touchSlop) {
                        overScrolling = true
                        onOverScroll(true)
                    }
                }
            } while (event.changes.any { it.pressed })
            if (overScrolling) onOverScroll(false)
        }
    }
