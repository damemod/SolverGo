package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.Projector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** S-3: last-use attribution must stay deterministic and never claim use for infrastructure permissions. */
class PermissionUsageTest {
    private fun entry(time: Long, tool: String) = Projector.auditEntry("a$time", time,
        RpcJson.parseToJsonElement("""{"tool":"$tool"}""") as kotlinx.serialization.json.JsonObject)

    @Test fun `maps only attributable tool families`() {
        assertTrue(PermissionUsage.covers("accessibility", "screen_read"))
        assertTrue(PermissionUsage.covers("write_settings", "setting_put"))
        assertTrue(PermissionUsage.covers("comms", "sms_read"))
        assertFalse(PermissionUsage.covers("notifications", "screen_read"))
        assertFalse(PermissionUsage.covers("accessibility", "file_read"))
    }

    @Test fun `lastUsed picks the newest matching audit entry`() {
        val entries = listOf(entry(1000L, "screen_read"), entry(3000L, "file_read"), entry(2000L, "screen_tap"))
        assertEquals(2000L, PermissionUsage.lastUsed(entries, "accessibility"))
        assertEquals(null, PermissionUsage.lastUsed(entries, "termux"))
        assertEquals(5L to "min", PermissionUsage.age(320_000L, 2000L))
    }
}
