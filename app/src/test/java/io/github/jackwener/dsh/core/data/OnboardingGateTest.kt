package io.github.jackwener.dsh.core.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1-7 C: onboarding skip is a pure gate. A skip suppresses the guide page but is NOT a credential;
 * the two real gates (DeepSeek credential / enabled third-party provider) still pass on their own.
 * Exhaustive over all 8 boolean combinations of (hasCredential, hasEnabledProvider, skipped).
 */
class OnboardingGateTest {
    @Test fun `all eight boolean combinations`() {
        // (credential, provider, skipped) -> expected pastOnboarding
        val cases = listOf(
            Triple(false, false, false) to false, // virgin user: guide must show
            Triple(false, false, true) to true,   // skipped: returning user lands on home directly
            Triple(false, true, false) to true,   // third-party provider configured
            Triple(false, true, true) to true,
            Triple(true, false, false) to true,   // DeepSeek credential present
            Triple(true, false, true) to true,
            Triple(true, true, false) to true,
            Triple(true, true, true) to true,
        )
        cases.forEach { (input, expected) ->
            val (cred, provider, skipped) = input
            val actual = pastOnboarding(cred, provider, skipped)
            if (expected) assertTrue("expected pastOnboarding for $input", actual)
            else assertFalse("expected guide for $input", actual)
        }
    }

    @Test fun `skip alone is sufficient but never fabricates a credential path`() {
        // A skipped user is past the guide, but with no credential/provider the real gate is still false
        // for the purpose of "is there a usable sign-in". pastOnboarding intentionally conflates them
        // only for navigation; this test pins that a skip alone flips navigation to home.
        assertTrue(pastOnboarding(false, false, true))
        assertFalse(pastOnboarding(false, false, false))
    }
}
