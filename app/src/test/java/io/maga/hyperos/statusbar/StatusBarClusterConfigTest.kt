package io.maga.hyperos.statusbar

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StatusBarClusterConfigTest {
    @Test fun defaultIsOptInAndMalformedSettingsFailClosed() {
        val defaults = StatusBarClusterConfig.DEFAULT
        assertFalse(defaults.enabled)
        assertEquals(ClusterStyle.B3_TAPERED_DOTS_PILL, defaults.style)
        assertEquals(ClusterColorMode.ADAPTIVE, defaults.colorMode)
        assertEquals(100, defaults.scalePercent)
        assertEquals(NetworkSlotMode.MERGE_WIFI, defaults.networkSlotMode)
        assertEquals(1000, defaults.numberWeight)
        assertEquals(1000, defaults.badgeWeight)
        assertEquals(140, defaults.arcThicknessPercent)
        assertEquals(140, defaults.signalThicknessPercent)
        for (raw in listOf(null, "", "invalid", "{}", configJson("style", "B10"), configJson("enabled", "true"))) {
            assertEquals(defaults, StatusBarClusterConfig.decode(raw))
        }
    }

    @Test fun everyStyleColorAndNetworkModeRoundTrips() {
        for (style in ClusterStyle.entries) for (color in ClusterColorMode.entries) for (net in NetworkSlotMode.entries) {
            val config = StatusBarClusterConfig(true, style, color, 109, net,
                numberWeight = 960, badgeWeight = 610, arcThicknessPercent = 134, signalThicknessPercent = 79)
            val json = config.toJson()
            assertEquals(9, json.length())
            assertEquals(config, StatusBarClusterConfig.decode(json.toString()))
        }
    }

    @Test fun clampsScaleBeforeNarrowingLongAndRejectsNonIntegers() {
        assertEquals(85, StatusBarClusterConfig(scalePercent = Int.MIN_VALUE).normalized().scalePercent)
        assertEquals(120, StatusBarClusterConfig(scalePercent = Int.MAX_VALUE).normalized().scalePercent)
        assertEquals(85, StatusBarClusterConfig.decode(configJson("scalePercent", Long.MIN_VALUE)).scalePercent)
        assertEquals(120, StatusBarClusterConfig.decode(configJson("scalePercent", Long.MAX_VALUE)).scalePercent)
        for (value in listOf("90", 95.5, true, JSONObject.NULL)) {
            assertThrows(IllegalArgumentException::class.java) {
                StatusBarClusterConfig.fromJson(JSONObject(configJson("scalePercent", value)))
            }
        }
    }

    @Test fun legacySettingsDefaultOnlyMissingThicknessFields() {
        val json = JSONObject()
            .put("enabled", true).put("style", "B4_DUAL_CAPSULES").put("colorMode", "ALWAYS_GREEN")
            .put("scalePercent", 110).put("networkSlotMode", "ALWAYS_CELL")
        val expected = StatusBarClusterConfig(true, ClusterStyle.B4_DUAL_CAPSULES,
            ClusterColorMode.ALWAYS_GREEN, 110, NetworkSlotMode.ALWAYS_CELL,
            numberWeight = 1000, badgeWeight = 1000, arcThicknessPercent = 140, signalThicknessPercent = 140)
        assertEquals(expected, StatusBarClusterConfig.decode(json.toString()))
        json.put("badgeWeight", 920L)
        assertEquals(expected.copy(badgeWeight = 920), StatusBarClusterConfig.fromJson(json))
    }

    @Test fun clampsAllThicknessFieldsBeforeNarrowing() {
        val lower = StatusBarClusterConfig(numberWeight = 500, badgeWeight = 500,
            arcThicknessPercent = 70, signalThicknessPercent = 70)
        val upper = StatusBarClusterConfig(numberWeight = 1000, badgeWeight = 1000,
            arcThicknessPercent = 140, signalThicknessPercent = 140)
        for ((input, expected) in listOf(Int.MIN_VALUE to lower, Int.MAX_VALUE to upper)) {
            val config = StatusBarClusterConfig(numberWeight = input, badgeWeight = input,
                arcThicknessPercent = input, signalThicknessPercent = input)
            assertEquals(expected, config.normalized())
            assertEquals(expected.toJson().toString(), config.toJson().toString())
        }
        for ((input, expected) in listOf(Int.MIN_VALUE to lower, Int.MAX_VALUE to upper,
                Long.MIN_VALUE to lower, Long.MAX_VALUE to upper)) {
            val json = StatusBarClusterConfig.DEFAULT.toJson()
            for (key in thicknessKeys) json.put(key, input)
            assertEquals(expected, StatusBarClusterConfig.fromJson(json))
            assertEquals(expected, StatusBarClusterConfig.decode(json.toString()))
        }
    }

    @Test fun rejectsPresentNonIntegerThicknessFieldsAndDecodesToDefaults() {
        for (key in thicknessKeys) for (value in listOf("850", 850.0, 850.5, true, JSONObject.NULL)) {
            val json = StatusBarClusterConfig.DEFAULT.copy(enabled = true).toJson().put(key, value)
            assertThrows("$key: $value", IllegalArgumentException::class.java) {
                StatusBarClusterConfig.fromJson(json)
            }
            // An integer-valued Double may serialize as an integer; preserve its decimal form.
            val raw = if (value == 850.0) json.toString().replace("\"$key\":850", "\"$key\":850.0") else json.toString()
            assertEquals("$key: $value", StatusBarClusterConfig.DEFAULT, StatusBarClusterConfig.decode(raw))
        }
    }

    @Test fun distinguishesNoSimFromZeroBarsAndPromotesSingleSim() {
        val sample = StatusBarClusterState(battery = 101, sim1 = -20, sim2 = 0, cell = " 5g+ ", wifi = 99).normalized()
        assertEquals(StatusBarClusterState(battery = 100, sim1 = 0, sim2 = -1, cell = "5G+", wifi = 4), sample)
        assertEquals(sample, sample.normalized())
        val none = sample.copy(battery = -4, sim1 = -1, wifi = -5).normalized()
        assertEquals(0, none.battery)
        assertEquals(-1, none.wifi)
        assertEquals("", none.cell)
        assertEquals("", sample.copy(cell = "test").normalized().cell)
    }

    @Test fun airplaneRetainsWifiAndSlotModesObserveConnectionEvenAtZeroBars() {
        val sample = StatusBarClusterState(wifi = 0, cell = "4G+").normalized()
        assertEquals("4G+", sample.cellLabel(NetworkSlotMode.ALWAYS_CELL))
        assertEquals("", sample.cellLabel(NetworkSlotMode.HIDE_CELL_ON_WIFI))
        assertFalse(sample.mergesWifi(NetworkSlotMode.HIDE_CELL_ON_WIFI))
        assertTrue(sample.mergesWifi(NetworkSlotMode.MERGE_WIFI))
        val airplane = sample.copy(airplane = true).normalized()
        assertEquals(-1, airplane.sim1)
        assertEquals(-1, airplane.sim2)
        assertEquals("", airplane.cell)
        assertTrue(airplane.mergesWifi(NetworkSlotMode.MERGE_WIFI))
        val mobileOnly = sample.copy(wifi = -1)
        assertEquals("4G+", mobileOnly.cellLabel(NetworkSlotMode.MERGE_WIFI))
        assertFalse(mobileOnly.mergesWifi(NetworkSlotMode.MERGE_WIFI))
    }

    @Test fun displayOverrideWinsOverUnderlyingLte() {
        val lte = TelephonyManager.NETWORK_TYPE_LTE
        assertEquals("5G+", networkLabel(lte, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED))
        assertEquals("5G", networkLabel(lte, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA))
        assertEquals("4G+", networkLabel(lte, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA))
        assertEquals("4G", networkLabel(lte, TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE))
        assertEquals("", networkLabel(TelephonyManager.NETWORK_TYPE_UNKNOWN, 0))
    }

    private val thicknessKeys = listOf("numberWeight", "badgeWeight", "arcThicknessPercent", "signalThicknessPercent")

    private fun configJson(key: String, value: Any) = StatusBarClusterConfig.DEFAULT.toJson().put(key, value).toString()
}
