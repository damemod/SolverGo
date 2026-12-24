package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 审批账本的事件形状（P1′-SEC 批次2）。
 *
 * 这里只测纯函数 [ApprovalAudit.record]：`approve()` 本身依赖 Hilt 注入的
 * CapabilityHub/RuleDao/SessionDao，项目现有测试基建是纯函数直调（见 `TurnEndTest`、
 * `LogSeqsTest`），不为它建 Room/Hilt fake。接线正确性由 [ApprovalAudit.record] 的
 * 字段完整性 + 调用点逐一覆盖来保证。
 */
class ApprovalAuditTest {
    private fun str(o: JsonObject, k: String): String? = o[k]?.jsonPrimitive?.contentOrNull

    @Test fun `preset allow carries every decision field`() {
        val r = ApprovalAudit.record(
            tool = "file_write", scope = ApprovalAudit.SCOPE_PRESET,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "danger-full-access",
            risk = "write", outward = false, callId = "c-1",
        )
        assertEquals("file_write", str(r, "tool"))
        assertEquals(ApprovalAudit.SCOPE_PRESET, str(r, "scope"))
        assertEquals(ApprovalAudit.RESULT_ALLOWED_ONCE, str(r, "result"))
        assertEquals("danger-full-access", str(r, "preset"))
        assertEquals("write", str(r, "risk"))
        assertEquals(false, r["outward"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(ApprovalAudit.STAGE_APPROVE, str(r, "stage"))
        assertEquals("c-1", str(r, "callId"))
    }

    @Test fun `unattended record omits risk and outward but keeps stage`() {
        // A rule decision never classifies risk or outward egress: those are null by design,
        // so the fields are absent rather than written as a misleading default.
        val r = ApprovalAudit.record(
            tool = "adb_shell", scope = ApprovalAudit.SCOPE_UNATTENDED,
            result = ApprovalAudit.RESULT_REJECTED, preset = "rule",
        )
        assertEquals("rule", str(r, "preset"))
        assertNull(r["risk"])
        assertNull(r["outward"])
        assertEquals(ApprovalAudit.STAGE_APPROVE, str(r, "stage"))
    }

    @Test fun `card outcomes are distinguishable`() {
        val once = ApprovalAudit.record("sms_send", ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_ALLOWED_ONCE, "workspace-write", "dangerous", true)
        val session = ApprovalAudit.record("sms_send", ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_ALLOW_SESSION, "workspace-write", "dangerous", true)
        val reject = ApprovalAudit.record("sms_send", ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, "workspace-write", "dangerous", true)
        // "always allow" must be distinguishable from a one-off allow, otherwise the ledger
        // cannot explain why a later call ran without a card.
        assertTrue(str(once, "result") != str(session, "result"))
        assertTrue(str(session, "result") != str(reject, "result"))
    }

    @Test fun `never records arguments or a model supplied reason`() {
        // The record() signature has no parameter for either, and no key carries them. This is
        // the property the design source asks for: a ledger entry must not become a second leak
        // path for a credential, a privacy path or user data that the call arguments hold.
        val r = ApprovalAudit.record("file_read", ApprovalAudit.SCOPE_PRESET, ApprovalAudit.RESULT_ALLOWED_ONCE, "workspace-write", "read", false)
        for (k in r.keys) {
            assertFalse("key $k looks like call content", k == "arguments" || k == "args" || k == "reason")
        }
        // And nothing in the values could be a path or a credential blob for this call shape.
        assertTrue(str(r, "tool") == "file_read")
    }

    @Test fun `type and stage constants are the ones the store writes`() {
        // SessionStore.approve() writes ApprovalAudit.TYPE via appendLocal, and the record
        // carries STAGE_APPROVE. A silent change here would break the audit trail's contract
        // without breaking the build.
        assertEquals("app/audit", ApprovalAudit.TYPE)
        assertEquals("approve", ApprovalAudit.STAGE_APPROVE)
    }

    @Test fun `audit write result gates session grant and cancellation propagates`() {
        // CodeRabbit PR#9: appendLocal silently returns when the session was deleted mid-approval;
        // audit() must pass that through so AllowSession never creates a grant with no ledger entry,
        // and a CancellationException during the Room write must propagate (not become a verdict).
        // This store class needs Hilt/Room, so lock the two source-level invariants directly.
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt").readText()
        // 1. appendLocal returns a Boolean and its early-exit/deleted path returns false.
        assertTrue("appendLocal must report whether the event was written",
            Regex("""private suspend fun appendLocal\([^)]*\): Boolean""").containsMatchIn(src))
        assertTrue("deleted-session skip must return false (not a silent Unit return)",
            Regex("""if \(sessionId in deletedIds\) return false""").containsMatchIn(src))
        // 2. AllowSession gates the persistent grant on the audit result.
        assertTrue("session grant must be gated on a successful audit write",
            Regex("""val recorded = audit\([\s\S]*?\)\s*\n\s*if \(delegateNow && recorded\) sessionGrants""").containsMatchIn(src))
        // 3. Cancellation is rethrown before the generic write-failure catch logs and returns false.
        assertTrue("audit catch must rethrow CancellationException",
            Regex("""if \(t is kotlinx\.coroutines\.CancellationException\) throw t""").containsMatchIn(src))
    }

    @Test fun `source and ruleId are recorded when present and omitted when legacy`() {
        // C1: an unattended decision names the rule that allowed it, an engine decision names the engine.
        val unattended = ApprovalAudit.record(
            tool = "adb_shell", scope = ApprovalAudit.SCOPE_UNATTENDED,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "7",
            source = ApprovalAudit.SOURCE_RULE_AGENT, ruleId = "7",
        )
        assertEquals("7", str(unattended, "ruleId"))
        assertEquals("rule-agent", str(unattended, "source"))
        assertEquals("7", str(unattended, "preset"))
        val engine = ApprovalAudit.record(
            tool = "file_write", scope = ApprovalAudit.SCOPE_PRESET,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "danger-full-access",
            source = ApprovalAudit.SOURCE_ENGINE,
        )
        assertEquals("engine", str(engine, "source"))
        assertNull("engine records carry no ruleId", engine["ruleId"])
        // old events (no source / ruleId) stay readable: record() with defaults omits both keys
        val legacy = ApprovalAudit.record("file_read", ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_ALLOWED_ONCE, "workspace-write")
        assertNull(legacy["source"])
        assertNull(legacy["ruleId"])
        assertNull("stage approve omits execute fields", legacy["ruleId"])
    }

    @Test fun `execution stage record carries result and callId but no args`() {
        // C3: the execution-point record is a separate stage with ok/error/denied and the same callId.
        val exec = ApprovalAudit.record(
            tool = "file_write", scope = ApprovalAudit.SCOPE_EXECUTION,
            result = ApprovalAudit.EXEC_ERROR, preset = "workspace-write",
            callId = "c-9", stage = ApprovalAudit.STAGE_EXECUTE,
            source = ApprovalAudit.SOURCE_ENGINE,
        )
        assertEquals("execute", str(exec, "stage"))
        assertEquals("error", str(exec, "result"))
        assertEquals("c-9", str(exec, "callId"))
        assertEquals("engine", str(exec, "source"))
        for (k in exec.keys) {
            assertFalse("execution record must not carry $k", k == "arguments" || k == "args" || k == "reason")
        }
        assertEquals("ok", ApprovalAudit.EXEC_OK)
        assertEquals("denied", ApprovalAudit.EXEC_DENIED)
    }

    @Test fun `execution record source distinguishes rule steps from engine sessions`() {
        // C2/C3: a rule "steps" call has no engine approval record, yet its execution must be attributable.
        assertEquals("rule-steps", ApprovalAudit.SOURCE_RULE_STEPS)
        assertEquals("rule-agent", ApprovalAudit.SOURCE_RULE_AGENT)
        assertEquals("engine", ApprovalAudit.SOURCE_ENGINE)
    }

    @Test fun `every real capability call writes an execution record with a rule-steps source`() {
        // C2: TriggerHub calls CapabilityHub directly (no engine approval chain). The execution
        // record is written at the shared invoke() boundary, so rule steps are still attributable.
        // No Hilt/Room fake here: lock the wiring at source level; returning to the old code
        // (audit only inside approve()) makes this test fail.
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/core/capability/CapabilityHub.kt").readText()
        assertTrue("invoke must write an execution record for every real call",
            src.contains("sessions.get().auditExecution(sessionId, name, callId"))
        assertTrue("rule steps must be attributed from the rule id",
            src.contains("else -> io.github.jackwener.dsh.core.session.ApprovalAudit.SOURCE_RULE_STEPS"))
    }

    @Test fun `argsDigest is recorded without argument text`() {
        val r = ApprovalAudit.record(
            tool = "adb_shell", scope = ApprovalAudit.SCOPE_CARD,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "danger-full-access",
            callId = "c-d", argsDigest = "0123456789abcdef",
        )
        assertEquals("0123456789abcdef", str(r, "argsDigest"))
        assertNull(str(r, "arguments"))
    }

    @Test fun `displayed intent digest and effect contract fields are recorded when present`() {
        val r = ApprovalAudit.record(
            tool = "setting_put", scope = ApprovalAudit.SCOPE_CARD,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "danger-full-access",
            callId = "c-d", argsDigest = "args-digest", displayedIntentDigest = "intent-digest",
            bindingMethod = "intent-projection+argsDigest", finalitySink = true, channel = "shell",
            effectCode = "setting_ignored_by_rom",
        )
        assertEquals("intent-digest", str(r, "displayedIntentDigest"))
        assertEquals("args-digest", str(r, "argsDigest"))
        assertEquals("intent-projection+argsDigest", str(r, "bindingMethod"))
        assertEquals(true, r["finalitySink"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("shell", str(r, "channel"))
        assertEquals("setting_ignored_by_rom", str(r, "effectCode"))
        assertNull(str(r, "arguments"))
    }

    @Test fun `decision-time state is recorded for audit`() {
        val r = ApprovalAudit.record(
            tool = "file_write", scope = ApprovalAudit.SCOPE_CARD,
            result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "danger-full-access",
            untrusted = true, unrestricted = false, fullCapability = true, contentSource = "external_text",
        )
        assertEquals(true, r["untrusted"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(false, r["unrestricted"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(true, r["fullCapability"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("external_text", str(r, "contentSource"))
    }

    @Test fun `approval audit source has balanced block comments`() {
        // Kotlin 块注释可嵌套：KDoc 里的字面量 app + 星号 会开启一个永不闭合的嵌套注释，
        // 使文件在 EOF 报 "Unclosed comment" —— 正是 CI 在 ApprovalAudit.kt:76 遇到的。
        // 源码守卫：注释符计数必须配对，且不得再出现该字面量；退回旧写法此测试会真红。
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/core/session/ApprovalAudit.kt").readText()
        val opens = Regex(Regex.escape("/" + "*")).findAll(src).count()
        val closes = Regex(Regex.escape("*" + "/")).findAll(src).count()
        assertEquals("unbalanced block-comment delimiters cause a nested-comment compile error", opens, closes)
        assertFalse("a KDoc must not contain an app-star literal (it opens a nested comment)",
            src.contains("app/" + "*"))
    }
}
