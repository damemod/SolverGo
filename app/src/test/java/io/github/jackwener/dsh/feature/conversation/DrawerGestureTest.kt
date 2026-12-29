package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Rail parking on a retract, fast-flick collapse, and preview-band return. */
class DrawerGestureTest {
    private val m = DrawerMetrics.of(360.dp)
    private val r = m.rail.value
    private val f = m.full.value

    @Test fun `a deliberate leftward flick collapses full to closed`() {
        assertEquals(DrawerStop.Closed, m.snap((r + 30).dp, -200f, DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap((r * 0.4f).dp, 0f, DrawerStop.Full))
    }

    @Test fun `pulling past rail commits to full without parking at rail`() {
        assertEquals(DrawerStop.Full, m.snap((r + 40).dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap((r + 40).dp, 0f, DrawerStop.Rail))
        assertEquals(DrawerStop.Full, m.snap(r.dp, 250f, DrawerStop.Closed))
    }

    @Test fun `stopping at rail position selects rail`() {
        assertEquals(DrawerStop.Rail, m.snap(r.dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Rail, m.snap(r.dp, 0f, DrawerStop.Rail))
        // From Full, a slow retract parks at the rail so the 1档 state is preserved.
        assertEquals(DrawerStop.Rail, m.snap(r.dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Rail, m.snap((r - 5f).dp, 0f, DrawerStop.Full))
    }

    @Test fun `preview band returns to origin and tiny pull stays closed`() {
        assertEquals(DrawerStop.Rail, m.snap((r - 5).dp, 0f, DrawerStop.Rail))
        assertEquals(DrawerStop.Closed, m.snap((r * 0.4f).dp, 0f, DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap(f.dp, 0f, DrawerStop.Closed))
    }

    @Test fun `pulling the rail closed is a short drag and release jitter does not reopen full`() {
        assertEquals(DrawerStop.Closed, m.snap((r * 0.7f).dp, 0f, DrawerStop.Rail))
        // Pulled left off the rail, lifted with a rightward jitter: stays at the rail, never snapped to Full.
        assertEquals(DrawerStop.Rail, m.snap((r - 8f).dp, 400f, DrawerStop.Rail))
    }

    @Test fun `retracting full past half the overlay parks at the rail`() {
        // Regression: Full used to hold until the drag passed rail + 24dp, so collapsing it took
        // nearly the whole panel width.
        val park = (r + f) / 2f
        assertEquals(DrawerStop.Rail, m.snap((park - 1f).dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Rail, m.snap((r + 40).dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Full, m.snap((park + 1f).dp, 0f, DrawerStop.Full))
        assertEquals(DrawerStop.Full, m.snap(f.dp, 0f, DrawerStop.Full))
    }
}
