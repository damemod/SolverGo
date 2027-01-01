package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Duration shown on the small window/capsule is mm:ss and capped so a status line never wraps. */
class MiniStatusProjectionTest {
    @Test fun `elapsed is mm ss and caps at 60 00+`() {
        assertNull(MiniStatusProjection.elapsed(null, 120_000L))
        assertEquals("0:00", MiniStatusProjection.elapsed(100_000L, 100_500L))
        assertEquals("0:12", MiniStatusProjection.elapsed(100_000L, 112_345L))
        assertEquals("59:59", MiniStatusProjection.elapsed(0L, 3_599_999L))
        assertEquals("60:00+", MiniStatusProjection.elapsed(0L, 3_600_000L))
        assertEquals("0:00", MiniStatusProjection.elapsed(100_000L, 90_000L))
    }
}
