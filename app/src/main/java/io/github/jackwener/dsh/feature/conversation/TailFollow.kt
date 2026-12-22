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
 *
 * The settle guard ([guardUntil]) is the second, distinct race: scrolling a list that is already at
 * the bottom produces an over-scroll rebound. During that rebound `canScrollForward` flips and
 * `isScrollInProgress` oscillates false→true→false; a settle that reports "at bottom" would flip
 * follow back on and let `shouldPin` fire a `scrollToItem` that fights the rebound animation — the
 * list feels stuck and tool rows cannot be opened. [onScrollSettled] therefore opens a short settle
 * window at the bottom, and both [shouldPin] and [pin] refuse to pin inside it. The clock is injected
 * so this is unit-testable without sleeping.
 */
internal class TailFollow(
    private val followState: MutableState<Boolean> = mutableStateOf(true),
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        /**
         * 到底回弹的基础守卫窗口，ms。Android over-scroll 回弹动画约 200–400ms；
         * 原 160ms 短于回弹，抬手后守卫过期、pin 重新开火与剩余回弹互抢，
         * 正是用户说的「停下也会卡一段时间」。拉长到覆盖完整回弹。
         */
        const val SETTLE_GUARD_MS = 400L

        /**
         * 回弹窗口内再次手指按下（「滑到底后继续滑」），守卫至少延长到该时长。
         * Android 过度滚动回弹动画通常 200–400ms，固定 160ms 会在抬手后提前放行 pin，
         * 于是停手后的那段时间仍会卡一段。把守卫拉长到覆盖完整回弹。
         */
        const val REBOUND_GUARD_MS = 500L
    }

    private val holdState = mutableStateOf(false)
    private var job: Job? = null

    @Volatile
    private var interacting = false

    /** Epoch ms until which an at-bottom settle keeps pinning suppressed; 0 = no guard. */
    @Volatile
    private var guardUntil = 0L

    val follow: Boolean get() = followState.value
    val hold: Boolean get() = holdState.value
    /** Show the "back to bottom" affordance whenever following is detached or held. */
    val detached: Boolean get() = !follow || hold

    /** True inside the over-scroll rebound window. */
    private fun settling(): Boolean = now() < guardUntil

    /** Snapshot-observable part of the decision; [pin] adds the synchronous finger + live-motion guards. */
    fun shouldPin(scrolling: Boolean, canScrollForward: Boolean): Boolean =
        follow && !hold && !scrolling && !settling() && canScrollForward

    /**
     * @param holdViewport Stream keeps the viewport where the user expanded a row until a new turn;
     *   the trajectory list resumes following as soon as the finger lifts, so it opts out.
     */
    fun onPointerDown(holdViewport: Boolean = false) {
        interacting = true
        // 「滑到底继续滑」是回弹窗口内的第二次触摸：既不清除守卫，还要把它延长到覆盖完整回弹。
        // 否则抬手后 interacting=false 而回弹未完，canScrollForward 瞬间 true 触发 pin 与回弹互抢，
        // 表现为停手后仍卡一段时间、工具行点不开。手指按下期间的 pin 由 interacting 同步挡住。
        if (settling()) guardUntil = now() + REBOUND_GUARD_MS
        cancelScroll()
        if (holdViewport) holdState.value = true
    }

    fun onPointerUp() {
        interacting = false
    }

    /** The user deliberately left the tail (drag, timeline pick, record focus): stop following. */
    fun stopFollowing() {
        followState.value = false
        cancelScroll()
    }

    fun onScrollSettled(atBottom: Boolean) {
        // Only the bottom case over-scrolls into a rebound. Opening the guard here is what stops a
        // `scrollToItem` from fighting the rebound animation.
        if (atBottom) {
            // 回弹期间 isScrollInProgress 振荡会让本方法被反复调用。守卫已开 = 这是回弹振荡触发的
            // settle，不是用户主动拖回底部的新意图：此时清 hold 会夺走刚点开的工具行视口。
            val rebounding = settling()
            // 只增不减：连续 over-scroll 里 onPointerDown 已把守卫延长到 REBOUND_GUARD_MS，
            // 若这里无条件重置为更短的 SETTLE_GUARD_MS，守卫被削短，停手后 pin 提前开火又抢回弹。
            guardUntil = maxOf(guardUntil, now() + SETTLE_GUARD_MS)
            followState.value = true
            if (!rebounding) holdState.value = false
        } else {
            followState.value = false
        }
    }

    fun onAtBottom() {
        followState.value = true
        // over-scroll 回弹时 canScrollForward 抖动会让 atBottom effect 反复触发。
        // 守卫期内保留用户 tap 展开行的视口保持，否则点开的工具行会被回弹拉回底部（「点不开/点开又被拉回」）。
        if (!settling()) holdState.value = false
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
        guardUntil = 0L
        followState.value = true
        holdState.value = false
    }

    /**
     * @param pinToBottom the snapshotFlow decision ([shouldPin]); the finger guard is checked here
     *   because it is deliberately not observable.
     * @param isScrolling live scroll motion (also covers the programmatic tail `scrollToItem`, whose
     *   animation can still be settling when a new stream chunk arrives).
     * @param scroll performs the actual `scrollToItem` (suspend, as LazyListState requires); kept as
     *   a lambda so this class stays free of LazyListState and is unit-testable with a counter.
     */
    fun pin(scope: CoroutineScope, pinToBottom: Boolean, isScrolling: () -> Boolean = { false }, scroll: suspend () -> Unit) {
        if (!pinToBottom || interacting || settling() || isScrolling() || !follow || hold) return
        job?.cancel()
        job = scope.launch {
            // Re-check on the dispatcher: a pointer-down can land after the entry check but before
            // this coroutine starts, at which point cancelScroll() still saw a null job.
            // Also re-check live scroll motion: the snapshotFlow sample can be one frame stale and
            // a drag/fling/rebound may already be in flight; scrolling over it cancels the gesture
            // and is the oldest user-visible "swipe up is laggy while streaming" failure.
            if (interacting || settling() || isScrolling() || !follow || hold) return@launch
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
