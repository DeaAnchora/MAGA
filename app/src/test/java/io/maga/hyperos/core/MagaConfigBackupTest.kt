package io.maga.hyperos.core

import io.maga.hyperos.pageblur.Config
import io.maga.hyperos.statusbar.*
import org.json.JSONObject
import io.maga.hyperos.dualwallpaper.DualWallpaperConfig
import io.maga.hyperos.toolbox.ToolboxThemeStore.*
import org.junit.Assert.*
import org.junit.Test

class MagaConfigBackupTest {
    private val bar=ConfigModel.defaults()
    private val page=Config(maxRadius=34,darkening=60,pageBlurStates="101",keepSpan=false)
    private val n=MagaConfigBackup.Notifications(false,true,setOf("org.b","org.a"))
    @Test fun toolboxDefaultsAndBounds() {
        assertEquals("maga_toolbox_mode",MODE);assertEquals("maga_toolbox_normal_sidebar",NORMAL)
        assertEquals(listOf(0,1,2),listOf(MODE_OFF,MODE_DARK,MODE_LIQUID_GLASS))
        assertEquals(0,DEFAULT.mode());assertFalse(DEFAULT.normalSidebar())
        for(m in listOf(-1,3,Int.MAX_VALUE,Int.MIN_VALUE)) assertEquals(DEFAULT,io.maga.hyperos.toolbox.ToolboxThemeStore.Config(m,false))
    }
    @Test fun toolboxRoundTripAndPreview() {
        for(m in 0..2) for(side in listOf(false,true)) {
            val theme=io.maga.hyperos.toolbox.ToolboxThemeStore.Config(m,side)
            val data=MagaConfigBackup.encode(bar,page,n,"1.2",123L,theme)
            val parsed=MagaConfigBackup.parse(data)
            assertEquals(theme,parsed.toolboxTheme);assertTrue(parsed.description().contains(theme.label()))
        }
    }
    @Test fun oldBackupPreservesToolbox() {
        assertNull(MagaConfigBackup.parse(file()).toolboxTheme)
        assertNull(MagaConfigBackup.parse(bar.toJson()).toolboxTheme)
    }
    @Test fun rejectsInvalidToolbox() {
        for(mode in listOf(-1,3,"1",false,1.5)) reject { it.put("toolboxTheme",JSONObject().put("mode",mode).put("normalSidebar",true)) }
        reject { it.put("toolboxTheme",JSONObject().put("mode",1).put("normalSidebar",1)) }
        reject { it.put("toolboxTheme",JSONObject.NULL) }
    }
    @Test fun clusterRoundTripPreviewAndApplyModes() {
        for (style in ClusterStyle.entries) for (proportion in ClusterProportion.entries) {
            val cluster = StatusBarClusterConfig(true, style, ClusterColorMode.ALWAYS_GREEN, 120, NetworkSlotMode.MERGE_WIFI,
                numberWeight = 990, badgeWeight = 720, arcThicknessPercent = 135, signalThicknessPercent = 80,
                proportion = proportion, numberSizePercent = 125, badgeSizePercent = 150,
                    arcSizePercent = 74, signalSizePercent = 65)
            val data = MagaConfigBackup.encode(bar,page,n,"1.2",123L,cluster=cluster)
            assertEquals(14, JSONObject(data).getJSONObject("statusBarCluster").length())
            val parsed = MagaConfigBackup.parse(data)
            assertEquals(cluster, parsed.statusBarCluster)
            assertTrue(parsed.description().contains(style.label))
            assertTrue(parsed.description().contains(proportion.label))
            assertEquals(cluster, parsed.clusterToApply(ConfigBackup.ImportMode.REPLACE))
            assertNull(parsed.clusterToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
        }
    }
    @Test fun legacyV12ClusterSectionDefaultsMissingSizesAndProportionOnReplace() {
        val expected = StatusBarClusterConfig(true, ClusterStyle.B2_CONCENTRIC_ARCS,
            ClusterColorMode.ALWAYS_GREEN, 115, NetworkSlotMode.HIDE_CELL_ON_WIFI,
            numberWeight = 990, badgeWeight = 720, arcThicknessPercent = 135, signalThicknessPercent = 80,
            proportion = ClusterProportion.COMPACT)
        val legacy = expected.copy(proportion = ClusterProportion.WIDE).toJson().apply {
            for (part in listOf("number", "badge", "arc", "signal")) remove(part + "SizePercent")
        }
        assertEquals(10, legacy.length())
        assertEquals(expected.copy(proportion = ClusterProportion.WIDE),
            MagaConfigBackup.parse(JSONObject(file()).put("statusBarCluster", legacy).toString()).statusBarCluster)
        legacy.remove("proportion")
        val parsed = MagaConfigBackup.parse(JSONObject(file()).put("statusBarCluster", legacy).toString())
        assertEquals(expected, parsed.clusterToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(parsed.clusterToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
    }
    @Test fun legacyClusterSectionDefaultsMissingThicknessAndProportionOnReplace() {
        val legacy = JSONObject()
            .put("enabled", true).put("style", "B2_CONCENTRIC_ARCS").put("colorMode", "ALWAYS_GREEN")
            .put("scalePercent", 115).put("networkSlotMode", "HIDE_CELL_ON_WIFI")
        val parsed = MagaConfigBackup.parse(JSONObject(file()).put("statusBarCluster", legacy).toString())
        assertEquals(StatusBarClusterConfig(true, ClusterStyle.B2_CONCENTRIC_ARCS,
            ClusterColorMode.ALWAYS_GREEN, 115, NetworkSlotMode.HIDE_CELL_ON_WIFI,
            numberWeight = 1000, badgeWeight = 1000, arcThicknessPercent = 140, signalThicknessPercent = 140),
            parsed.clusterToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(parsed.clusterToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
    }
    @Test fun absentClusterPreservesLocalAndInvalidClusterIsRejected() {
        for (data in listOf(file(),bar.toJson(),ConfigBackup.export(bar,"1.1",123))) {
            assertNull(MagaConfigBackup.parse(data).clusterToApply(ConfigBackup.ImportMode.REPLACE))
        }
        reject { it.put("statusBarCluster",JSONObject.NULL) }
        reject { it.put("statusBarCluster",StatusBarClusterConfig.DEFAULT.toJson().put("style","BAD")) }
        reject { it.put("statusBarCluster",StatusBarClusterConfig.DEFAULT.toJson().apply { remove("networkSlotMode") }) }
        reject { it.put("statusBarCluster",StatusBarClusterConfig.DEFAULT.toJson().put("numberWeight", "850")) }
    }
    @Test fun validateClusterPartFieldsInBackup() {
        val ranges = mapOf("numberWeight" to 500..1500, "badgeWeight" to 500..1500,
            "arcThicknessPercent" to 70..210, "signalThicknessPercent" to 70..210,
            "numberSizePercent" to 60..140, "badgeSizePercent" to 50..150,
            "arcSizePercent" to 70..130, "signalSizePercent" to 60..140)
        for ((key, range) in ranges) {
            val cluster = StatusBarClusterConfig.DEFAULT.toJson()
            for (value in listOf("100", 100.5, true, JSONObject.NULL)) {
                reject { it.put("statusBarCluster", cluster.put(key, value)) }
            }
            for (value in listOf<Number>(Int.MIN_VALUE, Int.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE)) {
                val raw = JSONObject(file()).put("statusBarCluster", cluster.put(key, value)).toString()
                val parsed = MagaConfigBackup.parse(raw).statusBarCluster!!
                assertEquals(if (value.toLong() < 0) range.first else range.last, parsed.toJson().getInt(key))
            }
        }
    }

    @Test fun rejectsInvalidClusterProportionInBackup() {
        for (value in listOf(1, true, JSONObject(), "UNKNOWN", JSONObject.NULL)) {
            reject { it.put("statusBarCluster", StatusBarClusterConfig.DEFAULT.toJson().put("proportion", value)) }
        }
    }
    @Test fun dualBackupOnlyReplacesScalars() {
        assertNull(MagaConfigBackup.parse(file()).dualWallpaper)
        assertNull(MagaConfigBackup.parse(bar.toJson()).dualWallpaper)
        val src = DualWallpaperConfig(enabled=true,portraitVersion="abcdef",landscapeVersion="123456")
        val data = MagaConfigBackup.encode(bar,page,n,"1",10L,dualWallpaper=src)
        assertFalse(data.contains("portraitVersion"))
        assertFalse(data.contains("landscapeVersion"))
        val parsed = MagaConfigBackup.parse(data)
        val local = DualWallpaperConfig(portraitVersion="aa",landscapeVersion="bb")
        assertEquals(local.copy(enabled=true),parsed.dualToApply(ConfigBackup.ImportMode.REPLACE,local))
        assertNull(parsed.dualToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL,local))
        reject { it.put("dualWallpaper",src.toBackupJson().put("enabled","true")) }
        reject { it.put("dualWallpaper",JSONObject.NULL) }
    }
    @Test fun lockClockRoundTripAndLegacy() {
        val config = io.maga.hyperos.lockclock.LockscreenClockConfig(true, false, -24, 50, 30, 26, true)
        val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar,page,n,"1",10L,lockscreenClock=config))
        assertEquals(config, parsed.lockscreenClockToApply(ConfigBackup.ImportMode.REPLACE))
        assertTrue(parsed.description().contains(config.summaryText()))
        assertNull(parsed.lockscreenClockToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
        assertNull(MagaConfigBackup.parse(file()).lockscreenClockToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(MagaConfigBackup.parse(bar.toJson()).lockscreenClock)
    }
    @Test fun rejectsInvalidClockSection() {
        val config = io.maga.hyperos.lockclock.LockscreenClockConfig.DEFAULT
        reject { it.put("lockscreenClock", JSONObject.NULL) }
        reject { it.put("lockscreenClock", config.toJson().put("enabled", "true")) }
        reject { it.put("lockscreenClock", config.toJson().put("landscapeOffsetY", 66)) }
    }
    @Test fun assistantShortcutRoundTripAndLegacy() {
        val config = io.maga.hyperos.assistant.AssistantShortcutConfig(
            powerLongPress = true,
            gesturePillLongPress = true,
            pillLongPressAction = io.maga.hyperos.assistant.ScreenTriggerAction.CIRCLE_TO_SEARCH,
            gesturePillDoubleTap = true,
            pillDoubleTapAction = io.maga.hyperos.assistant.ScreenTriggerAction.GEMINI_OVERLAY,
            debug = true,
            restrictXiaoAiBackground = true,
        )
        val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar, page, n, "1", 10L, assistantShortcut = config))
        assertEquals(config, parsed.assistantShortcut)
        assertEquals(config, parsed.assistantShortcutToApply(ConfigBackup.ImportMode.REPLACE))
        assertTrue(parsed.description().contains(config.summaryText()))
        assertTrue(parsed.description().contains("精简小爱后台"))
        assertNull(parsed.assistantShortcutToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
        assertNull(MagaConfigBackup.parse(file()).assistantShortcutToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(MagaConfigBackup.parse(bar.toJson()).assistantShortcut)

        // Legacy backup without restrictXiaoAiBackground defaults to false.
        val legacyObj = JSONObject(MagaConfigBackup.encode(bar, page, n, "1", 10L, assistantShortcut = config))
        legacyObj.getJSONObject("assistantShortcut").remove("restrictXiaoAiBackground")
        val legacyParsed = MagaConfigBackup.parse(legacyObj.toString())
        assertEquals(config.copy(restrictXiaoAiBackground = false), legacyParsed.assistantShortcut)
    }
    @Test fun rejectsInvalidAssistantShortcutSection() {
        val config = io.maga.hyperos.assistant.AssistantShortcutConfig.DEFAULT
        reject { it.put("assistantShortcut", JSONObject.NULL) }
        reject { it.put("assistantShortcut", config.toJson().put("powerLongPress", "true")) }
        reject { it.put("assistantShortcut", config.toJson().put("restrictXiaoAiBackground", "true")) }
        reject { it.put("assistantShortcut", config.toJson().put("pillLongPressAction", "BAD")) }
        reject { it.put("assistantShortcut", config.toJson().apply { remove("debug") }) }
    }
    @Test fun accessibilityHideRoundTripMergeAndLegacy() {
        val incoming = io.maga.hyperos.a11yhide.AccessibilityHideConfig(
            enabled = true,
            packages = setOf("com.emiratesnbd.android", "com.bank.b"),
            hideInstalledThirdParty = false,
            debug = true,
        )
        val local = io.maga.hyperos.a11yhide.AccessibilityHideConfig(
            enabled = false,
            packages = setOf("com.bank.a", "com.emiratesnbd.android"),
            hideInstalledThirdParty = true,
            debug = false,
        )
        val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar, page, n, "1", 10L, accessibilityHide = incoming))
        assertEquals(incoming.normalized(), parsed.accessibilityHide)
        assertTrue(parsed.description().contains(incoming.summaryText()))
        assertEquals(
            incoming.normalized(),
            parsed.accessibilityHideToApply(ConfigBackup.ImportMode.REPLACE, local),
        )
        // MERGE_KEEP_LOCAL preserves local scalar switches and unions packages.
        assertEquals(
            local.copy(packages = setOf("com.bank.a", "com.bank.b", "com.emiratesnbd.android")).normalized(),
            parsed.accessibilityHideToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL, local),
        )
        // Legacy backups without accessibilityHide keep local config unchanged.
        assertNull(MagaConfigBackup.parse(file()).accessibilityHide)
        assertNull(MagaConfigBackup.parse(file()).accessibilityHideToApply(ConfigBackup.ImportMode.REPLACE, local))
        assertNull(MagaConfigBackup.parse(bar.toJson()).accessibilityHide)
    }
    @Test fun rejectsInvalidAccessibilityHideSection() {
        val config = io.maga.hyperos.a11yhide.AccessibilityHideConfig.DEFAULT
        reject { it.put("accessibilityHide", JSONObject.NULL) }
        reject { it.put("accessibilityHide", config.toJson().put("enabled", "true")) }
        reject { it.put("accessibilityHide", config.toJson().put("hideInstalledThirdParty", 1)) }
        reject { it.put("accessibilityHide", config.toJson().put("debug", "false")) }
        reject { it.put("accessibilityHide", config.toJson().put("packages", "com.emiratesnbd.android")) }
        reject { it.put("accessibilityHide", config.toJson().put("packages", org.json.JSONArray().put("io.maga.hyperos"))) }
        reject { it.put("accessibilityHide", config.toJson().put("packages", org.json.JSONArray().put("android"))) }
        reject { it.put("accessibilityHide", config.toJson().put("packages", org.json.JSONArray().put("bad pkg"))) }
        reject { it.put("accessibilityHide", config.toJson().apply { remove("debug") }) }
    }
    @Test fun vpnHideRoundTripMergeAndLegacy() {
        val incoming = io.maga.hyperos.vpnhide.VpnHideConfig(
            enabled = true,
            packages = setOf("com.emiratesnbd.android", "com.bank.b"),
            debug = true,
        )
        val local = io.maga.hyperos.vpnhide.VpnHideConfig(
            enabled = false,
            packages = setOf("com.bank.a", "com.emiratesnbd.android"),
            debug = false,
        )
        val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar, page, n, "1", 10L, vpnHide = incoming))
        assertEquals(incoming.normalized(), parsed.vpnHide)
        assertTrue(parsed.description().contains(incoming.summaryText()))
        assertEquals(
            incoming.normalized(),
            parsed.vpnHideToApply(ConfigBackup.ImportMode.REPLACE, local),
        )
        // MERGE_KEEP_LOCAL preserves local scalar switches and unions packages.
        assertEquals(
            local.copy(packages = setOf("com.bank.a", "com.bank.b", "com.emiratesnbd.android")).normalized(),
            parsed.vpnHideToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL, local),
        )
        // Legacy backups without vpnHide keep local config unchanged.
        assertNull(MagaConfigBackup.parse(file()).vpnHide)
        assertNull(MagaConfigBackup.parse(file()).vpnHideToApply(ConfigBackup.ImportMode.REPLACE, local))
        assertNull(MagaConfigBackup.parse(bar.toJson()).vpnHide)
    }
    @Test fun rejectsInvalidVpnHideSection() {
        val config = io.maga.hyperos.vpnhide.VpnHideConfig.DEFAULT
        reject { it.put("vpnHide", JSONObject.NULL) }
        reject { it.put("vpnHide", config.toJson().put("enabled", "true")) }
        reject { it.put("vpnHide", config.toJson().put("debug", "false")) }
        reject { it.put("vpnHide", config.toJson().put("packages", "com.emiratesnbd.android")) }
        reject { it.put("vpnHide", config.toJson().put("packages", org.json.JSONArray().put("io.maga.hyperos"))) }
        reject { it.put("vpnHide", config.toJson().put("packages", org.json.JSONArray().put("android"))) }
        reject { it.put("vpnHide", config.toJson().put("packages", org.json.JSONArray().put("com.android.vpndialogs"))) }
        reject { it.put("vpnHide", config.toJson().put("packages", org.json.JSONArray().put("bad pkg"))) }
        reject { it.put("vpnHide", config.toJson().apply { remove("debug") }) }
    }
    @Test fun interconnectRoundTripApplyModesAndLegacy() {
        val incoming = io.maga.hyperos.interconnect.InterconnectConfig(
            regionUnlockEnabled = true,
            regionTargetMode = "cn",
            mishareTapUnlockEnabled = true,
            disableTrustRiskEnabled = true,
            debug = true,
        )
        val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar, page, n, "1.7.0", 10L, interconnect = incoming))
        assertEquals(incoming.normalized(), parsed.interconnect)
        assertTrue(parsed.description().contains(incoming.summaryText()))
        assertEquals(incoming.normalized(), parsed.interconnectToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(parsed.interconnectToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
        // Legacy backups without interconnect leave local settings untouched.
        assertNull(MagaConfigBackup.parse(file()).interconnect)
        assertNull(MagaConfigBackup.parse(file()).interconnectToApply(ConfigBackup.ImportMode.REPLACE))
        assertNull(MagaConfigBackup.parse(bar.toJson()).interconnect)
    }
    @Test fun rejectsInvalidInterconnectSection() {
        val config = io.maga.hyperos.interconnect.InterconnectConfig.DEFAULT
        reject { it.put("interconnect", JSONObject.NULL) }
        reject { it.put("interconnect", config.toJson().put("regionUnlockEnabled", "true")) }
        reject { it.put("interconnect", config.toJson().put("regionTargetMode", "eu")) }
        reject { it.put("interconnect", config.toJson().put("mishareTapUnlockEnabled", 1)) }
        reject { it.put("interconnect", config.toJson().put("disableTrustRiskEnabled", "false")) }
        reject { it.put("interconnect", config.toJson().apply { remove("debug") }) }
    }
    private fun file()=MagaConfigBackup.encode(bar,page,n,"1.0.0",123L)
    private fun reject(change:(JSONObject)->Unit){val obj=JSONObject(file());change(obj);assertThrows(IllegalArgumentException::class.java){MagaConfigBackup.parse(obj.toString())}}
    @Test fun allSectionsRoundTrip(){val parsed=MagaConfigBackup.parse("\uFEFF"+file());assertEquals(page,parsed.page);assertEquals(n,parsed.notifications);assertEquals(bar.toJson(),parsed.config().toJson());assertEquals(123L,parsed.exportedAt())}
    @Test fun acceptsLegacyWrapped(){val parsed=MagaConfigBackup.parse(ConfigBackup.export(bar,"1.1.3",123));assertNull(parsed.page);assertNull(parsed.notifications);assertTrue(parsed.wrappedFormat())}
    @Test fun acceptsLegacyBare(){assertFalse(MagaConfigBackup.parse(bar.toJson()).wrappedFormat())}
    @Test fun mergeKeepsLocalSwitchesAndCombinesPackages(){val local=MagaConfigBackup.Notifications(true,false,setOf("org.c"));assertEquals(local.copy(pins=setOf("org.c","org.a","org.b")),n.merge(local))}
    @Test fun rejectsFutureVersions(){reject{it.put("version",2)}}
    @Test fun requiresAllThreeSections(){for(k in listOf("pageBlur","hyperBar","notifPriority"))reject{it.remove(k)}}
    @Test fun rejectsClampedOrDefaultedPageValues(){reject{it.getJSONObject("pageBlur").put("maxRadius",120)};reject{it.getJSONObject("pageBlur").remove("enabled")}}
    @Test fun rejectsCoercedSwitchAndIllegalPins(){reject{it.getJSONObject("notifPriority").put("pinEnabled","false")};reject{it.getJSONObject("notifPriority").getJSONArray("pins").put("bad name")}}
    @Test fun rejectsTrailingDataAndOversize(){for(text in listOf(file()+" !","x".repeat(ConfigBackup.MAX_BACKUP_BYTES+1)))assertThrows(IllegalArgumentException::class.java){MagaConfigBackup.parse(text)}}
}
