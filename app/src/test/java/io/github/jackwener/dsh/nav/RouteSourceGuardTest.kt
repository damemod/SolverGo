package io.github.jackwener.dsh.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Deterministic source guard for the type-safe nav routes — regression for the engine-entry crash
 * (m03095): a companion on a route data class makes the bare class name resolve to that companion in
 * value position, so `nav.navigate(EngineRoute)` handed the Navigator the companion object instead of
 * a route and crashed. Route classes carry no companions, and call sites construct the route they pass.
 */
class RouteSourceGuardTest {
    private fun read(name: String) = File("src/main/java/io/github/jackwener/dsh/nav/$name").readText()

    @Test fun engineRouteHasNoCompanionAndTabNamesLiveInEngineTabs() {
        val routes = read("Routes.kt")
        assertTrue("tab constants live in the separate EngineTabs object", routes.contains("object EngineTabs"))
        assertFalse("EngineRoute must not declare a companion object (a bare EngineRoute would resolve to it)",
            routes.contains("companion object"))
    }

    @Test fun callSitesConstructEngineRoutesTheyNeverPassTheBareClassName() {
        val graph = read("DshNavGraph.kt")
        assertFalse("bare navigate(EngineRoute) resolves to the companion, not the route (the crash)",
            graph.contains("navigate(EngineRoute)"))
        assertTrue("the engine entry navigates to a constructed route", graph.contains("navigate(EngineRoute())"))
    }
}
