package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The tail-follow state machine behind the streaming lists (ChatStream, TrajectoryView), in one
 * place so the "never scroll out from under a finger" rule is enforced synchronously instead of
 * scattered over effects.
 *
 * The finger guard is deliberately a plain [Volatile] boolean, not Compose State: a State write is
 * only observed on the next recomposition, but a tail scroll can be launched from a snapshotFlow
 * collector in the *same* frame as a pointer-down. That one-frame gap let a streamed `scrollToItem`
 * cancel the in-progress drag/tap — "cannot scroll for a few seconds while streaming at the bottom"
 * and "tapping a tool row does nothing". [onPointerDown] writes the guard in the pointerInput Initial
 * pass; [pin] re-reads it immediately before the scroll, closing the gap without recombination.
 */
internal class TailFollow(
    private val followState: MutableState<Boolean> = mutableStateOf(true),
) {
    private val holdState = mutableStateOf(false)
    private var job: Job? = null

    @Volatile
    private var interacting = false

    val follow: Boolean get() = followState.value
    val hold: Boolean get() = holdState.value
    /** Show the "back to bottom" affordance whenever following is detached or held. */
    val detached: Boolean get() = !follow || hold

    /** Snapshot-observable part of the decision; [pin] adds the synchronous finger guard. */
    fun shouldPin(scrolling: Boolean, canScrollForward: Boolean): Boolean =
        follow && !hold && !scrolling && canScrollForward

    /**
     * @param holdViewport Stream keeps the viewport where the user expanded a row until a new turn;
     *   the trajectory list resumes following as soon as the finger lifts, so it opts out.
     */
    fun onPointerDown(holdViewport: Boolean = false) {
        interacting = true
        cancelScroll()
        if (holdViewport) holdState.value = true
    }

    fun onPointerUp() {
        interacting = false
    }

    /** The user deliberately left the tail (drag, timeline pick, record focus): stop following. */
    fun stopFollowing() {
        followState.value = false
    }

    fun onScrollSettled(atBottom: Boolean) {
        followState.value = atBottom
        if (atBottom) holdState.value = false
    }

    fun onAtBottom() {
        followState.value = true
        holdState.value = false
    }

    fun onSessionChanged() {
        followState.value = true
        holdState.value = false
    }

    fun onNewTurn() {
        holdState.value = false
    }

    fun onBackToBottom() {
        interacting = false
        followState.value = true
        holdState.value = false
    }

    /**
     * @param pinToBottom the snapshotFlow decision ([shouldPin]); the finger guard is checked here
     *   because it is deliberately not observable.
     * @param scroll performs the actual `scrollToItem` (suspend, as LazyListState requires); kept as
     *   a lambda so this class stays free of LazyListState and is unit-testable with a counter.
     */
    fun pin(scope: CoroutineScope, pinToBottom: Boolean, scroll: suspend () -> Unit) {
        if (!pinToBottom || interacting || !follow || hold) return
        job?.cancel()
        job = scope.launch {
            // Re-check on the dispatcher: a pointer-down can land after the entry check but before
            // this coroutine starts, at which point cancelScroll() still saw a null job.
            if (interacting || !follow || hold) return@launch
            scroll()
        }
    }

    fun cancelScroll() {
        job?.cancel()
        job = null
    }
}

/** One pointer guard for every tail-following list; no gesture code duplicated at call sites. */
internal fun Modifier.tailFollowGuard(controller: TailFollow, holdOnTap: Boolean = false): Modifier =
    pointerInput(controller) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            controller.onPointerDown(holdViewport = holdOnTap)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                controller.onPointerUp()
            }
        }
    }
