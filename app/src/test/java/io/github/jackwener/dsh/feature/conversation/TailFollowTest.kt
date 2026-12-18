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

    @Test fun dragStopsFollowingAndSettlingAtBottomResumes() {
        val follow = TailFollow()
        assertTrue(follow.shouldPin(scrolling = false, canScrollForward = true))
        follow.stopFollowing()
        assertFalse(follow.shouldPin(false, true))
        assertTrue(follow.detached)
        follow.onScrollSettled(atBottom = true)
        assertTrue(follow.shouldPin(false, true))
        assertFalse(follow.detached)
        follow.onScrollSettled(atBottom = false)
        assertFalse(follow.shouldPin(false, true))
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
        assertTrue(follow.shouldPin(false, true))
    }
}
