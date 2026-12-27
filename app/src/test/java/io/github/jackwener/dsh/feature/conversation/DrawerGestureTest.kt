package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** One-swipe collapse, tier-2 without tier-1 parking, and preview-band return. */
class DrawerGestureTest {
    private val m = DrawerMetrics.of(360.dp)
    private val r = m.rail.value
    private val f = m.full.value

    @Test fun `one leftward gesture collapses full to closed`() {
        assertEquals(DrawerStop.Closed, m.snap((r + 30).dp, -200f, DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap((r + 20).dp, 0f, DrawerStop.Full))
    }

    @Test fun `pulling past rail commits to full without parking at rail`() {
        assertEquals(DrawerStop.Full, m.snap((r + 40).dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap((r + 40).dp, 0f, DrawerStop.Rail))
        assertEquals(DrawerStop.Full, m.snap(r.dp, 250f, DrawerStop.Closed))
    }

    @Test fun `stopping at rail position selects rail`() {
        assertEquals(DrawerStop.Rail, m.snap(r.dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Rail, m.snap(r.dp, 0f, DrawerStop.Rail))
        // From Full, dragging back into the rail band collapses in the same gesture.
        assertEquals(DrawerStop.Closed, m.snap(r.dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap((r - 5f).dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap((r * 0.4f).dp, 0f, DrawerStop.Full))
    }

    @Test fun `preview band returns to origin and tiny pull stays closed`() {
        assertEquals(DrawerStop.Full, m.snap((r + 40).dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Rail, m.snap((r - 5).dp, 0f, DrawerStop.Rail))
        assertEquals(DrawerStop.Closed, m.snap((r * 0.4f).dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap(f.dp, 0f, DrawerStop.Closed))
    }
}
