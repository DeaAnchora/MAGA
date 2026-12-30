package io.maga.hyperos.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureRegistryTest {
    private val defaults = FeatureRegistry.features

    @Test fun registersOnlyRealModulesWithIconsAndScopes() {
        assertEquals(listOf("wallpaper_blur", "dual_wallpaper", "lockscreen_clock", "tablet_home", "toolbox_theme", "hyper_bar", "assistant_shortcut", "notif_priority", "statusbar_cluster", "a11y_hide", "vpn_hide", "interconnect"), defaults.map { it.id })
        assertTrue(defaults.all { it.iconRes != 0 && it.scopes.isNotEmpty() })
    }

    @Test fun groupsInCategoryOrderAndPreservesEntryOrderWithinCategory() {
        val extra = defaults.first().copy(id = "another_wallpaper")
        val result = FeatureRegistry.filterAndGroup(defaults.reversed() + extra, "   ")
        assertEquals(FeatureCategory.entries.toList(), result.map { it.category })
        assertEquals(listOf("toolbox_theme", "tablet_home", "lockscreen_clock", "dual_wallpaper", "wallpaper_blur", "another_wallpaper"), result.first().features.map { it.id })
    }

    @Test fun matchesTitleSubtitleAndCategory() {
        assertEquals(listOf("桌面分页模糊"), matches("桌面分页").map { it.title })
        assertEquals(listOf("wallpaper_blur"), matches("解锁渐入").map { it.id })
        assertEquals(listOf("hyper_bar", "assistant_shortcut"), matches("导航与手势").map { it.id })
    }

    @Test fun matchesKeywordsAndScopesIgnoringCase() {
        assertEquals(listOf("hyper_bar"), matches("  hYpErBaR ").map { it.id })
        assertEquals(listOf("lockscreen_clock", "hyper_bar", "notif_priority", "statusbar_cluster"), matches("COM.ANDROID.SYSTEMUI").map { it.id })
    }

    @Test fun omitsEmptySectionsAndHandlesNoMatches() {
        assertTrue(FeatureRegistry.filterAndGroup(defaults, "no-match").isEmpty())
        assertTrue(FeatureRegistry.filterAndGroup(emptyList(), "").isEmpty())
        assertEquals(1, FeatureRegistry.filterAndGroup(defaults, "小米壁纸").size)
    }

    @Test fun toolboxKeywordsAndCategory() {
        for (query in listOf("视频工具箱","游戏工具箱","侧边栏","毛玻璃","安全中心","TOOLBOX","dock","com.miui.securitycenter")) {
            val feature=matches(query).single()
            assertEquals(FeatureRegistry.TOOLBOX_THEME,feature.id)
            assertEquals(FeatureCategory.DESKTOP_VISUAL,feature.category)
            assertEquals(listOf("com.miui.securitycenter"),feature.scopes)
        }
    }
    @Test fun clusterSearchAndScope() {
        for (keyword in listOf("状态栏信号电量合体", "双卡", "b1", "B2", "B3", "b4")) {
            val entry = matches(keyword).single()
            assertEquals(FeatureRegistry.STATUSBAR_CLUSTER, entry.id)
            assertEquals(FeatureCategory.NOTIFICATION_STATUS, entry.category)
            assertEquals(listOf("com.android.systemui"), entry.scopes)
        }
    }
    @Test fun dualScope() {
        val entry = matches("双壁纸").single()
        assertEquals(FeatureRegistry.DUAL_WALLPAPER,entry.id)
        assertEquals(FeatureCategory.DESKTOP_VISUAL,entry.category)
        assertEquals(listOf("com.miui.miwallpaper"),entry.scopes)
    }
    @Test fun lockClockSearchAndScope() {
        for (query in listOf("锁屏", "时钟", "KeyGuard", "lockscreen", "clock")) {
            val entry = matches(query).single()
            assertEquals(FeatureRegistry.LOCKSCREEN_CLOCK, entry.id)
            assertEquals(FeatureCategory.DESKTOP_VISUAL, entry.category)
            assertEquals(listOf("com.android.systemui"), entry.scopes)
        }
    }
    @Test fun assistantShortcutSearchAndScope() {
        for (query in listOf("Gemini", "小爱", "电源键", "识屏", "画圈搜索", "Circle to Search", "默认助理", "assistant")) {
            val entry = matches(query).single()
            assertEquals(FeatureRegistry.ASSISTANT_SHORTCUT, entry.id)
            assertEquals(FeatureCategory.NAVIGATION_GESTURE, entry.category)
            assertEquals(listOf("android"), entry.scopes)
        }
    }
    @Test fun a11yHideSearchAndScope() {
        for (query in listOf("无障碍", "a11y", "accessibility", "UiAutomation", "GKD")) {
            val entry = matches(query).single()
            assertEquals(FeatureRegistry.A11Y_HIDE, entry.id)
            assertEquals(FeatureCategory.SYSTEM_PRIVACY, entry.category)
            assertEquals(listOf("android"), entry.scopes)
        }
    }
    @Test fun vpnHideSearchAndScope() {
        for (query in listOf("VPN", "代理", "tun0", "Clash", "ConnectivityManager")) {
            val entry = matches(query).single()
            assertEquals(FeatureRegistry.VPN_HIDE, entry.id)
            assertEquals(FeatureCategory.SYSTEM_PRIVACY, entry.category)
            assertEquals(listOf("android"), entry.scopes)
        }
        for (shared in listOf("隐匿", "银行", "防检测")) {
            assertEquals(listOf(FeatureRegistry.A11Y_HIDE, FeatureRegistry.VPN_HIDE), matches(shared).map { it.id })
        }
        assertEquals(
            listOf(FeatureRegistry.A11Y_HIDE, FeatureRegistry.VPN_HIDE, FeatureRegistry.INTERCONNECT),
            matches("系统与隐私").map { it.id },
        )
    }
    @Test fun interconnectSearchAndScope() {
        val expectedScopes = listOf(
            "com.xiaomi.mi_connect_service",
            "com.milink.service",
            "com.xiaomi.mirror",
            "com.miui.mishare.connectivity",
            "com.xiaomi.trustservice",
        )
        for (query in listOf("跨区互联", "互联互通", "小米互传", "碰一碰", "妙享桌面", "MiShare", "MiLink", "MiTrustService", "风险解除", "interconnect", "com.xiaomi.trustservice")) {
            val entry = matches(query).single()
            assertEquals(FeatureRegistry.INTERCONNECT, entry.id)
            assertEquals(FeatureCategory.SYSTEM_PRIVACY, entry.category)
            assertEquals(expectedScopes, entry.scopes)
        }
    }
    private fun matches(query: String) = FeatureRegistry.filterAndGroup(defaults, query).flatMap { it.features }
}
