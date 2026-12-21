package io.github.jackwener.dsh.feature.conversation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic guards for the same-frame finger race. Reverting to the old scattered State logic
 * makes these fail: a State write cannot be observed synchronously by the pin collector. */
class TailFollowTest {
    @Test fun aFingerDownBlocksSameFramePinEvenBeforeRecomposition() {
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        // The exact race: snapshotFlow emitted pin=true from the previous frame, then the pointer-down
        // landed before recomposition. The old cancel()-only fix still launched this scroll and yanked
        // the row out from under the finger.
        follow.onPointerDown(holdViewport = true)
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(0, scrolls)
    }

    @Test fun aFingerDownCancelsTheInFlightScroll() {
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.pin(scope, true) { scrolls++ }
        assertEquals(1, scrolls)
        follow.pin(scope, true) { scrolls++ }
        assertEquals(2, scrolls)
        follow.onPointerDown(holdViewport = true)
        follow.pin(scope, true) { scrolls++ }
        assertEquals(2, scrolls)
    }

    @Test fun fingerUpKeepsHoldUntilNewTurnOrBottom() {
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.onPointerDown(holdViewport = true)
        follow.onPointerUp()
        // Lifting the finger does NOT resume following: the user may have expanded a tool row and is
        // reading it. Streaming events must not yank the list back (the whole bug).
        follow.pin(scope, true) { scrolls++ }
        assertEquals(0, scrolls)
        follow.onNewTurn()
        follow.pin(scope, true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun fingerUpWithoutHoldResumesImmediately() {
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        // Trajectory list opts out of viewport hold: pin resumes as soon as the finger lifts.
        follow.onPointerDown(holdViewport = false)
        follow.pin(scope, true) { scrolls++ }
        assertEquals(0, scrolls)
        follow.onPointerUp()
        follow.pin(scope, true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun dragStartCancelsAnInFlightTailScroll() {
        // A drag begins while a streamed pin is already running (a pending scroll job). Starting a
        // drag calls stopFollowing (DragInteraction.Start); it must cancel that job too, so the
        // queued scrollToItem cannot fire mid-drag and stall the list for a frame.
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(1, scrolls)
        follow.stopFollowing()
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun dragStopsFollowingAndSettlingAtBottomResumes() {
        val follow = TailFollow()
        assertTrue(follow.shouldPin(scrolling = false, canScrollForward = true))
        follow.stopFollowing()
        assertFalse(follow.shouldPin(false, true))
        assertTrue(follow.detached)
        follow.onScrollSettled(atBottom = true)
        // An at-bottom settle restores follow and clears hold, but opens the rebound guard, so
        // detached is false and shouldPin stays false until the window elapses.
        assertFalse(follow.detached)
        assertFalse(follow.shouldPin(false, true))
    }

    @Test fun atBottomSettleSuppressesPinDuringReboundThenResumes() {
        // The over-scroll race: dragging a list already at the bottom rebounds; the settle reports
        // "at bottom" and flips follow back on, so the stream pin fires a scrollToItem that fights the
        // rebound animation (list stuck, tool rows unopenable). Reverting the guard makes this fail.
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.onScrollSettled(atBottom = true)
        // Inside the rebound window: follow is restored but pin is refused.
        assertTrue(follow.follow)
        assertFalse(follow.shouldPin(scrolling = false, canScrollForward = true))
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(0, scrolls)
        // After the window elapses, normal tail-follow resumes.
        clock += TailFollow.SETTLE_GUARD_MS + 1
        assertTrue(follow.shouldPin(false, true))
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun continuousOverScrollAtBottomStaysGuardedUntilReboundEnds() {
        // 用户场景：滑到底后“继续滑”，然后停手。第二次手指按下若清掉守卫，或守卫短于回弹，
        // 抬手后 interacting=false 而回弹未完，canScrollForward 瞬间 true 触发 pin 与回弹互抢，
        // 停手后卡一段时间。此测试锁定修复：守卫不清反延，且抬手后仍覆盖完整回弹。
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0

        follow.onScrollSettled(atBottom = true) // 第一次到底回弹，守卫 160ms
        // 回弹窗口内再次按下并上滑（滑到底继续滑）
        clock += 40
        follow.onPointerDown(holdViewport = false)
        follow.onPointerUp()
        // 抬手后：原来 160ms 守卫若被清零/未延长，这里 shouldPin=true 会开火
        assertFalse(follow.shouldPin(false, true))
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(0, scrolls)

        // 基础守卫（400ms）时刻已过，但回弹中再次触摸延长的守卫仍在，停手后不抢回弹
        clock += TailFollow.SETTLE_GUARD_MS
        assertFalse(follow.shouldPin(false, true))

        // 回弹真正结束（≥500ms）后，跟随恢复
        clock += TailFollow.REBOUND_GUARD_MS
        assertTrue(follow.shouldPin(false, true))
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun settleAfterExtendedGuardNeverShortensIt() {
        // 抬手后回弹结束会触发 onScrollSettled(atBottom=true)。若它无条件把守卫重置为较短的
        // SETTLE_GUARD_MS，就削短了 onPointerDown 刚延长的 REBOUND_GUARD_MS，停手后 pin 提前开火。
        // 锁定：守卫只增不减。
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        follow.onScrollSettled(atBottom = true)          // 守卫 = 1000 + SETTLE_GUARD_MS
        clock += 40
        follow.onPointerDown(holdViewport = false)       // 延长到 1040 + REBOUND_GUARD_MS
        follow.onPointerUp()
        clock += TailFollow.SETTLE_GUARD_MS              // 越过基础守卫窗口
        follow.onScrollSettled(atBottom = true)          // 此调用不得把守卫缩回 (clock + 400)
        assertFalse(follow.shouldPin(false, true))       // 延长守卫仍在 → 不 pin
        clock += TailFollow.REBOUND_GUARD_MS
        assertTrue(follow.shouldPin(false, true))
    }

    @Test fun overScrollDoesNotYankViewportOfTappedRow() {
        // over-scroll 时 canScrollForward 抖动触发 onAtBottom effect；守卫期内它不能清掉
        // 用户 tap 展开行留下的 hold，否则点开的工具行被拉回底部（点开又弹回 / 点不开）。
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.onPointerDown(holdViewport = true)
        follow.onPointerUp()
        follow.onScrollSettled(atBottom = true)
        // 回弹抖动导致 atBottom effect 反复触发
        follow.onAtBottom()
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(0, scrolls)
        // 回弹结束后 hold 才释放
        clock += TailFollow.REBOUND_GUARD_MS + 1
        follow.onAtBottom()
        follow.pin(scope, pinToBottom = true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun nonBottomSettleDoesNotOpenGuard() {
        // Settling away from the bottom must not suppress pinning: no over-scroll rebound there.
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        follow.onScrollSettled(atBottom = false)
        assertFalse(follow.shouldPin(false, true)) // follow=false after a non-bottom settle
        follow.onAtBottom()
        assertTrue(follow.shouldPin(false, true)) // no lingering guard
    }

    @Test fun backToBottomClearsGuardAndResumes() {
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.onScrollSettled(atBottom = true)
        follow.pin(scope, true) { scrolls++ }
        assertEquals(0, scrolls)
        follow.onBackToBottom() // explicit 回到底部 supersedes the rebound guard
        assertTrue(follow.shouldPin(false, true))
        follow.pin(scope, true) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun streamedContentDoesNotClearTheHold() {
        val follow = TailFollow()
        follow.onPointerDown(holdViewport = true)
        follow.onPointerUp()
        assertTrue(follow.hold)
        assertFalse(follow.shouldPin(false, true))
        follow.onNewTurn()
        assertTrue(follow.shouldPin(false, true))
    }

    @Test fun backToBottomResumesFollowingAndClearsHold() {
        val follow = TailFollow()
        follow.onPointerDown(holdViewport = true)
        follow.onPointerUp()
        follow.stopFollowing()
        assertFalse(follow.shouldPin(false, true))
        follow.onBackToBottom()
        assertTrue(follow.shouldPin(false, true))
        assertFalse(follow.hold)
    }

    @Test fun dragThenSettleAtBottomResumesFollow() {
        val follow = TailFollow()
        follow.stopFollowing()
        assertFalse(follow.shouldPin(false, true))
        follow.onScrollSettled(atBottom = true)
        // follow is restored but the rebound guard keeps shouldPin false until the window elapses.
        assertTrue(follow.follow)
        assertFalse(follow.shouldPin(false, true))
    }

    @Test fun reboundStartedAfterSampleAbortsPin() {
        // The exact stuck-at-bottom race: snapshotFlow sampled isScrollInProgress=false, so pin was
        // admitted; before the launch body ran the over-scroll rebound started. Reading live motion
        // at execution time must abort the scroll instead of fighting the spring. Reverting to the
        // clock-only pin makes this fail (scrolls becomes 1).
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        var reads = 0
        // First read (entry check) = idle → admit; second read (launch body) = rebound started.
        follow.pin(scope, pinToBottom = true, isScrolling = { reads++ == 1 }) { scrolls++ }
        assertEquals(0, scrolls)
        assertEquals(2, reads)
    }

    @Test fun liveMotionBlocksPinAfterClockGuardExpires() {
        // A hard fling past the bottom can rebound longer than the fixed guard. Once the clock guard
        // expires, follow=true and shouldPin returns true, but the list is STILL rebounding. The old
        // code fires scrollToItem here (→ stuck list, tool rows unopenable); the live-motion guard
        // must refuse until the rebound truly ends.
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.onScrollSettled(atBottom = true)
        clock += TailFollow.SETTLE_GUARD_MS + 1
        assertTrue(follow.shouldPin(false, true)) // clock guard no longer suppresses
        follow.pin(scope, pinToBottom = true, isScrolling = { true }) { scrolls++ }
        assertEquals(0, scrolls)
        // Rebound genuinely over: the next content-growth sample may pin again.
        follow.pin(scope, pinToBottom = true, isScrolling = { false }) { scrolls++ }
        assertEquals(1, scrolls)
    }

    @Test fun pinStillRunsWhenListIsIdle() {
        // Guard against over-correcting: normal tail-follow must still scroll when nothing is moving.
        val follow = TailFollow()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var scrolls = 0
        follow.pin(scope, pinToBottom = true, isScrolling = { false }) { scrolls++ }
        assertEquals(1, scrolls)
    }
}
