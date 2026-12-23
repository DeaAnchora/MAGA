package io.maga.hyperos.pageblur.xposed

import io.maga.hyperos.dualwallpaper.*
import android.os.Handler
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.util.Log
import android.view.Choreographer
import io.maga.hyperos.pageblur.Config
import io.maga.hyperos.pageblur.PageOffsetTracker
import io.maga.hyperos.pageblur.RenderTarget
import io.maga.hyperos.pageblur.TAG
import io.maga.hyperos.pageblur.UNLOCK_FADE_DURATION_MS
import io.maga.hyperos.pageblur.blendUnlockTarget
import io.maga.hyperos.pageblur.unlockElapsedMs
import io.maga.hyperos.pageblur.unlockExpiresAtMs
import io.maga.hyperos.pageblur.renderTarget
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs

internal class DesktopRender(
    val abi: WallpaperAbi,
    val owner: WallpaperService.Engine,
    val impl: Any,
    val renderer: Any,
    private val worker: Handler,
    private val main: Handler,
    private val config: () -> Config,
    private val locked: () -> Boolean,
    val syntheticGlass: () -> Boolean,
    private val systemEffect: () -> Int = { -1 },
) {
    @Volatile var pass: Pass? = null
    @Volatile var page: Float? = null
        private set
    @Volatile var detectedPages: Int? = null
        private set
    @Volatile var lockClearing = false
        private set
    @Volatile private var alive = true
    @Volatile private var hasSurface = owner.surfaceHolder.surface?.isValid == true
    private val pendingRefresh = AtomicBoolean()
    private val pendingRetry = AtomicBoolean()
    private val pendingCrop = AtomicBoolean()
    // Lock/visibility signals and the OEM GL worker share this transition state.
    private val unlockLock = Any()
    @Volatile private var unlockFade: UnlockFade? = null
    private var needsUnlockFade = false
    private val pendingUnlockFrame = AtomicBoolean()
    private var optedInOffsets = false
    var lastType3HealAt: Long? = null // Main thread only.
    @Volatile private var lastRequestTime = 0L
    @Volatile private var lastDebugAt = 0L

    companion object {
        private val CLEAR = RenderTarget(0f, 1f)
        val internalWrite = ThreadLocal<Boolean>()
        val frame = ThreadLocal<Frame>()
    }

    private inner class UnlockFade(val from: RenderTarget, val armedAt: Long) {
        val durationMs = UNLOCK_FADE_DURATION_MS
        var firstFrameAt = 0L // Guarded by unlockLock.
        var choreographer: Choreographer? = null
        val expiry = Runnable { expire() }

        private fun expire() {
            val expired = synchronized(unlockLock) {
                if (unlockFade !== this) return@synchronized false
                val expiresAt = unlockExpiresAtMs(armedAt, firstFrameAt)
                if (SystemClock.uptimeMillis() < expiresAt) {
                    main.postAtTime(expiry, expiresAt)
                    false
                } else {
                    cancelUnlockFadeLocked()
                    true
                }
            }
            if (expired) {
                if (owner.isVisible) request() else scheduleIdleRelease()
            }
        }
        val callback = Choreographer.FrameCallback {
            val active = synchronized(unlockLock) {
                if (unlockFade !== this) false else {
                    choreographer = null
                    pendingUnlockFrame.set(false)
                    canPumpUnlock()
                }
            }
            if (active) request()
        }
        val postCallback = Runnable {
            synchronized(unlockLock) {
                if (unlockFade !== this) return@synchronized
                if (canPumpUnlock()) {
                    Choreographer.getInstance().also { choreographer = it }.postFrameCallback(callback)
                } else {
                    pendingUnlockFrame.set(false)
                }
            }
        }
    }

    class Pass(val animator: Any, val glass: Any, radius: Float, shadow: Float) {
        val io = ReentrantLock()
        @Volatile var nativeRadius = radius
            private set
        @Volatile var nativeShadow = shadow
            private set
        @Volatile var lastFrame: RenderTarget? = null
        fun noteNative(radius: Boolean, value: Float) {
            if (radius) nativeRadius = value else nativeShadow = value
        }
        fun native() = RenderTarget(nativeRadius, nativeShadow)
    }

    private val offsetLock = Any()
    private val tracker = PageOffsetTracker()
    private var settleSeq = 0L
    private var settleRunnable: Runnable? = null

    private fun cancelSettleLocked() {
        settleSeq++ // Also invalidate a callback already dequeued on main.
        settleRunnable?.let { main.removeCallbacks(it) }
        settleRunnable = null
    }

    fun onOffsetsChanged(x: Float, step: Float) {
        synchronized(offsetLock) {
            if (!alive) return
            val update = tracker.onOffset(x, step)
            page = update.page
            detectedPages = update.detectedPages
            cancelSettleLocked()
            val candidate = update.settleCandidateX ?: return
            val seq = settleSeq
            val task = Runnable {
                val changed = synchronized(offsetLock) {
                    if (seq != settleSeq) return@Runnable
                    settleRunnable = null
                    if (!alive || !owner.isVisible || lockClearing || locked()) return@Runnable
                    val promoted = tracker.onSettled(candidate)
                    page = tracker.page
                    detectedPages = tracker.detectedPages
                    promoted
                }
                if (changed) request()
            }
            settleRunnable = task
            main.postDelayed(task, 350L)
        }
    }

    fun invalidateFrame() { pass?.lastFrame = null }

    private fun surfaceReady(): Boolean = hasSurface ||
        (owner.surfaceHolder.surface?.isValid == true).also { if (it) hasSurface = true }

    @Volatile var anyAnimator: Any? = null
    val orientation = OrientationTransitionStateMachine()
    val dualRenderer = DualWallpaperGlRenderer()
    private val dualPending = AtomicBoolean()
    private val vsyncPending = AtomicBoolean()
    fun dualActive() = orientation.sample(SystemClock.uptimeMillis()) != null

    fun shouldKeepEglWarm(): Boolean = alive && (dualActive() ||
        (config().enabled && (unlockFade != null || owner.isVisible) &&
            !lockClearing && !locked() && surfaceReady()))

    fun computeEffectiveRenderTarget(): RenderTarget {
        val p = pass ?: return CLEAR
        return if (!config().enabled || lockClearing || locked()) CLEAR else frameTarget(p)
    }

    fun requestDualFrame() {
        if (!alive || !dualPending.compareAndSet(false,true)) return
        if (!worker.post {
            dualPending.set(false)
            if (alive && surfaceReady()) runCatching {
                (abi.animatorOf(renderer) ?: anyAnimator)?.let { abi.refresh.invoke(it) }
            }.onFailure { Log.w(DUAL_TAG,"Refresh failed",it) }
        }) dualPending.set(false)
    }

    fun dualDrawn(target: RenderTarget) {
        pass?.lastFrame = target
        pendingRefresh.set(false)
        if (unlockFade != null) scheduleUnlockFrame() else request()
    }

    fun nextDualFrame() {
        if (!vsyncPending.compareAndSet(false,true)) return
        main.post {
            Choreographer.getInstance().postFrameCallback {
                vsyncPending.set(false)
                // Always request the terminal frame, even if a sample just expired.
                requestDualFrame()
            }
        }
    }

    fun shouldKeepBitmapCacheWarm(): Boolean =
        alive && config().enabled && surfaceReady()

    fun scheduleIdleRelease(delayMs: Long = 1000L) {
        if (!alive) return
        val r = abi.idleTeardownOf(impl) ?: return
        worker.removeCallbacks(r)
        worker.postDelayed(r, delayMs)
    }

    fun flushForLock() {
        synchronized(offsetLock) { cancelSettleLocked() }
        synchronized(unlockLock) {
            lockClearing = true
            cancelUnlockFadeLocked()
            needsUnlockFade = true
            pendingRefresh.set(false) // A pre-lock request must not throttle the first unlock frame.
            invalidateFrame()
        }
        try {
            val p = pass
            if (alive && surfaceReady() && p != null && differs(p.lastFrame, computeBaseTarget(p))) {
                // Bypass normal redraw gating/coalescing to clear the shared lockscreen buffer.
                worker.post {
                    try {
                        if (alive && lockClearing && surfaceReady() && pass === p) abi.refresh.invoke(p.animator)
                    } catch (e: Exception) {
                        Log.w(TAG, "Native lockscreen clear request failed", e)
                    }
                }
            }
        } finally {
            scheduleIdleRelease()
        }
    }

    fun resumeFromLock(animate: Boolean = true) {
        synchronized(unlockLock) {
            if (!alive || locked()) return
            var resetRefresh = lockClearing
            lockClearing = false
            if (unlockFade == null) {
                if (animate && needsUnlockFade && config().enabled) {
                    val fade = UnlockFade(pass?.lastFrame ?: CLEAR, SystemClock.uptimeMillis())
                    unlockFade = fade
                    resetRefresh = true
                    // Bound the lifetime even if the native engine declines every redraw.
                    main.postAtTime(fade.expiry, unlockExpiresAtMs(fade.armedAt, 0L))
                }
                needsUnlockFade = false
                invalidateFrame()
            }
            if (resetRefresh) pendingRefresh.set(false)
        }
        request(allowHidden = true)
    }

    fun cancelUnlockFade() = synchronized(unlockLock) { cancelUnlockFadeLocked() }

    private fun cancelUnlockFadeLocked() {
        val fade = unlockFade ?: return
        unlockFade = null
        pendingUnlockFrame.set(false)
        main.removeCallbacks(fade.expiry)
        main.removeCallbacks(fade.postCallback)
        fade.choreographer?.removeFrameCallback(fade.callback)
        fade.choreographer = null
    }

    private fun canPumpUnlock(): Boolean =
        alive && config().enabled && surfaceReady() && owner.isVisible && !lockClearing && !locked()

    private fun scheduleUnlockFrame() = synchronized(unlockLock) {
        val fade = unlockFade ?: return@synchronized
        if (canPumpUnlock() && pendingUnlockFrame.compareAndSet(false, true) && !main.post(fade.postCallback)) {
            pendingUnlockFrame.set(false)
        }
    }

    fun surface(available: Boolean) {
        hasSurface = available
        if (!available) {
            synchronized(offsetLock) { cancelSettleLocked() }
            cancelUnlockFade()
            pass = null
            pendingRefresh.set(false)
        }
    }
    fun finish() {
        alive = false
        anyAnimator = null
        orientation.reset()
        surface(false)
    }

    @Synchronized fun capture(animator: Any, glass: Any): Boolean {
        if (!alive || !surfaceReady()) return false
        if (pass?.let { it.animator === animator && it.glass === glass } == true) return false
        val radius = (abi.getRadius.invoke(glass) as Float).takeIf { it.isFinite() } ?: 76f
        val shadow = abi.initialShadow(glass).takeIf { it.isFinite() } ?: 0f
        pass = Pass(animator, glass, radius, shadow)
        if (config().debug) Log.d(TAG, "capture: ${animator.javaClass.simpleName}, synthetic=${syntheticGlass()}, native radius=$radius, shadow=$shadow")
        return true
    }

    @Synchronized fun syncOffsets(span: Boolean, force: Boolean = false) {
        if (!alive || abi.implOf(owner) !== impl) return
        if (!span) {
            val hadPage = synchronized(offsetLock) {
                cancelSettleLocked()
                tracker.clearPage()
                val previous = page
                page = null
                previous != null
            }
            if (hadPage) request()
        }
        val want = span && config().enabled
        if (!force && want == optedInOffsets) return
        owner.setOffsetNotificationsEnabled(want || !abi.nativeSuppressesOffsets())
        optedInOffsets = want
        if (config().debug) Log.d(TAG, "Desktop offset notifications: opted in=$want, span=$span")
    }

    fun wantPanLock(): Boolean {
        val settings = config()
        return alive && settings.enabled && settings.lockPan && abi.rendererPanCandidate(systemEffect())
    }

    fun rebuildCrop(): Boolean {
        val sourceField = abi.imageSource ?: return false
        val updateMethod = abi.updateImage ?: return false
        if (!alive || !surfaceReady() || abi.implOf(owner) !== impl || !pendingCrop.compareAndSet(false, true)) return false
        val queued = main.post {
            try {
                if (!alive || !surfaceReady() || abi.implOf(owner) !== impl) return@post
                val source = sourceField.get(impl) as? String ?: return@post
                // Reuse the OEM texture/SurfaceHolder resize path (DesktopImageEngineImpl.onWallpaperUpdate).
                updateMethod.invoke(impl, source, android.app.WallpaperManager.FLAG_SYSTEM)
            } catch (e: Exception) { Log.w(TAG, "Could not refresh desktop crop; restart wallpaper to apply", e) }
            finally { pendingCrop.set(false) }
        }
        if (!queued) pendingCrop.set(false)
        return queued
    }

    private fun computeBaseTarget(p: Pass, cfg: Config = config(), blocked: Boolean = lockClearing || locked()): RenderTarget {
        val synth = syntheticGlass()
        if (!cfg.enabled) return if (synth) CLEAR else p.native()
        if (lockClearing) return CLEAR
        if (blocked) return if (synth) CLEAR else p.native()
        if (!owner.isVisible && !synth && unlockFade == null) return p.native()
        val baseRadius = if (synth) 76f else p.nativeRadius
        return renderTarget(cfg, page, baseRadius, p.nativeShadow, detectedPages)
    }

    private fun frameTarget(p: Pass): RenderTarget {
        val cfg = config()
        val blocked = lockClearing || locked()
        val base = computeBaseTarget(p, cfg, blocked)
        if (blocked || !cfg.enabled || unlockFade == null) return base
        return synchronized(unlockLock) {
            val fade = unlockFade ?: return@synchronized base
            val now = SystemClock.uptimeMillis()
            val bothClear = base.radius < 1f && fade.from.radius < 1f
            val isFirstVisible = !bothClear && fade.firstFrameAt == 0L && owner.isVisible
            if (isFirstVisible) fade.firstFrameAt = now
            val elapsed = unlockElapsedMs(fade.armedAt, fade.firstFrameAt, now)
            if (isFirstVisible && cfg.debug) {
                Log.d(TAG, "Unlock fade start: waitMs=${(now - fade.armedAt).coerceAtLeast(0L)} elapsedMs=$elapsed")
            }
            if (bothClear || elapsed >= fade.durationMs) {
                cancelUnlockFadeLocked()
                return@synchronized base
            }
            blendUnlockTarget(fade.from, base, elapsed, fade.durationMs)
        }
    }

    private fun differs(a: RenderTarget?, b: RenderTarget): Boolean = a == null ||
        (a.radius >= 1f) != (b.radius >= 1f) || abs(a.radius - b.radius) > .05f || abs(a.shadow - b.shadow) > .003f

    fun request(retryIfPending: Boolean = true, allowHidden: Boolean = false) {
        fun canRefresh() = owner.isVisible || (allowHidden && unlockFade != null)
        val p = pass ?: return
        if (!alive || !surfaceReady() || !canRefresh() || lockClearing || locked()) return
        if (pendingUnlockFrame.get()) return // A queued VSync will request the newest page target.
        if (unlockFade == null && !differs(p.lastFrame, computeBaseTarget(p))) return
        if (pendingRefresh.get()) {
            // Native U() can decline to draw while switching engines. Keep one retry for
            // a coalesced update (e.g. settings/unlock) even if no further offsets arrive.
            val remaining = 250L - (SystemClock.uptimeMillis() - lastRequestTime)
            if (remaining > 0) {
                if (retryIfPending && pendingRetry.compareAndSet(false, true) && !worker.postDelayed({
                        pendingRetry.set(false)
                        request(retryIfPending = false, allowHidden = allowHidden)
                    }, remaining)) pendingRetry.set(false)
                return
            }
            pendingRefresh.set(false)
        }
        if (!pendingRefresh.compareAndSet(false, true)) return
        lastRequestTime = SystemClock.uptimeMillis()
        if (!worker.post {
            try {
                val current = pass
                if (!alive || !surfaceReady() || current == null || !canRefresh() || lockClearing || locked()) {
                    pendingRefresh.set(false)
                    return@post
                }
                val latest = computeBaseTarget(current)
                if (unlockFade == null && !differs(current.lastFrame, latest)) {
                    pendingRefresh.set(false)
                    return@post
                }
                if (config().debug && SystemClock.uptimeMillis() - lastDebugAt >= 300L) {
                    lastDebugAt = SystemClock.uptimeMillis()
                    Log.d(TAG, "Request redraw: page=$page baseRadius=${latest.radius} baseShadow=${latest.shadow}")
                }
                abi.refresh.invoke(current.animator)
            } catch (e: Exception) {
                pendingRefresh.set(false)
                Log.w(TAG, "Native redraw request failed", e)
            }
        }) pendingRefresh.set(false)
    }

    fun beginFrame(): Frame? {
        val p = pass ?: return null
        if (!alive || !surfaceReady() || frame.get() != null) return null
        p.io.lock()
        return try {
            Frame(this, p, p.native(), frameTarget(p)).also { frame.set(it) }
        } catch (e: Throwable) {
            p.io.unlock()
            throw e
        }
    }

    internal class Frame(
        private val state: DesktopRender, val pass: Pass,
        private val native: RenderTarget, private val target: RenderTarget,
    ) {
        private var began = false
        private var changedRadius = false
        private var changedShadow = false
        private var drawn = native

        fun apply() {
            if (began) return
            began = true
            try {
                internalWrite.set(true)
                if (native.radius != target.radius) {
                    changedRadius = true
                    state.abi.setRadius.invoke(pass.glass, target.radius)
                }
                if (native.shadow != target.shadow) {
                    changedShadow = true
                    state.abi.setShadow.invoke(pass.glass, target.shadow)
                }
                drawn = target
            } finally { internalWrite.remove() }
        }

        fun close() {
            try {
                internalWrite.set(true)
                try {
                    if (changedRadius) state.abi.setRadius.invoke(pass.glass, pass.nativeRadius)
                } finally {
                    if (changedShadow) state.abi.setShadow.invoke(pass.glass, pass.nativeShadow)
                }
            } finally {
                internalWrite.remove()
                frame.remove()
                pass.io.unlock()
                pass.lastFrame = drawn
                state.pendingRefresh.set(false)
                if (began && state.pass === pass) {
                    if (state.unlockFade != null) state.scheduleUnlockFrame()
                    // An offset may have arrived during a non-animated draw.
                    else state.request()
                }
            }
        }
    }
}
