package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.feature.conversation.StatusBundle.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBundleTest {
    private val full = StatusBundle(
        time = "2026-12-26 16:50",
        foreground = "Chrome (com.android.chrome)",
        network = "Wi-Fi (connected)",
        safRoots = listOf("/sdcard/Download", "/sdcard/Documents"),
        notifications = listOf("银行: 账单已生成", "快递: 包裹已发出"),
    )

    @Test fun `all fields serialize in a compact labeled block`() {
        assertEquals(
            listOf(
                "状态包 · 时间 / 前台 / 网络 / SAF 根 / 最近通知摘要",
                "时间: 2026-12-26 16:50",
                "前台: Chrome (com.android.chrome)",
                "网络: Wi-Fi (connected)",
                "SAF 根: /sdcard/Download, /sdcard/Documents",
                "最近通知摘要:",
                "- 银行: 账单已生成",
                "- 快递: 包裹已发出",
            ).joinToString("\n"),
            full.serialize(),
        )
    }

    @Test fun `selected filters both header and body`() {
        val out = full.serialize(setOf(Field.TIME, Field.FOREGROUND))
        assertEquals(
            "状态包 · 时间 / 前台\n时间: 2026-12-26 16:50\n前台: Chrome (com.android.chrome)",
            out,
        )
        assertTrue("网络" !in out)
        assertTrue("SAF 根" !in out)
        assertTrue("最近通知摘要" !in out)
    }

    @Test fun `notification summaries are redacted by ScreenPrivacy by default`() {
        val bundle = full.copy(notifications = listOf(
            "身份核验 11010519491231002X",
            "支付 4111 1111 1111 1111",
        ))
        val out = bundle.serialize(setOf(Field.NOTIFICATIONS))
        assertEquals(
            "状态包 · 最近通知摘要\n最近通知摘要:\n- 身份核验 «身份证 ****002X»\n- 支付 «银行卡 ****1111»",
            out,
        )
    }

    @Test fun `custom ScreenPrivacy regex rules and custom redactor both apply`() {
        val bundle = full.copy(notifications = listOf("验证码 123456，用户 11010519491231002X"))
        assertEquals(
            "状态包 · 最近通知摘要\n最近通知摘要:\n- [REDACTED]，用户 «身份证 ****002X»",
            bundle.serialize(setOf(Field.NOTIFICATIONS), StatusBundle.redactor(listOf("验证码 \\d{6}"))),
        )
        assertEquals(
            "状态包 · 时间 / 最近通知摘要\n时间: 2026-12-26 16:50\n最近通知摘要:\n- <masked>",
            bundle.serialize(setOf(Field.TIME, Field.NOTIFICATIONS)) { "<masked>" },
        )
    }

    @Test fun `empty state produces an empty block`() {
        assertEquals("", StatusBundle().serialize())
        assertEquals("", full.serialize(emptySet()))
        assertEquals("", StatusBundle(time = "  ", safRoots = listOf("", "  "), notifications = listOf(" ")).serialize())
        assertEquals("", full.copy(time = null, foreground = null, network = null, safRoots = emptyList())
            .serialize(setOf(Field.NOTIFICATIONS)) { "" })
    }
}
