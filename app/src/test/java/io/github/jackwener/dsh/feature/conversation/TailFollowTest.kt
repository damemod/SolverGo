package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Contract of the content-driven tail state: only explicit actions resume pinning. */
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

    @Test fun newTurnAndAtBottomResumeFollowing() {
        val turn = TailFollow()
        turn.stopFollowing()
        turn.onNewTurn()
        assertTrue(turn.following)

        val bottom = TailFollow()
        bottom.stopFollowing()
        bottom.onAtBottom()
        assertTrue(bottom.following)
    }
}
