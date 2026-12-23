package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract of the content-driven tail state: taps hold pinning, only scrolling away ends following. */
class TailFollowTest {
    @Test fun startsFollowing() { assertTrue(TailFollow().following) }

    @Test fun aPointerDownOnlyHoldsPinning() {
        val follow = TailFollow()
        follow.onPointerDown()
        assertTrue(follow.following)
        assertFalse(follow.canPin)
        // A tap lifts without a drag: pinning resumes, following never stopped.
        follow.onPointerUp()
        assertTrue(follow.canPin)
    }

    @Test fun scrollingAwayStopsFollowingUntilResumed() {
        val follow = TailFollow()
        follow.stopFollowing()
        assertFalse(follow.following)
        assertFalse(follow.canPin)
        follow.resumeFollowing()
        assertTrue(follow.following)
    }

    @Test fun aHeldPointerKeepsFollowingAfterRelease() {
        val follow = TailFollow()
        follow.onPointerDown()
        follow.stopFollowing()
        follow.onPointerUp()
        assertFalse(follow.canPin)
        follow.resumeFollowing()
        assertTrue(follow.canPin)
    }

    @Test fun onlyADragTowardOlderContentTakesOver() {
        // A tap or jitter below touch slop, an upward swipe at the bottom, and a drag on a short
        // list that cannot scroll backward all keep following.
        assertFalse(dragsAway(3f, 8f, canScrollBackward = true))
        assertFalse(dragsAway(-20f, 8f, canScrollBackward = true))
        assertFalse(dragsAway(20f, 8f, canScrollBackward = false))
        assertTrue(dragsAway(20f, 8f, canScrollBackward = true))
    }
}
