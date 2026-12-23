package io.maga.hyperos.dualwallpaper

import android.content.SharedPreferences
import android.os.Bundle
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Properties

const val DUAL_WALLPAPER_PREFS = "maga_dual_wallpaper_prefs"
const val DUAL_TAG = "HyperDualWallpaper"
const val DUAL_ASSET_AUTHORITY = "io.maga.hyperos.dualwallpaper.assets"
const val GLOBAL_DUAL_WALLPAPER_CONFIG = "maga_dual_wallpaper_config"
const val METHOD_GET_PAGE_BLUR_CONFIG = "get_page_blur_config"
const val METHOD_GET_DUAL_CONFIG = "get_dual_wallpaper_config"
const val EXTRA_HAS_CONFIG = "has_config"
const val EXTRA_CONFIG = "config"
const val ACTION_DUAL_WALLPAPER_CHANGED = "io.maga.hyperos.ACTION_DUAL_WALLPAPER_CHANGED"
const val ACTION_DUAL_WALLPAPER_PING = "io.maga.hyperos.ACTION_DUAL_WALLPAPER_PING"
const val ACTION_DUAL_WALLPAPER_TEST_TRANSITION = "io.maga.hyperos.ACTION_DUAL_WALLPAPER_TEST_TRANSITION"
const val DUAL_ACK = 422

enum class WallpaperOrientation { PORTRAIT, LANDSCAPE;
    fun opposite() = if (this == PORTRAIT) LANDSCAPE else PORTRAIT
}

enum class TransitionStyle(val label: String, val summary: String, val shaderId: Int) {
    LIQUID_FLOW("液态流光溶解", "柔焦起雾，双层旋度液态像素流动与虹彩变色，阻尼收束清晰", 0),
    VORTEX_BLOOM("柔焦旋流过渡", "散景柔光叠加轻旋涡折射与冷暖色移，丝滑切入新方向壁纸", 1),
    AURORA_MIST("静谧光晕渐变", "低扰动极光光幕扫过，温和柔焦与色彩过渡，克制耐看", 2),
    INSTANT("即时无动画", "旋转后直接切换目标方向壁纸，不播放额外着色器动画", 3)
}

data class DualWallpaperConfig(
    val enabled: Boolean = false,
    val style: TransitionStyle = TransitionStyle.LIQUID_FLOW,
    val durationMs: Int = 850,
    val flowIntensity: Int = 100,
    val blurPeak: Int = 100,
    val portraitVersion: String = "",
    val landscapeVersion: String = "",
    val debug: Boolean = false
) {
    fun version(o: WallpaperOrientation) = if (o == WallpaperOrientation.PORTRAIT) portraitVersion else landscapeVersion
    private fun scalars() = mapOf<String, Any>("enabled" to enabled, "style" to style.name,
        "durationMs" to durationMs.coerceIn(350,1600), "flowIntensity" to flowIntensity.coerceIn(20,160),
        "blurPeak" to blurPeak.coerceIn(20,150), "debug" to debug)
    fun values() = scalars() + mapOf("portraitVersion" to clean(portraitVersion), "landscapeVersion" to clean(landscapeVersion))
    fun write(prefs: SharedPreferences) = prefs.edit().apply {
        values().forEach { (k,v) -> when (v) {
            is Int -> putInt(k,v)
            is Boolean -> putBoolean(k,v)
            is String -> putString(k,v)
        } }
    }.apply()
    fun bundle() = Bundle().apply {
        this@DualWallpaperConfig.values().forEach { (k,v) -> when (v) {
            is Int -> putInt(k,v)
            is Boolean -> putBoolean(k,v)
            is String -> putString(k,v)
        } }
    }
    fun toProperties(): Properties = Properties().also { properties ->
        values().forEach { (key, value) -> properties.setProperty(key, value.toString()) }
    }
    fun toJsonString(): String = JSONObject(values()).toString()
    fun toBackupJson() = JSONObject(scalars())
    companion object {
        private fun clean(v: Any?) = (v as? String).orEmpty().filter { it in "0123456789abcdefABCDEF_-" }.take(32)
        fun from(p: SharedPreferences) = from(p.all)
        @Suppress("DEPRECATION")
        fun from(b: Bundle) = from(b.keySet().associateWith { b.get(it) })
        fun from(m: Map<String,*>) = DualWallpaperConfig(
            m["enabled"] as? Boolean ?: false,
            TransitionStyle.entries.firstOrNull { it.name == m["style"] } ?: TransitionStyle.LIQUID_FLOW,
            (m["durationMs"] as? Int ?: 850).coerceIn(350,1600),
            (m["flowIntensity"] as? Int ?: 100).coerceIn(20,160),
            (m["blurPeak"] as? Int ?: 100).coerceIn(20,150),
            clean(m["portraitVersion"]), clean(m["landscapeVersion"]), m["debug"] as? Boolean ?: false)
        fun fromProperties(properties: Properties): DualWallpaperConfig = from(mapOf(
            "enabled" to properties.getProperty("enabled")?.toBooleanStrictOrNull(),
            "style" to properties.getProperty("style"),
            "durationMs" to properties.getProperty("durationMs")?.toIntOrNull(),
            "flowIntensity" to properties.getProperty("flowIntensity")?.toIntOrNull(),
            "blurPeak" to properties.getProperty("blurPeak")?.toIntOrNull(),
            "portraitVersion" to properties.getProperty("portraitVersion"),
            "landscapeVersion" to properties.getProperty("landscapeVersion"),
            "debug" to properties.getProperty("debug")?.toBooleanStrictOrNull()
        ))
        fun fromJsonString(raw: String?): DualWallpaperConfig? = runCatching {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) return null
            val tokener = JSONTokener(trimmed)
            val json = tokener.nextValue() as? JSONObject ?: return null
            if (tokener.nextClean() != '\u0000' || json.length() == 0) return null
            val fields = LinkedHashMap<String, Any?>(json.length())
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.get(key)
                fields[key] = if (value === JSONObject.NULL) null else value
            }
            from(fields)
        }.getOrNull()
        fun fromBackupJson(json: JSONObject): DualWallpaperConfig {
            val fields = json.keys().asSequence().associateWith { json.get(it) }
            return from(fields).also { require(it.scalars() == fields) { "横竖屏壁纸配置无效" } }
        }
    }
}
