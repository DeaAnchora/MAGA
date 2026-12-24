package io.maga.hyperos.assistant

import java.util.Locale

const val PKG_HOME = "com.miui.home"
const val PKG_SYSTEMUI = "com.android.systemui"
const val PKG_VOICE_ASSIST = "com.miui.voiceassist"
const val CLS_VOICE_SERVICE = "com.xiaomi.voiceassistant.VoiceService"

const val ACTION_LONG_PRESS_POWER = "long_press_power_key"
const val ACTION_LONG_PRESS_HOME = "long_press_home_key"
const val FUNC_LAUNCH_VOICE_ASSISTANT = "launch_voice_assistant"
const val FUNC_LAUNCH_GOOGLE_SEARCH = "launch_google_search"
const val FUNC_LAUNCH_XIAOAI_SCREEN = "launch_xiaoai_screen_identification"

const val EXTRA_LONG_PRESS_POWER_FUNCTION = "extra_long_press_power_function"
const val VALUE_POWER_UP = "power_up"
const val EXTRA_START_FROM = "voice_assist_start_from_key"
const val EXTRA_FUNCTION_KEY = "voice_assist_function_key"
const val VALUE_START_SCREEN_RECOGNITION = "start_screen_recognition"

enum class TriggerSource(val label: String) {
    POWER_LONG_PRESS("长按电源键 0.5 秒"),
    HOME_LONG_PRESS("长按主页键"),
    PILL_LONG_PRESS("长按小白条"),
    PILL_DOUBLE_TAP("双击小白条"),
}

sealed class ShortcutDecision {
    data object PassThrough : ShortcutDecision()
    data object SwallowPowerUp : ShortcutDecision()
    data object RedirectToGoogleSearch : ShortcutDecision()
    data class DispatchScreen(val source: TriggerSource, val action: ScreenTriggerAction) : ShortcutDecision()
}

sealed class ServiceDecision {
    data object PassThrough : ServiceDecision()
    data class Intercept(val source: TriggerSource, val action: ScreenTriggerAction) : ServiceDecision()
}

fun needsOmniSettings(config: AssistantShortcutConfig): Boolean =
    AssistantTriggerPolicy.needsOmniSettings(config)

object AssistantTriggerPolicy {
    fun evaluateShortcutTrigger(
        config: AssistantShortcutConfig,
        function: String?,
        action: String?,
        powerFunctionExtra: String?,
    ): ShortcutDecision {
        if (action == ACTION_LONG_PRESS_POWER && function == FUNC_LAUNCH_VOICE_ASSISTANT) {
            if (!config.powerLongPress) return ShortcutDecision.PassThrough
            return if (powerFunctionExtra == VALUE_POWER_UP) {
                ShortcutDecision.SwallowPowerUp
            } else {
                ShortcutDecision.RedirectToGoogleSearch
            }
        }
        if (action == ACTION_LONG_PRESS_HOME && function == FUNC_LAUNCH_XIAOAI_SCREEN) {
            return if (config.gesturePillLongPress) {
                ShortcutDecision.DispatchScreen(TriggerSource.HOME_LONG_PRESS, config.pillLongPressAction)
            } else {
                ShortcutDecision.PassThrough
            }
        }
        return ShortcutDecision.PassThrough
    }

    fun evaluateVoiceServiceStart(
        config: AssistantShortcutConfig,
        callingPackage: String?,
        targetPackage: String?,
        targetClass: String?,
        startFrom: String?,
        functionKey: String?,
        navDoubleClickSetting: String? = null,
        navLongPressSetting: String? = null,
    ): ServiceDecision {
        if (callingPackage != PKG_HOME && callingPackage != PKG_SYSTEMUI) {
            return ServiceDecision.PassThrough
        }
        if (targetPackage != PKG_VOICE_ASSIST) {
            return ServiceDecision.PassThrough
        }
        if (targetClass != null && targetClass != CLS_VOICE_SERVICE) {
            return ServiceDecision.PassThrough
        }

        val from = startFrom.orEmpty().lowercase(Locale.ROOT)
        val fn = functionKey.orEmpty().lowercase(Locale.ROOT)

        // Never intercept the side-slide intent ball gesture.
        if (from.contains("intentional_ball") || fn.contains("intentional_ball")) {
            return ServiceDecision.PassThrough
        }

        val isGestureLine = from.contains("gesture_line")
        val hasDoubleClick = from.contains("double_click")
        val hasLongPress = from.contains("long_press")
        val hasLongClick = from.contains("long_click")

        // Case 1: Explicit screen recognition or dedicated gesture-line long press.
        if (fn == VALUE_START_SCREEN_RECOGNITION ||
            (isGestureLine && hasLongPress && !hasDoubleClick)
        ) {
            return if (config.gesturePillLongPress) {
                ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, config.pillLongPressAction)
            } else {
                ServiceDecision.PassThrough
            }
        }

        // Case 2: Explicit gesture-line double-click (not combined with long-click/long-press).
        if (isGestureLine && hasDoubleClick && !hasLongClick && !hasLongPress) {
            return if (config.gesturePillDoubleTap) {
                ServiceDecision.Intercept(TriggerSource.PILL_DOUBLE_TAP, config.pillDoubleTapAction)
            } else {
                ServiceDecision.PassThrough
            }
        }

        // Case 3: Combined double_click + long_click/long_press gesture-line marker without screen-recognition key.
        if (isGestureLine && hasDoubleClick && (hasLongClick || hasLongPress)) {
            if (config.gesturePillDoubleTap) {
                return ServiceDecision.Intercept(TriggerSource.PILL_DOUBLE_TAP, config.pillDoubleTapAction)
            }
            if (config.gesturePillLongPress) {
                val doubleClickNotVoiceAssist = navDoubleClickSetting.isNullOrBlank() ||
                    navDoubleClickSetting.equals("none", ignoreCase = true) ||
                    !navDoubleClickSetting.contains("VoiceAssistant", ignoreCase = true)
                val longPressMayBeVoiceAssist = navLongPressSetting.isNullOrBlank() ||
                    navLongPressSetting.contains("VoiceAssistant", ignoreCase = true)
                if (doubleClickNotVoiceAssist && longPressMayBeVoiceAssist) {
                    return ServiceDecision.Intercept(TriggerSource.PILL_LONG_PRESS, config.pillLongPressAction)
                }
            }
            return ServiceDecision.PassThrough
        }

        return ServiceDecision.PassThrough
    }

    fun needsOmniSettings(config: AssistantShortcutConfig): Boolean =
        (config.gesturePillLongPress && config.pillLongPressAction == ScreenTriggerAction.CIRCLE_TO_SEARCH) ||
            (config.gesturePillDoubleTap && config.pillDoubleTapAction == ScreenTriggerAction.CIRCLE_TO_SEARCH)

    fun shouldRepairVoiceInteractionService(
        config: AssistantShortcutConfig,
        assistant: String?,
        voiceInteractionService: String?,
        assistantIsVoiceInteractionService: Boolean = true,
    ): String? {
        if (!config.anyEnabled()) return null
        if (!assistantIsVoiceInteractionService) return null
        val target = assistant?.trim().orEmpty()
        val slash = target.indexOf('/')
        if (target.isEmpty() || slash <= 0 || slash == target.lastIndex || target.indexOf('/', slash + 1) >= 0) {
            return null
        }
        if (target.startsWith("$PKG_VOICE_ASSIST/")) return null
        if (target == voiceInteractionService?.trim()) return null
        return target
    }
}
