package io.maga.hyperos.interconnect

import org.json.JSONObject
import java.util.Locale

const val INTERCONNECT_SETTINGS_KEY = "maga_interconnect_config"
const val INTERCONNECT_TAG = "MAGA/Interconnect"
const val ACTION_INTERCONNECT_PING = "io.maga.hyperos.action.INTERCONNECT_PING"
const val INTERCONNECT_ACK = 0x4943

const val PKG_MI_CONNECT = "com.xiaomi.mi_connect_service"
const val PKG_MILINK = "com.milink.service"
const val PKG_MIRROR = "com.xiaomi.mirror"
const val PKG_MISHARE = "com.miui.mishare.connectivity"
const val PKG_TRUST_SERVICE = "com.xiaomi.trustservice"

val INTERCONNECT_SCOPE_PACKAGES: List<String> = listOf(
    PKG_MI_CONNECT,
    PKG_MILINK,
    PKG_MIRROR,
    PKG_MISHARE,
    PKG_TRUST_SERVICE,
)

data class InterconnectConfig(
    val regionUnlockEnabled: Boolean = false,
    val regionTargetMode: String = MODE_AUTO,
    val mishareTapUnlockEnabled: Boolean = true,
    val disableTrustRiskEnabled: Boolean = false,
    val debug: Boolean = false,
) {
    fun normalized(): InterconnectConfig = copy(regionTargetMode = normalizeRegionMode(regionTargetMode))

    fun anyEnabled(): Boolean = regionUnlockEnabled || disableTrustRiskEnabled

    fun modeLabel(): String = when (normalizeRegionMode(regionTargetMode)) {
        MODE_CN -> "伪装国行 (cn)"
        MODE_GLOBAL -> "伪装国际 (global)"
        else -> "自动翻转"
    }

    fun summaryText(): String = when {
        regionUnlockEnabled && disableTrustRiskEnabled ->
            "跨区互联（${modeLabel()}）· 风险检测已禁用"
        regionUnlockEnabled ->
            if (mishareTapUnlockEnabled) {
                "跨区互联（${modeLabel()}）· 含互传碰一碰"
            } else {
                "跨区互联（${modeLabel()}）"
            }
        disableTrustRiskEnabled ->
            "已禁用 MiTrustService 风险检测"
        else ->
            "未启用"
    }

    fun toJson(): JSONObject = normalized().run {
        JSONObject()
            .put("regionUnlockEnabled", regionUnlockEnabled)
            .put("regionTargetMode", regionTargetMode)
            .put("mishareTapUnlockEnabled", mishareTapUnlockEnabled)
            .put("disableTrustRiskEnabled", disableTrustRiskEnabled)
            .put("debug", debug)
    }

    companion object {
        const val MODE_AUTO = "auto"
        const val MODE_CN = "cn"
        const val MODE_GLOBAL = "global"

        val VALID_REGION_MODES: Set<String> = setOf(MODE_AUTO, MODE_CN, MODE_GLOBAL)

        val DEFAULT = InterconnectConfig()

        fun normalizeRegionMode(raw: String?): String {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return if (clean in VALID_REGION_MODES) clean else MODE_AUTO
        }

        fun decode(raw: String?): InterconnectConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching { fromJsonLenient(JSONObject(raw)) }.getOrDefault(DEFAULT)
        }

        fun fromJsonStrict(obj: JSONObject): InterconnectConfig {
            fun flag(key: String): Boolean =
                requireNotNull(obj.opt(key) as? Boolean) { "$key must be boolean" }

            val rawMode = requireNotNull(obj.opt("regionTargetMode") as? String) {
                "regionTargetMode must be string"
            }
            val cleanMode = rawMode.trim().lowercase(Locale.ROOT)
            require(cleanMode in VALID_REGION_MODES) {
                "Invalid regionTargetMode: $rawMode"
            }
            return InterconnectConfig(
                regionUnlockEnabled = flag("regionUnlockEnabled"),
                regionTargetMode = cleanMode,
                mishareTapUnlockEnabled = flag("mishareTapUnlockEnabled"),
                disableTrustRiskEnabled = flag("disableTrustRiskEnabled"),
                debug = flag("debug"),
            )
        }

        private fun fromJsonLenient(obj: JSONObject): InterconnectConfig {
            val regionUnlock = if (obj.has("regionUnlockEnabled")) {
                requireNotNull(obj.opt("regionUnlockEnabled") as? Boolean) {
                    "regionUnlockEnabled must be boolean"
                }
            } else {
                false
            }
            val mode = if (obj.has("regionTargetMode")) {
                normalizeRegionMode(obj.opt("regionTargetMode") as? String)
            } else {
                MODE_AUTO
            }
            val mishareTap = if (obj.has("mishareTapUnlockEnabled")) {
                requireNotNull(obj.opt("mishareTapUnlockEnabled") as? Boolean) {
                    "mishareTapUnlockEnabled must be boolean"
                }
            } else {
                true
            }
            val disableTrust = if (obj.has("disableTrustRiskEnabled")) {
                requireNotNull(obj.opt("disableTrustRiskEnabled") as? Boolean) {
                    "disableTrustRiskEnabled must be boolean"
                }
            } else {
                false
            }
            val debug = if (obj.has("debug")) {
                requireNotNull(obj.opt("debug") as? Boolean) {
                    "debug must be boolean"
                }
            } else {
                false
            }
            return InterconnectConfig(
                regionUnlockEnabled = regionUnlock,
                regionTargetMode = mode,
                mishareTapUnlockEnabled = mishareTap,
                disableTrustRiskEnabled = disableTrust,
                debug = debug,
            )
        }
    }
}
