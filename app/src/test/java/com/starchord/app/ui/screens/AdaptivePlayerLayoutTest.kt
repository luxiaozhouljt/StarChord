package com.starchord.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptivePlayerLayoutTest {
    @Test fun compactLandscapeLeavesRoomForEveryPlaybackControl() {
        for (width in 480..1500) {
            val disc = requireNotNull(sideStageWidth(width.toFloat(), 265f))
            val controls = minOf(width, 1000) - disc
            assertTrue(disc >= 168f)
            assertTrue(controls >= 4 * 48 + 64 + 2 * 20 + 4 * 4 - 0.001f)
            if (width >= 600) assertEquals(minOf(width, 1000) * 0.47f, disc, 0.001f)
        }
    }

    @Test fun portraitAndVeryNarrowWindowsKeepTheStackedPlayer() {
        assertNull(sideStageWidth(392f, 720f))
        assertNull(sideStageWidth(640f, 640f))
        assertNull(sideStageWidth(479f, 250f))
    }

    @Test fun headerFitsTheTargetMatrixWithFullTabAndQualityTouchTargets() {
        for (screen in listOf(320, 360, 600)) {
            for (scale in listOf(1f, 1.3f, 1.5f, 2f)) {
                val width = screen - 28f
                val text = 30f * scale
                val badge = 43f * scale // representative six-character monospace label
                val plan = playerHeaderLayout(width, scale, text, badge)
                assertFalse(plan.secondRow)
                assertTrue((plan.tabsWidth - 8f) / 2f >= maxOf(48f, text))
                val sideSpace = width - plan.tabsWidth - 8f
                val right = if (plan.centered) sideSpace / 2f else sideSpace - 48f
                assertTrue(right >= maxOf(48f, badge + 2f * plan.qualityPadding) - 0.001f)
            }
        }
    }

    @Test fun centeredWhenRoomyAndBoundedForUnusualFormats() {
        val regular = playerHeaderLayout(332f, 1f, 30f, 43f)
        assertTrue(regular.centered)
        assertEquals(136f, regular.tabsWidth, 0f)
        val long = playerHeaderLayout(292f, 2f, 60f, 900f)
        assertFalse(long.centered)
        assertFalse(long.secondRow)
        assertTrue(long.tabsWidth + 48f + 8f + 48f <= 292f)
    }

    @Test fun veryNarrowWindowMovesTabsToTheirOwnRow() {
        val plan = playerHeaderLayout(212f, 2f, 60f, 86f)
        assertTrue(plan.secondRow)
        assertTrue(plan.tabsWidth in 140f..212f)
    }

    @Test fun offlineChoicesPreserveMinimaAcrossTheTargetMatrix() {
        for (screen in listOf(320, 360, 600)) {
            for (scale in listOf(1f, 1.3f, 1.5f, 2f)) {
                val width = screen - 64f
                val label = 46f * scale
                val columns = offlineChoiceColumns(width, label)
                val cell = (width - 6f * (columns - 1)) / columns
                assertTrue(cell >= maxOf(48f, label + 8f))
            }
        }
        assertEquals(4, offlineChoiceColumns(256f, 46f))
        assertEquals(2, offlineChoiceColumns(256f, 92f))
        assertEquals(1, offlineChoiceColumns(188f, 92f))
    }
}
