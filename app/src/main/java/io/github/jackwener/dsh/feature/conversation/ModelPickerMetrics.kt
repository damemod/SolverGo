package io.github.jackwener.dsh.feature.conversation

/**
 * N-9: sizing math for the model picker dropdown. Kept free of Compose so plain JVM tests can pin
 * the behavior (window height, IME/navigation occlusion, floor, search-row reserve).
 */
internal object ModelPickerMetrics {
    /** At most half of the window still available after bottom insets. */
    const val HEIGHT_FRACTION = 0.5f

    /** Keep enough room for the fixed search row and several model rows. */
    const val MIN_MENU_HEIGHT_DP = 240f

    /** Used only when the window container has not reported a size yet. */
    const val FALLBACK_WINDOW_HEIGHT_DP = 640f

    /** DropdownMenuContent pads its own scrolling column by 8.dp top and bottom. */
    const val MENU_VERTICAL_CHROME_DP = 16f

    /** Reserved height of the fixed search row: 34.dp field + 8.dp padding, plus font-scale slack. */
    const val SEARCH_ROW_RESERVED_DP = 56f

    /**
     * Maximum height of the model menu in dp.
     *
     * Subtracts the larger of IME and navigation-bar occlusion from the window height (the IME
     * inset normally includes the navigation bar, so summing them would double-count), takes
     * [HEIGHT_FRACTION] of what remains, applies [MIN_MENU_HEIGHT_DP] as a floor, and never
     * exceeds the usable height itself.
     */
    fun menuMaxHeightDp(
        windowHeightDp: Float,
        imeBottomDp: Float = 0f,
        navigationBottomDp: Float = 0f,
    ): Float {
        val window = if (windowHeightDp.isFinite() && windowHeightDp > 0f) windowHeightDp else FALLBACK_WINDOW_HEIGHT_DP
        val bottomOcclusion = maxOf(imeBottomDp.coerceAtLeast(0f), navigationBottomDp.coerceAtLeast(0f))
        val available = (window - bottomOcclusion).coerceAtLeast(0f)
        return minOf(maxOf(available * HEIGHT_FRACTION, MIN_MENU_HEIGHT_DP), available)
    }

    /**
     * Maximum height of the scrollable list region inside the menu. Leaves room for
     * DropdownMenuContent's vertical padding and, when shown, the fixed search bar so the menu
     * content fits inside the popup cap and the outer DropdownMenu scroll never takes over.
     */
    fun listMaxHeightDp(menuMaxHeightDp: Float, searchable: Boolean): Float {
        val content = (menuMaxHeightDp - MENU_VERTICAL_CHROME_DP).coerceAtLeast(0f)
        val reserved = if (searchable) SEARCH_ROW_RESERVED_DP else 0f
        return (content - reserved).coerceAtLeast(0f)
    }
}
