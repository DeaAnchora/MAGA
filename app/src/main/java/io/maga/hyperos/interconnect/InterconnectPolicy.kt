package io.maga.hyperos.interconnect

import java.util.Locale

/**
 * Pure JVM-testable policy rules for cross-region interconnectivity and MiTrustService risk bypass.
 */
object InterconnectPolicy {
    const val SAFE_SECURITY_LEVEL = 4
    const val DANGEROUS_SECURITY_LEVEL = 1

    const val PROP_BUILD_REGION = "ro.miui.build.region"
    const val SERVICE_DATA_CROSS_REGION_BIT = 0x20

    val SERVICE_DATA_NAMES: Set<String> = setOf("cast", "synergy", "car-cast")

    /**
     * Resolves the effective spoofed build region ("cn" or "global") given the device's real
     * `ro.miui.build.region` and user-configured target mode ("auto" | "cn" | "global").
     */
    fun resolveTargetRegion(realBuildRegion: String?, mode: String): String {
        return when (mode.trim().lowercase(Locale.ROOT)) {
            InterconnectConfig.MODE_CN -> InterconnectConfig.MODE_CN
            InterconnectConfig.MODE_GLOBAL -> InterconnectConfig.MODE_GLOBAL
            else -> {
                val real = realBuildRegion?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (real == InterconnectConfig.MODE_CN) {
                    InterconnectConfig.MODE_GLOBAL
                } else {
                    InterconnectConfig.MODE_CN
                }
            }
        }
    }

    /**
     * Only spoofs `ro.miui.build.region`. Never touches `ro.miui.region` or any other system property.
     */
    fun shouldSpoofProperty(key: String?): Boolean = key == PROP_BUILD_REGION

    fun isPatchableServiceName(serviceName: String?): Boolean =
        serviceName != null && serviceName in SERVICE_DATA_NAMES

    /**
     * Sets cross-region capability bit 5 (0x20) in `data[3]` for cast/synergy/car-cast service info.
     * Returns true when `serviceName` matches and `data` has at least 4 bytes.
     */
    fun patchServiceData(serviceName: String?, data: ByteArray?): Boolean {
        if (!isPatchableServiceName(serviceName) || data == null || data.size < 4) {
            return false
        }
        data[3] = (data[3].toInt() or SERVICE_DATA_CROSS_REGION_BIT).toByte()
        return true
    }

    /**
     * Maps dangerous device status (1) to normal safe/trusted level (4) when risk bypass is enabled.
     */
    fun sanitizeDeviceStatusLevel(rawLevel: Int, disableRisk: Boolean): Int {
        if (!disableRisk) return rawLevel
        return if (rawLevel == DANGEROUS_SECURITY_LEVEL) SAFE_SECURITY_LEVEL else rawLevel
    }
}
