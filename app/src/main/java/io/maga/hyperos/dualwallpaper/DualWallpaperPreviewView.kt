package io.maga.hyperos.dualwallpaper

import android.content.Context
import android.graphics.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

internal class DualWallpaperPreviewView(context: Context) : FrameLayout(context), GLSurfaceView.Renderer {
    private val surface = GLSurfaceView(context)
    private val gl = DualWallpaperGlRenderer()
    private val state = OrientationTransitionStateMachine()
    private var viewportWidth = 0
    private var viewportHeight = 0
    private var config = DualWallpaperConfig()
    private val cool by lazy { artwork(true) }
    private val warm by lazy { artwork(false) }
    private var portrait: WallpaperSlot? = null
    private var landscape: WallpaperSlot? = null
    private var playing = false

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0,0,width,height,resources.displayMetrics.density*16)
            }
        }
        clipToOutline = true
        surface.outlineProvider = outlineProvider
        surface.clipToOutline = true
        surface.setEGLContextClientVersion(3)
        surface.setRenderer(this)
        surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        addView(surface,LayoutParams(-1,-1))
    }

    private fun artwork(vertical: Boolean): WallpaperSlot {
        val bitmap = Bitmap.createBitmap(900,540,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val colors = if (vertical) intArrayOf(0xff111d53.toInt(),0xff584dab.toInt(),0xff9edaf9.toInt())
            else intArrayOf(0xff134752.toInt(),0xffed8960.toInt(),0xffffdf91.toInt())
        paint.shader = LinearGradient(0f,0f,if (vertical) 0f else 900f,if (vertical) 540f else 0f,colors,null,Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        val x = if (vertical) 240f else 660f
        paint.shader = RadialGradient(x,180f,240f,0xaafff7da.toInt(),0x00fff7da,Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0xfffff6d8.toInt()
        canvas.drawCircle(x,180f,56f,paint)
        paint.color = if (vertical) 0x6430176e else 0x64113741
        repeat(5) { i ->
            val y = 270f+i*47
            canvas.drawPath(Path().apply {
                moveTo(0f,y); cubicTo(300f,y-220+i*75,580f,y+200-i*95,900f,y-70)
                lineTo(900f,540f); lineTo(0f,540f); close()
            },paint)
        }
        return WallpaperSlot(bitmap,"demo-$vertical")
    }

    fun images(p: WallpaperSlot?, l: WallpaperSlot?) {
        surface.queueEvent { portrait = p; landscape = l }
        surface.requestRender()
    }
    fun play(to: WallpaperOrientation, cfg: DualWallpaperConfig) {
        surface.queueEvent {
            config = cfg
            surface.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            playing = true
            state.triggerPreviewTransition(to.opposite(),to,SystemClock.uptimeMillis(),cfg.durationMs,cfg.style)
        }
        surface.requestRender()
    }
    fun resume() { surface.onResume(); surface.requestRender() }
    fun pause() { surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY; surface.onPause() }
    override fun onSurfaceCreated(unused: GL10?, egl: EGLConfig?) = Unit
    override fun onSurfaceChanged(unused: GL10?, w: Int,h: Int) { viewportWidth = w; viewportHeight = h }
    override fun onDrawFrame(unused: GL10?) {
        val anim = state.sample(SystemClock.uptimeMillis())
        val frame = evaluateTransition(anim?.progress ?: 1f,config.style,config.flowIntensity,config.blurPeak,0f)
        gl.render(viewportWidth,viewportHeight,state.currentOrientation ?: WallpaperOrientation.PORTRAIT,
            frame,config.style,1f,portrait ?: cool,landscape ?: warm)
        if (playing && anim == null) {
            playing = false
            surface.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }
}
