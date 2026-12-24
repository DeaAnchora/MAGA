package io.maga.hyperos.assistant

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import java.util.concurrent.TimeUnit

object AssistantShortcutStore {
    private const val KEY_ASSISTANT = "assistant"
    private const val KEY_VOICE_INTERACTION_SERVICE = "voice_interaction_service"
    private const val KEY_LONG_PRESS_POWER = "long_press_power_key"
    private const val KEY_NAV_LONG_PRESS = "NavLongPress"
    private const val KEY_NAV_DOUBLE_CLICK = "NavDoubleClick"
    private const val KEY_LPNH_ENABLED = "search_press_hold_nav_handle_enabled"
    private const val KEY_LPH_ENABLED = "search_long_press_home_enabled"
    private const val KEY_ALL_ENTRYPOINTS = "search_all_entrypoints_enabled"

    private const val VALUE_NAV_LONG_PRESS_VOICE = "VoiceAssistantScreenRecognizer"
    private const val VALUE_NAV_DOUBLE_CLICK_VOICE = "VoiceAssistant"
    private const val GOOGLE_ASSISTANT_PREFIX = "com.google.android.googlequicksearchbox/"

    private val ALLOWED_SYSTEM_KEYS = setOf(KEY_LONG_PRESS_POWER)
    private val ALLOWED_SECURE_KEYS = setOf(
        KEY_NAV_LONG_PRESS,
        KEY_NAV_DOUBLE_CLICK,
        KEY_LPNH_ENABLED,
        KEY_LPH_ENABLED,
        KEY_ALL_ENTRYPOINTS,
    )
    private val SAFE_SHELL_TOKEN = Regex("^[A-Za-z0-9_]+$")
    private val SAFE_COMPONENT_TOKEN = Regex("^[A-Za-z0-9._]+/[A-Za-z0-9._\$]+\$")

    val uri: Uri get() = Settings.Global.getUriFor(ASSISTANT_SHORTCUT_SETTINGS_KEY)

    data class SystemStatus(
        val assistantComponent: String,
        val voiceInteractionService: String,
        val longPressPowerKey: String,
        val navLongPress: String,
        val navDoubleClick: String,
        val lpnhEnabled: Boolean,
        val lphEnabled: Boolean,
        val allEntrypointsEnabled: Boolean,
    ) {
        val isGoogleAssistant: Boolean
            get() = assistantComponent.startsWith(GOOGLE_ASSISTANT_PREFIX)
        val voiceInteractionAligned: Boolean
            get() = !isGoogleAssistant || voiceInteractionService == assistantComponent
        val powerEntryReady: Boolean
            get() = longPressPowerKey == FUNC_LAUNCH_VOICE_ASSISTANT ||
                longPressPowerKey == FUNC_LAUNCH_GOOGLE_SEARCH
        val pillLongPressEntryReady: Boolean
            get() = navLongPress.contains("VoiceAssistant", ignoreCase = true)
        val pillDoubleTapEntryReady: Boolean
            get() = navDoubleClick.contains("VoiceAssistant", ignoreCase = true)
        val omniFlagsReady: Boolean
            get() = lpnhEnabled && lphEnabled && allEntrypointsEnabled
    }

    fun read(context: Context): AssistantShortcutConfig =
        AssistantShortcutConfig.decode(
            Settings.Global.getString(context.contentResolver, ASSISTANT_SHORTCUT_SETTINGS_KEY),
        )

    @Synchronized
    fun write(context: Context, config: AssistantShortcutConfig): Boolean {
        val raw = config.toJson().toString()
        if (read(context) == config) return true
        try {
            if (Settings.Global.putString(context.contentResolver, ASSISTANT_SHORTCUT_SETTINGS_KEY, raw) &&
                read(context) == config
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command; only fixed keys and typed codec output are passed.
        }
        return runSu("settings put global $ASSISTANT_SHORTCUT_SETTINGS_KEY '$raw'") && read(context) == config
    }

    fun readSystemStatus(context: Context): SystemStatus {
        val cr = context.contentResolver
        return SystemStatus(
            assistantComponent = runCatching { Settings.Secure.getString(cr, KEY_ASSISTANT) }.getOrNull().orEmpty(),
            voiceInteractionService = runCatching { Settings.Secure.getString(cr, KEY_VOICE_INTERACTION_SERVICE) }.getOrNull().orEmpty(),
            longPressPowerKey = runCatching { Settings.System.getString(cr, KEY_LONG_PRESS_POWER) }.getOrNull().orEmpty(),
            navLongPress = runCatching { Settings.Secure.getString(cr, KEY_NAV_LONG_PRESS) }.getOrNull().orEmpty(),
            navDoubleClick = runCatching { Settings.Secure.getString(cr, KEY_NAV_DOUBLE_CLICK) }.getOrNull().orEmpty(),
            lpnhEnabled = runCatching { Settings.Secure.getInt(cr, KEY_LPNH_ENABLED, 0) == 1 }.getOrDefault(false),
            lphEnabled = runCatching { Settings.Secure.getInt(cr, KEY_LPH_ENABLED, 0) == 1 }.getOrDefault(false),
            allEntrypointsEnabled = runCatching { Settings.Secure.getInt(cr, KEY_ALL_ENTRYPOINTS, 0) == 1 }.getOrDefault(false),
        )
    }

    fun hasSyncableGaps(status: SystemStatus, config: AssistantShortcutConfig): Boolean {
        if (config.anyEnabled() && status.isGoogleAssistant && !status.voiceInteractionAligned) return true
        if (needsOmniSettings(config) && !status.omniFlagsReady) return true
        if (config.powerLongPress && isUnset(status.longPressPowerKey)) return true
        if (config.gesturePillLongPress && isUnset(status.navLongPress)) return true
        if (config.gesturePillDoubleTap && isUnset(status.navDoubleClick)) return true
        return false
    }

    @Synchronized
    fun syncVoiceInteractionService(context: Context): Boolean {
        val status = readSystemStatus(context)
        if (!status.isGoogleAssistant) return false
        if (status.voiceInteractionAligned) return true
        val target = status.assistantComponent
        if (!SAFE_COMPONENT_TOKEN.matches(target)) return false
        try {
            if (Settings.Secure.putString(context.contentResolver, KEY_VOICE_INTERACTION_SERVICE, target) &&
                Settings.Secure.getString(context.contentResolver, KEY_VOICE_INTERACTION_SERVICE) == target
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command; value is strictly validated by SAFE_COMPONENT_TOKEN.
        }
        return runSu("settings put secure $KEY_VOICE_INTERACTION_SERVICE '$target'") &&
            Settings.Secure.getString(context.contentResolver, KEY_VOICE_INTERACTION_SERVICE) == target
    }

    @Synchronized
    fun syncOmniFlags(context: Context): Boolean {
        val a = putSecureSetting(context, KEY_LPNH_ENABLED, "1")
        val b = putSecureSetting(context, KEY_LPH_ENABLED, "1")
        val c = putSecureSetting(context, KEY_ALL_ENTRYPOINTS, "1")
        return a && b && c
    }

    @Synchronized
    fun syncSystemEntries(context: Context, config: AssistantShortcutConfig): Boolean {
        val status = readSystemStatus(context)
        var allOk = true
        if (config.anyEnabled() && status.isGoogleAssistant && !status.voiceInteractionAligned) {
            allOk = syncVoiceInteractionService(context) && allOk
        }
        if (needsOmniSettings(config) && !status.omniFlagsReady) {
            allOk = syncOmniFlags(context) && allOk
        }
        if (config.powerLongPress && isUnset(status.longPressPowerKey)) {
            allOk = putSystemSetting(context, KEY_LONG_PRESS_POWER, FUNC_LAUNCH_VOICE_ASSISTANT) && allOk
        }
        if (config.gesturePillLongPress && isUnset(status.navLongPress)) {
            allOk = putSecureSetting(context, KEY_NAV_LONG_PRESS, VALUE_NAV_LONG_PRESS_VOICE) && allOk
        }
        if (config.gesturePillDoubleTap && isUnset(status.navDoubleClick)) {
            allOk = putSecureSetting(context, KEY_NAV_DOUBLE_CLICK, VALUE_NAV_DOUBLE_CLICK_VOICE) && allOk
        }
        return allOk
    }

    fun ping(context: Context, onResult: (Bundle?) -> Unit) {
        val reply = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onResult(if (resultCode == ASSISTANT_ACK) getResultExtras(false) else null)
            }
        }
        runCatching { send(context, Intent(ACTION_ASSISTANT_PING), reply) }.onFailure { onResult(null) }
    }

    fun sendTest(context: Context, action: ScreenTriggerAction, onResult: (Bundle?) -> Unit) {
        val reply = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onResult(if (resultCode == ASSISTANT_ACK) getResultExtras(false) else null)
            }
        }
        runCatching {
            send(context, Intent(ACTION_ASSISTANT_TEST).putExtra(EXTRA_TEST_ACTION, action.name), reply)
        }.onFailure { onResult(null) }
    }

    private fun isUnset(value: String): Boolean =
        value.isBlank() || value.equals("none", ignoreCase = true)

    private fun putSystemSetting(context: Context, key: String, value: String): Boolean {
        if (key !in ALLOWED_SYSTEM_KEYS || !SAFE_SHELL_TOKEN.matches(value)) return false
        try {
            if (Settings.System.putString(context.contentResolver, key, value) &&
                Settings.System.getString(context.contentResolver, key) == value
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command.
        }
        return runSu("settings put system $key $value") &&
            Settings.System.getString(context.contentResolver, key) == value
    }

    private fun putSecureSetting(context: Context, key: String, value: String): Boolean {
        if (key !in ALLOWED_SECURE_KEYS || !SAFE_SHELL_TOKEN.matches(value)) return false
        try {
            if (Settings.Secure.putString(context.contentResolver, key, value) &&
                Settings.Secure.getString(context.contentResolver, key) == value
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command.
        }
        return runSu("settings put secure $key $value") &&
            Settings.Secure.getString(context.contentResolver, key) == value
    }

    private fun runSu(command: String): Boolean = runCatching {
        val child = ProcessBuilder("su", "-c", command).start()
        try {
            child.waitFor(12, TimeUnit.SECONDS) && child.exitValue() == 0
        } finally {
            child.destroy()
        }
    }.getOrDefault(false)

    private fun send(context: Context, intent: Intent, receiver: BroadcastReceiver?) {
        context.sendOrderedBroadcast(
            intent.setPackage("android"),
            null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
            receiver,
            null,
            0,
            null,
            null,
        )
    }
}
