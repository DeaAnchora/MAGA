package io.maga.hyperos.statusbar

import org.json.JSONObject
import java.util.Locale

enum class ClusterStyle(val label: String) {
    B1_STEPPED_BARS("B1 · 镜像阶梯微柱"),
    B2_CONCENTRIC_ARCS("B2 · 同心弧形刻度"),
    B3_TAPERED_DOTS_PILL("B3 · 渐进斜点+胶囊5G"),
    B4_DUAL_CAPSULES("B4 · 精工双层微胶囊"),
}

enum class ClusterColorMode(val label: String) { ADAPTIVE("自适应"), ALWAYS_GREEN("常绿强调") }
enum class NetworkSlotMode(val label: String) {
    ALWAYS_CELL("总是显示移动制式"),
    HIDE_CELL_ON_WIFI("连 Wi-Fi 时隐藏制式"),
    MERGE_WIFI("合并 Wi-Fi"),
}

data class StatusBarClusterConfig(
    val enabled: Boolean = false,
    val style: ClusterStyle = ClusterStyle.B3_TAPERED_DOTS_PILL,
    val colorMode: ClusterColorMode = ClusterColorMode.ADAPTIVE,
    val scalePercent: Int = DEFAULT_SCALE,
    val networkSlotMode: NetworkSlotMode = NetworkSlotMode.MERGE_WIFI,
    val numberWeight: Int = DEFAULT_NUMBER_WEIGHT,
    val badgeWeight: Int = DEFAULT_BADGE_WEIGHT,
    val arcThicknessPercent: Int = DEFAULT_THICKNESS_PERCENT,
    val signalThicknessPercent: Int = DEFAULT_THICKNESS_PERCENT,
) {
    fun normalized() = copy(
        scalePercent = scalePercent.coerceIn(MIN_SCALE, MAX_SCALE),
        numberWeight = numberWeight.coerceIn(MIN_TEXT_WEIGHT, MAX_TEXT_WEIGHT),
        badgeWeight = badgeWeight.coerceIn(MIN_TEXT_WEIGHT, MAX_TEXT_WEIGHT),
        arcThicknessPercent = arcThicknessPercent.coerceIn(MIN_THICKNESS_PERCENT, MAX_THICKNESS_PERCENT),
        signalThicknessPercent = signalThicknessPercent.coerceIn(MIN_THICKNESS_PERCENT, MAX_THICKNESS_PERCENT),
    )

    fun toJson(): JSONObject = with(normalized()) {
        JSONObject().put("enabled", enabled).put("style", style.name)
            .put("colorMode", colorMode.name).put("scalePercent", scalePercent)
            .put("networkSlotMode", networkSlotMode.name)
            .put("numberWeight", numberWeight).put("badgeWeight", badgeWeight)
            .put("arcThicknessPercent", arcThicknessPercent).put("signalThicknessPercent", signalThicknessPercent)
    }

    companion object {
        const val MIN_SCALE = 85
        const val MAX_SCALE = 120
        const val DEFAULT_SCALE = 100
        const val MIN_TEXT_WEIGHT = 500
        const val MAX_TEXT_WEIGHT = 1000
        const val DEFAULT_NUMBER_WEIGHT = 1000
        const val DEFAULT_BADGE_WEIGHT = 1000
        const val MIN_THICKNESS_PERCENT = 70
        const val MAX_THICKNESS_PERCENT = 140
        const val DEFAULT_THICKNESS_PERCENT = 140
        val DEFAULT = StatusBarClusterConfig()

        fun decode(raw: String?) = if (raw.isNullOrBlank()) DEFAULT else
            runCatching { fromJson(JSONObject(raw)) }.getOrDefault(DEFAULT)

        /** The original fields are required; only absent legacy thickness fields get defaults. */
        fun fromJson(json: JSONObject): StatusBarClusterConfig {
            val scale = json.get("scalePercent")
            require(scale is Int || scale is Long) { "状态栏缩放必须为整数" }
            return StatusBarClusterConfig(
                json.get("enabled") as Boolean,
                ClusterStyle.valueOf(json.get("style") as String),
                ClusterColorMode.valueOf(json.get("colorMode") as String),
                (scale as Number).toLong().coerceIn(MIN_SCALE.toLong(), MAX_SCALE.toLong()).toInt(),
                NetworkSlotMode.valueOf(json.get("networkSlotMode") as String),
                optionalInt(json, "numberWeight", DEFAULT_NUMBER_WEIGHT, MIN_TEXT_WEIGHT, MAX_TEXT_WEIGHT),
                optionalInt(json, "badgeWeight", DEFAULT_BADGE_WEIGHT, MIN_TEXT_WEIGHT, MAX_TEXT_WEIGHT),
                optionalInt(json, "arcThicknessPercent", DEFAULT_THICKNESS_PERCENT, MIN_THICKNESS_PERCENT, MAX_THICKNESS_PERCENT),
                optionalInt(json, "signalThicknessPercent", DEFAULT_THICKNESS_PERCENT, MIN_THICKNESS_PERCENT, MAX_THICKNESS_PERCENT),
            )
        }

        private fun optionalInt(json: JSONObject, key: String, default: Int, min: Int, max: Int): Int {
            if (!json.has(key)) return default
            val value = json.get(key)
            require(value is Int || value is Long) { "$key 必须为整数" }
            return (value as Number).toLong().coerceIn(min.toLong(), max.toLong()).toInt()
        }
    }
}

/** -1 denotes no SIM / no Wi-Fi; 0 denotes an active radio with zero bars. */
data class StatusBarClusterState(
    val battery: Int = 68,
    val charging: Boolean = false,
    val powerSave: Boolean = false,
    val sim1: Int = 4,
    val sim2: Int = 2,
    val cell: String = "5G",
    val wifi: Int = -1,
    val airplane: Boolean = false,
) {
    fun normalized(): StatusBarClusterState {
        val first = sim1.coerceIn(-1, 4)
        val second = sim2.coerceIn(-1, 4)
        val label = cell.trim().uppercase(Locale.ROOT).takeIf { it in CELL_LABELS }.orEmpty()
        return copy(
            battery = battery.coerceIn(0, 100), wifi = wifi.coerceIn(-1, 4),
            sim1 = if (airplane) -1 else if (first < 0) second else first,
            sim2 = if (airplane || first < 0) -1 else second,
            cell = if (airplane || (first < 0 && second < 0)) "" else label,
        )
    }

    fun mergesWifi(mode: NetworkSlotMode) = wifi >= 0 && mode == NetworkSlotMode.MERGE_WIFI
    fun cellLabel(mode: NetworkSlotMode) = if (wifi >= 0 && mode != NetworkSlotMode.ALWAYS_CELL) "" else cell

    companion object {
        private val CELL_LABELS = setOf("5G++", "5G+", "5G", "4G+", "4G", "3G", "H+", "H", "E", "G", "1X", "2G")
    }
}
