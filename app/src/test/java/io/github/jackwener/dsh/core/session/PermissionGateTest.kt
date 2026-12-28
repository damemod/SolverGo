package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The single decision table: order preset > session grant > ratified call > card. */
class PermissionGateTest {
    private fun q(
        preset: PermissionPreset = PermissionPreset.Ask,
        risk: Risk = Risk.write,
        outward: Boolean = false,
        canDelegate: Boolean = true,
        sessionGranted: Boolean = false,
        approvedCallMatched: Boolean = false,
        presetOnce: Boolean = false,
        unrestricted: Boolean = false,
        unrestrictedOptIn: Boolean = false,
        screenTargetTrusted: Boolean = false,
    ) = PermissionGate.Query(preset, risk, outward, presetOnce, unrestricted, unrestrictedOptIn,
        canDelegate, sessionGranted, approvedCallMatched, screenTargetTrusted)

    @Test fun `preset allow wins before every other layer`() {
        val d = PermissionGate.decide("file_read", q(
            preset = PermissionPreset.Ask, risk = Risk.read, sessionGranted = true, approvedCallMatched = true,
        ))
        assertEquals(PermissionGate.Decision.Allow(PermissionGate.Source.PRESET), d)
    }

    @Test fun `read-only rejects instead of showing a card`() {
        val d = PermissionGate.decide("file_write", q(
            preset = PermissionPreset.ReadOnly, risk = Risk.write, sessionGranted = true, approvedCallMatched = true,
        ))
        assertEquals(PermissionGate.Decision.Reject, d)
    }

    @Test fun `session grant applies only to delegable non-automation calls`() {
        assertEquals(
            PermissionGate.Decision.Allow(PermissionGate.Source.SESSION_GRANT),
            PermissionGate.decide("file_write", q(sessionGranted = true)),
        )
        assertEquals(
            PermissionGate.Decision.Card,
            PermissionGate.decide("file_write", q(canDelegate = false, sessionGranted = true)),
        )
        assertEquals(
            PermissionGate.Decision.Card,
            PermissionGate.decide("rule_create", q(sessionGranted = true)),
        )
    }

    @Test fun `ratified call is considered after session grants and before card`() {
        assertEquals(
            PermissionGate.Decision.Allow(PermissionGate.Source.APPROVED_CALL),
            PermissionGate.decide("file_write", q(approvedCallMatched = true)),
        )
        assertEquals(
            PermissionGate.Decision.Allow(PermissionGate.Source.SESSION_GRANT),
            PermissionGate.decide("file_write", q(sessionGranted = true, approvedCallMatched = true)),
        )
    }

    @Test fun `explicitly trusted screen target bypasses only its own card`() {
        assertEquals(
            PermissionGate.Decision.Allow(PermissionGate.Source.TRUSTED_SCREEN_TARGET),
            PermissionGate.decide("screen_tap", q(screenTargetTrusted = true)),
        )
        // Without trust, or on a different tool, the card remains.
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("screen_tap", q()))
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("screen_swipe", q(screenTargetTrusted = true)))
        // Dangerous, outward, unrestricted and read-only never inherit target trust.
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("screen_tap", q(screenTargetTrusted = true, risk = Risk.dangerous)))
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("screen_tap", q(screenTargetTrusted = true, outward = true)))
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("screen_tap", q(screenTargetTrusted = true, unrestricted = true, unrestrictedOptIn = true)))
        assertEquals(PermissionGate.Decision.Reject, PermissionGate.decide("screen_tap", q(screenTargetTrusted = true, preset = PermissionPreset.ReadOnly)))
    }

    @Test fun `outward calls never use a session grant or ratified call`() {
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("mail_send", q(outward = true, sessionGranted = true)))
        assertEquals(PermissionGate.Decision.Card, PermissionGate.decide("mail_send", q(outward = true, approvedCallMatched = true)))
    }

    @Test fun `unattended tools exclude dangerous and automation writes`() {
        assertTrue(PermissionGate.unattendedAllows("file_write", Risk.write))
        assertFalse(PermissionGate.unattendedAllows("setting_put", Risk.dangerous))
        assertFalse(PermissionGate.unattendedAllows("share_to_app", Risk.write))
        assertFalse(PermissionGate.unattendedAllows("rule_create", Risk.write))
        assertFalse(PermissionGate.unattendedAllows("rule_update", Risk.write))
        assertFalse(PermissionGate.unattendedAllows("rule_delete", Risk.write))
        val blocked = PermissionGate.blockedUnattendedTools(listOf("setting_put", "file_write", "rule_create")) { name ->
            if (name == "setting_put") Risk.dangerous else Risk.write
        }
        assertEquals(setOf("setting_put", "rule_create"), blocked)
    }
}
