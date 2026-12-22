package io.maga.hyperos.lockclock

import android.content.Context
import android.graphics.*
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.min
import kotlin.math.roundToInt

internal class LockscreenClockPreviewView(context: Context) : View(context) {
    var onPositionChanged: (Int, Int, Boolean) -> Unit = { _, _, _ -> }
    var wallpaper: Bitmap? = null
        set(value) { field = value; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val screen = RectF()
    private val clip = Path()
    private val dash = DashPathEffect(floatArrayOf(7f, 8f), 0f)
    private var gradient: Shader? = null
    private var portrait = true
    private var ox = 0
    private var oy = 0
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private val baselineFraction get() = if (portrait) .20f else .19f

    fun display(o: LockOrientation, x: Int, y: Int) {
        if (portrait != (o == LockOrientation.PORTRAIT)) {
            portrait = !portrait
            resize()
        }
        ox = x
        oy = y
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = resize()

    private fun resize() {
        if (width == 0 || height == 0) return
        val ratio = if (portrait) .625f else 1.6f
        val w = min(width.toFloat(), height * ratio)
        val h = w / ratio
        screen.set((width-w)/2, (height-h)/2, (width+w)/2, (height+h)/2)
        val radius = min(w,h) * .085f
        clip.reset()
        clip.addRoundRect(screen, radius, radius, Path.Direction.CW)
        gradient = LinearGradient(0f, 0f, w * .55f, h, intArrayOf(0xff111932.toInt(),
            0xff384584.toInt(), 0xff965f80.toInt(), 0xff211e40.toInt()), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = screen.width()
        val h = screen.height()
        if (w <= 0f || h <= 0f) return
        val unit = min(w, h)
        paint.alpha = 255
        canvas.save()
        canvas.clipPath(clip)
        canvas.translate(screen.left, screen.top)
        val image = wallpaper
        if (image == null) {
            paint.shader = gradient
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
        } else {
            val scale = maxOf(w/image.width, h/image.height)
            val dx = (w - image.width*scale)/2
            val dy = (h - image.height*scale)/2
            canvas.drawBitmap(image, null, RectF(dx,dy,w-dx,h-dy), paint)
            canvas.drawColor(0x66000000)
        }
        val base = baselineFraction*h
        paint.color = 0x60ffffff
        paint.pathEffect = dash
        paint.strokeWidth = unit * .004f
        if (ox == 0) canvas.drawLine(w/2, 0f, w/2, h, paint)
        if (oy == 0) canvas.drawLine(0f, base, w, base, paint)
        paint.pathEffect = null
        paint.color = 0xddffffff.toInt()
        paint.typeface = Typeface.DEFAULT
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = unit*.035f
        canvas.drawText("15:38", w*.10f, h*.064f, paint)
        val edge = w*.94f
        val top = h*.05f
        canvas.drawRoundRect(edge-unit*.06f, top-unit*.013f, edge, top+unit*.013f, 4f, 4f, paint)
        for (i in 1..4) {
            val x = edge-unit*(.13f-i*.011f)
            canvas.drawLine(x,top+unit*.014f,x,top+unit*(.014f-i*.007f),paint)
        }
        canvas.drawText("向上滑动解锁", w/2, h*.927f, paint)
        canvas.drawRoundRect(w*.405f, h*.96f, w*.595f, h*.96f+unit*.012f, 12f, 12f, paint)
        val x = w*(.5f+ox/100f)
        val y = base+h*oy/100f
        paint.color = Color.WHITE
        paint.textSize = unit * if (portrait) .158f else .135f
        paint.setShadowLayer(unit*.025f,0f,unit*.006f,0x66000000)
        paint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText("15:38", x, y+unit*.035f, paint)
        paint.typeface = Typeface.DEFAULT
        paint.textSize = unit*.041f
        canvas.drawText("10月18日  星期五", x, y+unit*.105f, paint)
        paint.clearShadowLayer()
        canvas.restore()

        val radius = unit * .085f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * resources.displayMetrics.density
        paint.color = 0x38ffffff
        canvas.drawRoundRect(screen, radius, radius, paint)
        paint.style = Paint.Style.FILL
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!screen.contains(event.x,event.y)) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = event.x
                downY = event.y
                startX = ox
                startY = oy
            }
            MotionEvent.ACTION_MOVE -> {
                val (x,y) = snapOffsetPercent(startX + ((event.x-downX)*100/screen.width()).roundToInt(),
                    startY + ((event.y-downY)*100/screen.height()).roundToInt())
                if (x == ox && y == oy) return true
                if ((x == 0 && ox != 0) || (y == 0 && oy != 0)) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                ox = x
                oy = y
                invalidate()
                onPositionChanged(x,y,true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                onPositionChanged(ox,oy,false)
                if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }
}
