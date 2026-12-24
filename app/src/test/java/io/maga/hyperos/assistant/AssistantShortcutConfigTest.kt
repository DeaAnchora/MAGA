package io.maga.hyperos.assistant

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantShortcutConfigTest {
    private val defaults = AssistantShortcutConfig.DEFAULT

    @Test fun defaultsAndBasicHelpers() {
        assertEquals(
            AssistantShortcutConfig(
                powerLongPress = false,
                gesturePillLongPress = false,
                pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
                gesturePillDoubleTap = false,
                pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY,
                debug = false,
                restrictXiaoAiBackground = false,
            ),
            defaults,
        )
        assertFalse(defaults.restrictXiaoAiBackground)
        assertFalse(defaults.anyEnabled())
        assertFalse(defaults.anyFeatureEnabled())
        assertEquals(0, defaults.enabledCount())
        assertEquals("已关闭", defaults.summaryText())
        assertFalse(needsOmniSettings(defaults))
    }

    @Test fun jsonRoundTripAndStrictParsing() {
        val cfg = AssistantShortcutConfig(
            powerLongPress = true,
            gesturePillLongPress = true,
            pillLongPressAction = ScreenTriggerAction.GEMINI_OVERLAY,
            gesturePillDoubleTap = true,
            pillDoubleTapAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
            debug = true,
            restrictXiaoAiBackground = true,
        )
        val raw = cfg.toJson().toString()
        assertEquals(cfg, AssistantShortcutConfig.decode(raw))
        assertEquals(cfg, AssistantShortcutConfig.fromJsonStrict(JSONObject(raw)))
        assertTrue(cfg.anyEnabled())
        assertTrue(cfg.anyFeatureEnabled())
        assertEquals(3, cfg.enabledCount())

        // Enabling restrictXiaoAiBackground alone keeps gesture anyEnabled() false while anyFeatureEnabled() is true.
        val restrictOnly = defaults.copy(restrictXiaoAiBackground = true)
        assertFalse(restrictOnly.anyEnabled())
        assertTrue(restrictOnly.anyFeatureEnabled())
        assertEquals(0, restrictOnly.enabledCount())
        assertEquals("精简小爱后台", restrictOnly.summaryText())

        // Legacy JSON without restrictXiaoAiBackground defaults cleanly to false.
        val legacyJson = cfg.toJson().apply { remove("restrictXiaoAiBackground") }
        assertEquals(cfg.copy(restrictXiaoAiBackground = false), AssistantShortcutConfig.fromJsonStrict(legacyJson))
        assertEquals(cfg.copy(restrictXiaoAiBackground = false), AssistantShortcutConfig.decode(legacyJson.toString()))
    }

    @Test fun lenientDecodeFallsBackToDefaultOnInvalidInput() {
        val unknownEnum = defaults.toJson().put("pillLongPressAction", "UNKNOWN_ACTION").toString()
        val unknownDoubleTapEnum = defaults.toJson().put("pillDoubleTapAction", "BAD").toString()
        val missingField = defaults.toJson().apply { remove("debug") }.toString()
        val wrongType = defaults.toJson().put("powerLongPress", "true").toString()
        for (input in listOf(null, "", "   ", "{", "{}", "not-json", unknownEnum, unknownDoubleTapEnum, missingField, wrongType)) {
            assertEquals(defaults, AssistantShortcutConfig.decode(input))
        }
    }

    @Test fun strictFromJsonRejectsMissingWrongTypeAndInvalidEnums() {
        val badPairs: List<Pair<String, Any?>> = listOf(
            "powerLongPress" to "true",
            "powerLongPress" to 1,
            "powerLongPress" to JSONObject.NULL,
            "gesturePillLongPress" to "false",
            "gesturePillDoubleTap" to 0,
            "debug" to "false",
            "restrictXiaoAiBackground" to "true",
            "restrictXiaoAiBackground" to 1,
            "restrictXiaoAiBackground" to JSONObject.NULL,
            "pillLongPressAction" to "INVALID",
            "pillLongPressAction" to 123,
            "pillLongPressAction" to JSONObject.NULL,
            "pillDoubleTapAction" to "OTHER",
            "pillDoubleTapAction" to false,
        )
        for ((key, value) in badPairs) {
            assertThrows(IllegalArgumentException::class.java) {
                AssistantShortcutConfig.fromJsonStrict(defaults.toJson().put(key, value))
            }
        }
        for (key in listOf(
            "powerLongPress",
            "gesturePillLongPress",
            "pillLongPressAction",
            "gesturePillDoubleTap",
            "pillDoubleTapAction",
            "debug",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                AssistantShortcutConfig.fromJsonStrict(defaults.toJson().apply { remove(key) })
            }
        }
    }

    @Test fun summaryTextFormatting() {
        assertEquals("已关闭", defaults.summaryText())
        assertEquals("电源键长按", defaults.copy(powerLongPress = true).summaryText())
        assertEquals(
            "小白条长按(画圈搜索)",
            defaults.copy(gesturePillLongPress = true, pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH).summaryText(),
        )
        assertEquals(
            "小白条双击(Gemini 浮层)",
            defaults.copy(gesturePillDoubleTap = true, pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY).summaryText(),
        )
        val allOn = AssistantShortcutConfig(
            powerLongPress = true,
            gesturePillLongPress = true,
            pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
            gesturePillDoubleTap = true,
            pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY,
        )
        assertEquals("电源键长按 · 小白条长按(画圈搜索) · 小白条双击(Gemini 浮层)", allOn.summaryText())
        assertEquals(
            "电源键长按 · 小白条长按(画圈搜索) · 小白条双击(Gemini 浮层) · 精简小爱后台",
            allOn.copy(restrictXiaoAiBackground = true).summaryText(),
        )
    }

    @Test fun needsOmniSettingsFollowsActiveCircleToSearchEntries() {
        assertFalse(needsOmniSettings(defaults))
        assertFalse(needsOmniSettings(defaults.copy(powerLongPress = true)))
        assertFalse(
            needsOmniSettings(
                defaults.copy(
                    gesturePillLongPress = true,
                    pillLongPressAction = ScreenTriggerAction.GEMINI_OVERLAY,
                    gesturePillDoubleTap = true,
                    pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY,
                ),
            ),
        )
        assertTrue(
            needsOmniSettings(
                defaults.copy(
                    gesturePillLongPress = true,
                    pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
                ),
            ),
        )
        assertTrue(
            needsOmniSettings(
                defaults.copy(
                    gesturePillDoubleTap = true,
                    pillDoubleTapAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
                ),
            ),
        )
        // Disabled entry set to CIRCLE_TO_SEARCH must not require omni flags.
        assertFalse(
            needsOmniSettings(
                defaults.copy(
                    gesturePillLongPress = false,
                    pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
                    gesturePillDoubleTap = false,
                    pillDoubleTapAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
                ),
            ),
        )
    }
}
