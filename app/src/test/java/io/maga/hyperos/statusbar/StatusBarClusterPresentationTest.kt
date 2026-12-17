package io.maga.hyperos.statusbar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBarClusterPresentationTest {
    @Test fun `include IDs are specific to the four host variants`() {
        assertTrue(supportsClusterHost("MiuiPhoneStatusBarView", "system_icons"))
        assertTrue(supportsClusterHost("MiuiKeyguardStatusBarView", "system_icons_container"))
        assertTrue(supportsClusterHost("ControlCenterStatusBarIcon", "system_icons"))
        assertTrue(supportsClusterHost("ControlCenterFakeStatusIcons", "system_icon_area"))
        assertFalse(supportsClusterHost("MiuiPhoneStatusBarView", "status_bar_start_side_content"))
        assertFalse(supportsClusterHost("MiuiKeyguardStatusBarView", "system_icons"))
        assertFalse(supportsClusterHost("DynamicIsland", "system_icons"))
        assertFalse(supportsClusterHost("ControlCenterStatusBarIcon", null))
    }

    @Test fun `charging island hides only occupied slot and keeps replacements selected`() {
        val selected = replacedClusterSlots(mergeWifi = true)
        // INVISIBLE alone does not remove the slot; MIUI separately asks to reclaim its width.
        assertTrue(clusterOccupiesBatterySlot(nativeGone = false, oemHidesSlot = false, privacyOwnsSlot = false))
        assertFalse(clusterOccupiesBatterySlot(nativeGone = false, oemHidesSlot = true, privacyOwnsSlot = false))
        assertEquals(setOf("mobile", "stacked_mobile", "wifi"), selected)
        assertTrue(clusterOccupiesBatterySlot(nativeGone = false, oemHidesSlot = false, privacyOwnsSlot = false))
    }

    @Test fun `gone battery and privacy cannot overlap the cluster`() {
        assertFalse(clusterOccupiesBatterySlot(nativeGone = true, oemHidesSlot = false, privacyOwnsSlot = false))
        assertFalse(clusterOccupiesBatterySlot(nativeGone = false, oemHidesSlot = false, privacyOwnsSlot = true))
    }

    @Test fun `only merge wifi suppresses native wifi and disconnect returns to mobile only`() {
        val connected = StatusBarClusterState(wifi = 0)
        val disconnected = connected.copy(wifi = -1)
        val mobile = setOf("mobile", "stacked_mobile")
        for (mode in NetworkSlotMode.entries) {
            assertEquals(if (mode == NetworkSlotMode.MERGE_WIFI) mobile + "wifi" else mobile,
                replacedClusterSlots(connected.mergesWifi(mode)))
            assertEquals(mobile, replacedClusterSlots(disconnected.mergesWifi(mode)))
        }
    }
}
