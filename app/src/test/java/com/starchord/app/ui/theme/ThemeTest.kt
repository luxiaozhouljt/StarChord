package com.starchord.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class ThemeTest {
    @Test fun themePreferenceSurvivesRestartsAndDefaultsToDark() {
        assertEquals(ThemeMode.DARK, ThemeMode.restore(null))
        assertEquals(ThemeMode.DARK, ThemeMode.restore("unknown"))
        ThemeMode.entries.forEach { assertEquals(it, ThemeMode.restore(it.name)) }
    }

    @Test fun onlySystemModeTracksSystemChanges() {
        for (dark in listOf(true, false)) {
            assertEquals(dark, ThemeMode.SYSTEM.isDark(dark))
            assertFalse(ThemeMode.LIGHT.isDark(dark))
            assertTrue(ThemeMode.DARK.isDark(dark))
        }
    }

    @Test fun bothPalettesKeepSettingsAndControlsReadable() {
        fun contrast(foreground: Color, background: Color) {
            val a = foreground.luminance()
            val b = background.luminance()
            val ratio = (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            assertTrue("Contrast = $ratio for $foreground on $background", ratio >= 4.5f)
        }
        for (palette in listOf(DarkPalette, LightPalette)) with(palette) {
            for (surface in listOf(Background, Panel, ElevatedCard)) {
                contrast(Ink, surface)
                contrast(SecondaryInk, surface)
                contrast(Accent, surface)
                contrast(ErrorCrimson, surface)
            }
            contrast(OnAccent, Accent)
            contrast(DeepAccent, AccentContainer)
            contrast(TileInk, Tile)
        }
    }
}
