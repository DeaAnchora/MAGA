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

/** Draws the selected proportion in its calibrated 60 × 40 or 64 × 40 viewBox. */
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
    private val partial = Path()
    private val compactLayout = LayoutSpec(
        viewBoxWidth = 60f, baseWidthDp = 27f, baseHeightDp = 18f,
        top = Path().apply {
            moveTo(4.0f, 17.5f); cubicTo(4.0f, 6.5f, 11.0f, 3.2f, 21.5f, 3.2f); lineTo(36.2f, 3.2f)
        },
        bottom = Path().apply {
            moveTo(23.6f, 36.8f); lineTo(38.5f, 36.8f); cubicTo(49.2f, 36.8f, 56.0f, 33.5f, 56.0f, 22.5f)
        },
        arcBaseWidth = 3.22f, arcInset = 4f, boltX = 17.2f,
        capsule = CapsuleSpec(x = 42.0f, y = 1.6f, width = 16.8f, height = 11.2f, radius = 3.8f),
        capsuleText = BadgeTextSpec(centerX = 50.4f, centerY = 7.2f, size = 9.0f, limit = 14.8f),
        bareText = BadgeTextSpec(centerX = 50.6f, centerY = 7.4f, size = 10.0f, limit = 16.8f),
        wifiX = 50.4f, wifiY = 6.9f, wifiScale = 0.78f,
        bolt = makeBolt(17.2f, 20.4f, 0.85f),
        number = BatteryNumberSpec(
            centerX = 29.8f, chargingX = 32.2f, centerY = 20.6f,
            size = 24.8f, threeDigitSize = 19.6f, limit = 23.0f, chargingLimit = 20.6f,
        ),
        signalScale = 0.92f, signalOffsetX = -0.3f, signalOffsetY = 0.2f,
    )
    private val wideLayout = LayoutSpec(
        viewBoxWidth = 64f, baseWidthDp = 28.8f, baseHeightDp = 18f,
        top = Path().apply {
            moveTo(4.2f, 17.2f); cubicTo(4.2f, 6.4f, 11.4f, 3.2f, 22.0f, 3.2f); lineTo(38.6f, 3.2f)
        },
        bottom = Path().apply {
            moveTo(25.2f, 36.8f); lineTo(42.0f, 36.8f); cubicTo(52.8f, 36.8f, 59.8f, 33.4f, 59.8f, 22.8f)
        },
        arcBaseWidth = 3.25f, arcInset = 4.2f, boltX = 18.4f,
        capsule = CapsuleSpec(x = 44.8f, y = 1.6f, width = 17.6f, height = 11.6f, radius = 4.0f),
        capsuleText = BadgeTextSpec(centerX = 53.6f, centerY = 7.4f, size = 9.4f, limit = 15.6f),
        bareText = BadgeTextSpec(centerX = 53.8f, centerY = 7.6f, size = 10.4f, limit = 17.8f),
        wifiX = 53.6f, wifiY = 7.1f, wifiScale = 0.82f,
        bolt = makeBolt(18.4f, 20.2f, 0.88f),
        number = BatteryNumberSpec(
            centerX = 31.8f, chargingX = 34.2f, centerY = 20.4f,
            size = 26.0f, threeDigitSize = 20.8f, limit = 24.6f, chargingLimit = 22.2f,
        ),
        signalScale = 0.96f, signalOffsetX = -0.2f, signalOffsetY = 0.1f,
    )
    private val layoutSpec: LayoutSpec
        get() = when (config.proportion) {
            ClusterProportion.COMPACT -> compactLayout
            ClusterProportion.WIDE -> wideLayout
        }

    private data class Insets(val left: Float, val top: Float, val right: Float, val bottom: Float)
    private var insets = computePadding(layoutSpec, config)

    private fun wifiFactor(weight: Int) = if (weight <= 1000) .76f + (weight - 500) / 500f * .56f
        else 1.32f + (weight - 1000) / 500f * .36f

    private fun signalExtra(percent: Int) = ((percent - 140) / 70f).coerceIn(0f, 1f)

    private fun computePadding(spec: LayoutSpec, config: StatusBarClusterConfig): Insets {
        val w = spec.viewBoxWidth
        val arc = config.arcSizePercent / 100f
        val halfStroke = spec.arcBaseWidth * (config.arcThicknessPercent / 100f) / 2f
        val arcX = (w / 2f - spec.arcInset) * arc + halfStroke - w / 2f
        val arcY = 16.8f * arc + halfStroke - 20f

        // Reserve both radio states so switching networks never moves the cluster.
        val badge = config.badgeSizePercent / 100f
        val grow = (badge - 1f).coerceAtLeast(0f)
        val wifiHalf = 1.05f * wifiFactor(config.badgeWeight)
        val wifiScale = spec.wifiScale * badge
        val capsule = config.style == ClusterStyle.B3_TAPERED_DOTS_PILL
        val label = if (capsule) spec.capsuleText else spec.bareText
        val border = .45f * (.8f + .2f * (config.signalThicknessPercent / 100f))
        val halfW = if (capsule) spec.capsule.width * badge / 2f + border else label.limit * badge / 2f
        val halfH = if (capsule) spec.capsule.height * badge / 2f + border
            else (label.size * badge + extraTextStroke(config.badgeWeight, .52f, .63f)) / 2f
        val right = maxOf(label.centerX + halfW, spec.wifiX + (7f + wifiHalf) * wifiScale) + grow * 2f - w
        val top = maxOf(halfH - label.centerY, (11f - sqrt(41.25f) + wifiHalf) * wifiScale - spec.wifiY) - grow * 1.5f

        // Bound single and dual SIM geometry before applying the two nested signal transforms.
        val extra = signalExtra(config.signalThicknessPercent)
        val size = config.signalSizePercent / 100f
        val radius = 16.5f + (min(3.35f, 2.5f * (config.signalThicknessPercent / 100f)) + .8f * extra) / 2f
        val x = when (config.style) {
            ClusterStyle.B1_STEPPED_BARS -> 3.8f
            ClusterStyle.B2_CONCENTRIC_ARCS -> 20.7f - radius
            ClusterStyle.B3_TAPERED_DOTS_PILL -> 3.5f
            ClusterStyle.B4_DUAL_CAPSULES -> 2.6f - .35f * extra
        }
        val y = when (config.style) {
            ClusterStyle.B1_STEPPED_BARS -> 35.7f
            ClusterStyle.B2_CONCENTRIC_ARCS -> 20.5f + radius
            ClusterStyle.B3_TAPERED_DOTS_PILL -> 38.58f
            ClusterStyle.B4_DUAL_CAPSULES -> 36f + .7f * extra
        }
        val left = spec.signalOffsetX + 4f + (13.5f + (x - 17.5f) * size) * spec.signalScale
        val bottom = spec.signalOffsetY + 36.2f + ((y - 27.5f) * size - 8.7f) * spec.signalScale
        return Insets(maxOf(arcX, -left).coerceIn(0f, 12f), maxOf(arcY, top).coerceIn(0f, 10f),
            maxOf(arcX, right).coerceIn(0f, 12f), maxOf(arcY, bottom - VIEW_BOX_HEIGHT).coerceIn(0f, 10f))
    }

    private fun makeBolt(x: Float, y: Float, s: Float) = Path().apply {
        moveTo(x, y - 4.2f*s); lineTo(x - 2.5f*s, y + .5f*s); lineTo(x - .1f*s, y + .5f*s)
        lineTo(x - 1.1f*s, y + 4.2f*s); lineTo(x + 2.5f*s, y - .7f*s); lineTo(x + .1f*s, y - .7f*s); close()
    }

    fun setConfig(value: StatusBarClusterConfig) {
        val next = value.normalized()
        if (config == next) return
        val resize = config.scalePercent != next.scalePercent || config.proportion != next.proportion
        config = next
        val previousInsets = insets
        insets = computePadding(layoutSpec, next)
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
        if (resize || previousInsets != insets) requestLayout()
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
        val spec = layoutSpec
        val effW = spec.viewBoxWidth + insets.left + insets.right
        val effH = VIEW_BOX_HEIGHT + insets.top + insets.bottom
        val factor = resources.displayMetrics.density * config.scalePercent / 100f
        setMeasuredDimension(resolveSize((spec.baseWidthDp * (effW / spec.viewBoxWidth) * factor).roundToInt(), widthMeasureSpec),
            resolveSize((spec.baseHeightDp * (effH / VIEW_BOX_HEIGHT) * factor).roundToInt(), heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        val spec = layoutSpec
        val effW = spec.viewBoxWidth + insets.left + insets.right
        val effH = VIEW_BOX_HEIGHT + insets.top + insets.bottom
        val scale = min(width / effW, height / effH)
        if (scale <= 0f || drawingFailed) return
        val save = canvas.save()
        try {
            canvas.translate((width - effW * scale) / 2f + insets.left * scale,
                (height - effH * scale) / 2f + insets.top * scale)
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
            val arcScale = config.arcSizePercent / 100f
            val arcSave = canvas.save()
            if (arcScale != 1f) canvas.scale(arcScale, arcScale, spec.viewBoxWidth / 2f, VIEW_BOX_HEIGHT / 2f)
            val arcWidth = spec.arcBaseWidth * (config.arcThicknessPercent / 100f) / arcScale
            stroke(track, arcWidth)
            canvas.drawPath(spec.top, paint); canvas.drawPath(spec.bottom, paint)
            stroke(accent, arcWidth)
            arcProgress(canvas, spec.topMeasure, state.battery.coerceAtMost(50)/50f)
            arcProgress(canvas, spec.bottomMeasure, (state.battery - 50).coerceAtLeast(0)/50f)
            canvas.restoreToCount(arcSave)
            val signalFactor = config.signalThicknessPercent / 100f
            if (state.sim1 >= 0) {
                val signalSave = canvas.save()
                try {
                    canvas.translate(spec.signalOffsetX, spec.signalOffsetY)
                    canvas.scale(spec.signalScale, spec.signalScale, 4.0f, 36.2f)
                    val signalSize = config.signalSizePercent / 100f
                    if (signalSize != 1f) canvas.scale(signalSize, signalSize, 17.5f, 27.5f)
                    drawSignal(canvas, soft, track, dim, pill, signalFactor)
                } finally { canvas.restoreToCount(signalSave) }
            }
            val badge = state.cellLabel(config.networkSlotMode)
            val wifi = state.mergesWifi(config.networkSlotMode)
            val capsule = config.style == ClusterStyle.B3_TAPERED_DOTS_PILL
            if (badge.isNotEmpty() || wifi) {
                val badgeScale = config.badgeSizePercent / 100f
                val grow = (badgeScale - 1f).coerceAtLeast(0f)
                val shiftX = grow * 2f
                val shiftY = grow * 1.5f
                if (capsule) {
                    val base = spec.capsule
                    val bounds = if (badgeScale == 1f) base else CapsuleSpec(
                        base.x + base.width * (1f - badgeScale) / 2f + shiftX,
                        base.y + base.height * (1f - badgeScale) / 2f + shiftY,
                        base.width * badgeScale, base.height * badgeScale, base.radius * badgeScale)
                    rect(canvas, bounds.x, bounds.y, bounds.width, bounds.height, bounds.radius, pill)
                    stroke(track, .9f * (.8f + .2f * signalFactor))
                    canvas.drawRoundRect(bounds.x, bounds.y, bounds.x + bounds.width, bounds.y + bounds.height,
                        bounds.radius, bounds.radius, paint)
                }
                if (wifi) drawWifi(canvas, if (capsule) tint else soft, track, spec, badgeScale, shiftX, shiftY)
                else {
                    val badgeText = if (capsule) spec.capsuleText else spec.bareText
                    lettering(canvas, badge, badgeText.centerX + shiftX, badgeText.centerY + shiftY,
                        badgeText.size * badgeScale, -.02f,
                        if (capsule) tint else soft, badgeFace, min(badgeText.limit * badgeScale, spec.viewBoxWidth * .42f),
                        extraTextStroke(config.badgeWeight, .52f, .63f))
                }
            }
            val numScale = config.numberSizePercent / 100f
            if (state.charging) {
                val boltSave = canvas.save()
                if (numScale != 1f) {
                    val boltScale = 1f + (numScale - 1f) * .55f
                    canvas.translate(-(numScale - 1f).coerceAtLeast(0f) * 3f, 0f)
                    canvas.scale(boltScale, boltScale, spec.boltX, spec.number.centerY - .2f)
                }
                fill(accent)
                canvas.drawPath(spec.bolt, paint)
                canvas.restoreToCount(boltSave)
            }
            val threeDigit = state.battery >= 100
            val number = spec.number
            lettering(canvas, state.battery.toString(), if (state.charging) number.chargingX else number.centerX,
                number.centerY, (if (threeDigit) number.threeDigitSize else number.size) * numScale, if (threeDigit) -.04f else -.02f,
                accent, numberFace,
                min((if (state.charging) number.chargingLimit else number.limit) * numScale, spec.viewBoxWidth * .62f),
                extraTextStroke(config.numberWeight, 1.05f, 1.15f))
        } catch (failure: Throwable) {
            val fallback = onDrawFailure ?: throw failure
            drawingFailed = true
            fallback(failure)
        } finally { canvas.restoreToCount(save) }
    }

    private fun drawSignal(c: Canvas, soft: Int, track: Int, dim: Int, pill: Int, signalFactor: Float) {
        val single = state.sim2 < 0
        val extra = signalExtra(config.signalThicknessPercent)
        val dotScale = 1f + (min(signalFactor, 1.4f) - 1f) * .55f + .12f * extra
        val capsuleWidthScale = 1f + (signalFactor - 1f) * .65f
        if (!single && config.style == ClusterStyle.B4_DUAL_CAPSULES)
            rect(c, 2.6f - .35f * extra, 23.8f - .7f * extra, 20f + .7f * extra, 12.2f + 1.4f * extra, 3.4f, pill)
        for (i in 0..3) {
            val a = i < state.sim1
            val b = i < state.sim2
            val ink = if (a) tint else track
            val subInk = if (b) soft else track
            when (config.style) {
                ClusterStyle.B1_STEPPED_BARS -> {
                    val x = 4.4f + 4f*i
                    if (single) {
                        val w = (2.5f * signalFactor).coerceIn(1.7f, 3.25f) + .45f * extra
                        scaledRect(c, x, 35.6f - SINGLE_BARS[i], 2.5f, SINGLE_BARS[i], w, SINGLE_BARS[i],
                            1.15f * signalFactor, ink)
                    } else {
                        val w = (2.4f * signalFactor).coerceIn(1.65f, 3.1f) + .50f * extra
                        scaledRect(c, x, 28.4f - MAIN_BARS[i], 2.4f, MAIN_BARS[i], w, MAIN_BARS[i],
                            1.1f * signalFactor, ink)
                        scaledRect(c, x, 30.2f, 2.4f, SUB_BARS[i], w, SUB_BARS[i], 1.1f * signalFactor, subInk)
                    }
                }
                ClusterStyle.B2_CONCENTRIC_ARCS -> {
                    val angle = (155 - 17*i).toFloat()
                    if (single) gauge(c, 15f, angle, (3f * signalFactor).coerceIn(2f, 4.1f) + 1.15f * extra, ink)
                    else {
                        gauge(c, 16.5f, angle, (2.5f * signalFactor).coerceIn(1.7f, 3.35f) + .80f * extra, ink)
                        gauge(c, 12.2f, angle, (2.2f * signalFactor).coerceIn(1.5f, 2.95f) + .70f * extra, subInk)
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
                        val w = (3.4f * capsuleWidthScale).coerceIn(2.7f, 3.85f) + .45f * extra
                        val h = (3.2f * signalFactor).coerceIn(2.2f, 4.2f) + 1.20f * extra
                        scaledRect(c, x, 28.4f, 3.4f, 3.2f, w, h, 1.4f * signalFactor, ink)
                    } else {
                        val w = (3.3f * capsuleWidthScale).coerceIn(2.6f, 3.75f) + .50f * extra
                        val mainH = (2.9f * signalFactor).coerceIn(2f, 3.7f) + .95f * extra
                        val subH = (2.3f * signalFactor).coerceIn(1.6f, 3.05f) + 1.00f * extra
                        scaledRect(c, x, 26f, 3.3f, 2.9f, w, mainH, 1.2f * signalFactor, ink)
                        scaledRect(c, x, 31.2f, 3.3f, 2.3f, w, subH, 1.1f * signalFactor, subInk)
                    }
                }
            }
        }
    }

    private fun drawWifi(c: Canvas, fg: Int, track: Int, spec: LayoutSpec,
                         size: Float, shiftX: Float, shiftY: Float) {
        val mark = c.save()
        c.translate(spec.wifiX + shiftX, spec.wifiY + shiftY)
        c.scale(spec.wifiScale * size, spec.wifiScale * size)
        val wifiFactor = wifiFactor(config.badgeWeight)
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

    private fun dot(c: Canvas, pts: FloatArray, i: Int, rawRadius: Float, inset: Float, rawWidth: Float, lit: Boolean, fg: Int, dim: Int) {
        // The largest legacy single-SIM dot already exceeds the new spacing cap.
        val r = if (config.signalThicknessPercent <= 140) rawRadius else min(rawRadius, 2.28f)
        val width = min(rawWidth, 1.85f)
        if (lit) fill(fg) else stroke(dim, width)
        // Keep the hollow ring within the same spacing budget as the lit dot.
        val radius = if (lit) r else r - maxOf(inset, width / 2f - .1f)
        c.drawCircle(pts[2*i], pts[2*i+1], radius, paint)
    }

    private fun arcProgress(c: Canvas, measure: PathMeasure, fraction: Float) {
        partial.rewind()
        if (fraction > .01f && measure.getSegment(0f, measure.length*fraction, partial, true)) c.drawPath(partial, paint)
    }

    private fun extraTextStroke(weight: Int, base: Float, extension: Float) =
        if (weight <= 1000) (weight - 700).coerceAtLeast(0) / 300f * base
        else base + (weight - 1000) / 500f * extension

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

    private class CapsuleSpec(val x: Float, val y: Float, val width: Float, val height: Float, val radius: Float)

    private class BadgeTextSpec(val centerX: Float, val centerY: Float, val size: Float, val limit: Float)

    private class BatteryNumberSpec(
        val centerX: Float,
        val chargingX: Float,
        val centerY: Float,
        val size: Float,
        val threeDigitSize: Float,
        val limit: Float,
        val chargingLimit: Float,
    )

    private class LayoutSpec(
        val viewBoxWidth: Float,
        val baseWidthDp: Float,
        val baseHeightDp: Float,
        val top: Path,
        val bottom: Path,
        val arcBaseWidth: Float,
        val arcInset: Float,
        val boltX: Float,
        val capsule: CapsuleSpec,
        val capsuleText: BadgeTextSpec,
        val bareText: BadgeTextSpec,
        val wifiX: Float,
        val wifiY: Float,
        val wifiScale: Float,
        val bolt: Path,
        val number: BatteryNumberSpec,
        val signalScale: Float,
        val signalOffsetX: Float,
        val signalOffsetY: Float,
    ) {
        val topMeasure = PathMeasure(top, false)
        val bottomMeasure = PathMeasure(bottom, false)
    }

    companion object {
        private const val VIEW_BOX_HEIGHT = 40f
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
