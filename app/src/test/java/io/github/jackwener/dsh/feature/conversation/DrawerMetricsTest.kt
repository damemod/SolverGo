package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Deterministic checks for the responsive three-stop sidebar widths (no Compose UI test dependency). */
class DrawerMetricsTest {
    @Test fun `small phone keeps part of the conversation visible`() {
        val m = DrawerMetrics.of(320.dp)
        assertEquals(64f, m.rail.value, 0.01f)
        assertEquals(272f, m.full.value, 0.01f)
        assertEquals(0f, m.width(DrawerStop.Closed).value, 0.01f)
        assertEquals(64f, m.width(DrawerStop.Rail).value, 0.01f)
        assertEquals(272f, m.width(DrawerStop.Full).value, 0.01f)
    }

    @Test fun `ordinary phone caps the full drawer at 300 dp`() {
        val m = DrawerMetrics.of(360.dp)
        assertEquals(64.8f, m.rail.value, 0.01f)
        assertEquals(300f, m.full.value, 0.01f)
    }

    @Test fun `large phone and foldable keep the rail bounded`() {
        val large = DrawerMetrics.of(412.dp)
        assertEquals(74.16f, large.rail.value, 0.01f)
        assertEquals(300f, large.full.value, 0.01f)

        val wide = DrawerMetrics.of(600.dp)
        assertEquals(80f, wide.rail.value, 0.01f)
        assertEquals(300f, wide.full.value, 0.01f)
    }

    @Test fun `very narrow window still leaves a 48 dp conversation sliver`() {
        val m = DrawerMetrics.of(280.dp)
        assertEquals(64f, m.rail.value, 0.01f)
        assertEquals(232f, m.full.value, 0.01f)
    }

    @Test fun `full drawer never shrinks below the rail`() {
        val m = DrawerMetrics.of(240.dp)
        assertEquals(64f, m.rail.value, 0.01f)
        assertEquals(192f, m.full.value, 0.01f)
        assertEquals(192f, m.width(DrawerStop.Full).value, 0.01f)
    }

    @Test fun `page translates only up to the rail and the full overlay leaves it in place`() {
        val m = DrawerMetrics.of(360.dp) // rail = 64.8, full = 300
        assertEquals(0f, m.contentOffset(0.dp).value, 0.01f)
        assertEquals(30f, m.contentOffset(30.dp).value, 0.01f)
        assertEquals(64.8f, m.contentOffset(64.8.dp).value, 0.01f)
        assertEquals(64.8f, m.contentOffset(180.dp).value, 0.01f)
        assertEquals(64.8f, m.contentOffset(300.dp).value, 0.01f)
    }

    @Test fun `release uses asymmetric hysteresis around the rail`() {
        val m = DrawerMetrics.of(320.dp) // rail = 64, full = 272
        assertEquals(DrawerStop.Closed, m.snap(0.dp, from = DrawerStop.Closed))
        assertEquals(DrawerStop.Closed, m.snap(31.9.dp, from = DrawerStop.Closed))
        assertEquals(DrawerStop.Rail, m.snap(32.dp, from = DrawerStop.Closed))
        assertEquals(DrawerStop.Rail, m.snap(64.dp, from = DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap(89.dp, from = DrawerStop.Closed))
        assertEquals(DrawerStop.Full, m.snap(272.dp, from = DrawerStop.Full))
        // Retracting Full parks at the rail once half the overlay range is gone: park = (64 + 272) / 2.
        assertEquals(DrawerStop.Rail, m.snap(167.dp, from = DrawerStop.Full))
        assertEquals(DrawerStop.Full, m.snap(168.dp, from = DrawerStop.Full))
        assertEquals(DrawerStop.Rail, m.snap(80.dp, from = DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap(30.dp, from = DrawerStop.Full))
    }

    @Test fun `a leftward flick closes completely and a fast rightward flick opens fully`() {
        val m = DrawerMetrics.of(320.dp) // rail = 64, full = 272
        assertEquals(DrawerStop.Closed, m.snap(64.dp, -400f, DrawerStop.Full))
        assertEquals(DrawerStop.Closed, m.snap(240.dp, -500f, DrawerStop.Full))
        assertEquals(DrawerStop.Full, m.snap(100.dp, 500f, DrawerStop.Rail))
        assertEquals(DrawerStop.Full, m.snap(100.dp, 200f, DrawerStop.Closed))
    }

    @Test fun `retracting full never bounces back open on residual rightward velocity`() {
        val m = DrawerMetrics.of(320.dp) // rail = 64, full = 272
        // P-UX-12: collapsing Full with the finger still carrying rightward velocity parks at the
        // rail — the old snap checked the flick before `from`, so it re-opened Full instead.
        assertEquals(DrawerStop.Rail, m.snap(64.dp, 500f, DrawerStop.Full))
        assertEquals(DrawerStop.Rail, m.snap(64.dp, 250f, DrawerStop.Full))
        assertEquals(DrawerStop.Full, m.snap(200.dp, 500f, DrawerStop.Full))
    }

    @Test fun `a zero-travel jitter at the rail does not open full`() {
        val m = DrawerMetrics.of(320.dp) // rail = 64, full = 272
        // Velocity without rightward travel past the rail's rest width is a release jitter.
        assertEquals(DrawerStop.Rail, m.snap(64.dp, 500f, DrawerStop.Rail))
        assertEquals(DrawerStop.Rail, m.snap(63.9f.dp, 500f, DrawerStop.Rail))
        // Real outward travel (or a deliberate flick past the rail) still opens Full (§2.1.2).
        assertEquals(DrawerStop.Full, m.snap(65.dp, 250f, DrawerStop.Rail))
        assertEquals(DrawerStop.Full, m.snap(64.dp, 250f, DrawerStop.Closed))
    }

    @Test fun `closing the rail is a short light slide not a quarter drag`() {
        val m = DrawerMetrics.of(320.dp) // rail = 64, full = 272
        // 12 dp of leftward travel closes (the old threshold wanted a quarter of the rail).
        assertEquals(DrawerStop.Closed, m.snap(52.dp, 0f, DrawerStop.Rail))
        assertEquals(DrawerStop.Closed, m.snap(49.8f.dp, 0f, DrawerStop.Rail))
        // Below the threshold it bounces gently back instead of sticking.
        assertEquals(DrawerStop.Rail, m.snap(53.dp, 0f, DrawerStop.Rail))
        // Any leftward flick still closes outright.
        assertEquals(DrawerStop.Closed, m.snap(64.dp, -200f, DrawerStop.Rail))
    }

    @Test fun `back closes the drawer in one step from any open stop`() {
        assertEquals(DrawerStop.Closed, DrawerMetrics.backTarget(DrawerStop.Rail))
        assertEquals(DrawerStop.Closed, DrawerMetrics.backTarget(DrawerStop.Full))
    }
}
