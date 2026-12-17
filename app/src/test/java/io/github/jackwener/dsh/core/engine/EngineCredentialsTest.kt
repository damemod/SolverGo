package io.github.jackwener.dsh.core.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The credential classifier that decides which startup vars leave the Bundle through the pipe. */
class EngineCredentialsTest {
    @Test fun `the three credential families are secrets`() {
        assertTrue(EngineCredentials.isSecret("DEEPSEEK_API_KEY"))
        assertTrue(EngineCredentials.isSecret("DSH_ANDROID_KEY_OPENAI"))
        assertTrue(EngineCredentials.isSecret("DSH_ANDROID_HDR_OPENAI_X_KEY"))
    }

    @Test fun `non-credential env names are left in setenv`() {
        listOf(
            "DSH_ANDROID_LOCALE", "DSH_ANDROID_PACKAGE", "DSH_MCP_FOO_X",
            "DEEPSEEK_BASE_URL", "DSH_CREDENTIALS_FD", "PATH",
        ).forEach { assertFalse("$it must not be treated as a credential", EngineCredentials.isSecret(it)) }
    }
}
