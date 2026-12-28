package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Screen-tap consequence grading under the不可伪造性分层 (L1 system surface > L3 app view tree > L4 text).
 *
 * App-reported resource ids, classes and text are L3/L4: they are display and snapshot-consistency
 * evidence, NEVER an allow basis for automatic approval. A tap on an ordinary app therefore always
 * stays UNKNOWN and keeps the full card; only framework-native back/up/close controls on system-owned
 * surfaces (provably back-recoverable UI state) can be classified NAVIGATION. Text and content
 * descriptions are display-only. Pure and JVM-testable — no Android dependencies, no bypass of its own.
 */
object ScreenTargetPolicy {
    enum class Level { NAVIGATION, DANGEROUS, UNKNOWN }

    data class Assessment(val level: Level, val fingerprint: String? = null, val display: String? = null)

    /** System decision surfaces (permission, install, secure shade): always require the full card. */
    private val CRITICAL_PACKAGES = setOf(
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.systemui",
    )
    /** System-owned packages whose framework navigation chrome is back-recoverable UI state. */
    private val SYSTEM_NAV_PACKAGES = setOf(
        "com.android.settings",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.android.deskclock",
        "com.android.calculator2",
        "com.android.contacts",
        "com.android.dialer",
        "com.android.messaging",
    )
    /** Framework widget classes only; app-defined or custom views never qualify. */
    private val FRAMEWORK_NAV_CLASS = Regex("(?i)^((android\\.widget\\.)?(ImageButton|Button|TextView)|androidx\\.appcompat\\.widget\\.AppCompatImageButton)$")
    /** Normalized framework back/up/close ids (resource-id prefix stripped at read site). */
    private val FRAMEWORK_NAV_ID = Regex(
        "(?i)^(back|up|nav_up|navigation_up|action_bar_up|home|close|dismiss|cancel|btn_back|btn_cancel|btn_close)$"
    )
    /** Resource-id tokens that imply a consequence, never navigation. */
    private val CONSEQUENCE_ID = Regex(
        "(?i)(delete|remove|wipe|erase|clear|reset|uninstall|install|pay|purchase|buy|checkout|" +
            "send|submit|transfer|grant|revoke|confirm|ok|done|save|apply|share|export|" +
            "notification|notif|entry|call|dial|message)"
    )
    private val DANGEROUS_CLASS = Regex("(?i)(Switch|CheckBox|ToggleButton|EditText|WebView|Password)")

    /**
     * [frame] is the current structural frame for the display; [packageName] is its foreground app.
     * Only a `screen_tap` with an explicit `node` (no coordinates, no free text) can be classified.
     */
    fun classify(
        tool: String,
        argsJson: String?,
        element: UiElement?,
        packageName: String?,
        frame: Frame? = null,
    ): Assessment {
        if (tool != "screen_tap" || element == null) return Assessment(Level.UNKNOWN)
        val obj = runCatching { RpcJson.parseToJsonElement(argsJson.orEmpty()) as? JsonObject }.getOrNull()
            ?: return Assessment(Level.UNKNOWN)
        val node = (obj["node"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return Assessment(Level.UNKNOWN)
        if (obj.containsKey("x") || obj.containsKey("y") || obj.containsKey("text")) return Assessment(Level.UNKNOWN)
        val display = "[$node] " + (element.label ?: element.cls)
        val resId = element.resId?.substringAfterLast('/')
        val fp = listOf(packageName.orEmpty(), resId.orEmpty(), element.cls).joinToString("|")
        val critical = packageName in CRITICAL_PACKAGES
        val irreversibleWidget = element.password || element.editable || "disabled" in element.flags ||
            "checked" in element.flags || "unchecked" in element.flags ||
            DANGEROUS_CLASS.containsMatchIn(element.cls)
        val consequenceId = resId?.let { CONSEQUENCE_ID.containsMatchIn(it) } == true
        if (critical || irreversibleWidget || consequenceId) return Assessment(Level.DANGEROUS, fp, display)
        // Long-press can reveal a menu whose items were never inspected at approval time.
        if ((obj["kind"] as? JsonPrimitive)?.contentOrNull == "long") return Assessment(Level.UNKNOWN, fp, display)

        // The only silent path: framework-native back/up/close chrome on system-owned surfaces.
        // Ordinary apps' own resource ids are L3 and cannot prove reversibility.
        if (packageName in SYSTEM_NAV_PACKAGES &&
            FRAMEWORK_NAV_CLASS.matches(element.cls) &&
            resId?.let { FRAMEWORK_NAV_ID.matches(it) } == true &&
            "click" in element.flags &&
            frame?.packageName == packageName
        ) return Assessment(Level.NAVIGATION, fp, display)
        return Assessment(Level.UNKNOWN, fp, display)
    }
}
