package io.maga.hyperos.lockclock

import kotlin.math.abs
import kotlin.math.roundToInt

data class PixelOffset(val dx: Int, val dy: Int)

fun isTabletSw(smallestScreenWidthDp: Int) = smallestScreenWidthDp >= TABLET_MIN_SW_DP

fun resolveOrientation(containerWidth: Int, containerHeight: Int, configLandscape: Boolean): LockOrientation {
    val landscape = if (containerWidth > 0 && containerHeight > 0 && containerWidth != containerHeight)
        containerWidth > containerHeight else configLandscape
    return if (landscape) LockOrientation.LANDSCAPE else LockOrientation.PORTRAIT
}

fun computePixelOffset(config: LockscreenClockConfig, containerWidth: Int, containerHeight: Int,
                       configLandscape: Boolean, smallestScreenWidthDp: Int): PixelOffset {
    if (!config.enabled || containerWidth <= 0 || containerHeight <= 0 ||
        (config.tabletOnly && !isTabletSw(smallestScreenWidthDp))) return PixelOffset(0, 0)
    val o = resolveOrientation(containerWidth, containerHeight, configLandscape)
    val c = config.normalized()
    return PixelOffset((containerWidth * (c.offsetX(o) / 100.0)).roundToInt(),
        (containerHeight * (c.offsetY(o) / 100.0)).roundToInt())
}

fun snapOffsetPercent(rawX: Int, rawY: Int, snapThreshold: Int = 2): Pair<Int, Int> {
    fun snap(v: Int) = if (abs(v) <= snapThreshold) 0 else v
    return snap(rawX.coerceIn(MIN_OFFSET_X, MAX_OFFSET_X)) to snap(rawY.coerceIn(MIN_OFFSET_Y, MAX_OFFSET_Y))
}

/** Layout callbacks supply fresh OEM coordinates; live updates see our last shifted coordinates. */
class ChildLayoutOffsetState {
    private var baseLeft = 0
    private var baseTop = 0
    private var applied: PixelOffset? = null

    fun onOemLayout(left: Int, top: Int, target: PixelOffset): PixelOffset {
        baseLeft = left
        baseTop = top
        applied = target
        return target
    }

    fun syncCurrent(currentLeft: Int, currentTop: Int, target: PixelOffset): PixelOffset {
        val old = applied
        if (old == null || currentLeft != baseLeft + old.dx || currentTop != baseTop + old.dy)
            return onOemLayout(currentLeft, currentTop, target)
        applied = target
        return PixelOffset(target.dx - old.dx, target.dy - old.dy)
    }
}
