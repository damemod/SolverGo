package io.github.jackwener.dsh.core.provider

import io.github.jackwener.dsh.core.engine.EngineManager

/** One selectable model inside a source tab. */
data class ModelOption(
    val id: String,
    val label: String,
    val description: String? = null,
    /** The route id sent to `android/session/model` ("" for DeepSeek). */
    val routeProvider: String,
    val isDeepSeek: Boolean = false,
    val isEngine: Boolean = false,
    /** App provider's id, for the pre-selection connectivity check; null otherwise. */
    val providerId: String? = null,
)

/** One flat, equal-level source tab: DeepSeek, a configured provider, or an engine plugin route. */
data class ModelSource(val id: String, val label: String, val models: List<ModelOption>)

/**
 * Builds the equal-level source list shared by the composer model picker, the default-model card
 * and the quarantined-model picker. Sources are tabs (one list visible at a time), not one long
 * stacked list; [selected] keeps its source visible even if its provider is currently disabled.
 */
object ModelSources {
    const val DEEPSEEK = "deepseek"

    fun build(
        providers: List<ProviderConfig>,
        engineProviders: List<EngineCatalog.EngineProvider>,
        selected: ModelChoice? = null,
    ): List<ModelSource> {
        val out = mutableListOf<ModelSource>()
        out += ModelSource(DEEPSEEK, "DeepSeek", DEEPSEEK_MODELS.map { (id, label) ->
            ModelOption(id, label, routeProvider = "", isDeepSeek = true)
        })
        val enabled = providers.filter { it.enabled && it.models.isNotEmpty() }
        enabled.forEach { p ->
            out += ModelSource(p.id, p.name.ifBlank { p.id }, p.models.map { m ->
                ModelOption(m, m, routeProvider = p.id, providerId = p.id)
            })
        }
        engineProviders.filter { p ->
            providers.none { it.id == p.id } && p.id !in EngineManager.DEEPSEEK_ROUTES && p.models.isNotEmpty()
        }.forEach { p ->
            out += ModelSource(p.id, p.label, p.models.map { m ->
                ModelOption(m.id, m.label, m.description, routeProvider = p.id, isEngine = true)
            })
        }
        if (selected != null) {
            val sid = sourceIdOf(selected)
            if (out.none { it.id == sid }) {
                val label = when {
                    selected.isDeepSeek -> "DeepSeek"
                    selected.engine != null -> selected.engine.label
                    else -> selected.provider?.name?.ifBlank { selected.provider.id } ?: sid
                }
                out += ModelSource(sid, label, listOf(ModelOption(
                    selected.model, selected.label, routeProvider = selected.routeProvider,
                    isDeepSeek = selected.isDeepSeek, isEngine = selected.engine != null,
                    providerId = selected.provider?.id,
                )))
            }
        }
        return out
    }

    fun sourceIdOf(choice: ModelChoice): String = when {
        choice.isDeepSeek -> DEEPSEEK
        choice.engine != null -> choice.engine.id
        else -> choice.provider?.id ?: DEEPSEEK
    }

    /** Whether [option] is the model described by the `(provider, model)` pair (`""` = DeepSeek). */
    fun isSelected(option: ModelOption, provider: String?, model: String?): Boolean = when {
        model == null -> false
        option.isDeepSeek -> provider == "" && model == option.id
        else -> provider == option.routeProvider && model == option.id
    }

    /** Whether [option] is the model [choice] points at; null = no selection. */
    fun matches(option: ModelOption, choice: ModelChoice?): Boolean {
        if (choice == null) return false
        val provider = when {
            choice.isDeepSeek -> ""
            choice.engine != null -> choice.engine.id
            else -> choice.provider?.id
        }
        return isSelected(option, provider, choice.model)
    }
}
