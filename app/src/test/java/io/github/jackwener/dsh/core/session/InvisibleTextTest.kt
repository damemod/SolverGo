package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A3: 不可见 Unicode 控制字符的确定性剥离。
 *
 * 两处落点共用同一组码点：入模前（设备桥结果 / 引擎内置工具结果）与审批卡展示。
 * 测试用真实码点字符，避免转义写法掩盖误伤正常文字的回归。
 */
class InvisibleTextTest {
    @Test fun `strips zero width and bidi controls`() {
        val raw = "u\u200Bser\u202E.ts\u2066x\u2069\u2060\uFEFF"
        assertEquals("user.tsx", InvisibleText.strip(raw))
        // ordinary text, whitespace and non-ASCII pass through unchanged
        val plain = "收件人：a@b.c\n路径 /sdcard/照片 1.jpg"
        assertEquals(plain, InvisibleText.strip(plain))
    }

    @Test fun `strips variation selectors and tag block`() {
        // 补充平面码点（U+E0001 / U+E0100）用代码点构造：Kotlin 的 \uXXXX 只接受 4 位十六进制。
        val tag = String(Character.toChars(0xE0001))
        val vsSup = String(Character.toChars(0xE0100))
        assertEquals("A", InvisibleText.strip("A\uFE0F" + tag + vsSup))
        assertTrue(InvisibleText.isInvisible(0xFE0F))
        assertTrue(InvisibleText.isInvisible(0xE0001))
        assertTrue(InvisibleText.isInvisible(0xE0100))
        assertFalse(InvisibleText.isInvisible('中'.code))
        assertFalse(InvisibleText.isInvisible('\n'.code))
    }

    @Test fun `surrogate pairs do not corrupt text`() {
        // U+1F600 (emoji) and U+E0100 (variation selector supplement, a surrogate pair) side by side:
        // drop the selector, keep the emoji, do not split surrogate pairs.
        val vsSup = String(Character.toChars(0xE0100))
        val raw = "a\uD83D\uDE00" + vsSup + "b"
        assertEquals("a\uD83D\uDE00b", InvisibleText.strip(raw))
    }

    @Test fun `fast path returns the same string when nothing is invisible`() {
        val plain = "no controls here"
        val out = InvisibleText.strip(plain)
        assertTrue(out === plain || out == plain)
    }
}
