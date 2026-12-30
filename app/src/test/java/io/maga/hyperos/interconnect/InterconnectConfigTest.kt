package io.maga.hyperos.interconnect

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InterconnectConfigTest {
    @Test
    fun defaultsAndNormalization() {
        val def = InterconnectConfig.DEFAULT
        assertFalse(def.regionUnlockEnabled)
        assertEquals("auto", def.regionTargetMode)
        assertTrue(def.mishareTapUnlockEnabled)
        assertFalse(def.disableTrustRiskEnabled)
        assertFalse(def.debug)
        assertFalse(def.anyEnabled())
        assertEquals("未启用", def.summaryText())

        assertEquals("cn", InterconnectConfig(regionTargetMode = " CN ").normalized().regionTargetMode)
        assertEquals("global", InterconnectConfig(regionTargetMode = "Global").normalized().regionTargetMode)
        assertEquals("auto", InterconnectConfig(regionTargetMode = "invalid").normalized().regionTargetMode)
    }

    @Test
    fun jsonRoundTripAndStrictParsing() {
        val cfg = InterconnectConfig(
            regionUnlockEnabled = true,
            regionTargetMode = "global",
            mishareTapUnlockEnabled = false,
            disableTrustRiskEnabled = true,
            debug = true,
        )
        val json = cfg.toJson()
        assertEquals(5, json.length())
        assertEquals(cfg, InterconnectConfig.fromJsonStrict(json))
        assertEquals(cfg, InterconnectConfig.decode(json.toString()))
        assertTrue(cfg.anyEnabled())
        assertTrue(cfg.summaryText().contains("伪装国际 (global)"))
        assertTrue(cfg.summaryText().contains("风险检测已禁用"))
    }

    @Test
    fun decodeLenientHandlesBlankMalformedAndPartialJson() {
        assertEquals(InterconnectConfig.DEFAULT, InterconnectConfig.decode(null))
        assertEquals(InterconnectConfig.DEFAULT, InterconnectConfig.decode(""))
        assertEquals(InterconnectConfig.DEFAULT, InterconnectConfig.decode("{broken"))

        val partial = JSONObject().put("regionUnlockEnabled", true)
        assertEquals(
            InterconnectConfig(
                regionUnlockEnabled = true,
                regionTargetMode = "auto",
                mishareTapUnlockEnabled = true,
                disableTrustRiskEnabled = false,
                debug = false,
            ),
            InterconnectConfig.decode(partial.toString()),
        )

        val unknownMode = JSONObject()
            .put("regionUnlockEnabled", true)
            .put("regionTargetMode", "mars")
        assertEquals("auto", InterconnectConfig.decode(unknownMode.toString()).regionTargetMode)
    }

    @Test
    fun fromJsonStrictRejectsWrongTypesMissingKeysAndInvalidMode() {
        val base = InterconnectConfig.DEFAULT.toJson()
        for (boolKey in listOf("regionUnlockEnabled", "mishareTapUnlockEnabled", "disableTrustRiskEnabled", "debug")) {
            val badType = JSONObject(base.toString()).put(boolKey, "true")
            assertThrows(IllegalArgumentException::class.java) {
                InterconnectConfig.fromJsonStrict(badType)
            }
            val missing = JSONObject(base.toString()).apply { remove(boolKey) }
            assertThrows(IllegalArgumentException::class.java) {
                InterconnectConfig.fromJsonStrict(missing)
            }
        }

        for (badMode in listOf("invalid", "", 1, true, JSONObject.NULL)) {
            val obj = JSONObject(base.toString()).put("regionTargetMode", badMode)
            assertThrows(IllegalArgumentException::class.java) {
                InterconnectConfig.fromJsonStrict(obj)
            }
        }
        val missingMode = JSONObject(base.toString()).apply { remove("regionTargetMode") }
        assertThrows(IllegalArgumentException::class.java) {
            InterconnectConfig.fromJsonStrict(missingMode)
        }
    }

    @Test
    fun summaryTextCoversAllCombinations() {
        assertEquals("未启用", InterconnectConfig().summaryText())
        assertEquals(
            "已禁用 MiTrustService 风险检测",
            InterconnectConfig(disableTrustRiskEnabled = true).summaryText(),
        )
        assertEquals(
            "跨区互联（自动翻转）· 含互传碰一碰",
            InterconnectConfig(regionUnlockEnabled = true, mishareTapUnlockEnabled = true).summaryText(),
        )
        assertEquals(
            "跨区互联（伪装国行 (cn)）",
            InterconnectConfig(
                regionUnlockEnabled = true,
                regionTargetMode = "cn",
                mishareTapUnlockEnabled = false,
            ).summaryText(),
        )
    }
}
