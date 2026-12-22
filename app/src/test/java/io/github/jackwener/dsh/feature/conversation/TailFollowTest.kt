package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content-driven tail state: bottom over-scroll keeps q弹 and resumes follow, other gestures hand off. */
class TailFollowTest {
    @Test fun startsFollowing() { assertTrue(TailFollow().following) }

    @Test fun aPointerDownStopsFollowingUntilAnExplicitReturn() {
        val follow = TailFollow()
        follow.stopFollowing()
        assertFalse(follow.following)
        follow.onBackToBottom()
        assertTrue(follow.following)
    }

    @Test fun sessionChangeResumesFollowing() {
        val follow = TailFollow()
        follow.stopFollowing()
        follow.onSessionChanged()
        assertTrue(follow.following)
    }

    @Test fun bottomOverScrollPausesPinThenResumesFollowing() {
        var clock = 1_000L
        val follow = TailFollow(now = { clock })
        follow.onPointerDown(atBottom = true)
        assertFalse(follow.canPin)
        follow.onPointerMove()
        follow.onPointerUp(atBottom = true)
        assertTrue(follow.following)
        assertFalse(follow.canPin) // rebound settle, q弹 stays alive without a competing pin
        clock += TailFollow.REBOUND_SETTLE_MS + 1
        assertTrue(follow.canPin)
    }

    @Test fun draggingAwayFromBottomOrTappingHandsOff() {
        val follow = TailFollow()
        follow.onPointerDown(atBottom = true)
        follow.onPointerMove()
        follow.onPointerUp(atBottom = false)
        assertFalse(follow.following)

        val tap = TailFollow()
        tap.onPointerDown(atBottom = true)
        tap.onPointerUp(atBottom = true)
        assertFalse(tap.following)
    }
}
