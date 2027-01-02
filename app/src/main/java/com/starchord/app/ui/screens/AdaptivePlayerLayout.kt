package com.starchord.app.ui.screens

internal data class PlayerHeaderLayout(
    val tabsWidth: Float,
    val centered: Boolean,
    val secondRow: Boolean,
    val qualityPadding: Float
)

/** Inputs are dp inside the screen padding. Text widths come from the active Compose font. */
internal fun playerHeaderLayout(
    width: Float,
    fontScale: Float,
    tabTextWidth: Float,
    qualityTextWidth: Float
): PlayerHeaderLayout {
    val minimum = 8f + 2f * maxOf(48f, tabTextWidth + 6f)
    val preferred = maxOf(minimum, 136f * fontScale.coerceIn(1f, 1.45f))
    val quality = maxOf(48f, qualityTextWidth + 24f)
    val centered = width - 2f * (quality + 4f)
    if (centered >= minimum) return PlayerHeaderLayout(minOf(preferred, centered), true, false, 12f)

    // Keep the player body visible. Give up symmetry before adding height.
    val remaining = width - 48f - 8f // collapse and two 4 dp gaps
    if (remaining >= minimum + 48f) {
        val tabs = (remaining - quality).coerceIn(minimum, preferred)
        return PlayerHeaderLayout(tabs, false, false, if (remaining - tabs >= quality) 12f else 4f)
    }
    return PlayerHeaderLayout(minOf(preferred, width), false, true, 4f)
}

/** In dp. Keep a 168 dp record area plus four 48 dp buttons, a 64 dp play button, padding and gaps. */
internal fun sideStageWidth(width: Float, height: Float): Float? {
    if (width <= height || width < 480f) return null
    val pane = minOf(width, 1000f)
    return minOf(pane * 0.47f, pane - 312f)
}

internal fun offlineChoiceColumns(width: Float, labelWidth: Float): Int {
    val cell = maxOf(48f, labelWidth + 12f)
    return when {
        width >= 4f * cell + 18f -> 4
        width >= 2f * cell + 6f -> 2
        else -> 1
    }
}
