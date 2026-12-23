package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

class QuarantineRouteTest {
    @Test fun anExplicitDeepSeekModelResolvesToTheCredentialRoute() {
        val st = Settings(quarantineProvider = "", quarantineModel = "deepseek-v4")
        assertEquals(QuarantineRoute("deepseek-account", "deepseek-v4"), quarantineRoute(st, null, null, "deepseek-account"))
        assertEquals(QuarantineRoute("deepseek-official", "deepseek-v4"), quarantineRoute(st, null, null, "deepseek-official"))
    }

    @Test fun theDefaultFollowsTheRunningEngineRoute() {
        val st = Settings(provider = "", model = "deepseek-v4")
        assertEquals(QuarantineRoute("deepseek-account", "deepseek-v4"), quarantineRoute(st, "deepseek-account", "deepseek-v4", "deepseek-official"))
    }

    @Test fun withoutAnEngineAnswerTheSettingsDefaultIsUsed() {
        val defaults = Settings()
        assertEquals(QuarantineRoute("deepseek-official", defaults.model), quarantineRoute(defaults, null, null, "deepseek-official"))
        val kimi = Settings(provider = "kimi", model = "kimi-k3")
        assertEquals(QuarantineRoute("kimi", "kimi-k3"), quarantineRoute(kimi, null, null, "deepseek-official"))
    }

    @Test fun anExplicitThirdPartyOrPluginModelIsSentVerbatim() {
        val st = Settings(quarantineProvider = "plugin", quarantineModel = "p1")
        assertEquals(QuarantineRoute("plugin", "p1"), quarantineRoute(st, "deepseek-account", "deepseek-v4", "deepseek-account"))
    }
}
