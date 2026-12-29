package io.maga.hyperos.vpnhide

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnHidePolicyTest {
    @Test fun shouldHideUidProtectsSystemAndPrivilegedUidsAcrossUsers() {
        for (uid in listOf(-1, 0, 1000, 1001, 1002, 2000, 9999)) {
            assertFalse("UID $uid must not be hidden", VpnHidePolicy.shouldHideUid(uid))
        }
        for (uid in listOf(1000000, 1001000, 1002000, 99900000, 99901000, 99902000)) {
            assertFalse("Secondary system UID $uid must not be hidden", VpnHidePolicy.shouldHideUid(uid))
        }
        for (uid in listOf(10000, 10256, 19999, 1010256, 99910256)) {
            assertTrue("App UID $uid should be eligible", VpnHidePolicy.shouldHideUid(uid))
        }
    }

    @Test fun isVpnOwnerUidProtectsVpnOwnerAppOnly() {
        assertTrue(VpnHidePolicy.isVpnOwnerUid(10300, 10300))
        assertTrue(VpnHidePolicy.isVpnOwnerUid(99910300, 99910300))
        assertFalse(VpnHidePolicy.isVpnOwnerUid(10300, 10301))
        assertFalse(VpnHidePolicy.isVpnOwnerUid(10300, -1))
        assertFalse(VpnHidePolicy.isVpnOwnerUid(-1, -1))
        assertFalse(VpnHidePolicy.isVpnOwnerUid(1000, 1000))
        assertFalse(VpnHidePolicy.isVpnOwnerUid(0, 0))
    }

    @Test fun shouldHidePackageEnforcesEnabledListAndForbiddenGuard() {
        val activeCfg = VpnHideConfig(
            enabled = true,
            packages = setOf("com.emiratesnbd.android", "com.bank.other"),
        )
        val disabledCfg = activeCfg.copy(enabled = false)
        val emptyCfg = VpnHideConfig(enabled = true, packages = emptySet())

        assertFalse(VpnHidePolicy.shouldHidePackage("com.emiratesnbd.android", disabledCfg))
        assertFalse(VpnHidePolicy.shouldHidePackage("com.emiratesnbd.android", emptyCfg))
        assertFalse(VpnHidePolicy.shouldHidePackage(null, activeCfg))
        assertFalse(VpnHidePolicy.shouldHidePackage("", activeCfg))
        assertFalse(VpnHidePolicy.shouldHidePackage("com.other.app", activeCfg))
        assertTrue(VpnHidePolicy.shouldHidePackage("com.emiratesnbd.android", activeCfg))

        assertEquals(
            "com.emiratesnbd.android",
            VpnHidePolicy.findHiddenPackage(arrayOf("com.shared.helper", "com.emiratesnbd.android"), activeCfg),
        )
        assertNull(VpnHidePolicy.findHiddenPackage(null, activeCfg))
        assertNull(VpnHidePolicy.findHiddenPackage(emptyArray(), activeCfg))

        val poisoned = VpnHideConfig(
            enabled = true,
            packages = setOf(
                "io.maga.hyperos",
                "android",
                "com.android.vpndialogs",
                "com.android.networkstack",
                "com.android.systemui",
                "com.emiratesnbd.android",
            ),
        )
        for (forbidden in FORBIDDEN_VPN_HIDE_PACKAGES) {
            assertFalse("Forbidden $forbidden must never be hidden", VpnHidePolicy.shouldHidePackage(forbidden, poisoned))
            assertNull(VpnHidePolicy.findHiddenPackage(arrayOf(forbidden), poisoned))
        }
        assertTrue(VpnHidePolicy.shouldHidePackage("com.emiratesnbd.android", poisoned))
    }

    @Test fun isVpnInterfaceNameMatchesTunnelIfacesWithoutFalsePositives() {
        for (vpnIface in listOf(
            "tun",
            "tun0",
            "tun1",
            "TUN0",
            "tun_0",
            "tun-0",
            "ppp",
            "ppp0",
            "pptp0",
            "wg",
            "wg0",
            "wg-mullvad",
            "wg_cf",
            "ipsec0",
            "IPSEC_1",
            "xfrm0",
            "tap0",
        )) {
            assertTrue("Expected VPN interface: $vpnIface", VpnHidePolicy.isVpnInterfaceName(vpnIface))
        }

        for (nonVpnIface in listOf(
            null,
            "",
            "   ",
            "wlan0",
            "rmnet_data0",
            "rmnet_ipa0",
            "eth0",
            "lo",
            "dummy0",
            "p2p0",
            "ccmni0",
            "tunnel_not",
            "tunnel0",
            "tuner0",
            "tun 0",
            "tapper",
        )) {
            assertFalse("Expected non-VPN interface: $nonVpnIface", VpnHidePolicy.isVpnInterfaceName(nonVpnIface))
        }
    }

    @Test fun isVpnNetworkTypeMatchesTypeVpnOnly() {
        assertTrue(VpnHidePolicy.isVpnNetworkType(VpnHidePolicy.TYPE_VPN))
        assertTrue(VpnHidePolicy.isVpnNetworkType(17))
        for (other in listOf(-1, 0, 1, 9, 16, 18)) {
            assertFalse("Type $other should not be VPN", VpnHidePolicy.isVpnNetworkType(other))
        }
    }

    @Test fun isVpnTransportInfoClassNameMatchesExpectedNames() {
        assertTrue(VpnHidePolicy.isVpnTransportInfoClassName("android.net.VpnTransportInfo"))
        assertTrue(VpnHidePolicy.isVpnTransportInfoClassName("android.net.connectivity.android.net.VpnTransportInfo"))
        assertTrue(VpnHidePolicy.isVpnTransportInfoClassName("android.net.Outer\$VpnTransportInfo"))

        assertFalse(VpnHidePolicy.isVpnTransportInfoClassName(null))
        assertFalse(VpnHidePolicy.isVpnTransportInfoClassName(""))
        assertFalse(VpnHidePolicy.isVpnTransportInfoClassName("android.net.wifi.WifiInfo"))
        assertFalse(VpnHidePolicy.isVpnTransportInfoClassName("com.example.FakeVpnTransportInfo"))
    }

    @Test fun computeReplacementTransportsPreservesNonVpnOrFallsBackCleanly() {
        // Keeps non-VPN transports already on currentTransports (deduped, preserving order)
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN, VpnHidePolicy.TRANSPORT_WIFI),
                intArrayOf(VpnHidePolicy.TRANSPORT_CELLULAR),
            ),
        )
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_CELLULAR, VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(
                intArrayOf(
                    VpnHidePolicy.TRANSPORT_CELLULAR,
                    VpnHidePolicy.TRANSPORT_VPN,
                    VpnHidePolicy.TRANSPORT_WIFI,
                    VpnHidePolicy.TRANSPORT_CELLULAR,
                ),
                null,
            ),
        )

        // Falls back to underlyingTransports when current only has VPN
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_CELLULAR),
            VpnHidePolicy.computeReplacementTransports(
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN),
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN, VpnHidePolicy.TRANSPORT_CELLULAR),
            ),
        )
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_ETHERNET, VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN),
                intArrayOf(VpnHidePolicy.TRANSPORT_ETHERNET, VpnHidePolicy.TRANSPORT_WIFI, VpnHidePolicy.TRANSPORT_ETHERNET),
            ),
        )

        // Defaults to TRANSPORT_WIFI when neither current nor underlying provides a non-VPN transport
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(intArrayOf(VpnHidePolicy.TRANSPORT_VPN), null),
        )
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(intArrayOf(VpnHidePolicy.TRANSPORT_VPN), intArrayOf()),
        )
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN),
                intArrayOf(VpnHidePolicy.TRANSPORT_VPN),
            ),
        )
        assertArrayEquals(
            intArrayOf(VpnHidePolicy.TRANSPORT_WIFI),
            VpnHidePolicy.computeReplacementTransports(intArrayOf(), null),
        )
    }
}
