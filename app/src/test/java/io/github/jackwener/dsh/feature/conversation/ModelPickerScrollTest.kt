package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * N-9: deterministic checks for the model picker's height math (no Compose UI test dependency).
 */
class ModelPickerScrollTest {
    @Test fun `menu takes half of the window height`() {
        assertEquals(400f, ModelPickerMetrics.menuMaxHeightDp(800f), 0.01f)
    }

    @Test fun `menu shrinks when the IME covers the bottom of the window`() {
        // 800 - 300 IME = 500 usable; half is 250.
        assertEquals(250f, ModelPickerMetrics.menuMaxHeightDp(800f, imeBottomDp = 300f), 0.01f)
    }

    @Test fun `navigation bar reduces the usable height when larger than the IME inset`() {
        // Navigation bar occlusion wins when the IME is closed; max (not sum) avoids double-counting.
        assertEquals(365f, ModelPickerMetrics.menuMaxHeightDp(800f, imeBottomDp = 0f, navigationBottomDp = 70f), 0.01f)
        assertEquals(250f, ModelPickerMetrics.menuMaxHeightDp(800f, imeBottomDp = 300f, navigationBottomDp = 70f), 0.01f)
    }

    @Test fun `short windows keep the minimum usable menu height`() {
        assertEquals(ModelPickerMetrics.MIN_MENU_HEIGHT_DP, ModelPickerMetrics.menuMaxHeightDp(400f), 0.01f)
    }

    @Test fun `menu never exceeds the available height on very short windows`() {
        assertEquals(200f, ModelPickerMetrics.menuMaxHeightDp(200f), 0.01f)
        assertEquals(0f, ModelPickerMetrics.menuMaxHeightDp(300f, imeBottomDp = 350f), 0.01f)
    }

    @Test fun `invalid window height falls back to the default`() {
        assertEquals(ModelPickerMetrics.FALLBACK_WINDOW_HEIGHT_DP * ModelPickerMetrics.HEIGHT_FRACTION,
            ModelPickerMetrics.menuMaxHeightDp(0f), 0.01f)
        assertEquals(ModelPickerMetrics.FALLBACK_WINDOW_HEIGHT_DP * ModelPickerMetrics.HEIGHT_FRACTION,
            ModelPickerMetrics.menuMaxHeightDp(Float.NaN), 0.01f)
    }

    @Test fun `list cap reserves menu padding and the fixed search row`() {
        val menu = 400f
        assertEquals(menu - ModelPickerMetrics.MENU_VERTICAL_CHROME_DP,
            ModelPickerMetrics.listMaxHeightDp(menu, searchable = false), 0.01f)
        assertEquals(menu - ModelPickerMetrics.MENU_VERTICAL_CHROME_DP - ModelPickerMetrics.SEARCH_ROW_RESERVED_DP,
            ModelPickerMetrics.listMaxHeightDp(menu, searchable = true), 0.01f)
        assertEquals(0f, ModelPickerMetrics.listMaxHeightDp(10f, searchable = true), 0.01f)
    }
}
