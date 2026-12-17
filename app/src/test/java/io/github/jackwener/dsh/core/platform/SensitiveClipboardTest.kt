package io.github.jackwener.dsh.core.platform

import android.content.ClipData
import android.content.ClipDescription
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Batch 6 (#6): every clipboard write DSH makes is flagged sensitive, and no main-source caller can
 * bypass the helper with a bare ClipData.newPlainText (source guard, same style as the other
 * hardline guards in this repo).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SensitiveClipboardTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test fun `text clip is flagged sensitive and keeps its content`() {
        val clip = SensitiveClipboard.text("DSH", "sk-test-123")
        assertEquals(ClipDescription.MIMETYPE_TEXT_PLAIN, clip.description.getMimeType(0))
        assertEquals("sk-test-123", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }

    @Test fun `markSensitive flags an existing clip and keeps its content`() {
        val original = ClipData.newPlainText("dsh", "restored-from-user")
        assertFalse(original.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        val marked = SensitiveClipboard.markSensitive(original)
        assertEquals("restored-from-user", marked.getItemAt(0).text.toString())
        assertTrue(marked.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }

    @Test fun `no main source writes the clipboard without the helper`() {
        val src = File("src/main/java/io/github/jackwener/dsh")
        val offenders = src.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().filter { (_, line) ->
                line.contains("ClipData.newPlainText") && !f.name.endsWith("SensitiveClipboard.kt")
            }.map { (i, _) -> "${f.relativeTo(src)}:${i + 1}" }
        }.toList()
        assertTrue("clipboard writes must go through SensitiveClipboard: $offenders", offenders.isEmpty())
    }

    @Test fun `system clipboard receives the sensitive flag`() {
        val cm = app.getSystemService(android.content.ClipboardManager::class.java)
        cm.setPrimaryClip(SensitiveClipboard.text("dsh", "otp 123456"))
        val clip = cm.primaryClip!!
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        assertEquals("otp 123456", clip.getItemAt(0).text.toString())
    }
}
