package io.maga.hyperos.pageblur.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import io.maga.hyperos.ui.MagaStyle
import kotlin.math.roundToInt

internal fun pagePreviewColumns(screenWidthDp: Int): Int = if (screenWidthDp >= 600) 4 else 3

internal fun pagePreviewHeightPx(widthPx: Int, minHeightPx: Int, maxHeightPx: Int): Int {
    if (widthPx <= 0) return minHeightPx
    val ceiling = maxOf(minHeightPx, maxHeightPx)
    return (widthPx * 0.64f).roundToInt().coerceIn(minHeightPx, ceiling)
}

internal fun MagaStyle.disclosureRow(
    title: String,
    subtitle: String,
    standalone: Boolean = false,
    click: () -> Unit,
) = object : LinearLayout(context) {
    override fun getAccessibilityClassName() = Button::class.java.name
}.apply {
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = dp(48)
    background = if (standalone) ripple(card, 22, stroke) else ripple(Color.TRANSPARENT, 0)
    setPadding(dp(16), dp(13), dp(16), dp(13))
    val labels = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(text(title, 15, bold = true))
        addView(text(subtitle, 13, secondary), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }
    addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
    addView(text("›", 22, muted).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) scaleX = -1f
    }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
    contentDescription = "$title，$subtitle"
    isFocusable = true
    setOnClickListener { click() }
}

internal class SegmentedControl(
    private val ui: MagaStyle,
    labels: List<String>,
    selected: Int,
    private val onSelect: (Int) -> Unit,
) : LinearLayout(ui.context) {
    private var selection = selected
    private val segments = labels.mapIndexed { index, label ->
        val display = label.replace(" · ", "\n")
        object : Button(ui.context) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.isCheckable = true
                info.isChecked = index == selection
            }
        }.apply {
            text = display
            contentDescription = label
            isAllCaps = false
            letterSpacing = 0f
            textSize = 11f
            includeFontPadding = false
            minWidth = 0
            minimumWidth = 0
            minHeight = ui.dp(48)
            minimumHeight = ui.dp(48)
            gravity = Gravity.CENTER
            stateListAnimator = null
            backgroundTintList = null
            setOnClickListener {
                if (index != selection) {
                    selection = index
                    render()
                    onSelect(index)
                }
            }
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = ui.shape(ui.inner, 14)
        val inset = ui.dp(3)
        setPadding(inset, inset, inset, inset)
        segments.forEachIndexed { index, item ->
            addView(item, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = ui.dp(2)
            })
        }
        render()
    }

    fun setSelectedIndex(index: Int) {
        if (index !in segments.indices || index == selection) return
        selection = index
        render()
    }

    private fun render() {
        segments.forEachIndexed { index, segment ->
            val active = index == selection
            segment.background = ui.ripple(
                if (!active) Color.TRANSPARENT else if (ui.dark) ui.accentSoft else ui.card,
                11, if (active && !ui.dark) ui.stroke else 0,
            )
            segment.setPadding(ui.dp(2), ui.dp(6), ui.dp(2), ui.dp(6))
            segment.elevation = if (active && !ui.dark) ui.px(1f) else 0f
            segment.setTextColor(if (active) ui.accentText else ui.secondary)
            segment.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            segment.isSelected = active
        }
    }
}

internal fun MagaStyle.radiusSeekBar(value: Int) = SeekBar(context).apply {
    val track = shape(inner, 4)
    val fill = ClipDrawable(shape(accent, 4), Gravity.START, ClipDrawable.HORIZONTAL)
    progressTintList = null
    progressBackgroundTintList = null
    secondaryProgressTintList = null
    progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
        setId(0, android.R.id.background)
        setId(1, android.R.id.progress)
        for (i in 0..1) {
            setLayerHeight(i, dp(8))
            setLayerGravity(i, Gravity.FILL_HORIZONTAL or Gravity.CENTER_VERTICAL)
        }
    }
    splitTrack = false
    background = ripple(Color.TRANSPARENT, 14)
    thumbTintList = null
    thumb = shape(Color.WHITE, 16, accent, 2).apply { setSize(dp(22), dp(22)) }
    thumbOffset = dp(11)
    setPadding(dp(12), 0, dp(12), 0)
    min = 10
    max = 100
    progress = value
    contentDescription = "最大模糊半径"
}

internal fun TextView.setStatusDot(ui: MagaStyle, color: Int, size: Int = 6, gap: Int = 5) {
    val dot = ui.shape(color, size).apply { setBounds(0, 0, ui.dp(size), ui.dp(size)) }
    compoundDrawablePadding = ui.dp(gap)
    setCompoundDrawablesRelative(dot, null, null, null)
}

internal class PagePreviewCard(
    private val ui: MagaStyle,
    index: Int,
    onClick: () -> Unit,
) : LinearLayout(ui.context) {
    private val title = "第 ${index + 1} 页"
    private val live = ui.text("当前", 9, ui.okText, true).apply { setStatusDot(ui, ui.ok, 4, 2) }
    private val preview = WallpaperPreview(ui)
    private val surface = ui.shape(ui.card, 15, ui.stroke)
    private val state = ui.pill("", ui.clearSoft, ui.clearText, size = 11, side = 9)
    private var lastState: Pair<Boolean, Boolean>? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        background = ui.ripple(surface, 15)
        setPadding(ui.dp(7), ui.dp(9), ui.dp(7), ui.dp(8))
        isFocusable = true
        setOnClickListener { onClick() }
        val header = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(title, 11, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(live)
        }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(7) })
        addView(state, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(7) })
        listOf(header, preview, state).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    }

    fun bind(blurred: Boolean, current: Boolean) {
        val next = blurred to current
        if (next == lastState) return
        if (lastState?.first != blurred) {
            surface.setStroke(ui.dp(if (blurred) 2 else 1), if (blurred) ui.accent else ui.stroke)
            preview.blurred = blurred
            state.text = if (blurred) "模糊" else "清晰"
            state.setTextColor(if (blurred) ui.accentText else ui.clearText)
            state.background = ui.shape(if (blurred) ui.accentSoft else ui.clearSoft, 12)
        }
        lastState = next
        live.visibility = if (current) VISIBLE else GONE
        contentDescription = "$title，${state.text}" + if (current) "，当前页" else ""
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Button::class.java.name
    }
}

/** Small illustrations share a normalized coordinate system; nothing is blurred at runtime. */
private class WallpaperPreview(ui: MagaStyle) : View(ui.context) {
    var blurred = false
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = RectF(0f, 0f, 100f, 76f)
    private val viewBounds = RectF()
    private val clipPath = Path()
    private val minHeightPx = ui.dp(62)
    private val maxHeightPx = ui.dp(136)
    private val cornerRadiusPx = ui.px(10f)
    private val sky = gradient(0xff3489f8.toInt(), 0xffb4e9ff.toInt())
    private val haze = gradient(0xff667cf0.toInt(), 0xff9cbfff.toInt())
    private val snow = gradient(Color.WHITE, 0xffa2d9ff.toInt())
    private val blobs = listOf(
        glow(18f, 20f, 46f, 0xe8c5edff.toInt()), glow(85f, 3f, 52f, 0xebd5b6ff.toInt()),
        glow(71f, 72f, 50f, 0xda675be6.toInt()), glow(9f, 74f, 53f, 0xde8be9fb.toInt()),
    )
    private val farPeaks = polygon(0f, 55f, 26f, 30f, 43f, 47f, 67f, 20f, 100f, 51f, 100f, 76f, 0f, 76f)
    private val snowPeaks = polygon(0f, 58f, 28f, 37f, 44f, 51f, 67f, 26f, 100f, 57f, 100f, 76f, 0f, 76f)
    private val foreground = polygon(0f, 67f, 21f, 55f, 40f, 63f, 65f, 53f, 100f, 66f, 100f, 76f, 0f, 76f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = pagePreviewHeightPx(w, minHeightPx, maxHeightPx)
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewBounds.set(0f, 0f, w.toFloat(), h.toFloat())
        clipPath.reset()
        clipPath.addRoundRect(viewBounds, cornerRadiusPx, cornerRadiusPx, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.save()
        canvas.clipPath(clipPath)

        val bgScale = maxOf(w / frame.width(), h / frame.height())
        val bgDx = (w - frame.width() * bgScale) * 0.5f
        val bgDy = (h - frame.height() * bgScale) * if (blurred) 0.5f else 0.62f
        canvas.save()
        canvas.translate(bgDx, bgDy)
        canvas.scale(bgScale, bgScale)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = if (blurred) haze else sky
        canvas.drawRect(frame, paint)
        paint.shader = null
        if (blurred) drawHazeBackdrop(canvas) else drawClear(canvas)
        canvas.restore()

        if (blurred) {
            val fgScale = minOf(w / frame.width(), h / frame.height())
            val fgDx = (w - frame.width() * fgScale) * 0.5f
            val fgDy = (h - frame.height() * fgScale) * 0.5f
            canvas.save()
            canvas.translate(fgDx, fgDy)
            canvas.scale(fgScale, fgScale)
            drawHazeGlass(canvas)
            canvas.restore()
        }

        canvas.restore()
    }

    private fun drawClear(canvas: Canvas) {
        paint.color = 0xdbfff8e5.toInt()
        canvas.drawCircle(26f, 21f, 6.5f, paint)
        paint.color = 0x7de5f8ff
        canvas.drawPath(farPeaks, paint)
        paint.color = Color.WHITE
        paint.shader = snow
        canvas.drawPath(snowPeaks, paint)
        paint.shader = null
        paint.color = 0xb772b9f3.toInt()
        canvas.drawPath(foreground, paint)
        paint.color = 0xa2ffffff.toInt()
        canvas.drawRoundRect(13f, 65f, 34f, 66.5f, 1f, 1f, paint)
        canvas.drawRoundRect(40f, 69f, 62f, 70.5f, 1f, 1f, paint)
    }

    private fun drawHazeBackdrop(canvas: Canvas) {
        for (blob in blobs) {
            paint.shader = blob
            canvas.drawRect(frame, paint)
        }
        paint.shader = null
    }

    private fun drawHazeGlass(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0x35ffffff
        canvas.drawRoundRect(21f, 18f, 79f, 57f, 9f, 9f, paint)
        paint.color = 0x55ffffff
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f
        canvas.drawRoundRect(21f, 18f, 79f, 57f, 9f, 9f, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0x65ffffff
        canvas.drawRoundRect(31f, 32f, 69f, 35.5f, 2f, 2f, paint)
        paint.color = 0x40ffffff
        canvas.drawRoundRect(31f, 42f, 57f, 45f, 2f, 2f, paint)
    }

    private fun gradient(top: Int, bottom: Int) = LinearGradient(0f, 0f, 100f, 76f, top, bottom, Shader.TileMode.CLAMP)

    private fun glow(x: Float, y: Float, radius: Float, color: Int) = RadialGradient(
        x, y, radius, intArrayOf(color, color and 0x77FFFFFF, color and 0x00FFFFFF),
        floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP,
    )

    private fun polygon(vararg points: Float) = Path().apply {
        moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
        close()
    }
}
