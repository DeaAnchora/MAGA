package io.maga.hyperos.a11yhide

/**
 * Pure policy helpers for system_server-only accessibility state hiding.
 * Kept free of Android framework types so every edge case is unit-testable on the JVM.
 */
object AccessibilityHidePolicy {
    const val FIRST_APPLICATION_UID = 10000
    const val PER_USER_RANGE = 100000

    const val KEY_ACCESSIBILITY_ENABLED = "accessibility_enabled"
    const val KEY_ENABLED_ACCESSIBILITY_SERVICES = "enabled_accessibility_services"
    const val KEY_TOUCH_EXPLORATION_ENABLED = "touch_exploration_enabled"

    val HIDDEN_SECURE_SETTINGS: Map<String, String> = mapOf(
        KEY_ACCESSIBILITY_ENABLED to "0",
        KEY_ENABLED_ACCESSIBILITY_SERVICES to "",
        KEY_TOUCH_EXPLORATION_ENABLED to "0",
    )

    // android.view.accessibility.AccessibilityManager.STATE_FLAG_* constants
    const val STATE_FLAG_ACCESSIBILITY_ENABLED = 1 shl 0
    const val STATE_FLAG_TOUCH_EXPLORATION_ENABLED = 1 shl 1
    const val STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED = 1 shl 2
    const val STATE_FLAG_DISPATCH_DOUBLE_TAP = 1 shl 3
    const val STATE_FLAG_REQUEST_MULTI_FINGER_GESTURES = 1 shl 4
    const val STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED = 1 shl 12

    // Clear bits 0, 1, 3, 4, and 5..11 (accessibility service/gesture/trace/connection flags),
    // while preserving harmless visual/audio preferences such as bit 2 and bit 12.
    const val MASKED_STATE_FLAGS: Int =
        STATE_FLAG_ACCESSIBILITY_ENABLED or
            STATE_FLAG_TOUCH_EXPLORATION_ENABLED or
            STATE_FLAG_DISPATCH_DOUBLE_TAP or
            STATE_FLAG_REQUEST_MULTI_FINGER_GESTURES or
            (0x7F shl 5)

    fun maskClientState(stateFlags: Int): Int = stateFlags and MASKED_STATE_FLAGS.inv()

    fun hasHiddenStateFlags(stateFlags: Int): Boolean = (stateFlags and MASKED_STATE_FLAGS) != 0

    fun maskAddClientResult(rawResult: Long): Long {
        val clientState = (rawResult ushr 32).toInt()
        val maskedState = maskClientState(clientState)
        // Low 32 bits (relevantEventTypes) are zeroed so the client skips event dispatch.
        return maskedState.toLong() shl 32
    }

    /**
     * Never hide from system/privileged UIDs (root=0, system=1000, phone=1001, shell=2000, etc.)
     * across primary or secondary/dual-app user ranges.
     */
    fun shouldHideUid(uid: Int): Boolean {
        if (uid < FIRST_APPLICATION_UID) return false
        val appId = uid % PER_USER_RANGE
        return appId >= FIRST_APPLICATION_UID
    }

    fun shouldHidePackage(pkg: String?, config: AccessibilityHideConfig): Boolean {
        if (!config.enabled || config.packages.isEmpty() || pkg.isNullOrEmpty()) return false
        if (pkg in FORBIDDEN_A11Y_HIDE_PACKAGES) return false
        return pkg in config.packages
    }

    fun shouldHidePackages(packages: Array<out String?>?, config: AccessibilityHideConfig): Boolean =
        findHiddenPackage(packages, config) != null

    fun findHiddenPackage(packages: Array<out String?>?, config: AccessibilityHideConfig): String? {
        if (!config.enabled || config.packages.isEmpty() || packages.isNullOrEmpty()) return null
        for (pkg in packages) {
            if (pkg != null && pkg !in FORBIDDEN_A11Y_HIDE_PACKAGES && pkg in config.packages) {
                return pkg
            }
        }
        return null
    }

    fun isSettingsAuthority(authority: String?): Boolean {
        if (authority.isNullOrEmpty()) return false
        if (authority == "settings") return true
        val at = authority.indexOf('@')
        if (at <= 0 || at >= authority.length - 1) return false
        if (authority.substring(at + 1) != "settings") return false
        for (i in 0 until at) {
            if (!authority[i].isDigit()) return false
        }
        return true
    }

    fun isSecureSettingsUri(uriString: String?): Boolean {
        val path = extractSettingsPath(uriString) ?: return false
        return path == "/secure" || path.startsWith("/secure/")
    }

    fun extractSecureKeyFromUri(uriString: String?): String? {
        val path = extractSettingsPath(uriString) ?: return null
        if (!path.startsWith("/secure/")) return null
        val key = path.substring("/secure/".length)
        if (key.isEmpty() || key.contains('/')) return null
        return key
    }

    fun fakeSecureValue(key: String?): String? =
        if (key == null) null else HIDDEN_SECURE_SETTINGS[key]

    private fun extractSettingsPath(uriString: String?): String? {
        if (uriString.isNullOrBlank()) return null
        val withoutQuery = uriString.substringBefore('?').substringBefore('#')
        if (!withoutQuery.startsWith("content://", ignoreCase = true)) return null
        val rest = withoutQuery.substring("content://".length)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val authority = rest.substring(0, slash)
        if (!isSettingsAuthority(authority)) return null
        return rest.substring(slash)
    }
}
