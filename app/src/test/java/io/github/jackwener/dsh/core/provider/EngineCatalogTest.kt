package io.github.jackwener.dsh.core.provider

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The engine's model directory (`android/models/list`): the app lists and routes plugin-provided models from
 * it, with no hand-written ids and no provider entry of its own.
 */
class EngineCatalogTest {
    private val payload = """
        {"providers":[
          {"id":"deepseek-official","name":"DeepSeek","models":[{"id":"deepseek-flash","name":"DeepSeek-V4.1-Flash"}]},
          {"id":"kimi","name":"Kimi","models":[{"id":"kimi-k3","name":"Kimi K3","description":"256K context"}]},
          {"id":"opencode","name":"OpenCode Zen","models":[
            {"id":"gpt-5.1-codex","name":"GPT-5.1 Codex","description":"codex lane","capabilities":{"tools":true}},
            {"id":"big-pickle"}
          ]},
          {"id":"quiet","models":[]}
        ],"generatedAt":123}
    """.trimIndent()

    @Test fun parsesTheEngineAnswerInItsOwnOrder() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement(payload)) ?: error("not parsed")
        assertEquals(listOf("deepseek-official", "kimi", "opencode", "quiet"), catalog.providers.map { it.id })
        val opencode = catalog.provider("opencode") ?: error("missing")
        assertEquals("OpenCode Zen", opencode.label)
        assertEquals(listOf("gpt-5.1-codex", "big-pickle"), opencode.models.map { it.id })
        // Names are the engine's; an absent one reads as the id.
        assertEquals("GPT-5.1 Codex", opencode.model("gpt-5.1-codex")?.label)
        assertEquals("codex lane", opencode.model("gpt-5.1-codex")?.description)
        assertEquals("big-pickle", opencode.model("big-pickle")?.label)
        // Unknown keys (capabilities, generatedAt) are ignored.
        assertNull(opencode.model("big-pickle")?.description)
        // A provider that cannot list keeps its route, with no models.
        assertEquals(emptyList<EngineCatalog.EngineModel>(), catalog.provider("quiet")?.models)
        assertEquals("quiet", catalog.provider("quiet")?.label)
        assertFalse(catalog.isEmpty)
    }

    @Test fun dropsMalformedEntriesAndKeepsTheValidOnes() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement("""
            {"providers":[
              {"name":"no id"},
              "not an object",
              {"id":"  ","models":[{"id":"m"}]},
              {"id":"kimi","models":[{"name":"no id"},{"id":"kimi-k3"},{"id":"kimi-k3","name":"again"}]}
            ]}
        """.trimIndent())) ?: error("not parsed")
        assertEquals(listOf("kimi"), catalog.providers.map { it.id })
        // A repeated id keeps the first (no name from the later one).
        assertEquals(listOf(EngineCatalog.EngineModel("kimi-k3")), catalog.provider("kimi")?.models)
    }

    @Test fun anAnswerThatIsNotADirectoryIsNotTaken() {
        for (body in listOf("{}", "[]", """{"models":[]}""", """{"providers":{}}""", "\"ok\"", "null"))
            assertNull(body, EngineCatalog.parse(Json.parseToJsonElement(body)))
    }

    @Test fun aDuplicateProviderKeepsTheFirst() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement("""
            {"providers":[{"id":"kimi","name":"Kimi","models":[]},{"id":"kimi","name":"Other","models":[{"id":"m"}]}]}
        """.trimIndent())) ?: error("not parsed")
        assertEquals(1, catalog.providers.size)
        assertEquals("Kimi", catalog.provider("kimi")?.label)
    }

    @Test fun knownIsTrueFalseOrUnknown() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement(payload)) ?: error("not parsed")
        // Listed.
        assertEquals(true, catalog.known("opencode", "gpt-5.1-codex"))
        // Registered without that model: the adapter dropped it, or the plugin is gone.
        assertEquals(false, catalog.known("opencode", "gone"))
        assertEquals(false, catalog.known("uninstalled", "m"))
        // Nothing known: no answer at all, or a route that cannot list its models.
        assertNull(catalog.known("quiet", "anything"))
        assertNull(EngineCatalog.Empty.known("opencode", "gpt-5.1-codex"))
        assertTrue(EngineCatalog.Empty.isEmpty)
    }

    @Test fun effectivePrefersThisProcessAnswer() {
        val live = EngineCatalog(listOf(EngineCatalog.EngineProvider("opencode", "OpenCode Zen", listOf(EngineCatalog.EngineModel("m")))))
        val stored = EngineCatalog(listOf(EngineCatalog.EngineProvider("old", null, listOf(EngineCatalog.EngineModel("x")))))
        assertEquals(live, EngineCatalog.effective(live, stored))
        // Before the first answer (or an engine without the method) the stored copy stands: a saved model stays known.
        assertEquals(stored, EngineCatalog.effective(EngineCatalog.Empty, stored))
        assertEquals(EngineCatalog.Empty, EngineCatalog.effective(EngineCatalog.Empty, EngineCatalog.Empty))
    }

    @Test fun theFirstAnswerKeepsKnownProvidersAndModels() {
        val stored = EngineCatalog(listOf(
            EngineCatalog.EngineProvider("plugin", "Plugin", listOf(EngineCatalog.EngineModel("a"), EngineCatalog.EngineModel("b"))),
            EngineCatalog.EngineProvider("quiet", "Quiet", listOf(EngineCatalog.EngineModel("q"))),
        ))
        // The engine answered before the plugin registered: only the built-in route is present.
        val early = EngineCatalog(listOf(EngineCatalog.EngineProvider("deepseek-official", "DeepSeek", listOf(EngineCatalog.EngineModel("deepseek-flash")))))
        val merged = EngineCatalog.merge(early, stored, keepMissing = true)
        assertEquals(listOf("deepseek-official", "plugin", "quiet"), merged.providers.map { it.id })
        assertEquals(listOf("a", "b"), merged.provider("plugin")?.models?.map { it.id })
        // A provider that registered but cannot list yet keeps its saved models; partial lists keep the old tail.
        val partial = EngineCatalog(listOf(
            EngineCatalog.EngineProvider("deepseek-official", "DeepSeek", listOf(EngineCatalog.EngineModel("deepseek-flash"))),
            EngineCatalog.EngineProvider("plugin", "Plugin", listOf(EngineCatalog.EngineModel("a"))),
            EngineCatalog.EngineProvider("quiet", "Quiet", emptyList()),
        ))
        val kept = EngineCatalog.merge(partial, stored, keepMissing = true)
        assertEquals(listOf("a", "b"), kept.provider("plugin")?.models?.map { it.id })
        assertEquals(listOf("q"), kept.provider("quiet")?.models?.map { it.id })
        // The later authoritative answer may drop what the engine no longer lists.
        assertEquals(listOf("deepseek-official"), EngineCatalog.merge(early, stored, keepMissing = false).providers.map { it.id })
        // Without keepMissing, an empty list still falls back to the saved models for that route.
        assertEquals(listOf("q"), EngineCatalog.merge(
            EngineCatalog(listOf(EngineCatalog.EngineProvider("quiet", "Quiet", emptyList()))), stored, keepMissing = false
        ).provider("quiet")?.models?.map { it.id })
    }

    @Test fun theStoredCopySurvivesTheSettingsRoundTrip() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement(payload)) ?: error("not parsed")
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        assertEquals(catalog, json.decodeFromString(EngineCatalog.serializer(), json.encodeToString(EngineCatalog.serializer(), catalog)))
        // A newer app's fields in the stored value do not lose the models.
        val forward = """{"providers":[{"id":"opencode","name":"OpenCode Zen","models":[{"id":"m","name":"M","context":200000}]}]}"""
        assertEquals(listOf(EngineCatalog.EngineModel("m", "M")), json.decodeFromString(EngineCatalog.serializer(), forward).provider("opencode")?.models)
    }

    @Test fun aListedModelResolvesToItsRouteWithoutAnAppProvider() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement(payload)) ?: error("not parsed")
        val choice = resolveChoice("opencode", "gpt-5.1-codex", emptyList(), catalog)
        assertFalse(choice.isDeepSeek)
        assertNull(choice.provider)
        assertEquals("opencode", choice.engine?.id)
        // The route `android/session/model` gets, and the name the composer shows.
        assertEquals("opencode", choice.routeProvider)
        assertEquals("GPT-5.1 Codex", choice.label)
        // The directory carries no capabilities: the composer does not claim such a model is text-only.
        assertTrue(choice.acceptsImages)
        // DeepSeek and the app's own providers are unchanged; anything unlisted still falls back to DeepSeek.
        assertTrue(resolveChoice("", "deepseek-flash", emptyList(), catalog).isDeepSeek)
        assertEquals("deepseek-flash", resolveChoice("opencode", "gone", emptyList(), catalog).model)
        // The app's own entry wins over the directory's for the same route (its limits, its display name).
        val kimi = ProviderConfig("kimi", "kimi", "Kimi", "https://api.moonshot.cn/v1", listOf("kimi-k3"))
        val own = resolveChoice("kimi", "kimi-k3", listOf(kimi), catalog)
        assertEquals(kimi, own.provider); assertNull(own.engine); assertEquals("kimi", own.routeProvider)
    }

    @Test fun imagesFollowTheAdaptersDeclaredModalities() {
        val catalog = EngineCatalog.parse(Json.parseToJsonElement("""
            {"providers":[{"id":"opencode","models":[
              {"id":"sees","inputModalities":["text","image"]},
              {"id":"text-only","inputModalities":["text"]},
              {"id":"silent"}
            ]}]}
        """.trimIndent())) ?: error("not parsed")
        val p = catalog.provider("opencode") ?: error("missing")
        assertTrue(ModelChoice(null, "sees", p).acceptsImages)
        assertFalse(ModelChoice(null, "text-only", p).acceptsImages)
        // Undeclared: assumed to see images rather than warn falsely.
        assertTrue(ModelChoice(null, "silent", p).acceptsImages)
        assertEquals(listOf("text"), p.model("text-only")?.inputModalities)
    }
}
