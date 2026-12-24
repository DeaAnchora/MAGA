package io.maga.hyperos.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AssistantTriggerPolicyTest {
    private val allOff = AssistantShortcutConfig.DEFAULT
    private val powerOnly = allOff.copy(powerLongPress = true)
    private val pillLongOnly = allOff.copy(
        gesturePillLongPress = true,
        pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
    )
    private val pillDoubleOnly = allOff.copy(
        gesturePillDoubleTap = true,
        pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY,
    )
    private val bothPill = allOff.copy(
        gesturePillLongPress = true,
        pillLongPressAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
        gesturePillDoubleTap = true,
        pillDoubleTapAction = ScreenTriggerAction.GEMINI_OVERLAY,
    )

    @Test fun powerKeyLongPressDownRedirectsOnlyWhenEnabled() {
        assertEquals(
            ShortcutDecision.RedirectToGoogleSearch,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                powerOnly,
                FUNC_LAUNCH_VOICE_ASSISTANT,
                ACTION_LONG_PRESS_POWER,
                ACTION_LONG_PRESS_POWER,
            ),
        )
        assertEquals(
            ShortcutDecision.RedirectToGoogleSearch,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                powerOnly,
                FUNC_LAUNCH_VOICE_ASSISTANT,
                ACTION_LONG_PRESS_POWER,
                null,
            ),
        )
        assertEquals(
            ShortcutDecision.PassThrough,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                allOff,
                FUNC_LAUNCH_VOICE_ASSISTANT,
                ACTION_LONG_PRESS_POWER,
                ACTION_LONG_PRESS_POWER,
            ),
        )
    }

    @Test fun powerKeyReleaseSwallowsPowerUpOnlyWhenEnabled() {
        assertEquals(
            ShortcutDecision.SwallowPowerUp,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                powerOnly,
                FUNC_LAUNCH_VOICE_ASSISTANT,
                ACTION_LONG_PRESS_POWER,
                VALUE_POWER_UP,
            ),
        )
        assertEquals(
            ShortcutDecision.PassThrough,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                allOff,
                FUNC_LAUNCH_VOICE_ASSISTANT,
                ACTION_LONG_PRESS_POWER,
                VALUE_POWER_UP,
            ),
        )
    }

    @Test fun unrelatedShortcutsAlwaysPassThrough() {
        val allOn = AssistantShortcutConfig(
            powerLongPress = true,
            gesturePillLongPress = true,
            gesturePillDoubleTap = true,
        )
        val unrelated = listOf(
            Triple("launch_smarthome", ACTION_LONG_PRESS_POWER, null),
            Triple(FUNC_LAUNCH_VOICE_ASSISTANT, "double_click_power_key", null),
            Triple(FUNC_LAUNCH_XIAOAI_SCREEN, "two_gesture_long_press", null),
            Triple(FUNC_LAUNCH_GOOGLE_SEARCH, ACTION_LONG_PRESS_POWER, null),
            Triple(null, ACTION_LONG_PRESS_POWER, null),
            Triple(FUNC_LAUNCH_VOICE_ASSISTANT, null, null),
        )
        for ((fn, action, extra) in unrelated) {
            assertEquals(
                ShortcutDecision.PassThrough,
                AssistantTriggerPolicy.evaluateShortcutTrigger(allOn, fn, action, extra),
            )
        }
    }

    @Test fun threeButtonHomeLongPressDispatchesScreenWhenEnabled() {
        assertEquals(
            ShortcutDecision.DispatchScreen(TriggerSource.HOME_LONG_PRESS, ScreenTriggerAction.CIRCLE_TO_SEARCH),
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                pillLongOnly,
                FUNC_LAUNCH_XIAOAI_SCREEN,
                ACTION_LONG_PRESS_HOME,
                null,
            ),
        )
        val geminiLong = pillLongOnly.copy(pillLongPressAction = ScreenTriggerAction.GEMINI_OVERLAY)
        assertEquals(
            ShortcutDecision.DispatchScreen(TriggerSource.HOME_LONG_PRESS, ScreenTriggerAction.GEMINI_OVERLAY),
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                geminiLong,
                FUNC_LAUNCH_XIAOAI_SCREEN,
                ACTION_LONG_PRESS_HOME,
                null,
            ),
        )
        assertEquals(
            ShortcutDecision.PassThrough,
            AssistantTriggerPolicy.evaluateShortcutTrigger(
                allOff,
                FUNC_LAUNCH_XIAOAI_SCREEN,
                ACTION_LONG_PRESS_HOME,
                null,
            ),
        )
    }

    @Test fun voiceServiceScreenRecognitionInterceptsLongPress() {
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, ScreenTriggerAction.CIRCLE_TO_SEARCH),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = "double_click_and_long_click_fullscreen_gesture_line",
                functionKey = VALUE_START_SCREEN_RECOGNITION,
            ),
        )
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillDoubleOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = "double_click_and_long_click_fullscreen_gesture_line",
                functionKey = VALUE_START_SCREEN_RECOGNITION,
            ),
        )
        // Implicit service intent (null className) from SystemUI is also supported.
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, ScreenTriggerAction.CIRCLE_TO_SEARCH),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_SYSTEMUI,
                PKG_VOICE_ASSIST,
                targetClass = null,
                startFrom = "long_press_fullscreen_gesture_line",
                functionKey = null,
            ),
        )
    }

    @Test fun voiceServiceExplicitDoubleClickInterceptsDoubleTap() {
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_DOUBLE_TAP, ScreenTriggerAction.GEMINI_OVERLAY),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillDoubleOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = "double_click_full_screen_gesture_line",
                functionKey = null,
            ),
        )
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = "double_click_full_screen_gesture_line",
                functionKey = null,
            ),
        )
    }

    @Test fun voiceServiceCombinedMarkerDisambiguatesUsingSettings() {
        val combined = "double_click_and_long_click_fullscreen_gesture_line"

        // Double-tap enabled takes priority when functionKey is not start_screen_recognition.
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_DOUBLE_TAP, ScreenTriggerAction.GEMINI_OVERLAY),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                bothPill,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = combined,
                functionKey = null,
                navDoubleClickSetting = "VoiceAssistant",
                navLongPressSetting = "VoiceAssistantScreenRecognizer",
            ),
        )

        // Double-tap disabled, long-press enabled, and NavDoubleClick is NOT VoiceAssistant -> intercepts long-press.
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, ScreenTriggerAction.CIRCLE_TO_SEARCH),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = combined,
                functionKey = null,
                navDoubleClickSetting = "none",
                navLongPressSetting = "VoiceAssistantScreenRecognizer",
            ),
        )
        assertEquals(
            ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, ScreenTriggerAction.CIRCLE_TO_SEARCH),
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = combined,
                functionKey = null,
                navDoubleClickSetting = null,
                navLongPressSetting = null,
            ),
        )

        // Double-tap disabled, long-press enabled, but NavDoubleClick IS VoiceAssistant -> must NOT hijack double-tap!
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                pillLongOnly,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = combined,
                functionKey = null,
                navDoubleClickSetting = "VoiceAssistant",
                navLongPressSetting = "VoiceAssistantScreenRecognizer",
            ),
        )

        // Both disabled -> PassThrough.
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                allOff,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = combined,
                functionKey = null,
            ),
        )
    }

    @Test fun safetyGuardsProtectIntentionalBallAndForeignCallersAndTargets() {
        val allOn = AssistantShortcutConfig(
            powerLongPress = true,
            gesturePillLongPress = true,
            gesturePillDoubleTap = true,
        )

        // Side-slide intent ball variants must always pass through even if functionKey is start_screen_recognition.
        for (ball in listOf("home_intentional_ball", "home_intentional_ball_up", "home_intentional_ball_cancel", "HOME_INTENTIONAL_BALL")) {
            assertEquals(
                ServiceDecision.PassThrough,
                AssistantTriggerPolicy.evaluateVoiceServiceStart(
                    allOn,
                    PKG_HOME,
                    PKG_VOICE_ASSIST,
                    CLS_VOICE_SERVICE,
                    startFrom = ball,
                    functionKey = VALUE_START_SCREEN_RECOGNITION,
                ),
            )
        }

        // Non-home / non-systemui callers must always pass through.
        for (caller in listOf(PKG_VOICE_ASSIST, "com.android.bluetooth", "com.android.settings", null)) {
            assertEquals(
                ServiceDecision.PassThrough,
                AssistantTriggerPolicy.evaluateVoiceServiceStart(
                    allOn,
                    caller,
                    PKG_VOICE_ASSIST,
                    CLS_VOICE_SERVICE,
                    startFrom = "long_press_fullscreen_gesture_line",
                    functionKey = VALUE_START_SCREEN_RECOGNITION,
                ),
            )
        }

        // Non-VoiceService targets must always pass through.
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                allOn,
                PKG_HOME,
                "com.google.android.googlequicksearchbox",
                CLS_VOICE_SERVICE,
                startFrom = "long_press_fullscreen_gesture_line",
                functionKey = VALUE_START_SCREEN_RECOGNITION,
            ),
        )
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                allOn,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                "com.xiaomi.voiceassistant.OtherService",
                startFrom = "long_press_fullscreen_gesture_line",
                functionKey = VALUE_START_SCREEN_RECOGNITION,
            ),
        )

        // Generic launcher search must always pass through.
        assertEquals(
            ServiceDecision.PassThrough,
            AssistantTriggerPolicy.evaluateVoiceServiceStart(
                allOn,
                PKG_HOME,
                PKG_VOICE_ASSIST,
                CLS_VOICE_SERVICE,
                startFrom = "launcher_search",
                functionKey = null,
            ),
        )
    }

    @Test fun voiceInteractionRepairSkipsWhenConfigDisabled() {
        val googleVis = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"
        val xiaoAiVis = "$PKG_VOICE_ASSIST/com.xiaomi.voiceassistant.AssistInteractionService"

        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = allOff,
                assistant = googleVis,
                voiceInteractionService = xiaoAiVis,
            ),
        )
        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = allOff,
                assistant = googleVis,
                voiceInteractionService = "",
            ),
        )
    }

    @Test fun voiceInteractionRepairTriggersOnGoogleMismatchWithXiaoAiOrBlank() {
        val googleVis = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"
        val xiaoAiVis = "$PKG_VOICE_ASSIST/com.xiaomi.voiceassistant.AssistInteractionService"

        for (cfg in listOf(powerOnly, pillLongOnly, pillDoubleOnly, bothPill)) {
            assertEquals(
                googleVis,
                AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = cfg,
                    assistant = googleVis,
                    voiceInteractionService = xiaoAiVis,
                ),
            )
            assertEquals(
                googleVis,
                AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = cfg,
                    assistant = " $googleVis ",
                    voiceInteractionService = null,
                ),
            )
            assertEquals(
                googleVis,
                AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = cfg,
                    assistant = googleVis,
                    voiceInteractionService = "   ",
                ),
            )
        }
    }

    @Test fun voiceInteractionRepairSkipsWhenAlreadyAligned() {
        val googleVis = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"

        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = powerOnly,
                assistant = googleVis,
                voiceInteractionService = googleVis,
            ),
        )
        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = bothPill,
                assistant = " $googleVis ",
                voiceInteractionService = " $googleVis ",
            ),
        )
    }

    @Test fun voiceInteractionRepairRespectsXiaoAiChoiceAndInvalidOrNonVisAssistants() {
        val googleVis = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService"
        val xiaoAiVis = "$PKG_VOICE_ASSIST/com.xiaomi.voiceassistant.AssistInteractionService"

        // Respect user choosing XiaoAi as default assistant.
        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = bothPill,
                assistant = xiaoAiVis,
                voiceInteractionService = googleVis,
            ),
        )
        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = bothPill,
                assistant = xiaoAiVis,
                voiceInteractionService = "",
            ),
        )

        // Blank or malformed assistant values must never be written.
        for (invalid in listOf(
            null,
            "",
            "   ",
            "com.google.android.googlequicksearchbox",
            "/",
            "/GsaVoiceInteractionService",
            "com.google.android.googlequicksearchbox/",
            "com.google.android.googlequicksearchbox/a/b",
        )) {
            assertNull(
                AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = bothPill,
                    assistant = invalid,
                    voiceInteractionService = xiaoAiVis,
                ),
            )
        }

        // Activity-only / non-VoiceInteractionService assistant must not be written to voice_interaction_service.
        assertNull(
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = bothPill,
                assistant = "com.example.assist/.AssistActivity",
                voiceInteractionService = xiaoAiVis,
                assistantIsVoiceInteractionService = false,
            ),
        )

        // Valid third-party VoiceInteractionService is repaired when drifted.
        assertEquals(
            "com.example.assist/.CustomVoiceInteractionService",
            AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                config = bothPill,
                assistant = "com.example.assist/.CustomVoiceInteractionService",
                voiceInteractionService = xiaoAiVis,
                assistantIsVoiceInteractionService = true,
            ),
        )
    }
}
