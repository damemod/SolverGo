package io.github.jackwener.dsh.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Test

class CodeGutterTest {
    @Test
    fun shortCodeHasNoGutter() {
        val code = (1 until CodeGutter.MIN_LINES).joinToString("\n") { "line$it" }
        assertEquals(code, CodeGutter.format(code))
    }

    @Test
    fun longCodeGetsMonospaceLineNumbers() {
        val code = (1..CodeGutter.MIN_LINES).joinToString("\n") { "line$it" }
        val out = CodeGutter.format(code)
        assertEquals("  1  line1", out.lineSequence().first())
        assertEquals(" 12  line12", out.lineSequence().last())
        assertEquals(CodeGutter.MIN_LINES, out.lineSequence().count())
    }
}
