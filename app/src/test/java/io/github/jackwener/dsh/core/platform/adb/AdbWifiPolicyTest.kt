package io.github.jackwener.dsh.core.platform.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-7 A: the adbd lifecycle policy — pure logic, no Android imports. Covers the three device-level
 * knobs (autoClose / idleMinutes / silentReconnect) and the alwaysOn/manual/autoClose combinations.
 */
class AdbWifiPolicyTest {
    @Test fun `idle millis honors choices and clamps out of range`() {
        assertEquals(60_000L, AdbWifiPolicy.idleMillis(1))
        assertEquals(180_000L, AdbWifiPolicy.idleMillis(3))
        assertEquals(600_000L, AdbWifiPolicy.idleMillis(10))
        assertEquals(1_800_000L, AdbWifiPolicy.idleMillis(30))
        // clamp: a corrupted/stale preference cannot create a 0 ms busy loop or a multi-hour leak
        assertEquals(60_000L, AdbWifiPolicy.idleMillis(0))
        assertEquals(1_800_000L, AdbWifiPolicy.idleMillis(999))
        assertEquals(listOf(1, 3, 10, 30), AdbWifiPolicy.IDLE_MINUTE_CHOICES)
    }

    @Test fun `may close on idle only in auto close mode`() {
        assertTrue(AdbWifiPolicy.mayCloseOnIdle(true))
        assertFalse(AdbWifiPolicy.mayCloseOnIdle(false)) // alwaysOn: never disconnect
    }

    @Test fun `auto enable only when silent reconnect on or the user tapped`() {
        // Background action: only silent-reconnect opt-in allows reopening adbd.
        assertTrue(AdbWifiPolicy.mayAutoEnable(userInitiated = false, silentReconnect = true))
        assertFalse(AdbWifiPolicy.mayAutoEnable(userInitiated = false, silentReconnect = false))
        // Explicit reconnect button always wins, regardless of silent flag.
        assertTrue(AdbWifiPolicy.mayAutoEnable(userInitiated = true, silentReconnect = true))
        assertTrue(AdbWifiPolicy.mayAutoEnable(userInitiated = true, silentReconnect = false))
    }

    @Test fun `reconnect after loss across the three modes`() {
        // alwaysOn (autoClose=false): hold the session unconditionally.
        assertTrue(AdbWifiPolicy.mayReconnectAfterLoss(autoClose = false, wifiStillOn = false, silentReconnect = false))
        // autoClose + silent: reconnect while adbd is still on.
        assertTrue(AdbWifiPolicy.mayReconnectAfterLoss(autoClose = true, wifiStillOn = true, silentReconnect = true))
        // autoClose + manual (silent off): never chase mDNS in the background.
        assertFalse(AdbWifiPolicy.mayReconnectAfterLoss(autoClose = true, wifiStillOn = true, silentReconnect = false))
        // We closed adbd ourselves: no churn even with silent on.
        assertFalse(AdbWifiPolicy.mayReconnectAfterLoss(autoClose = true, wifiStillOn = false, silentReconnect = true))
        assertFalse(AdbWifiPolicy.mayReconnectAfterLoss(autoClose = true, wifiStillOn = false, silentReconnect = false))
    }

    @Test fun `adb active only from real exec bookkeeping`() {
        // In-flight real adb command: active regardless of elapsed time.
        assertTrue(AdbWifiPolicy.adbActive(inFlight = 1, lastExecElapsedMs = 60_000L))
        // Just finished inside the grace window: active.
        assertTrue(AdbWifiPolicy.adbActive(inFlight = 0, lastExecElapsedMs = 0))
        assertTrue(AdbWifiPolicy.adbActive(inFlight = 0, lastExecElapsedMs = AdbWifiPolicy.SESSION_END_GRACE_MS - 1))
        // Boundary: grace elapsed exactly -> no longer active. A negative (clock skew) is not active.
        assertFalse(AdbWifiPolicy.adbActive(inFlight = 0, lastExecElapsedMs = AdbWifiPolicy.SESSION_END_GRACE_MS))
        assertFalse(AdbWifiPolicy.adbActive(inFlight = 0, lastExecElapsedMs = -1))
    }

    @Test fun `idle wifi close respects the connection-binding sub-switch`() {
        // closeWithoutConnection=true：无论 DSH 是否持有连接都关。
        assertTrue(AdbWifiPolicy.mayCloseWifiOnIdle(closeWithoutConnection = true, dshHoldsConnection = true))
        assertTrue(AdbWifiPolicy.mayCloseWifiOnIdle(closeWithoutConnection = true, dshHoldsConnection = false))
        // 保守模式（closeWithoutConnection=false）：只关 DSH 自己持有的连接。
        assertTrue(AdbWifiPolicy.mayCloseWifiOnIdle(closeWithoutConnection = false, dshHoldsConnection = true))
        // 这正是被修的竞态：exec 未取得连接却重挂了 timer，到期时 DSH 无连接 —— 保守模式下不关，
        // 避免误伤后来为其他调试客户端开启的系统无线调试端口。
        assertFalse(AdbWifiPolicy.mayCloseWifiOnIdle(closeWithoutConnection = false, dshHoldsConnection = false))
    }

    @Test fun `session end closes adbd only when no real adb activity in auto close mode`() {
        // autoClose + no real adb activity: close (a session that merely talks cannot pin adbd).
        assertTrue(AdbWifiPolicy.mayCloseOnSessionEnd(autoClose = true, adbActive = false))
        // Real adb command in flight or inside grace: keep adbd up.
        assertFalse(AdbWifiPolicy.mayCloseOnSessionEnd(autoClose = true, adbActive = true))
        // alwaysOn ("never disconnect"): never close on a session end, even when idle.
        assertFalse(AdbWifiPolicy.mayCloseOnSessionEnd(autoClose = false, adbActive = false))
        assertFalse(AdbWifiPolicy.mayCloseOnSessionEnd(autoClose = false, adbActive = true))
    }
}
