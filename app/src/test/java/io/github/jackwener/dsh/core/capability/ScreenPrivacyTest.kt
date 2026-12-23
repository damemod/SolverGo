package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPrivacyTest {
    @Test fun `patterns are validated and redacted case-sensitively by the regex itself`() {
        assertTrue(ScreenPrivacy.isValidPattern("\\d{16}"))
        assertTrue(ScreenPrivacy.isValidPattern("[0-9]{4}-[0-9]{4}"))
        assertFalse(ScreenPrivacy.isValidPattern(""))
        assertFalse(ScreenPrivacy.isValidPattern("("))
        assertFalse(ScreenPrivacy.isValidPattern(".*"))
        assertFalse(ScreenPrivacy.isValidPattern("a".repeat(ScreenPrivacy.MAX_PATTERN_LENGTH + 1)))
        val regexes = ScreenPrivacy.compile(listOf("\\d{16}", "(", "[A-Z]{3}-\\d+"))
        assertEquals(listOf("\\d{16}", "[A-Z]{3}-\\d+"), ScreenPrivacy.normalizePatterns(listOf("\\d{16}", "(", "[A-Z]{3}-\\d+")))
        assertEquals("card 4111 **** **** 1111 / [REDACTED]", ScreenPrivacy.redact("card 4111 **** **** 1111 / ABC-123", regexes))
        assertEquals("[REDACTED]", ScreenPrivacy.redact("1234567890123456", regexes))
    }

    @Test fun `package blocks match exact package names only`() {
        assertTrue(ScreenPrivacy.isBlocked("com.example.bank", setOf("com.example.bank")))
        assertFalse(ScreenPrivacy.isBlocked("com.example.bank2", setOf("com.example.bank")))
        assertFalse(ScreenPrivacy.isBlocked(null, setOf("com.example.bank")))
    }

    @Test fun `redactResult only touches model-facing text`() {
        val result = ToolResult.text("token 1234567890123456").withOutcome(ActionOutcome.ReadChanged, 42)
        val redacted = ScreenPrivacy.redactResult(result, listOf("\\d{16}"))
        assertEquals("token [REDACTED]", (redacted.content.single() as Content.Text).text)
        assertEquals(result.outcome, redacted.outcome)
        assertEquals(result.screen, redacted.screen)
        assertEquals(result.errorCode, redacted.errorCode)
    }

    @Test fun `redactLines keeps coordinates and redacts matching text`() {
        val lines = listOf(OcrLine("call 1234567890123456", 10, 20), OcrLine("keep me", 30, 40))
        val out = ScreenPrivacy.redactLines(lines, listOf("\\d{16}"))
        assertEquals("call [REDACTED]", out[0].text)
        assertEquals(10, out[0].x)
        assertEquals("keep me", out[1].text)
    }

    /** 屏幕隐私对所有桥调用生效：参数包名（含 adb_op 嵌套 args）与前台包名统一过 firstBlocked。 */
    private val blocked = setOf("com.bank.app")

    @Test fun `named packages in structured op arguments are blocked`() {
        val args = buildJsonObject {
            put("op", "AM_FORCE_STOP")
            putJsonObject("args") { put("package", "com.bank.app") }
        }
        assertEquals("com.bank.app", ScreenPrivacy.firstBlocked(args, null, blocked))
    }

    @Test fun `top level package arguments are blocked`() {
        val args = buildJsonObject { put("package", "com.bank.app"); put("action", "open") }
        assertEquals("com.bank.app", ScreenPrivacy.firstBlocked(args, null, blocked))
    }

    @Test fun `foreground package is blocked for screen calls`() {
        assertEquals("com.bank.app", ScreenPrivacy.firstBlocked(buildJsonObject {}, "com.bank.app", blocked))
    }

    @Test fun `foreground parses from dumpsys shell output`() {
        assertEquals("com.bank.app", ScreenPrivacy.foregroundFromDumpsys(
            "  mCurrentFocus=Window{1234 u0 com.bank.app/com.bank.app.MainActivity}"))
        assertEquals("com.bank.app", ScreenPrivacy.foregroundFromDumpsys(
            "  mFocusedApp=AppWindowToken{1234 token=Token{5678 ActivityRecord{... com.bank.app/.MainActivity}}}"))
        assertEquals("com.bank.app", ScreenPrivacy.foregroundFromDumpsys(
            "  topResumedActivity=ActivityRecord{1234 u0 com.bank.app/.MainActivity t42}"))
        assertNull(ScreenPrivacy.foregroundFromDumpsys("  mCurrentFocus=Window{1234 u0 systemui/}"))
        assertNull(ScreenPrivacy.foregroundFromDumpsys("dumpsys error"))
    }

    @Test fun `unrelated calls pass`() {
        val args = buildJsonObject {
            put("op", "GETPROP")
            putJsonObject("args") { put("name", "ro.build.version.release") }
        }
        assertNull(ScreenPrivacy.firstBlocked(args, "com.example.other", blocked))
        assertNull(ScreenPrivacy.firstBlocked(args, "com.bank.app", emptySet()))
    }
}
