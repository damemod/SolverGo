package io.github.jackwener.dsh.core.engine

/**
 * Credential-name classification for engine startup, kept free of Android dependencies so it can
 * be unit-tested. Only these families leave the start Bundle through the credentials pipe; every
 * other variable (including `DSH_MCP_*` header secrets read by stdio subprocesses) stays in setenv.
 */
internal object EngineCredentials {
    /** Above this, writing the payload into the 64 KiB pipe could block before Node reads it. */
    const val CREDENTIALS_MAX_BYTES = 32 * 1024

    fun isSecret(name: String): Boolean =
        name == "DEEPSEEK_API_KEY" || name.startsWith("DSH_ANDROID_KEY_") || name.startsWith("DSH_ANDROID_HDR_")
}
