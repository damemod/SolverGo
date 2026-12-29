package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.session.SessionLive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Duration and title shown on the small window/capsule stay bounded and come from the session itself. */
class MiniStatusProjectionTest {
    @Test fun `elapsed is mm ss and caps at 60 00+`() {
        assertNull(MiniStatusProjection.elapsed(null, 120_000L))
        assertEquals("0:00", MiniStatusProjection.elapsed(100_000L, 100_500L))
        assertEquals("0:12", MiniStatusProjection.elapsed(100_000L, 112_345L))
        assertEquals("59:59", MiniStatusProjection.elapsed(0L, 3_599_999L))
        assertEquals("60:00+", MiniStatusProjection.elapsed(0L, 3_600_000L))
        assertEquals("0:00", MiniStatusProjection.elapsed(100_000L, 90_000L))
    }

    @Test fun `title is truncated and stripped of control characters`() {
        val long = "预订 上海 的 餐厅 并 同步 到 家庭 日历 与 备忘 录 里 再 发 给 家人"
        assertEquals(long.take(27) + "…", MiniStatusProjection.title(SessionLive("s", title = long)))
        assertEquals("预订餐厅", MiniStatusProjection.title(SessionLive("s", title = "预订\\餐厅\n")))
        assertEquals("", MiniStatusProjection.title(SessionLive("s")))
    }
}
