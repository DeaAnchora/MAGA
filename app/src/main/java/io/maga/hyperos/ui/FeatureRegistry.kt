package io.maga.hyperos.ui

import androidx.annotation.DrawableRes
import io.maga.hyperos.R

/** Declaration order is the order used by the module catalog. */
enum class FeatureCategory(val title: String) {
    DESKTOP_VISUAL("桌面与视觉"),
    NAVIGATION_GESTURE("导航与手势"),
    NOTIFICATION_STATUS("通知与状态栏"),
}

data class FeatureDescriptor(
    val id: String,
    val category: FeatureCategory,
    val title: String,
    val subtitle: String,
    val keywords: List<String>,
    val scopes: List<String>,
    @DrawableRes val iconRes: Int,
)

data class FeatureSection(val category: FeatureCategory, val features: List<FeatureDescriptor>)

object FeatureRegistry {
    const val WALLPAPER_BLUR = "wallpaper_blur"
    const val TABLET_HOME = "tablet_home"
    const val HYPER_BAR = "hyper_bar"
    const val NOTIF_PRIORITY = "notif_priority"

    val features = listOf(
        FeatureDescriptor(WALLPAPER_BLUR, FeatureCategory.DESKTOP_VISUAL, "桌面分页模糊",
            "逐页设置壁纸模糊与解锁渐入", listOf("壁纸", "wallpaper", "blur", "滑动信号", "小米壁纸"),
            listOf("com.miui.miwallpaper"), R.drawable.ic_mod_wallpaper),
        FeatureDescriptor(TABLET_HOME, FeatureCategory.DESKTOP_VISUAL, "平板桌面",
            "单应用图标放大与文件夹占格调整", listOf("HYOS", "图标", "文件夹", "拖拽"),
            listOf("android", "com.miui.home"), R.drawable.ic_mod_wallpaper),
        FeatureDescriptor(HYPER_BAR, FeatureCategory.NAVIGATION_GESTURE, "小白条优化",
            "按应用控制手势提示线与背景", listOf("HyperBar", "底部栏", "全面屏", "IME", "扫描", "系统框架", "系统界面"),
            listOf("android", "com.android.systemui"), R.drawable.ic_mod_bar),
        FeatureDescriptor(NOTIF_PRIORITY, FeatureCategory.NOTIFICATION_STATUS, "通知优先级",
            "恢复应用置顶与通知渠道四档重要程度", listOf("notification", "优先", "紧急", "系统设置", "系统界面"),
            listOf("com.android.settings", "com.android.systemui"), R.drawable.ic_mod_notif),
    )

    fun byId(id: String?) = features.firstOrNull { it.id == id }

    fun filterAndGroup(features: List<FeatureDescriptor>, query: String): List<FeatureSection> {
        val needle = query.trim()
        val grouped = features.filter { feature ->
            needle.isEmpty() || sequenceOf(feature.title, feature.subtitle, feature.category.title)
                .plus(feature.keywords).plus(feature.scopes).any { it.contains(needle, ignoreCase = true) }
        }.groupBy { it.category }
        return FeatureCategory.entries.mapNotNull { category ->
            grouped[category]?.let { FeatureSection(category, it) }
        }
    }
}
