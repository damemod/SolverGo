package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.UiElement
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenTargetPolicyTest {
    private fun node(
        cls: String = "android.widget.ImageButton",
        resId: String? = "back",
        text: String? = null,
        flags: List<String> = listOf("click"),
        editable: Boolean = false,
        password: Boolean = false,
        depth: Int = 1,
    ) = UiElement(cls, text, null, resId, 10, 20, depth, flags, editable, false, password)

    private fun frame(pkg: String = "com.example", elements: List<UiElement>) =
        Frame(1, pkg, elements, elements.mapIndexed { i, _ -> "e$i" })

    @Test
    fun ordinaryAppResourceIdIsNeverAnAllowBasis() {
        val n = node(text = "Back")
        val a = ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", n,
            "com.example", frame("com.example", listOf(n)),
        )
        assertEquals(ScreenTargetPolicy.Level.UNKNOWN, a.level)
    }

    @Test
    fun frameworkBackControlOnSystemSurfaceIsNavigation() {
        val n = node(text = "Delete account")
        val a = ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", n,
            "com.android.settings", frame("com.android.settings", listOf(n)),
        )
        assertEquals(ScreenTargetPolicy.Level.NAVIGATION, a.level)
    }

    @Test
    fun dangerousResourceIdIsNeverQuickEvenWhenLabelSaysBack() {
        val a = ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""",
            node(resId = "btn_delete", text = "Back"),
            "com.android.settings",
        )
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, a.level)
    }

    @Test
    fun criticalSystemDecisionPackagesAndNotificationEntriesAlwaysRequireCard() {
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", node(), "com.android.permissioncontroller").level)
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", node(resId = "notification_entry"), "com.android.systemui").level)
    }

    @Test
    fun editableAndToggleableWidgetsAreNotQuick() {
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", node(editable = true), "com.android.settings").level)
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e0"}""", node(cls = "Switch", flags = listOf("click", "checked")), "com.android.settings").level)
    }

    @Test
    fun coordinatesFreeTextLongPressAndListRowsStayUnknown() {
        val n = node()
        assertEquals(ScreenTargetPolicy.Level.UNKNOWN, ScreenTargetPolicy.classify("screen_tap", """{"x":10,"y":20}""", n, "com.android.settings").level)
        assertEquals(ScreenTargetPolicy.Level.UNKNOWN, ScreenTargetPolicy.classify("screen_tap", """{"text":"Back"}""", n, "com.android.settings").level)
        assertEquals(ScreenTargetPolicy.Level.UNKNOWN, ScreenTargetPolicy.classify("screen_tap", """{"node":"e0","kind":"long"}""", n, "com.android.settings").level)
        val scroll = UiElement("ListView", null, null, "list", 0, 0, 0, listOf("scroll"))
        val row = node(cls = "RowView", resId = "row", depth = 1)
        assertEquals(ScreenTargetPolicy.Level.UNKNOWN, ScreenTargetPolicy.classify(
            "screen_tap", """{"node":"e1"}""", row, "com.android.settings", frame("com.android.settings", listOf(scroll, row))).level)
    }
}
