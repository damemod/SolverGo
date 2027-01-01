package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The 1档 (Rail) stop is a persistent workspace state; rail actions must not auto-dismiss it,
 * and the drawer animation must be driven by a single Animatable consumed in layout/graphicsLayer
 * lambdas (no per-frame composition or remeasure).
 */
class DrawerPersistenceTest {
    @Test fun `drawer stop is persisted and restored`() {
        val settings = File("src/main/java/io/github/jackwener/dsh/core/data/SettingsRepository.kt").readText()
        assertTrue(settings.contains("val drawerStop = intPreferencesKey(\"drawer_stop\")"))
        assertTrue(settings.contains("drawerStop = (this[K.drawerStop] ?: 0).coerceIn(0, 2)"))
        val home = File("src/main/java/io/github/jackwener/dsh/feature/conversation/HomeScreen.kt").readText()
        assertTrue(home.contains("var drawerStop by rememberSaveable"))
        assertTrue(home.contains("vm.setDrawerStop(next.ordinal)"))
        assertFalse("rail taps must not close the drawer", home.contains("closeDrawer()"))
        // P-UX-12 §2.2: Back closes the drawer in one step THROUGH the persisted entry — the old
        // handler wrote the local state only (never persisted) and interposed a Full→Rail hop.
        assertTrue("Back must go through the unified persisted entry",
            home.contains("changeStop(DrawerMetrics.backTarget(drawerStop))"))
        assertFalse("Back must not only write local state", home.contains("drawerStop = if (drawerStop == DrawerStop.Full)"))
    }

    @Test fun `animation never recomposes on width frames`() {
        val drawer = File("src/main/java/io/github/jackwener/dsh/feature/conversation/ProgressiveDrawer.kt").readText()
        assertTrue(drawer.contains("val width = remember(metrics) { Animatable(targetPx) }"))
        assertTrue("drag frames must accumulate outside Compose state and drive the single Animatable",
            drawer.contains("dragWidth = (dragWidth + dp).coerceIn(0f, metrics.full.value)"))
        assertTrue(drawer.contains("scope.launch { width.snapTo(dragWidth) }"))
        assertTrue(drawer.contains("return pointerInput(metrics) {"))
        assertFalse("no per-frame mutable float state", drawer.contains("mutableFloatStateOf"))
    }
}
