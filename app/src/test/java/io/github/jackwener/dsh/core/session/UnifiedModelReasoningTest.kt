package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.provider.EngineCatalog
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ReasoningLevel
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** All model sources (DeepSeek, configured providers, plugin routes) share one reasoning selection path. */
class UnifiedModelReasoningTest {
    private val kimi = ProviderConfig(id = "kimi", preset = "kimi", name = "Kimi", baseUrl = "https://api.moonshot.cn/v1", models = listOf("kimi-k3"), enabled = true)
    private val catalog = mapOf(
        ReasoningLevels.key("kimi", "kimi-k3") to ModelReasoning(listOf(ReasoningLevel("low", "Low"), ReasoningLevel("high", "High"))),
        ReasoningLevels.key("plugin", "model") to ModelReasoning(listOf(ReasoningLevel("fast", "Fast"), ReasoningLevel("deep", "Deep"))),
    )

    @Test fun `settings reasoning and choice resolve for configured and plugin models`() {
        val app = Settings(providers = listOf(kimi), provider = "kimi", model = "kimi-k3",
            reasoningChoices = mapOf(ReasoningLevels.key("kimi", "kimi-k3") to "high"), reasoningCatalog = catalog)
        assertEquals(listOf("low", "high"), app.reasoning?.levels?.map { it.id })
        assertEquals("high", app.reasoningChoice)
        assertEquals("high", app.reasoningEffort)
        val directory = EngineCatalog(listOf(EngineCatalog.EngineProvider("plugin", "Plugin", listOf(EngineCatalog.EngineModel("model")))))
        val plugin = Settings(provider = "plugin", model = "model", engineCatalog = directory,
            reasoningChoices = mapOf(ReasoningLevels.key("plugin", "model") to "deep"), reasoningCatalog = catalog)
        assertEquals(listOf("fast", "deep"), plugin.reasoning?.levels?.map { it.id })
        assertEquals("deep", plugin.reasoningChoice)
        assertEquals("deep", plugin.reasoningEffort)
        val ds = Settings(model = "deepseek-v4-pro", effort = Effort.Max)
        assertNull(ds.reasoning)
        assertNull(ds.reasoningChoice)
        assertNull(ds.reasoningEffort)
    }

    @Test fun `session route sends the saved level for every model source`() {
        val st = Settings(providers = listOf(kimi), reasoningCatalog = catalog, engineCatalog = EngineCatalog(listOf(EngineCatalog.EngineProvider("plugin", "Plugin", listOf(EngineCatalog.EngineModel("model"))))))
        assertEquals("high", SessionModels.route(SessionModel("kimi", "kimi-k3", "high"), st, catalog, "deepseek-official").effort)
        assertEquals("deep", SessionModels.route(SessionModel("plugin", "model", "deep"), st, catalog, "deepseek-official").effort)
        assertEquals("max", SessionModels.route(SessionModel("", "deepseek-v4-pro", "max"), st, catalog, "deepseek-official").effort)
        val resolved = SessionModels.resolve(SessionModel("plugin", "model", "deep"), st, st.engineCatalog)
        assertTrue(resolved.reasoning(catalog)?.levels?.map { it.id }?.contains("deep") == true)
        assertEquals("deep", resolved.reasoningChoice)
    }

    @Test fun `title levels follow pinned model for every source`() {
        val st = Settings(providers = listOf(kimi), reasoningCatalog = catalog,
            engineCatalog = EngineCatalog(listOf(EngineCatalog.EngineProvider("plugin", "Plugin", listOf(EngineCatalog.EngineModel("model"))))))
        assertEquals(Effort.entries.map { it.id }, SessionTitles.levels(st.copy(titleProvider = "", titleModel = "deepseek-flash")).map { it.id })
        assertEquals(listOf("low", "high"), SessionTitles.levels(st.copy(titleProvider = "kimi", titleModel = "kimi-k3")).map { it.id })
        assertEquals(listOf("fast", "deep"), SessionTitles.levels(st.copy(titleProvider = "plugin", titleModel = "model")).map { it.id })
    }
}
