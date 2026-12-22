package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.JsonRpcException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionPresetSyncTest {
    @Test fun `transient extension resolution failure is retried`() {
        assertTrue(PermissionPresetSync.shouldRetry(JsonRpcException(-32601, "unknown DeepSeek Harness SDK runtime method: android/session/permission")))
        assertTrue(PermissionPresetSync.shouldRetry(JsonRpcException(-32000, "sdk channel timeout")))
    }

    @Test fun `deterministic validation errors and dead channels are not retried`() {
        assertFalse(PermissionPresetSync.shouldRetry(JsonRpcException(-32602, "android/session/permission: unknown preset \"bogus\"")))
        assertFalse(PermissionPresetSync.shouldRetry(JsonRpcException(-32602, "android/session/permission requires a sessionId string")))
        assertFalse(PermissionPresetSync.shouldRetry(JsonRpcException(-32000, "sdk channel closed")))
        assertFalse(PermissionPresetSync.shouldRetry(CancellationException("stopped")))
    }
}
