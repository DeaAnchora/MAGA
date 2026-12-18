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
        assertEquals(ClusterProportion.COMPACT, defaults.proportion)
        for (raw in listOf(null, "", "invalid", "{}", configJson("style", "B10"), configJson("enabled", "true"))) {
            assertEquals(defaults, StatusBarClusterConfig.decode(raw))
        }
    }

    @Test fun everyStyleColorNetworkModeAndProportionRoundTrips() {
        for (style in ClusterStyle.entries) for (color in ClusterColorMode.entries) for (net in NetworkSlotMode.entries) {
            for (proportion in ClusterProportion.entries) {
                val config = StatusBarClusterConfig(true, style, color, 109, net,
                    numberWeight = 960, badgeWeight = 610, arcThicknessPercent = 134, signalThicknessPercent = 79,
                    proportion = proportion, numberSizePercent = 125, badgeSizePercent = 150,
                    arcSizePercent = 74, signalSizePercent = 65)
                val json = config.toJson()
                assertEquals(14, json.length())
                assertEquals(proportion.name, json.get("proportion"))
                assertEquals(config, StatusBarClusterConfig.fromJson(json))
                assertEquals(config, StatusBarClusterConfig.decode(json.toString()))
            }
        }
    }

    @Test fun legacyV12SettingsDefaultMissingSizesAndProportion() {
        val expected = StatusBarClusterConfig(true, ClusterStyle.B4_DUAL_CAPSULES,
            ClusterColorMode.ALWAYS_GREEN, 110, NetworkSlotMode.ALWAYS_CELL,
            numberWeight = 960, badgeWeight = 610, arcThicknessPercent = 134, signalThicknessPercent = 79,
            proportion = ClusterProportion.COMPACT)
        val json = expected.copy(proportion = ClusterProportion.WIDE).toJson().apply {
            for (part in listOf("number", "badge", "arc", "signal")) remove(part + "SizePercent")
        }
        assertEquals(10, json.length())
        assertEquals(expected.copy(proportion = ClusterProportion.WIDE),
            StatusBarClusterConfig.fromJson(json))
        json.remove("proportion")
        assertEquals(9, json.length())
        assertEquals(expected, StatusBarClusterConfig.fromJson(json))
        assertEquals(expected, StatusBarClusterConfig.decode(json.toString()))
    }

    @Test fun rejectsPresentInvalidProportionsAndDecodesToDefaults() {
        val defaults = StatusBarClusterConfig.DEFAULT
        for (value in listOf(1, true, JSONObject(), "UNKNOWN", JSONObject.NULL)) {
            val json = defaults.copy(enabled = true).toJson().put("proportion", value)
            assertThrows("proportion: $value", IllegalArgumentException::class.java) {
                StatusBarClusterConfig.fromJson(json)
            }
            assertEquals("proportion: $value", defaults, StatusBarClusterConfig.decode(json.toString()))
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

    @Test fun legacySettingsDefaultMissingThicknessAndProportionFields() {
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

    @Test fun clampsAllPartFieldsBeforeNarrowing() {
        val lower = StatusBarClusterConfig(numberWeight = 500, badgeWeight = 500,
            arcThicknessPercent = 70, signalThicknessPercent = 70,
            numberSizePercent = 60, badgeSizePercent = 50, arcSizePercent = 70, signalSizePercent = 60)
        val upper = StatusBarClusterConfig(numberWeight = 1500, badgeWeight = 1500,
            arcThicknessPercent = 210, signalThicknessPercent = 210,
            numberSizePercent = 140, badgeSizePercent = 150, arcSizePercent = 130, signalSizePercent = 140)
        for ((input, expected) in listOf(Int.MIN_VALUE to lower, Int.MAX_VALUE to upper)) {
            val config = StatusBarClusterConfig(numberWeight = input, badgeWeight = input,
                arcThicknessPercent = input, signalThicknessPercent = input,
                numberSizePercent = input, badgeSizePercent = input, arcSizePercent = input, signalSizePercent = input)
            assertEquals(expected, config.normalized())
            assertEquals(expected.toJson().toString(), config.toJson().toString())
        }
        for ((input, expected) in listOf(Int.MIN_VALUE to lower, Int.MAX_VALUE to upper,
                Long.MIN_VALUE to lower, Long.MAX_VALUE to upper)) {
            val json = StatusBarClusterConfig.DEFAULT.toJson()
            for (key in partKeys) json.put(key, input)
            assertEquals(expected, StatusBarClusterConfig.fromJson(json))
            assertEquals(expected, StatusBarClusterConfig.decode(json.toString()))
        }
    }

    @Test fun rejectsPresentNonIntegerPartFieldsAndDecodesToDefaults() {
        for (key in partKeys) for (value in listOf("850", 850.0, 850.5, true, JSONObject.NULL)) {
            val json = StatusBarClusterConfig.DEFAULT.copy(enabled = true).toJson().put(key, value)
            assertThrows("$key: $value", IllegalArgumentException::class.java) {
                StatusBarClusterConfig.fromJson(json)
            }
            // An integer-valued Double may serialize as an integer; preserve its decimal form.
            val raw = if (value == 850.0) json.toString().replace("\"$key\":850", "\"$key\":850.0") else json.toString()
            assertEquals("$key: $value", StatusBarClusterConfig.DEFAULT, StatusBarClusterConfig.decode(raw))
        }
    }

    @Test fun partMidpointsAndRelativeSteps() {
        with(StatusBarClusterConfig) {
            val d = DEFAULT
            assertEquals((MIN_TEXT_WEIGHT + MAX_TEXT_WEIGHT) / 2, d.numberWeight)
            assertEquals((MIN_TEXT_WEIGHT + MAX_TEXT_WEIGHT) / 2, d.badgeWeight)
            assertEquals((MIN_THICKNESS_PERCENT + MAX_THICKNESS_PERCENT) / 2, d.arcThicknessPercent)
            assertEquals((MIN_THICKNESS_PERCENT + MAX_THICKNESS_PERCENT) / 2, d.signalThicknessPercent)
            assertEquals((MIN_PART_SIZE_PERCENT + MAX_PART_SIZE_PERCENT) / 2, d.numberSizePercent)
            assertEquals((MIN_PART_SIZE_PERCENT + MAX_PART_SIZE_PERCENT) / 2, d.signalSizePercent)
            assertEquals((MIN_BADGE_SIZE_PERCENT + MAX_BADGE_SIZE_PERCENT) / 2, d.badgeSizePercent)
            assertEquals((MIN_ARC_SIZE_PERCENT + MAX_ARC_SIZE_PERCENT) / 2, d.arcSizePercent)
            assertEquals(1000, relativePercentToWeight(100))
            assertEquals(140, relativePercentToThickness(100))
            for (percent in 50..150) {
                assertEquals(percent, weightToRelativePercent(relativePercentToWeight(percent)))
                assertEquals(percent, thicknessToRelativePercent(relativePercentToThickness(percent)))
            }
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

    private val partKeys = listOf("numberWeight", "badgeWeight", "arcThicknessPercent", "signalThicknessPercent",
        "numberSizePercent", "badgeSizePercent", "arcSizePercent", "signalSizePercent")

    private fun configJson(key: String, value: Any) = StatusBarClusterConfig.DEFAULT.toJson().put(key, value).toString()
}
