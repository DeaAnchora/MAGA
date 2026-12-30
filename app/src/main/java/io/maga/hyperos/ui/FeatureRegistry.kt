package io.maga.hyperos.ui

import androidx.annotation.DrawableRes
import io.maga.hyperos.R

/** Declaration order is the order used by the module catalog. */
enum class FeatureCategory(val title: String) {
    DESKTOP_VISUAL("桌面与视觉"),
    NAVIGATION_GESTURE("导航与手势"),
    NOTIFICATION_STATUS("通知与状态栏"),
    SYSTEM_PRIVACY("系统与隐私"),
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
    const val DUAL_WALLPAPER = "dual_wallpaper"
    const val LOCKSCREEN_CLOCK = "lockscreen_clock"
    const val TOOLBOX_THEME = "toolbox_theme"
    const val TABLET_HOME = "tablet_home"
    const val HYPER_BAR = "hyper_bar"
    const val ASSISTANT_SHORTCUT = "assistant_shortcut"
    const val NOTIF_PRIORITY = "notif_priority"
    const val STATUSBAR_CLUSTER = "statusbar_cluster"
    const val A11Y_HIDE = "a11y_hide"
    const val VPN_HIDE = "vpn_hide"
    const val INTERCONNECT = "interconnect"

    val features = listOf(
        FeatureDescriptor(WALLPAPER_BLUR, FeatureCategory.DESKTOP_VISUAL, "桌面分页模糊",
            "逐页设置壁纸模糊与解锁渐入", listOf("壁纸", "wallpaper", "blur", "滑动信号", "小米壁纸"),
            listOf("com.miui.miwallpaper"), R.drawable.ic_mod_wallpaper),
        FeatureDescriptor(DUAL_WALLPAPER, FeatureCategory.DESKTOP_VISUAL, "横竖屏独立壁纸",
            "分别选择竖屏与横屏壁纸，旋转时柔焦流动", listOf("双壁纸", "液态流光", "dual wallpaper", "小米壁纸"),
            listOf("com.miui.miwallpaper"), R.drawable.ic_mod_dual_wallpaper),
        FeatureDescriptor(LOCKSCREEN_CLOCK, FeatureCategory.DESKTOP_VISUAL, "平板锁屏时钟位置",
            "分别自定义竖屏与横屏锁屏时钟位置", listOf("锁屏", "时钟", "位置", "平板", "横竖屏", "lockscreen", "clock", "keyguard", "系统界面"),
            listOf("com.android.systemui"), R.drawable.ic_mod_lockscreen_clock),
        FeatureDescriptor(TABLET_HOME, FeatureCategory.DESKTOP_VISUAL, "平板桌面",
            "单应用图标放大与文件夹占格调整", listOf("HYOS", "图标", "文件夹", "拖拽"),
            listOf("android", "com.miui.home"), R.drawable.ic_mod_wallpaper),
        FeatureDescriptor(TOOLBOX_THEME, FeatureCategory.DESKTOP_VISUAL, "工具箱配色统一",
            "统一视频工具箱、游戏工具箱与侧边栏材质", listOf("视频工具箱", "游戏工具箱", "侧边栏", "毛玻璃", "安全中心", "toolbox", "dock"),
            listOf("com.miui.securitycenter"), R.drawable.ic_mod_toolbox),
        FeatureDescriptor(HYPER_BAR, FeatureCategory.NAVIGATION_GESTURE, "小白条优化",
            "按应用控制手势提示线与背景", listOf("HyperBar", "底部栏", "全面屏", "IME", "扫描", "系统框架", "系统界面"),
            listOf("android", "com.android.systemui"), R.drawable.ic_mod_bar),
        FeatureDescriptor(ASSISTANT_SHORTCUT, FeatureCategory.NAVIGATION_GESTURE, "默认助理与识屏唤醒",
            "长按电源键与小白条长按/双击唤起 Gemini 或画圈搜索",
            listOf("Gemini", "小爱", "超级小爱", "电源键", "小白条", "识屏", "画圈搜索", "Circle to Search", "默认助理", "语音助手", "后台精简", "省电", "assistant"),
            listOf("android"), R.drawable.ic_mod_assistant),
        FeatureDescriptor(NOTIF_PRIORITY, FeatureCategory.NOTIFICATION_STATUS, "通知优先级",
            "恢复应用置顶与通知渠道四档重要程度", listOf("notification", "优先", "紧急", "系统设置", "系统界面"),
            listOf("com.android.settings", "com.android.systemui"), R.drawable.ic_mod_notif),
        FeatureDescriptor(STATUSBAR_CLUSTER, FeatureCategory.NOTIFICATION_STATUS, "状态栏信号电量合体",
            "将双卡信号、电池和网络制式合为一枚图标", listOf("信号电量", "双卡", "电池", "Wi-Fi", "B1", "B2", "B3", "B4"),
            listOf("com.android.systemui"), R.drawable.ic_mod_statusbar_cluster),
        FeatureDescriptor(A11Y_HIDE, FeatureCategory.SYSTEM_PRIVACY, "无障碍状态隐匿",
            "在系统框架层向指定应用隐藏无障碍与 UiAutomation 状态",
            listOf("无障碍", "隐匿", "银行", "a11y", "accessibility", "UiAutomation", "GKD", "防检测", "系统框架"),
            listOf("android"), R.drawable.ic_mod_a11y_hide),
        FeatureDescriptor(VPN_HIDE, FeatureCategory.SYSTEM_PRIVACY, "VPN 状态隐匿",
            "在系统框架层向指定应用隐藏 VPN 与 tun0 网络状态",
            listOf("VPN", "代理", "隐匿", "tun0", "Clash", "ConnectivityManager", "银行", "防检测", "系统框架"),
            listOf("android"), R.drawable.ic_mod_vpn_hide),
        FeatureDescriptor(INTERCONNECT, FeatureCategory.SYSTEM_PRIVACY, "跨区互联与风险解除",
            "解除小米互联互通跨区限制、互传碰一碰与 MiTrustService 风险拦截",
            listOf("跨区互联", "互联互通", "小米互传", "碰一碰", "妙享桌面", "投屏", "MiShare", "MiLink", "MiTrustService", "风险解除", "interconnect"),
            listOf(
                "com.xiaomi.mi_connect_service",
                "com.milink.service",
                "com.xiaomi.mirror",
                "com.miui.mishare.connectivity",
                "com.xiaomi.trustservice",
            ), R.drawable.ic_mod_interconnect),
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
