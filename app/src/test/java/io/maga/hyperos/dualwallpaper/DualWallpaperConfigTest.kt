package io.maga.hyperos.dualwallpaper

import org.junit.Assert.*
import org.junit.Test

class DualWallpaperConfigTest {
    @Test fun defaultsAndRoundTrip() {
        val d = DualWallpaperConfig.from(emptyMap<String,Any>())
        assertEquals(DualWallpaperConfig(),d)
        assertFalse(d.enabled)
        assertEquals(850,d.durationMs)
        for (style in TransitionStyle.entries) {
            val config = d.copy(enabled=true,debug=true,style=style,portraitVersion="abc",landscapeVersion="B1")
            assertEquals(config,DualWallpaperConfig.from(config.values()))
            val json = config.toBackupJson()
            assertEquals(6,json.length())
            assertFalse(json.toString().contains("Version"))
            assertEquals(config.copy(portraitVersion="",landscapeVersion=""),DualWallpaperConfig.fromBackupJson(json))
        }
    }
    @Test fun propertiesRoundTrip() {
        for (style in TransitionStyle.entries) for (enabled in listOf(true, false)) {
            val config = DualWallpaperConfig(enabled, style, 1200, 35, 140, "ab_F", "D-90", true)
            val properties = config.toProperties()
            assertEquals(8, properties.size)
            assertEquals(config, DualWallpaperConfig.fromProperties(properties))
        }
    }
    @Test fun propertiesUseDefaultsAndClamp() {
        val properties = java.util.Properties().apply {
            setProperty("enabled", "yes")
            setProperty("debug", "1")
            setProperty("style", "bad")
            setProperty("durationMs", "not an integer")
            setProperty("flowIntensity", "170")
            setProperty("blurPeak", "-1")
            setProperty("portraitVersion", "../a_2-!Z")
            setProperty("landscapeVersion", "F".repeat(99))
        }
        assertEquals(DualWallpaperConfig(flowIntensity = 160, blurPeak = 20, portraitVersion = "a_2-",
            landscapeVersion = "F".repeat(32)), DualWallpaperConfig.fromProperties(properties))
        properties.setProperty("durationMs", "2000")
        assertEquals(1600, DualWallpaperConfig.fromProperties(properties).durationMs)
    }
    @Test fun sanitizeVersionsAndClamp() {
        val c = DualWallpaperConfig.from(mapOf("durationMs" to -1,"flowIntensity" to 200,"blurPeak" to 1,
            "portraitVersion" to "../a_2-!Z","landscapeVersion" to "F".repeat(99)))
        assertEquals(DualWallpaperConfig(durationMs=350,flowIntensity=160,blurPeak=20,
            portraitVersion="a_2-",landscapeVersion="F".repeat(32)),c)
    }
    @Test fun rejectsNonCanonicalBackup() {
        for ((k,v) in listOf("portraitVersion" to "aa", "enabled" to 1, "durationMs" to 1601,
            "style" to "x", "flowIntensity" to "100", "blurPeak" to false, "debug" to null)) {
            val json = DualWallpaperConfig().toBackupJson().put(k,v)
            assertThrows(IllegalArgumentException::class.java) { DualWallpaperConfig.fromBackupJson(json) }
        }
    }
    @Test fun jsonStringRoundTripIncludesImageVersions() {
        for (style in TransitionStyle.entries) {
            val config = DualWallpaperConfig(
                enabled = true,
                style = style,
                durationMs = 1150,
                flowIntensity = 75,
                blurPeak = 130,
                portraitVersion = "a1b2c3d4e5f60708",
                landscapeVersion = "0F_9-AB",
                debug = true
            )
            val raw = config.toJsonString()
            assertTrue(raw.contains("portraitVersion"))
            assertTrue(raw.contains("landscapeVersion"))
            assertEquals(config, DualWallpaperConfig.fromJsonString(raw))
        }
    }
    @Test fun jsonStringRejectsMalformedOrEmptyAndClampsValidObjects() {
        for (raw in listOf(null, "", "   ", "{}", "[]", "123", "true", "\"x\"", "{bad", "{\"enabled\":true} trailing")) {
            assertNull("Expected null for input: $raw", DualWallpaperConfig.fromJsonString(raw))
        }
        val clamped = DualWallpaperConfig.fromJsonString(
            """{"enabled":true,"style":"INVALID","durationMs":2000,"flowIntensity":10,"blurPeak":999,"portraitVersion":"../a_2-!Z","landscapeVersion":"${"F".repeat(64)}","debug":true}"""
        )
        assertEquals(
            DualWallpaperConfig(
                enabled = true,
                style = TransitionStyle.LIQUID_FLOW,
                durationMs = 1600,
                flowIntensity = 20,
                blurPeak = 150,
                portraitVersion = "a_2-",
                landscapeVersion = "F".repeat(32),
                debug = true
            ),
            clamped
        )
    }
}
