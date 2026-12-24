package io.maga.hyperos.assistant

import org.json.JSONObject

const val ASSISTANT_SHORTCUT_TAG = "MAGA/AssistShortcut"
const val ASSISTANT_SHORTCUT_SETTINGS_KEY = "maga_assistant_shortcut"
const val ACTION_ASSISTANT_PING = "io.maga.hyperos.ACTION_ASSISTANT_PING"
const val ACTION_ASSISTANT_TEST = "io.maga.hyperos.ACTION_ASSISTANT_TEST"
const val EXTRA_TEST_ACTION = "action"
const val ASSISTANT_ACK = 0x4D415354

enum class ScreenTriggerAction(val label: String) {
    CIRCLE_TO_SEARCH("画圈搜索"),
    GEMINI_OVERLAY("Gemini 浮层"),
}

data class AssistantShortcutConfig(
    val powerLongPress: Boolean = false,
    val gesturePillLongPress: Boolean = false,
    val pillLongPressAction: ScreenTriggerAction = ScreenTriggerAction.CIRCLE_TO_SEARCH,
    val gesturePillDoubleTap: Boolean = false,
    val pillDoubleTapAction: ScreenTriggerAction = ScreenTriggerAction.GEMINI_OVERLAY,
    val debug: Boolean = false,
    val restrictXiaoAiBackground: Boolean = false,
) {
    fun anyEnabled(): Boolean = powerLongPress || gesturePillLongPress || gesturePillDoubleTap

    fun anyFeatureEnabled(): Boolean = anyEnabled() || restrictXiaoAiBackground

    fun enabledCount(): Int =
        (if (powerLongPress) 1 else 0) +
            (if (gesturePillLongPress) 1 else 0) +
            (if (gesturePillDoubleTap) 1 else 0)

    fun summaryText(): String {
        val active = buildList {
            if (powerLongPress) add("电源键长按")
            if (gesturePillLongPress) add("小白条长按(${pillLongPressAction.label})")
            if (gesturePillDoubleTap) add("小白条双击(${pillDoubleTapAction.label})")
            if (restrictXiaoAiBackground) add("精简小爱后台")
        }
        return if (active.isEmpty()) "已关闭" else active.joinToString(" · ")
    }

    fun toJson(): JSONObject = JSONObject()
        .put("powerLongPress", powerLongPress)
        .put("gesturePillLongPress", gesturePillLongPress)
        .put("pillLongPressAction", pillLongPressAction.name)
        .put("gesturePillDoubleTap", gesturePillDoubleTap)
        .put("pillDoubleTapAction", pillDoubleTapAction.name)
        .put("debug", debug)
        .put("restrictXiaoAiBackground", restrictXiaoAiBackground)

    companion object {
        val DEFAULT = AssistantShortcutConfig()

        fun decode(raw: String?): AssistantShortcutConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching { fromJsonStrict(JSONObject(raw)) }.getOrDefault(DEFAULT)
        }

        fun fromJsonStrict(obj: JSONObject): AssistantShortcutConfig {
            fun flag(key: String): Boolean =
                requireNotNull(obj.opt(key) as? Boolean) { "$key must be boolean" }

            fun action(key: String): ScreenTriggerAction {
                val raw = requireNotNull(obj.opt(key) as? String) { "$key must be string" }
                return ScreenTriggerAction.entries.firstOrNull { it.name == raw }
                    ?: throw IllegalArgumentException("Unsupported $key: $raw")
            }

            fun optionalFlag(key: String, default: Boolean): Boolean {
                if (!obj.has(key)) return default
                return requireNotNull(obj.opt(key) as? Boolean) { "$key must be boolean" }
            }

            return AssistantShortcutConfig(
                powerLongPress = flag("powerLongPress"),
                gesturePillLongPress = flag("gesturePillLongPress"),
                pillLongPressAction = action("pillLongPressAction"),
                gesturePillDoubleTap = flag("gesturePillDoubleTap"),
                pillDoubleTapAction = action("pillDoubleTapAction"),
                debug = flag("debug"),
                restrictXiaoAiBackground = optionalFlag("restrictXiaoAiBackground", false),
            )
        }
    }
}
