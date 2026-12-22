package io.github.jackwener.dsh.core.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginModelReasoningTest {
    @Test fun `engine-listed model reasoning resolves without an app provider entry`() {
        val catalog = mapOf(
            "plugin/model" to ModelReasoning(listOf(ReasoningLevel("high", "High")), default = null, decl = null),
        )
        assertEquals("high", ReasoningLevels.of("plugin", "model", catalog)?.levels?.single()?.id)
        assertNull(ReasoningLevels.of("plugin", "other", catalog))
    }

    @Test fun `resolveChoice keeps a plugin route while its model directory is unknown`() {
        val engine = EngineCatalog(listOf(EngineCatalog.EngineProvider("plugin", "Plugin", emptyList())))
        val c = resolveChoice("plugin", "model", emptyList(), engine)
        assertEquals("plugin", c.routeProvider)
        assertEquals("model", c.model)
        assertEquals("plugin", c.engine?.id)
    }
}
