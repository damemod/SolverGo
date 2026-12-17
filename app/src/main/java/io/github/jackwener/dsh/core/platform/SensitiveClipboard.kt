package io.github.jackwener.dsh.core.platform

import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle

/**
 * Every clipboard write DSH makes (#6) goes through here and is flagged
 * [ClipDescription.EXTRA_IS_SENSITIVE]: Android 13+ then hides the clip's preview on the system
 * clipboard overlay and on the keyboard's clipboard bar. The flag is a plain PersistableBundle
 * extra (API 24+), so on older releases it simply has no effect.
 */
object SensitiveClipboard {
    /** A plain-text clip flagged sensitive. [label] only shows in the system's clipboard UI. */
    fun text(label: String, text: String): ClipData = markSensitive(ClipData.newPlainText(label, text))

    /**
     * Adds the sensitive flag to an existing clip (to a clip DSH restores afterwards: the user's
     * previous clipboard comes back from TextInput's accessibility paste, content untouched).
     */
    fun markSensitive(clip: ClipData): ClipData {
        val extras = PersistableBundle(clip.description.extras ?: PersistableBundle())
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        clip.description.setExtras(extras)
        return clip
    }
}
