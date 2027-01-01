package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动化「运行条件」rows (v0.3): the battery exemption is required for any enabled rule, the rule
 * monitor only appears for hardware triggers, the geofence row only for place triggers, and no
 * enabled rules means nothing to show. Pure gating — the context reads live in [ReliabilityDoctor.runConditionChecks].
 */
class ReliabilityDoctorTest {
    private fun spec(trigger: Trigger) = RuleSpec("r", trigger, action = RuleAction.Agent("你好"))

    private fun rows(vararg triggers: Trigger, exempt: Boolean = false, monitorRunning: Boolean = false,
                     refused: Boolean = false, geofencing: Boolean = false) =
        ReliabilityDoctor.runConditionRows(true, triggers.map(::spec), exempt, monitorRunning, refused, geofencing)

    @Test fun `no enabled specs means no run conditions`() {
        assertTrue(ReliabilityDoctor.runConditionRows(true, emptyList(), batteryExempt = false, monitorRunning = false,
            monitorStartRefused = false, geofencing = false).isEmpty())
        assertTrue(rows(Trigger.Time(at = "7:30", days = listOf(1)), exempt = false).size == 1) // battery only
    }

    @Test fun `battery row is required for any enabled rule`() {
        val battery = rows(Trigger.Time(at = "7:30", days = listOf(1)), exempt = false)
        assertEquals(1, battery.size)
        assertEquals(false, battery[0].ok)
        assertTrue(battery[0].title.contains("电池"))
        val ok = rows(Trigger.Time(at = "7:30", days = listOf(1)), exempt = true)
        assertEquals(true, ok[0].ok)
        assertNull(ok[0].fix) // the fix intent is attached by the context wrapper, not the pure rows
    }

    @Test fun `monitor row appears only for hardware triggers`() {
        // Screen on/off is a monitor event too (delivered by RuleMonitorService); Time is the pure-alarm trigger.
        assertTrue(rows(Trigger.Time(at = "7:30", days = listOf(1)), exempt = true).none { it.title.contains("监听") })
        val monitor = rows(Trigger.Wifi(connected = true), exempt = true, monitorRunning = true)
        assertEquals(2, monitor.size)
        assertEquals(true, monitor[1].ok)
        val refused = rows(Trigger.Wifi(connected = true), exempt = true, monitorRunning = false, refused = true)
        assertTrue(refused[1].detail.contains("系统拒绝"))
    }

    @Test fun `geofence row appears only for place triggers`() {
        val gms = rows(Trigger.Geofence(lat = 31.2, lng = 121.4), exempt = true, geofencing = true)
        assertEquals(2, gms.size)
        assertEquals(true, gms[1].ok)
        val noGms = rows(Trigger.Geofence(lat = 31.2, lng = 121.4), exempt = true, geofencing = false)
        assertNull(noGms[1].ok) // platform fallback: informational, not an error
        assertTrue(rows(Trigger.Screen("on"), exempt = true, geofencing = false).none { it.title.contains("地点") })
    }

    @Test fun `english rows keep the same gating`() {
        val rows = ReliabilityDoctor.runConditionRows(false, listOf(spec(Trigger.Screen("on"))), batteryExempt = false,
            monitorRunning = false, monitorStartRefused = false, geofencing = false)
        assertTrue(rows[0].title.contains("battery"))
        assertEquals(false, rows[0].ok)
    }

    /** B01-R1 P1-1 guard: run-condition reads are system IPC — computed off-composition on IO,
     *  keyed on resume + language so a fix made in system settings shows on return (P1-2). */
    @Test fun `run conditions are computed off the main thread and refreshed on resume`() {
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/feature/automation/AutomationScreen.kt").readText()
        assertTrue(src.contains("produceState(initialValue = emptyList(), rules, resume, zh)"))
        assertTrue(src.contains("withContext(Dispatchers.IO)"))
        assertTrue(src.contains("resumeTick()"))
        assertFalse("composition-time remember(rules) must not come back", src.contains("remember(rules)"))
    }
}
