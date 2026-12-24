package io.maga.hyperos.a11yhide

import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.TreeSet

const val A11Y_HIDE_SETTINGS_KEY = "maga_a11y_hide_config"
const val A11Y_HIDE_TAG = "MAGA/A11yHide"
const val ACTION_A11Y_HIDE_PING = "io.maga.hyperos.action.A11Y_HIDE_PING"
const val A11Y_HIDE_ACK = 0x4148

val FORBIDDEN_A11Y_HIDE_PACKAGES: Set<String> = setOf("io.maga.hyperos", "android")

data class AccessibilityHideConfig(
    val enabled: Boolean = false,
    val packages: Set<String> = emptySet(),
    val hideInstalledThirdParty: Boolean = true,
    val debug: Boolean = false,
) {
    fun normalized(): AccessibilityHideConfig = copy(packages = normalizePackages(packages))

    fun isActive(): Boolean = enabled && normalized().packages.isNotEmpty()

    fun withPackage(pkg: String, hidden: Boolean): AccessibilityHideConfig {
        val clean = pkg.trim()
        val next = TreeSet(normalizePackages(packages))
        if (hidden) {
            if (isAllowedPackage(clean)) next.add(clean)
        } else {
            next.remove(clean)
        }
        return copy(packages = Collections.unmodifiableSet(next))
    }

    fun summaryText(): String {
        val count = normalizePackages(packages).size
        return when {
            !enabled && count == 0 -> "未启用"
            !enabled -> "未启用 · 已选 $count 个应用"
            count == 0 -> "已启用 · 未选择应用"
            else -> "已对 $count 个应用隐匿"
        }
    }

    fun toJson(): JSONObject = normalized().run {
        val array = JSONArray()
        for (pkg in packages) {
            array.put(pkg)
        }
        JSONObject()
            .put("enabled", enabled)
            .put("packages", array)
            .put("hideInstalledThirdParty", hideInstalledThirdParty)
            .put("debug", debug)
    }

    companion object {
        private const val MAX_PACKAGE_LENGTH = 255
        private val PACKAGE_TOKEN_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+$")

        val DEFAULT = AccessibilityHideConfig()

        fun isValidPackageToken(raw: String?): Boolean {
            if (raw.isNullOrBlank() || raw.length > MAX_PACKAGE_LENGTH) return false
            if (raw != raw.trim()) return false
            return PACKAGE_TOKEN_REGEX.matches(raw)
        }

        fun isAllowedPackage(raw: String?): Boolean {
            if (raw == null) return false
            val trimmed = raw.trim()
            return isValidPackageToken(trimmed) && trimmed !in FORBIDDEN_A11Y_HIDE_PACKAGES
        }

        fun normalizePackages(rawPackages: Collection<String>): Set<String> {
            if (rawPackages.isEmpty()) return emptySet()
            val sorted = TreeSet<String>()
            for (item in rawPackages) {
                val trimmed = item.trim()
                if (isAllowedPackage(trimmed)) {
                    sorted.add(trimmed)
                }
            }
            return if (sorted.isEmpty()) emptySet() else Collections.unmodifiableSet(sorted)
        }

        fun decode(raw: String?): AccessibilityHideConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching { fromJsonLenient(JSONObject(raw)) }.getOrDefault(DEFAULT)
        }

        fun fromJsonStrict(obj: JSONObject): AccessibilityHideConfig {
            fun flag(key: String): Boolean =
                requireNotNull(obj.opt(key) as? Boolean) { "$key must be boolean" }

            val rawArray = requireNotNull(obj.opt("packages") as? JSONArray) {
                "packages must be array"
            }
            val parsed = TreeSet<String>()
            for (i in 0 until rawArray.length()) {
                val entry = requireNotNull(rawArray.opt(i) as? String) {
                    "packages[$i] must be string"
                }
                val trimmed = entry.trim()
                require(trimmed.isNotEmpty() && isValidPackageToken(trimmed)) {
                    "Invalid package token: $entry"
                }
                require(trimmed !in FORBIDDEN_A11Y_HIDE_PACKAGES) {
                    "Forbidden package: $trimmed"
                }
                parsed.add(trimmed)
            }
            return AccessibilityHideConfig(
                enabled = flag("enabled"),
                packages = if (parsed.isEmpty()) emptySet() else Collections.unmodifiableSet(parsed),
                hideInstalledThirdParty = flag("hideInstalledThirdParty"),
                debug = flag("debug"),
            )
        }

        private fun fromJsonLenient(obj: JSONObject): AccessibilityHideConfig {
            val enabled = requireNotNull(obj.opt("enabled") as? Boolean) { "enabled must be boolean" }
            val rawArray = requireNotNull(obj.opt("packages") as? JSONArray) { "packages must be array" }
            val hideInstalled = if (obj.has("hideInstalledThirdParty")) {
                requireNotNull(obj.opt("hideInstalledThirdParty") as? Boolean) {
                    "hideInstalledThirdParty must be boolean"
                }
            } else {
                true
            }
            val debug = if (obj.has("debug")) {
                requireNotNull(obj.opt("debug") as? Boolean) { "debug must be boolean" }
            } else {
                false
            }
            val parsed = TreeSet<String>()
            for (i in 0 until rawArray.length()) {
                val entry = requireNotNull(rawArray.opt(i) as? String) {
                    "packages[$i] must be string"
                }
                val trimmed = entry.trim()
                if (isAllowedPackage(trimmed)) {
                    parsed.add(trimmed)
                }
            }
            return AccessibilityHideConfig(
                enabled = enabled,
                packages = if (parsed.isEmpty()) emptySet() else Collections.unmodifiableSet(parsed),
                hideInstalledThirdParty = hideInstalled,
                debug = debug,
            )
        }
    }
}
