package io.maga.hyperos.lockclock

import android.os.Bundle
import org.json.JSONObject

const val LOCK_CLOCK_TAG = "HyperLockClock"
const val LOCK_CLOCK_SETTINGS_KEY = "maga_lockscreen_clock_pos"
const val ACTION_LOCK_CLOCK_PING = "io.maga.hyperos.ACTION_LOCKSCREEN_CLOCK_PING"
const val ACTION_LOCK_CLOCK_CHANGED = "io.maga.hyperos.ACTION_LOCKSCREEN_CLOCK_CHANGED"
const val LOCK_CLOCK_ACK = 423
const val MIN_OFFSET_X = -45
const val MAX_OFFSET_X = 45
const val MIN_OFFSET_Y = -20
const val MAX_OFFSET_Y = 65
const val TABLET_MIN_SW_DP = 600

enum class LockOrientation { PORTRAIT, LANDSCAPE }

enum class ClockPreset(val label: String, val portraitX: Int, val portraitY: Int,
                       val landscapeX: Int, val landscapeY: Int) {
    TOP_LEFT("左上", -18, -8, -28, -8),
    DEFAULT("默认顶中", 0, 0, 0, 0),
    TOP_RIGHT("右上", 18, -8, 28, -8),
    MID_LEFT("左中", -18, 24, -28, 26),
    CENTER("正中央", 0, 24, 0, 26),
    MID_RIGHT("右中", 18, 24, 28, 26),
    BOTTOM_LEFT("左下", -18, 50, -28, 52),
    BOTTOM_CENTER("底中", 0, 50, 0, 52),
    BOTTOM_RIGHT("右下", 18, 50, 28, 52);

    fun position(o: LockOrientation) = if (o == LockOrientation.PORTRAIT)
        portraitX to portraitY else landscapeX to landscapeY
}

data class LockscreenClockConfig(
    val enabled: Boolean = false, val tabletOnly: Boolean = true,
    val portraitOffsetX: Int = 0, val portraitOffsetY: Int = 0,
    val landscapeOffsetX: Int = 0, val landscapeOffsetY: Int = 0,
    val debug: Boolean = false
) {
    fun normalized() = copy(
        portraitOffsetX = portraitOffsetX.coerceIn(MIN_OFFSET_X, MAX_OFFSET_X),
        portraitOffsetY = portraitOffsetY.coerceIn(MIN_OFFSET_Y, MAX_OFFSET_Y),
        landscapeOffsetX = landscapeOffsetX.coerceIn(MIN_OFFSET_X, MAX_OFFSET_X),
        landscapeOffsetY = landscapeOffsetY.coerceIn(MIN_OFFSET_Y, MAX_OFFSET_Y))

    fun offsetX(o: LockOrientation) = if (o == LockOrientation.PORTRAIT) portraitOffsetX else landscapeOffsetX
    fun offsetY(o: LockOrientation) = if (o == LockOrientation.PORTRAIT) portraitOffsetY else landscapeOffsetY
    fun withOffset(o: LockOrientation, x: Int, y: Int) = (if (o == LockOrientation.PORTRAIT)
        copy(portraitOffsetX = x, portraitOffsetY = y) else copy(landscapeOffsetX = x, landscapeOffsetY = y)).normalized()
    fun resetOrientation(o: LockOrientation) = withOffset(o, 0, 0)
    fun summaryText() = "竖屏 $portraitOffsetX%, $portraitOffsetY% · 横屏 $landscapeOffsetX%, $landscapeOffsetY%"

    fun toJson(): JSONObject = normalized().run {
        JSONObject().put("enabled", enabled).put("tabletOnly", tabletOnly)
            .put("portraitOffsetX", portraitOffsetX).put("portraitOffsetY", portraitOffsetY)
            .put("landscapeOffsetX", landscapeOffsetX).put("landscapeOffsetY", landscapeOffsetY)
            .put("debug", debug)
    }

    fun toBundle() = normalized().run {
        Bundle().also {
            it.putBoolean("enabled", enabled)
            it.putBoolean("tabletOnly", tabletOnly)
            it.putInt("portraitOffsetX", portraitOffsetX)
            it.putInt("portraitOffsetY", portraitOffsetY)
            it.putInt("landscapeOffsetX", landscapeOffsetX)
            it.putInt("landscapeOffsetY", landscapeOffsetY)
            it.putBoolean("debug", debug)
        }
    }

    companion object {
        val DEFAULT = LockscreenClockConfig()
        fun fromBundle(b: Bundle) = LockscreenClockConfig(b.getBoolean("enabled"), b.getBoolean("tabletOnly", true),
            b.getInt("portraitOffsetX"), b.getInt("portraitOffsetY"), b.getInt("landscapeOffsetX"),
            b.getInt("landscapeOffsetY"), b.getBoolean("debug")).normalized()

        private fun parse(json: JSONObject): LockscreenClockConfig {
            fun flag(key: String) = requireNotNull(json.opt(key) as? Boolean) { "$key must be boolean" }
            fun number(key: String) = requireNotNull(json.opt(key) as? Int) { "$key must be integer" }
            return LockscreenClockConfig(flag("enabled"), flag("tabletOnly"), number("portraitOffsetX"),
                number("portraitOffsetY"), number("landscapeOffsetX"), number("landscapeOffsetY"), flag("debug"))
        }
        fun decode(raw: String?) = runCatching { parse(JSONObject(raw.orEmpty())).normalized() }.getOrDefault(DEFAULT)
        fun fromJsonStrict(json: JSONObject) = parse(json).also {
            require(it == it.normalized()) { "锁屏时钟偏移超出范围" }
        }
    }
}
