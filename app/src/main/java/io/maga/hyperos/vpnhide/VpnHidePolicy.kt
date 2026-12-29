package io.maga.hyperos.vpnhide

/**
 * Pure policy helpers for system_server-only VPN state hiding.
 * Kept free of Android framework types so every edge case is unit-testable on the JVM.
 */
object VpnHidePolicy {
    const val FIRST_APPLICATION_UID = 10000
    const val PER_USER_RANGE = 100000

    // android.net.NetworkCapabilities.TRANSPORT_* constants
    const val TRANSPORT_CELLULAR = 0
    const val TRANSPORT_WIFI = 1
    const val TRANSPORT_ETHERNET = 3
    const val TRANSPORT_VPN = 4

    // android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN
    const val NET_CAPABILITY_NOT_VPN = 15

    // android.net.ConnectivityManager.TYPE_VPN
    const val TYPE_VPN = 17

    // Match common VPN tunnel interfaces (tun0, tun, ppp0, pptp0, wg0, wg-mullvad, ipsec0, xfrm0, tap0)
    // without false positives on ordinary words like "tunnel_not" or physical NICs like "wlan0"/"eth0".
    private val VPN_IFACE_REGEX = Regex(
        "^(?:tun|ppp|pptp|wg|ipsec|xfrm|tap)(?:$|[0-9_-].*)$",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Never hide from system/privileged UIDs (root=0, system=1000, phone=1001, shell=2000, etc.)
     * across primary or secondary/dual-app user ranges.
     */
    fun shouldHideUid(uid: Int): Boolean {
        if (uid < FIRST_APPLICATION_UID) return false
        val appId = uid % PER_USER_RANGE
        return appId >= FIRST_APPLICATION_UID
    }

    /**
     * Never hide VPN state from the VPN owner app itself so VPN management and routing stay intact.
     */
    fun isVpnOwnerUid(callingUid: Int, vpnOwnerUid: Int): Boolean =
        vpnOwnerUid >= FIRST_APPLICATION_UID && callingUid == vpnOwnerUid

    fun shouldHidePackage(pkg: String?, config: VpnHideConfig): Boolean {
        if (!config.enabled || config.packages.isEmpty() || pkg.isNullOrEmpty()) return false
        if (pkg in FORBIDDEN_VPN_HIDE_PACKAGES) return false
        return pkg in config.packages
    }

    fun shouldHidePackages(packages: Array<out String?>?, config: VpnHideConfig): Boolean =
        findHiddenPackage(packages, config) != null

    fun findHiddenPackage(packages: Array<out String?>?, config: VpnHideConfig): String? {
        if (!config.enabled || config.packages.isEmpty() || packages.isNullOrEmpty()) return null
        for (pkg in packages) {
            if (pkg != null && pkg !in FORBIDDEN_VPN_HIDE_PACKAGES && pkg in config.packages) {
                return pkg
            }
        }
        return null
    }

    fun isVpnInterfaceName(iface: String?): Boolean {
        if (iface.isNullOrEmpty()) return false
        val trimmed = iface.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        return VPN_IFACE_REGEX.matches(trimmed)
    }

    fun isVpnNetworkType(type: Int): Boolean = type == TYPE_VPN

    fun isVpnTransportInfoClassName(className: String?): Boolean {
        if (className.isNullOrEmpty()) return false
        return className == "android.net.VpnTransportInfo" ||
            className.endsWith(".VpnTransportInfo") ||
            className.endsWith("\$VpnTransportInfo")
    }

    /**
     * Computes replacement transports after stripping TRANSPORT_VPN:
     * 1. Keep non-VPN transports already on currentTransports (deduped, order preserved).
     * 2. Otherwise fall back to non-VPN transports from underlyingTransports (deduped, order preserved).
     * 3. Otherwise default to TRANSPORT_WIFI so callers never see a transportless network.
     */
    fun computeReplacementTransports(
        currentTransports: IntArray,
        underlyingTransports: IntArray?,
    ): IntArray {
        val fromCurrent = LinkedHashSet<Int>()
        for (t in currentTransports) {
            if (t != TRANSPORT_VPN) fromCurrent.add(t)
        }
        if (fromCurrent.isNotEmpty()) return fromCurrent.toIntArray()

        if (underlyingTransports != null) {
            val fromUnderlying = LinkedHashSet<Int>()
            for (t in underlyingTransports) {
                if (t != TRANSPORT_VPN) fromUnderlying.add(t)
            }
            if (fromUnderlying.isNotEmpty()) return fromUnderlying.toIntArray()
        }

        return intArrayOf(TRANSPORT_WIFI)
    }
}
