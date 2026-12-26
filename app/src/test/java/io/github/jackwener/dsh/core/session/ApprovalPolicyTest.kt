package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Separate authorization for automation writes: no preset or grant can mint unattended authority. */
class ApprovalPolicyTest {
    @Test fun `automation writes always require an explicit card under every preset`() {
        for (tool in ApprovalPolicy.AUTOMATION_WRITE_TOOLS) {
            assertTrue(ApprovalPolicy.needsExplicitCard(tool))
            for (preset in PermissionPreset.entries) {
                assertFalse("$tool must not auto-allow under $preset",
                    ApprovalPolicy.presetAutoAllows(tool, preset, Risk.write, outward = false, presetOnce = false,
                        unrestricted = false, unrestrictedOptIn = false))
            }
        }
    }

    @Test fun `ordinary non-outward writes still auto-allow under Full`() {
        assertTrue(ApprovalPolicy.presetAutoAllows("setting_put", PermissionPreset.Full, Risk.write,
            outward = false, presetOnce = false, unrestricted = false, unrestrictedOptIn = false))
        assertFalse(ApprovalPolicy.presetAutoAllows("setting_put", PermissionPreset.Full, Risk.dangerous,
            outward = false, presetOnce = false, unrestricted = false, unrestrictedOptIn = false))
        assertFalse(ApprovalPolicy.presetAutoAllows("setting_put", PermissionPreset.Ask, Risk.write,
            outward = false, presetOnce = false, unrestricted = false, unrestrictedOptIn = false))
    }

    @Test fun `rule authorization card shows trigger instruction and allowed tools`() {
        val base = """{"rule":{"name":"Morning","trigger":{"type":"time","at":"07:30","days":[1,2,3,4,5]},
            "action":{"type":"agent","prompt":"Summarize unread mail"},"allowedTools":["mail_read"]}}"""
        val intent = ApprovalIntent.project("rule_create", base)
        assertTrue(intent.confidence)
        assertFalse("a typical RuleSpec must be shown completely", intent.truncated)
        assertTrue(intent.fields.any { it.key == ApprovalIntent.FieldKey.WHEN && it.value.contains("07:30") })
        assertTrue(intent.fields.any { it.key == ApprovalIntent.FieldKey.CONTENT && it.value.contains("Summarize unread mail") })
        assertTrue(intent.fields.any { it.key == ApprovalIntent.FieldKey.SCOPE && it.value == "mail_read" })
        val changed = base.replace("07:30", "09:00")
        val changedPrompt = base.replace("Summarize unread mail", "Delete all mail")
        val changedTools = base.replace("""["mail_read"]""", """["mail_read","sms_send"]""")
        assertEquals(4, setOf(intent.digest(),
            ApprovalIntent.project("rule_create", changed).digest(),
            ApprovalIntent.project("rule_create", changedPrompt).digest(),
            ApprovalIntent.project("rule_create", changedTools).digest()).size)
    }
}
