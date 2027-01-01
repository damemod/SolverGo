package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P-UX-02: short-height drawers (landscape phones, split-screen slivers) collapse the secondary
 * entries into one 更多 row and the session list keeps a scrollable minimum. The threshold lives in
 * the pure [drawerCompact] — decided from the real available height, never from a device name.
 */
class DrawerCompactTest {
    @Test fun `a landscape phone collapses the entries and a portrait phone does not`() {
        // Pixel 4-class landscape usable height (~393dp): 7 entries + fixed chrome + list minimum exceed it.
        assertTrue(drawerCompact(393f, DRAWER_SECONDARY_ENTRIES, 0))
        // Plugin panels make it collapse even sooner.
        assertTrue(drawerCompact(393f, DRAWER_SECONDARY_ENTRIES, 3))
        // Portrait phone (~757dp) keeps every entry expanded.
        assertFalse(drawerCompact(757f, DRAWER_SECONDARY_ENTRIES, 0))
        assertFalse(drawerCompact(757f, DRAWER_SECONDARY_ENTRIES, 2))
        // Split-screen sliver.
        assertTrue(drawerCompact(320f, DRAWER_SECONDARY_ENTRIES, 0))
    }

    @Test fun `the boundary is the expanded layout not fitting with the list minimum`() {
        val needed = DRAWER_FIXED_DP + DRAWER_SECONDARY_ENTRIES * DRAWER_ENTRY_DP + MIN_SESSION_LIST_DP
        assertFalse("exactly the needed height stays expanded", drawerCompact(needed, DRAWER_SECONDARY_ENTRIES, 0))
        assertTrue("a hair less collapses", drawerCompact(needed - 0.5f, DRAWER_SECONDARY_ENTRIES, 0))
    }

    @Test fun `the collapsed drawer is wired in the real layout`() {
        val src = File("src/main/java/io/github/jackwener/dsh/feature/conversation/SessionDrawer.kt").readText()
        // Decided from the real window height via BoxWithConstraints, not a device check.
        assertTrue("must read the real available height", src.contains("drawerCompact(maxHeight.value"))
        assertTrue("must offer a collapsed 更多 entry", src.contains("drawer_more"))
        // The session list keeps its scrollable minimum even when everything else competes for height.
        assertTrue("list must keep a minimum scrollable height",
            src.contains("heightIn(min = MIN_SESSION_LIST_DP.dp)"))
        assertTrue("list must stay scrollable in the expanded layout", src.contains("LazyColumn(Modifier.weight(1f)"))
    }
}
