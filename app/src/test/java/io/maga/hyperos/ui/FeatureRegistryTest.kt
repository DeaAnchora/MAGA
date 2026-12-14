package io.maga.hyperos.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureRegistryTest {
    private val defaults = FeatureRegistry.features

    @Test fun registersOnlyRealModulesWithIconsAndScopes() {
        assertEquals(listOf("wallpaper_blur", "tablet_home", "hyper_bar", "notif_priority"), defaults.map { it.id })
        assertTrue(defaults.all { it.iconRes != 0 && it.scopes.isNotEmpty() })
    }

    @Test fun groupsInCategoryOrderAndPreservesEntryOrderWithinCategory() {
        val extra = defaults.first().copy(id = "another_wallpaper")
        val result = FeatureRegistry.filterAndGroup(defaults.reversed() + extra, "   ")
        assertEquals(FeatureCategory.entries.toList(), result.map { it.category })
        assertEquals(listOf("tablet_home", "wallpaper_blur", "another_wallpaper"), result.first().features.map { it.id })
    }

    @Test fun matchesTitleSubtitleAndCategory() {
        assertEquals(listOf("桌面分页模糊"), matches("桌面分页").map { it.title })
        assertEquals(listOf("wallpaper_blur"), matches("解锁渐入").map { it.id })
        assertEquals(listOf("hyper_bar"), matches("导航与手势").map { it.id })
    }

    @Test fun matchesKeywordsAndScopesIgnoringCase() {
        assertEquals(listOf("hyper_bar"), matches("  hYpErBaR ").map { it.id })
        assertEquals(listOf("hyper_bar", "notif_priority"), matches("COM.ANDROID.SYSTEMUI").map { it.id })
    }

    @Test fun omitsEmptySectionsAndHandlesNoMatches() {
        assertTrue(FeatureRegistry.filterAndGroup(defaults, "no-match").isEmpty())
        assertTrue(FeatureRegistry.filterAndGroup(emptyList(), "").isEmpty())
        assertEquals(1, FeatureRegistry.filterAndGroup(defaults, "小米壁纸").size)
    }

    private fun matches(query: String) = FeatureRegistry.filterAndGroup(defaults, query).flatMap { it.features }
}
