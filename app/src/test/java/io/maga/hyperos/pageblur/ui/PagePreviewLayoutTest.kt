package io.maga.hyperos.pageblur.ui

import io.maga.hyperos.pageblur.MAX_CONFIGURED_PAGES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePreviewLayoutTest {
    @Test fun pagePreviewColumnsUsesThreeForPhonesAndFourForTablets() {
        for (phoneWidthDp in listOf(-1, 0, 320, 360, 411, 480, 599)) {
            assertEquals("width=$phoneWidthDp", 3, pagePreviewColumns(phoneWidthDp))
        }
        for (tabletWidthDp in listOf(600, 640, 720, 840, 1000, 1280)) {
            assertEquals("width=$tabletWidthDp", 4, pagePreviewColumns(tabletWidthDp))
        }
    }

    @Test fun pagePreviewColumnsEvenlyDividesMaxConfiguredPages() {
        assertEquals(0, MAX_CONFIGURED_PAGES % pagePreviewColumns(360))
        assertEquals(0, MAX_CONFIGURED_PAGES % pagePreviewColumns(840))
    }

    @Test fun pagePreviewHeightPxHandlesNonPositiveWidthsWithMinimum() {
        assertEquals(62, pagePreviewHeightPx(0, 62, 136))
        assertEquals(62, pagePreviewHeightPx(-1, 62, 136))
        assertEquals(186, pagePreviewHeightPx(-50, 186, 408))
    }

    @Test fun pagePreviewHeightPxScalesProportionallyAndClampsBounds() {
        // Phone narrow card widths clamp at minimum height
        assertEquals(62, pagePreviewHeightPx(80, 62, 136))
        assertEquals(62, pagePreviewHeightPx(96, 62, 136))

        // Mid-range widths follow 0.64 aspect ratio with rounding
        assertEquals(64, pagePreviewHeightPx(100, 62, 136))
        assertEquals(80, pagePreviewHeightPx(125, 62, 136))
        assertEquals(96, pagePreviewHeightPx(150, 62, 136))
        assertEquals(97, pagePreviewHeightPx(151, 62, 136))
        assertEquals(115, pagePreviewHeightPx(180, 62, 136))
        assertEquals(128, pagePreviewHeightPx(200, 62, 136))

        // Wide tablet widths clamp at maximum height
        assertEquals(136, pagePreviewHeightPx(213, 62, 136))
        assertEquals(136, pagePreviewHeightPx(231, 62, 136))
        assertEquals(136, pagePreviewHeightPx(310, 62, 136))

        // Scaled density pixels (e.g., 2.5x density: 62dp=155px, 136dp=340px)
        assertEquals(155, pagePreviewHeightPx(200, 155, 340))
        assertEquals(256, pagePreviewHeightPx(400, 155, 340))
        assertEquals(340, pagePreviewHeightPx(600, 155, 340))
    }

    @Test fun pagePreviewHeightPxIsMonotonicAcrossWidths() {
        var previous = pagePreviewHeightPx(0, 62, 136)
        for (w in 1..600) {
            val current = pagePreviewHeightPx(w, 62, 136)
            assertTrue("w=$w: $current < $previous", current >= previous)
            assertTrue("w=$w out of [62, 136]: $current", current in 62..136)
            previous = current
        }
    }
}
