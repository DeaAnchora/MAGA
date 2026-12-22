package io.maga.hyperos.dualwallpaper

import kotlin.math.*

fun shadowBrightnessGain(shadowRatio: Float): Float =
    if (!shadowRatio.isFinite()) 1f else 0.9f + shadowRatio.coerceIn(0f, 1f) * 0.1f

fun shadowSaturationGain(shadowRatio: Float): Float =
    if (!shadowRatio.isFinite()) 1f else 1f + (1f - shadowRatio.coerceIn(0f, 1f)) * 0.1f

data class VisibleSurfaceRect(
    val x: Int, val y: Int, val width: Int, val height: Int,
    val offsetX: Float, val offsetY: Float, val scaleX: Float, val scaleY: Float,
)

// FLAG_SCALED centers the buffer after scaling it to cover the display.
fun computeVisibleSurfaceRect(bufferWidth: Int, bufferHeight: Int,
    displayWidth: Int, displayHeight: Int): VisibleSurfaceRect {
    if (minOf(bufferWidth,bufferHeight,displayWidth,displayHeight) <= 0)
        return VisibleSurfaceRect(0,0,bufferWidth.coerceAtLeast(1),bufferHeight.coerceAtLeast(1),0f,0f,1f,1f)
    val scale = maxOf(displayWidth.toFloat() / bufferWidth, displayHeight.toFloat() / bufferHeight)
    val scaleX = (displayWidth / (bufferWidth * scale)).coerceIn(0.01f, 1f)
    val scaleY = (displayHeight / (bufferHeight * scale)).coerceIn(0.01f, 1f)
    val offsetX = (1f - scaleX) * 0.5f
    val offsetY = (1f - scaleY) * 0.5f
    val visW = (bufferWidth * scaleX).roundToInt().coerceIn(1, bufferWidth)
    val visH = (bufferHeight * scaleY).roundToInt().coerceIn(1, bufferHeight)
    val visX = ((bufferWidth - visW) / 2).coerceIn(0, bufferWidth - visW)
    val visY = ((bufferHeight - visH) / 2).coerceIn(0, bufferHeight - visH)
    return VisibleSurfaceRect(visX,visY,visW,visH,offsetX,offsetY,scaleX,scaleY)
}

data class UvCrop(val scaleX: Float, val scaleY: Float, val offsetX: Float, val offsetY: Float)

fun computeCenterCropUv(texWidth: Int, texHeight: Int, viewWidth: Int, viewHeight: Int): UvCrop {
    if (minOf(texWidth,texHeight,viewWidth,viewHeight) <= 0) return UvCrop(1f,1f,0f,0f)
    val ratio = viewWidth.toDouble() * texHeight / (viewHeight.toDouble() * texWidth)
    val x = min(1.0, ratio).toFloat()
    val y = min(1.0, 1.0 / ratio).toFloat()
    return UvCrop(x,y,(1-x)/2,(1-y)/2)
}

data class TransitionFrame(val progress: Float, val mixFactor: Float, val blurRadius: Float,
    val flowStrength: Float, val chromaticStrength: Float, val colorGlow: Float,
    val swirlAngle: Float, val active: Boolean)

private fun smooth(a: Float, b: Float, t: Float): Float {
    val x = ((t-a)/(b-a)).coerceIn(0f,1f)
    return x*x*(3-2*x)
}

fun evaluateTransition(progress: Float, style: TransitionStyle, flowIntensityPercent: Int,
    blurPeakPercent: Int, targetPageBlur: Float): TransitionFrame {
    if (style == TransitionStyle.INSTANT || progress >= 1f)
        return TransitionFrame(1f,1f,targetPageBlur,0f,0f,0f,0f,false)
    val t = progress.coerceAtLeast(0f)
    val peak = (56f * blurPeakPercent / 100).coerceAtLeast(targetPageBlur+22).coerceAtMost(96f)
    val bell = smooth(0f,.28f,t) * (1-smooth(.52f,1f,t)).pow(1.5f)
    val blur = targetPageBlur + (max(targetPageBlur,peak)-targetPageBlur)*bell
    val soft = style == TransitionStyle.AURORA_MIST
    val pulse = sin(PI * smooth(.08f,.92f,t)).toFloat().coerceAtLeast(0f).pow(1.35f)
    val flow = pulse * flowIntensityPercent.coerceIn(20,160)/100 * if (soft) .34f else 1f
    return TransitionFrame(t,smooth(.18f,.82f,t),blur,flow,.014f*flow,
        pulse * if (soft) .12f else .24f, if (style == TransitionStyle.VORTEX_BLOOM) flow*.68f else 0f,true)
}

data class ActiveTransition(val from: WallpaperOrientation, val to: WallpaperOrientation,
    val startMs: Long, val durationMs: Int, val style: TransitionStyle,
    val startProgress: Float, val progress: Float = startProgress, val leadInMs: Long = 0L)

private const val REAL_ROTATION_LEAD_IN_MS = 140L
private const val LEAD_IN_PROGRESS = .06f

class OrientationTransitionStateMachine {
    @Volatile var currentOrientation: WallpaperOrientation? = null
        private set
    private var transition: ActiveTransition? = null
    private var lastVisible: Long? = null
    @Synchronized fun noteVisible(nowMs: Long) { lastVisible = nowMs }
    @Synchronized fun reset() { currentOrientation = null; transition = null; lastVisible = null }

    @Synchronized fun observe(orientation: WallpaperOrientation, nowMs: Long, visible: Boolean,
        durationMs: Int, style: TransitionStyle): Boolean {
        if (visible) noteVisible(nowMs)
        val old = currentOrientation
        if (old == orientation) return false
        currentOrientation = orientation
        val prior = sample(nowMs)
        transition = if (old == null || style == TransitionStyle.INSTANT ||
            lastVisible?.let { nowMs-it <= 1500 } != true) null else {
            val start = if (prior?.from == orientation) (1-prior.progress).coerceIn(0f,.85f) else 0f
            ActiveTransition(old, orientation, nowMs, durationMs.coerceAtLeast(1), style, start,
                leadInMs = if (start == 0f) REAL_ROTATION_LEAD_IN_MS else 0L)
        }
        return transition != null
    }

    @Synchronized fun triggerPreviewTransition(from: WallpaperOrientation, to: WallpaperOrientation,
        nowMs: Long, durationMs: Int, style: TransitionStyle) {
        currentOrientation = to
        transition = if (from == to || style == TransitionStyle.INSTANT) null
            else ActiveTransition(from,to,nowMs,durationMs.coerceAtLeast(1),style,0f)
    }

    @Synchronized fun sample(nowMs: Long): ActiveTransition? {
        val a = transition ?: return null
        val elapsed = (nowMs-a.startMs).coerceAtLeast(0L)
        val p = when {
            a.leadInMs == 0L -> a.startProgress + elapsed.toFloat()/a.durationMs
            elapsed < a.leadInMs -> LEAD_IN_PROGRESS * elapsed / a.leadInMs
            elapsed >= a.leadInMs + a.durationMs -> 1f
            else -> LEAD_IN_PROGRESS + (1f-LEAD_IN_PROGRESS) * ((elapsed-a.leadInMs).toFloat()/a.durationMs)
        }
        if (p < 1f) return a.copy(progress=p)
        transition = null
        return null
    }
}
