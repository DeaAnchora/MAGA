package io.maga.hyperos.lockclock

import io.maga.hyperos.lockclock.LockOrientation.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LockscreenClockConfigTest {
    private val defaults = LockscreenClockConfig.DEFAULT

    @Test fun defaultsAndMalformedSettings() {
        assertEquals(LockscreenClockConfig(false, true, 0, 0, 0, 0, false), defaults)
        for (s in listOf(null, "", "{", "{}")) assertEquals(defaults, LockscreenClockConfig.decode(s))
    }

    @Test fun clampBothOrientations() {
        val raw = defaults.copy(portraitOffsetX = -46, portraitOffsetY = 70, landscapeOffsetX = 80, landscapeOffsetY = -21)
        assertEquals(LockscreenClockConfig(false, true, -45, 65, 45, -20), raw.normalized())
        assertEquals(45, defaults.withOffset(PORTRAIT, 99, 0).portraitOffsetX)
    }

    @Test fun jsonRoundTrip() {
        val config = LockscreenClockConfig(true, false, -30, 50, 24, -8, true)
        assertEquals(config, LockscreenClockConfig.decode(config.toJson().toString()))
        assertEquals(config, LockscreenClockConfig.fromJsonStrict(config.toJson()))
    }

    @Test fun rejectsMissingNullCoercedAndOutOfBounds() {
        for ((key, value) in listOf("enabled" to 1, "debug" to "false", "tabletOnly" to JSONObject.NULL,
            "portraitOffsetX" to 3.0, "portraitOffsetY" to "20", "landscapeOffsetY" to false,
            "portraitOffsetX" to 46, "portraitOffsetY" to -21, "landscapeOffsetX" to -46,
            "landscapeOffsetY" to 66, "debug" to null)) {
            assertThrows(IllegalArgumentException::class.java) {
                LockscreenClockConfig.fromJsonStrict(defaults.toJson().put(key, value))
            }
        }
    }

    @Test fun presetsFitBothOrientations() {
        for (o in LockOrientation.entries) {
            val positions = ClockPreset.entries.map { it.position(o) }
            assertEquals(9, positions.distinct().size)
            assertEquals(0 to 0, positions[1])
            for ((x,y) in positions) assertEquals(x to y, snapOffsetPercent(x,y))
        }
        assertEquals(-18 to 24, ClockPreset.MID_LEFT.position(PORTRAIT))
        assertEquals(-28 to 26, ClockPreset.MID_LEFT.position(LANDSCAPE))
    }

    @Test fun independentResetAndSummary() {
        val c = defaults.withOffset(PORTRAIT, -24, -8).withOffset(LANDSCAPE, 30, 52)
        assertEquals(-24, c.offsetX(PORTRAIT))
        assertEquals(52, c.offsetY(LANDSCAPE))
        assertEquals(defaults.withOffset(LANDSCAPE, 30, 52), c.resetOrientation(PORTRAIT))
        assertTrue(c.summaryText().contains("竖屏 -24%"))
        assertTrue(c.summaryText().contains("横屏 30%"))
    }
}
