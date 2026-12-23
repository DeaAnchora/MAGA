package io.maga.hyperos.pageblur

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Properties

class ConfigSerializationTest {
    @Test fun `properties round trip preserves every field`() {
        for (curve in Curve.entries) {
            for (enabled in listOf(true, false)) {
                val original = Config(
                    enabled = enabled,
                    maxRadius = 42,
                    curve = curve,
                    pageBlurStates = "10101",
                    blurBeyond = !enabled,
                    lockPan = !enabled,
                    smoothLight = enabled,
                    debug = !enabled,
                    keepSpan = enabled,
                    darkening = 63,
                )
                val properties = original.toProperties()
                assertEquals(10, properties.size)
                assertEquals(original, Config.fromProperties(properties))
            }
        }
    }

    @Test fun `properties clamp out of range values and sanitize invalid fields`() {
        val properties = Properties().apply {
            setProperty("enabled", "invalid")
            setProperty("maxRadius", "250")
            setProperty("curve", "UNKNOWN")
            setProperty("pageBlurStates", "x1a0b1234567890123456789")
            setProperty("blurBeyond", "false")
            setProperty("lockPan", "nope")
            setProperty("smoothLight", "false")
            setProperty("debug", "true")
            setProperty("keepSpan", "false")
            setProperty("darkening", "-15")
        }
        assertEquals(
            Config(
                enabled = true,
                maxRadius = 100,
                curve = Curve.SMOOTHSTEP,
                pageBlurStates = "10101",
                blurBeyond = false,
                lockPan = true,
                smoothLight = false,
                debug = true,
                keepSpan = false,
                darkening = 0,
            ),
            Config.fromProperties(properties),
        )
        properties.setProperty("maxRadius", "3")
        properties.setProperty("darkening", "180")
        properties.setProperty("pageBlurStates", "abc")
        val clamped = Config.fromProperties(properties)
        assertEquals(10, clamped.maxRadius)
        assertEquals(100, clamped.darkening)
        assertEquals("011", clamped.pageBlurStates)
    }

    @Test fun `properties preserve legacy homePageIndex fallback when pageBlurStates absent`() {
        val properties = Properties().apply {
            setProperty("enabled", "false")
            setProperty("homePageIndex", "1")
            setProperty("onlyRightOfHome", "true")
        }
        assertEquals(Config(enabled = false, pageBlurStates = "001"), Config.fromProperties(properties))
    }

    @Test fun `json string round trip preserves every field`() {
        for (curve in Curve.entries) {
            val original = Config(
                enabled = curve.ordinal % 2 == 0,
                maxRadius = 25 + curve.ordinal * 15,
                curve = curve,
                pageBlurStates = "0101",
                blurBeyond = false,
                lockPan = false,
                smoothLight = false,
                debug = true,
                keepSpan = false,
                darkening = 37,
            )
            val raw = original.toJsonString()
            assertEquals(original, Config.fromJsonString(raw))
        }
    }

    @Test fun `json string rejects blank empty non object or malformed input`() {
        val invalid = listOf(
            null,
            "",
            "   ",
            "{}",
            "[]",
            "[1,2]",
            "123",
            "true",
            "\"text\"",
            "null",
            "{invalid",
            "{\"enabled\":true} trailing",
            "{\"enabled\":}",
        )
        for (raw in invalid) {
            assertNull("Expected null for input: $raw", Config.fromJsonString(raw))
        }
    }

    @Test fun `json string clamps and sanitizes out of range or mistyped fields`() {
        val parsed = Config.fromJsonString(
            """{"enabled":false,"maxRadius":999,"curve":"BAD","pageBlurStates":"zz10xx","blurBeyond":false,"lockPan":"no","darkening":-10,"keepSpan":false}"""
        )
        assertEquals(
            Config(
                enabled = false,
                maxRadius = 100,
                curve = Curve.SMOOTHSTEP,
                pageBlurStates = "10",
                blurBeyond = false,
                lockPan = true,
                smoothLight = true,
                debug = false,
                keepSpan = false,
                darkening = 0,
            ),
            parsed,
        )
    }
}
