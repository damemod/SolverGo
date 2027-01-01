package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.ControlMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The boundary page's status mappings: they must match the control section's judgement, never fake ready. */
class CapabilityBoundariesTest {
    private val all = ToolGroup.entries.toSet()

    // ---- groupSummaries: every group present, in enum order, empty groups at 0 ----

    @Test fun `all groups appear in enum order with stable output`() {
        val out = groupSummaries(emptyList(), all)
        assertEquals(ToolGroup.entries, out.map { it.group })
    }

    @Test fun `counts sum to the number of registered tools`() {
        val groups = listOf(ToolGroup.Files, ToolGroup.Files, ToolGroup.Comms, ToolGroup.Screen)
        val out = groupSummaries(groups, all)
        assertEquals(out.sumOf { it.count }, groups.size)
    }

    @Test fun `empty groups show zero and enabled flags follow the set`() {
        val out = groupSummaries(listOf(ToolGroup.Files, ToolGroup.Rules), setOf(ToolGroup.Files))
        assertEquals(0, out.first { it.group == ToolGroup.Comms }.count)
        assertTrue(out.first { it.group == ToolGroup.Files }.enabled)
        assertFalse(out.first { it.group == ToolGroup.Rules }.enabled)
        assertFalse(out.first { it.group == ToolGroup.Browser }.enabled) // not in the enabled set = disabled
    }

    // ---- screenChannelStatus: same priority the control section renders ----

    @Test fun `auto prefers shizuku, then adb, then accessibility`() {
        assertEquals(ScreenChannel.Shizuku,
            screenChannelStatus(ControlMode.Auto, shizukuReady = true, adbReady = true, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.Adb,
            screenChannelStatus(ControlMode.Auto, shizukuReady = false, adbReady = true, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.A11y,
            screenChannelStatus(ControlMode.Auto, shizukuReady = false, adbReady = false, adbChecking = false, a11yOn = true))
    }

    @Test fun `auto with nothing ready is not ready and a usable path beats still-connecting adb`() {
        assertEquals(ScreenChannel.Checking,
            screenChannelStatus(ControlMode.Auto, shizukuReady = false, adbReady = false, adbChecking = true, a11yOn = false))
        assertEquals(ScreenChannel.None,
            screenChannelStatus(ControlMode.Auto, shizukuReady = false, adbReady = false, adbChecking = false, a11yOn = false))
        // An actually usable path wins over a transient; only a bare connecting adb shows as checking.
        assertEquals(ScreenChannel.A11y,
            screenChannelStatus(ControlMode.Auto, shizukuReady = false, adbReady = false, adbChecking = true, a11yOn = true))
    }

    @Test fun `explicit modes report their own channel only`() {
        assertEquals(ScreenChannel.Shizuku,
            screenChannelStatus(ControlMode.Shizuku, shizukuReady = true, adbReady = true, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.None,
            screenChannelStatus(ControlMode.Shizuku, shizukuReady = false, adbReady = true, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.Adb,
            screenChannelStatus(ControlMode.Adb, shizukuReady = true, adbReady = true, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.None,
            screenChannelStatus(ControlMode.Adb, shizukuReady = true, adbReady = false, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.Checking,
            screenChannelStatus(ControlMode.Adb, shizukuReady = false, adbReady = false, adbChecking = true, a11yOn = true))
        assertEquals(ScreenChannel.A11y,
            screenChannelStatus(ControlMode.Accessibility, shizukuReady = false, adbReady = false, adbChecking = false, a11yOn = true))
        assertEquals(ScreenChannel.None,
            screenChannelStatus(ControlMode.Accessibility, shizukuReady = true, adbReady = true, adbChecking = false, a11yOn = false))
    }

    // ---- backgroundScreenStatus ----

    @Test fun `background screen needs shizuku whenever the mode or the server cannot provide it`() {
        assertEquals(BackgroundScreenStatus.NeedsShizuku,
            backgroundScreenStatus(ControlMode.Adb, shizukuReady = true, enabled = true))
        assertEquals(BackgroundScreenStatus.NeedsShizuku,
            backgroundScreenStatus(ControlMode.Accessibility, shizukuReady = true, enabled = true))
        assertEquals(BackgroundScreenStatus.NeedsShizuku,
            backgroundScreenStatus(ControlMode.Auto, shizukuReady = false, enabled = true))
        assertEquals(BackgroundScreenStatus.NeedsShizuku,
            backgroundScreenStatus(ControlMode.Shizuku, shizukuReady = false, enabled = true))
    }

    @Test fun `background screen reflects the switch once shizuku is ready`() {
        assertEquals(BackgroundScreenStatus.On,
            backgroundScreenStatus(ControlMode.Auto, shizukuReady = true, enabled = true))
        assertEquals(BackgroundScreenStatus.Off,
            backgroundScreenStatus(ControlMode.Auto, shizukuReady = true, enabled = false))
        assertEquals(BackgroundScreenStatus.On,
            backgroundScreenStatus(ControlMode.Shizuku, shizukuReady = true, enabled = true))
    }
}
