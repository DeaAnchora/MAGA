package io.maga.hyperos.statusbar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextPaint
import android.view.View
import kotlin.math.asin
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Coordinates are in the calibrated 72 × 40 viewBox (100% scale = 32.4 × 18 dp). */
class CombinedStatusClusterView(context: Context) : View(context) {
    private var config = StatusBarClusterConfig.DEFAULT
    private var state = StatusBarClusterState()
    private var tint = LIGHT_BAR_INK
    internal var onDrawFailure: ((Throwable) -> Unit)? = null
    private var drawingFailed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        fontFeatureSettings = "tnum"
    }
    private val textBounds = Rect()
    private var cachedNumberWeight = config.numberWeight.coerceIn(500, 900)
    private var numberFace = Typeface.create(Typeface.DEFAULT, cachedNumberWeight, false)
    private var cachedBadgeWeight = config.badgeWeight.coerceIn(500, 900)
    private var badgeFace = Typeface.create(Typeface.DEFAULT, cachedBadgeWeight, false)
    private val top = Path().apply { moveTo(4.2f, 17.2f); cubicTo(4.2f, 6.8f, 11.2f, 3f, 22f, 3f); lineTo(42.5f, 3f) }
    private val bottom = Path().apply { moveTo(28.5f, 37f); lineTo(49.5f, 37f); cubicTo(60.5f, 37f, 67.8f, 33.2f, 67.8f, 22.8f) }
    private val topMeasure = PathMeasure(top, false)
    private val bottomMeasure = PathMeasure(bottom, false)
    private val partial = Path()
    private val bolt = Path().apply {
        val x = 23.6f; val y = 20f; val s = 0.88f
        moveTo(x, y - 4.2f*s); lineTo(x - 2.5f*s, y + .5f*s); lineTo(x - .1f*s, y + .5f*s)
        lineTo(x - 1.1f*s, y + 4.2f*s); lineTo(x + 2.5f*s, y - .7f*s); lineTo(x + .1f*s, y - .7f*s); close()
    }

    fun setConfig(value: StatusBarClusterConfig) {
        val next = value.normalized()
        if (config == next) return
        val resize = config.scalePercent != next.scalePercent
        config = next
        val numberWeight = next.numberWeight.coerceIn(500, 900)
        if (numberWeight != cachedNumberWeight) {
            numberFace = Typeface.create(Typeface.DEFAULT, numberWeight, false)
            cachedNumberWeight = numberWeight
        }
        val badgeWeight = next.badgeWeight.coerceIn(500, 900)
        if (badgeWeight != cachedBadgeWeight) {
            badgeFace = Typeface.create(Typeface.DEFAULT, badgeWeight, false)
            cachedBadgeWeight = badgeWeight
        }
        if (resize) requestLayout()
        updateDescription()
        invalidate()
    }

    fun setState(value: StatusBarClusterState) {
        val next = value.normalized()
        if (state == next) return
        state = next
        updateDescription()
        invalidate()
    }

    internal fun retryDrawing() { drawingFailed = false; invalidate() }

    fun setTintColor(color: Int) {
        if (tint == color) return
        tint = color
        invalidate()
    }

    private fun updateDescription() {
        contentDescription = buildString {
            append("电量 ${state.battery}%")
            if (state.charging) append("，正在充电")
            if (state.powerSave) append("，省电模式")
            if (state.airplane) append("，飞行模式")
            else if (state.sim1 < 0) append("，无 SIM 卡")
            else {
                append("，蜂窝信号 ${state.sim1}/4")
                if (state.sim2 >= 0) append("、${state.sim2}/4")
            }
            if (state.mergesWifi(config.networkSlotMode)) append("，Wi-Fi ${state.wifi}/4")
            else state.cellLabel(config.networkSlotMode).takeIf { it.isNotEmpty() }?.let { append("，$it") }
        }
    }

    init { updateDescription() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val factor = resources.displayMetrics.density * config.scalePercent / 100f
        setMeasuredDimension(resolveSize((32.4f*factor).roundToInt(), widthMeasureSpec),
            resolveSize((18f*factor).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val scale = min(width / 72f, height / 40f)
        if (scale <= 0f || drawingFailed) return
        val save = canvas.save()
        try {
            canvas.translate((width - 72f*scale)/2, (height - 40f*scale)/2)
            canvas.scale(scale, scale)
            val lightInk = Color.luminance(tint or Color.BLACK) >= .5f
            val trackBase = if (lightInk) Color.WHITE else tint
            val soft = alpha(tint, .82f)
            val track = alpha(trackBase, if (lightInk) .22f else .16f)
            val dim = alpha(trackBase, if (lightInk) .34f else .28f)
            val pill = alpha(trackBase, if (lightInk) .14f else .09f)
            val accent = when {
                state.charging -> if (lightInk) 0xff34d399.toInt() else 0xff1fa855.toInt()
                state.battery <= 20 -> if (lightInk) 0xfff87171.toInt() else 0xffe53935.toInt()
                config.colorMode == ClusterColorMode.ALWAYS_GREEN -> if (lightInk) 0xff34d399.toInt() else 0xff1fa855.toInt()
                state.powerSave -> if (lightInk) 0xfffbbf24.toInt() else 0xffb56b00.toInt()
                else -> tint
            }
            val arcWidth = 3.4f * (config.arcThicknessPercent / 100f)
            stroke(track, arcWidth)
            canvas.drawPath(top, paint); canvas.drawPath(bottom, paint)
            stroke(accent, arcWidth)
            arcProgress(canvas, topMeasure, state.battery.coerceAtMost(50)/50f)
            arcProgress(canvas, bottomMeasure, (state.battery - 50).coerceAtLeast(0)/50f)
            val signalFactor = config.signalThicknessPercent / 100f
            if (state.sim1 >= 0) drawSignal(canvas, soft, track, dim, pill, signalFactor)
            val badge = state.cellLabel(config.networkSlotMode)
            val wifi = state.mergesWifi(config.networkSlotMode)
            val capsule = config.style == ClusterStyle.B3_TAPERED_DOTS_PILL
            if (badge.isNotEmpty() || wifi) {
                if (capsule) {
                    rect(canvas, 51.4f, 1.8f, 18.8f, 12.4f, 4.2f, pill)
                    stroke(track, .9f * (.8f + .2f * signalFactor))
                    canvas.drawRoundRect(51.4f, 1.8f, 70.2f, 14.2f, 4.2f, 4.2f, paint)
                }
                if (wifi) drawWifi(canvas, if (capsule) tint else soft, track)
                else lettering(canvas, badge, if (capsule) 60.8f else 61f, if (capsule) 8f else 8.2f,
                    if (capsule) 9.8f else 10.8f, -.02f,
                    if (capsule) tint else soft, badgeFace, if (capsule) 16.4f else 19f,
                    extraTextStroke(config.badgeWeight, .52f))
            }
            if (state.charging) { fill(accent); canvas.drawPath(bolt, paint) }
            val threeDigit = state.battery >= 100
            lettering(canvas, state.battery.toString(), if (state.charging) 38.2f else 36f, 20f,
                if (threeDigit) 18.2f else 21.8f, if (threeDigit) -.04f else -.02f,
                accent, numberFace, if (state.charging) 23.2f else 25.5f,
                extraTextStroke(config.numberWeight, 1.05f))
        } catch (failure: Throwable) {
            val fallback = onDrawFailure ?: throw failure
            drawingFailed = true
            fallback(failure)
        } finally { canvas.restoreToCount(save) }
    }

    private fun drawSignal(c: Canvas, soft: Int, track: Int, dim: Int, pill: Int, signalFactor: Float) {
        val single = state.sim2 < 0
        val dotScale = 1f + (signalFactor - 1f) * .55f
        val capsuleWidthScale = 1f + (signalFactor - 1f) * .65f
        if (!single && config.style == ClusterStyle.B4_DUAL_CAPSULES)
            rect(c, 2.6f, 23.8f, 20f, 12.2f, 3.4f, pill)
        for (i in 0..3) {
            val a = i < state.sim1
            val b = i < state.sim2
            val ink = if (a) tint else track
            val subInk = if (b) soft else track
            when (config.style) {
                ClusterStyle.B1_STEPPED_BARS -> {
                    val x = 4.4f + 4f*i
                    if (single) {
                        val w = (2.5f * signalFactor).coerceIn(1.7f, 3.25f)
                        scaledRect(c, x, 35.6f - SINGLE_BARS[i], 2.5f, SINGLE_BARS[i], w, SINGLE_BARS[i],
                            1.15f * signalFactor, ink)
                    } else {
                        val w = (2.4f * signalFactor).coerceIn(1.65f, 3.1f)
                        scaledRect(c, x, 28.4f - MAIN_BARS[i], 2.4f, MAIN_BARS[i], w, MAIN_BARS[i],
                            1.1f * signalFactor, ink)
                        scaledRect(c, x, 30.2f, 2.4f, SUB_BARS[i], w, SUB_BARS[i], 1.1f * signalFactor, subInk)
                    }
                }
                ClusterStyle.B2_CONCENTRIC_ARCS -> {
                    val angle = (155 - 17*i).toFloat()
                    if (single) gauge(c, 15f, angle, (3f * signalFactor).coerceIn(2f, 4.1f), ink)
                    else {
                        gauge(c, 16.5f, angle, (2.5f * signalFactor).coerceIn(1.7f, 3.35f), ink)
                        gauge(c, 12.2f, angle, (2.2f * signalFactor).coerceIn(1.5f, 2.95f), subInk)
                    }
                }
                ClusterStyle.B3_TAPERED_DOTS_PILL -> {
                    val r = DOT_RADII[i]
                    if (single) dot(c, SINGLE_DOTS, i, (r + .2f) * dotScale, .35f, 1.05f * signalFactor, a, tint, dim)
                    else {
                        dot(c, OUTER_DOTS, i, r * dotScale, .3f, .95f * signalFactor, a, tint, dim)
                        dot(c, INNER_DOTS, i, r * .92f * dotScale, .3f, .9f * signalFactor, b, soft, dim)
                    }
                }
                ClusterStyle.B4_DUAL_CAPSULES -> {
                    val x = 4f + 4.6f*i
                    if (single) {
                        val w = (3.4f * capsuleWidthScale).coerceIn(2.7f, 3.85f)
                        val h = (3.2f * signalFactor).coerceIn(2.2f, 4.2f)
                        scaledRect(c, x, 28.4f, 3.4f, 3.2f, w, h, 1.4f * signalFactor, ink)
                    } else {
                        val w = (3.3f * capsuleWidthScale).coerceIn(2.6f, 3.75f)
                        val mainH = (2.9f * signalFactor).coerceIn(2f, 3.7f)
                        val subH = (2.3f * signalFactor).coerceIn(1.6f, 3.05f)
                        scaledRect(c, x, 26f, 3.3f, 2.9f, w, mainH, 1.2f * signalFactor, ink)
                        scaledRect(c, x, 31.2f, 3.3f, 2.3f, w, subH, 1.1f * signalFactor, subInk)
                    }
                }
            }
        }
    }

    private fun drawWifi(c: Canvas, fg: Int, track: Int) {
        val mark = c.save()
        c.translate(60.8f, 7.6f)
        c.scale(.88f, .88f)
        val wifiFactor = .76f + (config.badgeWeight - 500) / 500f * .56f
        val width = 2.1f * wifiFactor
        wifiArc(c, 7f, -1.5f, 9.5f, width, when (state.wifi) { 4 -> fg; 3 -> alpha(fg, .60f); else -> track })
        wifiArc(c, 4.4f, 1.3f, 6f, width, if (state.wifi >= 2) fg else track)
        fill(if (state.wifi >= 1) fg else track)
        c.drawCircle(0f, 4.4f, 1.45f * (.85f + .15f * wifiFactor), paint)
        c.restoreToCount(mark)
    }

    private fun wifiArc(c: Canvas, half: Float, y: Float, r: Float, width: Float, color: Int) {
        val centerY = y + sqrt(r*r - half*half)
        val angle = Math.toDegrees(asin((half/r).toDouble())).toFloat()
        stroke(color, width)
        c.drawArc(-r, centerY-r, r, centerY+r, 270f-angle, 2f*angle, false, paint)
    }

    private fun gauge(c: Canvas, r: Float, angle: Float, thickness: Float, color: Int) {
        stroke(color, thickness)
        // Flat ends preserve the angular gap even when the radial stroke grows.
        paint.strokeCap = Paint.Cap.BUTT
        c.drawArc(20.7f-r, 20.5f-r, 20.7f+r, 20.5f+r, angle, 11f, false, paint)
        paint.strokeCap = Paint.Cap.ROUND
    }

    private fun dot(c: Canvas, pts: FloatArray, i: Int, r: Float, inset: Float, width: Float, lit: Boolean, fg: Int, dim: Int) {
        if (lit) fill(fg) else stroke(dim, width)
        // Keep the hollow ring within the same spacing budget as the lit dot.
        val radius = if (lit) r else r - maxOf(inset, width / 2f - .1f)
        c.drawCircle(pts[2*i], pts[2*i+1], radius, paint)
    }

    private fun arcProgress(c: Canvas, measure: PathMeasure, fraction: Float) {
        partial.rewind()
        if (fraction > .01f && measure.getSegment(0f, measure.length*fraction, partial, true)) c.drawPath(partial, paint)
    }

    private fun extraTextStroke(weight: Int, max: Float) = (weight - 700).coerceAtLeast(0) / 300f * max

    private fun lettering(c: Canvas, value: String, centerX: Float, centerY: Float, size: Float,
                          letterSpace: Float, color: Int, face: Typeface, limit: Float, extraStroke: Float) {
        text.typeface = face
        text.color = color
        text.letterSpacing = letterSpace
        text.style = Paint.Style.FILL
        text.strokeWidth = 0f
        // Measure the fill at 4x; add half the stroke on each side of the glyph bounds.
        var fittedSize = size
        var strokeWidth: Float
        while (true) {
            text.textSize = fittedSize * 4f
            text.getTextBounds(value, 0, value.length, textBounds)
            strokeWidth = extraStroke * (fittedSize / size)
            val width = textBounds.width() / 4f + strokeWidth
            if (width <= limit) break
            // Leave one 4x-measurement pixel of slack for the rounded Rect at the next size.
            fittedSize *= (limit - .25f) / width
        }
        val dx = textBounds.exactCenterX() / 4f
        val dy = textBounds.exactCenterY() / 4f
        text.textSize = fittedSize
        if (strokeWidth > .01f) {
            text.style = Paint.Style.FILL_AND_STROKE
            text.strokeJoin = Paint.Join.ROUND
            text.strokeCap = Paint.Cap.ROUND
            text.strokeWidth = strokeWidth
        }
        c.drawText(value, centerX - dx, centerY - dy, text)
    }

    private fun scaledRect(c: Canvas, x: Float, y: Float, baseW: Float, baseH: Float,
                           w: Float, h: Float, radius: Float, color: Int) {
        rect(c, x + (baseW - w) / 2f, y + (baseH - h) / 2f, w, h, min(radius, min(w, h) / 2f), color)
    }

    private fun rect(c: Canvas, x: Float, y: Float, w: Float, h: Float, r: Float, color: Int) {
        fill(color); c.drawRoundRect(x, y, x+w, y+h, r, r, paint)
    }
    private fun fill(color: Int) { paint.style = Paint.Style.FILL; paint.color = color }
    private fun stroke(color: Int, width: Float) { paint.style = Paint.Style.STROKE; paint.color = color; paint.strokeWidth = width }
    private fun alpha(color: Int, fraction: Float) = (color and 0xffffff) or ((Color.alpha(color)*fraction).roundToInt() shl 24)

    companion object {
        const val LIGHT_BAR_INK = 0xff161a20.toInt()
        const val DARK_BAR_INK = 0xfff5f7fa.toInt()
        private val SINGLE_BARS = floatArrayOf(3.6f, 5.6f, 7.6f, 9.6f)
        private val MAIN_BARS = floatArrayOf(2.6f, 4f, 5.4f, 6.8f)
        private val SUB_BARS = floatArrayOf(2.2f, 3.3f, 4.4f, 5.5f)
        private val DOT_RADII = floatArrayOf(1.15f, 1.38f, 1.6f, 1.82f)
        private val SINGLE_DOTS = floatArrayOf(6.8f, 25f, 10.4f, 28.4f, 14.1f, 31.8f, 18f, 35.1f)
        private val OUTER_DOTS = floatArrayOf(5.2f, 26.2f, 8.5f, 29.6f, 12.1f, 33f, 16f, 36.2f)
        private val INNER_DOTS = floatArrayOf(9.2f, 23.6f, 12.5f, 27f, 16.1f, 30.4f, 20f, 33.6f)
    }
}
