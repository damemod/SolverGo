package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.data.Settings

/** A concrete engine route for a quarantined-model call (provider ids are the engine's, never empty). */
internal data class QuarantineRoute(val provider: String, val model: String)

/**
 * The route a Dual-LLM isolation call uses. No configured quarantine model follows the active
 * engine default (including the DeepSeek account route); an explicit DeepSeek model (`provider == ""`
 * in the app's settings) resolves through [deepSeek] instead of sending an empty provider the engine
 * cannot dispatch. A plugin provider id passes through unchanged.
 */
internal fun quarantineRoute(
    st: Settings,
    activeProvider: String?,
    activeModel: String?,
    deepSeek: String,
): QuarantineRoute {
    val explicitProvider = st.quarantineProvider
    val explicitModel = st.quarantineModel
    if (explicitProvider != null && explicitModel != null) {
        return QuarantineRoute(explicitProvider.ifEmpty { deepSeek }, explicitModel)
    }
    val fallbackProvider = if (st.provider.isEmpty()) deepSeek else st.provider
    return QuarantineRoute(
        activeProvider?.takeIf { it.isNotEmpty() } ?: fallbackProvider,
        activeModel?.takeIf { it.isNotEmpty() } ?: st.model,
    )
}
