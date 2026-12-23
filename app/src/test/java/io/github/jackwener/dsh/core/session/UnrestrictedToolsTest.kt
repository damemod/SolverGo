package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 双通道门禁的确定性源码守卫：不受限工具默认逐次弹卡、知情开启后按权限档、
 * 且永不发放 AllowSession（finality_sink=false）。退回旧逻辑时这些断言会真红。
 */
class UnrestrictedToolsTest {
    @Test fun `unrestricted tools cannot get a session grant or preset fast path by default`() {
        val src = File("src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt").readText()
        assertTrue("free shell channels must be listed", src.contains("\"adb_shell\", \"termux_run\""))
        assertTrue("engine shell tools must be listed", src.contains("\"bash\", \"pwsh\", \"terminal_send\", \"terminal_open\""))
        assertTrue("preset auto-allow must respect informed opt-in", src.contains("(!unrestricted || unrestrictedOptIn)"))
        assertTrue("Full preset must not auto-allow onceOnly calls", src.contains("!outward && !onceOnly && risk != Risk.dangerous"))
        assertTrue("session grants must require finality_sink and not onceOnly", src.contains("if (finalitySink && !onceOnly && risk != Risk.dangerous && sessionGrants.allows"))
        assertTrue("AllowSession button must require finality_sink", src.contains("val canAlways = finalitySink &&"))
        assertTrue("card must show unrestricted warning", src.contains("unrestricted = unrestricted && !unrestrictedOptIn"))
    }

    @Test fun `informed opt-in defaults off and carries a warning`() {
        val settings = File("src/main/java/io/github/jackwener/dsh/core/data/SettingsRepository.kt").readText()
        assertTrue("opt-in must default off", settings.contains("val unrestrictedTools: Boolean = false"))
        val card = File("src/main/java/io/github/jackwener/dsh/feature/conversation/Slots.kt").readText()
        assertTrue("approval card must show the warning", card.contains("R.string.approval_unrestricted_note"))
    }
}
