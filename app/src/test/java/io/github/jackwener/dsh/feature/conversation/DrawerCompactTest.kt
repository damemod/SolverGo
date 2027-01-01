package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * P-UX-02: short-height drawers (landscape phones, split-screen slivers) collapse the secondary
 * entries into one 更多 row and the session list keeps a scrollable minimum. The threshold lives in
 * the pure [drawerCompact] — decided from the real available height, never from a device name — and
 * expanding 更多 renders a bounded scrollable overlay so nothing is ever clipped (P1-1).
 */
class DrawerCompactTest {
    @Test fun `a landscape phone collapses the entries and a portrait phone does not`() {
        // Pixel 4-class landscape usable height (~393dp): 7 entries + fixed chrome + list minimum exceed it.
        assertTrue(drawerCompact(393f, DRAWER_SECONDARY_ENTRIES, 0))
        // Plugin panels make it collapse even sooner.
        assertTrue(drawerCompact(393f, DRAWER_SECONDARY_ENTRIES, 3))
        // Portrait phone (~757dp) keeps every entry expanded (no panels).
        assertFalse(drawerCompact(757f, DRAWER_SECONDARY_ENTRIES, 0))
        // Two plugin panels + the conservatively counted search field / undo bar / panels title
        // exceed 757 — the entries collapse into 更多 (still reachable via the bounded overlay).
        assertTrue(drawerCompact(757f, DRAWER_SECONDARY_ENTRIES, 2))
        // Split-screen sliver.
        assertTrue(drawerCompact(320f, DRAWER_SECONDARY_ENTRIES, 0))
    }

    @Test fun `the boundary is the expanded layout not fitting with the list minimum`() {
        // DRAWER_FIXED_DP already counts the search field and undo bar; panels add their title + rows.
        val panels = 2
        val needed = DRAWER_FIXED_DP + (DRAWER_SECONDARY_ENTRIES + panels) * DRAWER_ENTRY_DP +
            DRAWER_PANEL_TITLE_DP + MIN_SESSION_LIST_DP
        assertFalse("exactly the needed height stays expanded", drawerCompact(needed, DRAWER_SECONDARY_ENTRIES, panels))
        assertTrue("a hair less collapses", drawerCompact(needed - 0.5f, DRAWER_SECONDARY_ENTRIES, panels))
        val noPanelsNeeded = DRAWER_FIXED_DP + DRAWER_SECONDARY_ENTRIES * DRAWER_ENTRY_DP + MIN_SESSION_LIST_DP
        assertFalse(drawerCompact(noPanelsNeeded, DRAWER_SECONDARY_ENTRIES, 0))
        assertTrue(drawerCompact(noPanelsNeeded - 0.5f, DRAWER_SECONDARY_ENTRIES, 0))
    }

    @Test fun `the collapsed drawer is wired in the real layout`() {
        val src = File("src/main/java/io/github/jackwener/dsh/feature/conversation/SessionDrawer.kt").readText()
        // Decided from the real window height via BoxWithConstraints, not a device check.
        assertTrue("must read the real available height", src.contains("drawerCompact(maxHeight.value"))
        assertTrue("must offer a collapsed 更多 entry", src.contains("drawer_more"))
        // The session list keeps its scrollable minimum even when everything else competes for height.
        assertTrue("list must keep a minimum scrollable height",
            src.contains("heightIn(min = MIN_SESSION_LIST_DP.dp)"))
        // P1-1: in compact mode the expanded entries must be a bounded scrollable overlay over the
        // list area — never inline rows — so no compact height can clip entries, list or footer.
        assertTrue("expanded entries must be a bounded scrollable overlay",
            src.contains("if (compact && moreOpen)") && src.contains("matchParentSize") &&
            src.contains("verticalScroll(rememberScrollState())"))
        assertFalse("compact expansion must not render inline rows (old code was `!compact || moreOpen`)",
            src.contains("!compact || moreOpen"))
    }
}
