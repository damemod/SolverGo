package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * N-9: the model picker can list dozens of third-party/engine models. Without a height cap the
 * DropdownMenu covers the whole conversation. Guard the two source facts that keep it inside
 * half a screen: DMenu exposes maxHeight, and the model menu actually uses it.
 */
class ModelPickerScrollTest {
    private val primitives = File("src/main/java/io/github/jackwener/dsh/core/designsystem/Primitives.kt").readText()
    private val composer = File("src/main/java/io/github/jackwener/dsh/feature/conversation/Composer.kt").readText()

    @Test fun `DMenu exposes an optional max height that caps the dropdown`() {
        assertTrue("DMenu must declare an optional maxHeight param", "maxHeight: Dp = Dp.Unspecified" in primitives)
        assertTrue("DMenu must cap its height when given", ".heightIn(max = maxHeight)" in primitives)
    }

    @Test fun `the model menu caps itself to half the screen`() {
        val call = Regex("DMenu\\(modelOpen[^\\n]*").find(composer)?.value
            ?: throw AssertionError("model menu DMenu call not found")
        assertTrue("model menu must pass maxHeight: $call", "maxHeight" in call)
        assertTrue("cap must be half the screen: $call", "0.5f" in call)
    }
}
