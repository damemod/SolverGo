package io.github.jackwener.dsh.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure guards for the shared spacing/size/motion tokens and font-scale composition. */
class DesignTokensTest {
    @Test fun `system and app font scales compose instead of replacing each other`() {
        assertEquals(2.5f, combinedFontScale(2f, 1.3f), 0.001f)
        assertEquals(2.5f, combinedFontScale(2f, 2f), 0.001f)
        assertEquals(1.3f, combinedFontScale(1f, 1.3f), 0.001f)
        assertEquals(0.9f, combinedFontScale(1f, 0.9f), 0.001f)
        assertEquals(2f, combinedFontScale(2f, 1f), 0.001f)
    }

    @Test fun `touch target and compact mini sizes stay aligned with the spec`() {
        assertEquals(48f, DshSize.Touch.value, 0.01f)
        assertEquals(144f, DshSize.MiniCompactW.value, 0.01f)
        assertEquals(176f, DshSize.MiniCompactH.value, 0.01f)
        assertEquals(48f, DshSize.MiniHeader.value, 0.01f)
        assertTrue(DshSpace.x1 < DshSpace.x2)
        assertTrue(DshMotion.micro < DshMotion.standard)
    }
}
