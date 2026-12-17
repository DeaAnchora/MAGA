package io.maga.hyperos.core

import io.maga.hyperos.pageblur.Config
import io.maga.hyperos.statusbar.*
import org.json.JSONObject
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
        for (style in ClusterStyle.entries) {
            val cluster = StatusBarClusterConfig(true, style, ClusterColorMode.ALWAYS_GREEN, 120, NetworkSlotMode.MERGE_WIFI,
                numberWeight = 990, badgeWeight = 720, arcThicknessPercent = 135, signalThicknessPercent = 80)
            val parsed = MagaConfigBackup.parse(MagaConfigBackup.encode(bar,page,n,"1.2",123L,cluster=cluster))
            assertEquals(cluster, parsed.statusBarCluster)
            assertTrue(parsed.description().contains(style.label))
            assertEquals(cluster, parsed.clusterToApply(ConfigBackup.ImportMode.REPLACE))
            assertNull(parsed.clusterToApply(ConfigBackup.ImportMode.MERGE_KEEP_LOCAL))
        }
    }
    @Test fun legacyClusterSectionDefaultsMissingThicknessOnReplace() {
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
