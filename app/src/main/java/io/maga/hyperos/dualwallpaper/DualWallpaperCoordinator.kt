package io.maga.hyperos.dualwallpaper

import android.content.*
import android.content.res.Configuration
import android.opengl.GLES30
import android.os.*
import android.util.Log
import android.view.WindowManager
import de.robv.android.xposed.XSharedPreferences
import io.maga.hyperos.pageblur.MODULE
import io.maga.hyperos.pageblur.xposed.DesktopRender

internal class DualWallpaperCoordinator(private val app: Context, private val engines: () -> List<DesktopRender>) {
    @Volatile private var config = DualWallpaperConfig()
    @Volatile private var error: String? = null
    @Volatile private var authoritativeLoaded = false
    private val cache = WallpaperAssetCache(app) {
        if (config.enabled) engines().forEach { it.requestDualFrame() }
    }
    private fun displayBounds(fallbackW: Int, fallbackH: Int): Pair<Int, Int> {
        val bounds = runCatching { app.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds }.getOrNull()
        return if (bounds != null && !bounds.isEmpty) bounds.width() to bounds.height() else fallbackW to fallbackH
    }

    private fun orientation(bounds: Pair<Int, Int> = displayBounds(0,0)): WallpaperOrientation {
        val (dispW,dispH) = bounds
        val landscape = if (dispW > 0 && dispH > 0 && dispW != dispH) dispW > dispH
            else app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (landscape) WallpaperOrientation.LANDSCAPE else WallpaperOrientation.PORTRAIT
    }

    private fun observe(s: DesktopRender, cfg: DualWallpaperConfig, now: Long, w: Int, h: Int,
        bounds: Pair<Int, Int>): WallpaperOrientation {
        val to = orientation(bounds)
        val started = s.orientation.observe(to,now,s.owner.isVisible,cfg.durationMs,cfg.style)
        if (cfg.debug && started) {
            val (dispW,dispH) = bounds
            val vis = computeVisibleSurfaceRect(w,h,dispW,dispH)
            Log.d(DUAL_TAG,"Transition $to surface=${w}x$h display=${dispW}x$dispH vis=${vis.width}x${vis.height}")
        }
        return to
    }

    private fun update(next: DualWallpaperConfig, persistConfig: Boolean, allowProviderFetch: Boolean) {
        val old = config
        val changed = old != next
        config = next
        cache.sync(next, preferred = orientation(), allowProviderFetch = allowProviderFetch, persistConfig = persistConfig)
        if (changed && (old.enabled || next.enabled)) engines().forEach {
            if (!next.enabled || next.style == TransitionStyle.INSTANT) it.orientation.reset()
            it.invalidateFrame()
            it.requestDualFrame()
        }
    }

    private fun isUserUnlocked(): Boolean = runCatching {
        app.getSystemService(UserManager::class.java)?.isUserUnlocked == true
    }.getOrDefault(false)

    private fun bootstrap() {
        if (!reload(force = true)) cache.readDirectBootConfig()?.let { snapshot ->
            update(snapshot, persistConfig = false, allowProviderFetch = false)
        }
    }

    fun reloadIfPending() {
        if (!authoritativeLoaded) reload(force = false)
    }

    fun reload(force: Boolean = false): Boolean {
        if (!force && authoritativeLoaded) return true
        return runCatching {
            val prefs = XSharedPreferences(MODULE, DUAL_WALLPAPER_PREFS)
            val readable = prefs.file.canRead()
            prefs.reload()
            val unlocked = isUserUnlocked()
            if (readable) {
                val all = prefs.all
                if (all.isNotEmpty()) {
                    if (unlocked) authoritativeLoaded = true
                    update(DualWallpaperConfig.from(all), persistConfig = true, allowProviderFetch = unlocked)
                    true
                } else if (unlocked) {
                    authoritativeLoaded = true
                    update(DualWallpaperConfig(), persistConfig = true, allowProviderFetch = true)
                    true
                } else false
            } else {
                if (unlocked && !prefs.file.exists() && !config.enabled) authoritativeLoaded = true
                false
            }
        }.onFailure { error = it.toString() }.getOrDefault(false)
    }

    fun register() {
        app.registerReceiver(object: BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!isOrderedBroadcast || sentFromPackage != MODULE || sentFromUid < 0 || sentFromUid == Process.myUid()) return
                runCatching {
                    when (intent.action) {
                        ACTION_DUAL_WALLPAPER_CHANGED -> {
                            val next = DualWallpaperConfig.from(intent.getBundleExtra("config") ?: return)
                            authoritativeLoaded = true
                            update(next, persistConfig = true, allowProviderFetch = true)
                        }
                        ACTION_DUAL_WALLPAPER_TEST_TRANSITION -> if (config.enabled) engines().forEach { s ->
                            val to = orientation()
                            s.orientation.triggerPreviewTransition(to.opposite(),to,SystemClock.uptimeMillis(),config.durationMs,config.style)
                            s.requestDualFrame()
                        }
                        ACTION_DUAL_WALLPAPER_PING -> Unit
                        else -> return
                    }
                    setResultExtras(Bundle().apply {
                        putString("orientation",orientation().name)
                        for (o in WallpaperOrientation.entries) {
                            val key = o.name.lowercase()
                            putBoolean(key+"Cached",cache.cached(o,config.version(o)))
                            putBoolean(key+"Loaded",cache.slot(o)?.version == config.version(o))
                        }
                        putBoolean("animating",engines().any { it.dualActive() })
                        putString("lastError",cache.error ?: error)
                    })
                    resultCode = DUAL_ACK
                }.onFailure { Log.w(DUAL_TAG,"Command failed",it) }
            }
        },IntentFilter().apply {
            addAction(ACTION_DUAL_WALLPAPER_CHANGED); addAction(ACTION_DUAL_WALLPAPER_PING)
            addAction(ACTION_DUAL_WALLPAPER_TEST_TRANSITION)
        },Context.RECEIVER_EXPORTED)
        bootstrap()
    }

    // Observe configuration even when the OEM suppresses all hidden draws. Arm before
    // ImageEngineImpl.M chooses keepEgl, not just inside the first onDrawFrame.
    fun changed(s: DesktopRender, request: Boolean = true) {
        val cfg = config
        if (!cfg.enabled || WallpaperOrientation.entries.none { cache.slot(it)?.version == cfg.version(it) }) return
        val size = s.abi.surfaceSize(s.renderer)
        val w = size?.width() ?: 0
        val h = size?.height() ?: 0
        observe(s,cfg,SystemClock.uptimeMillis(),w,h,displayBounds(w,h))
        if (request) s.requestDualFrame()
    }

    fun draw(s: DesktopRender): Boolean {
        val cfg = config
        if (!cfg.enabled) return false
        return runCatching {
            val portrait = cache.slot(WallpaperOrientation.PORTRAIT)?.takeIf { it.version == cfg.portraitVersion }
            val landscape = cache.slot(WallpaperOrientation.LANDSCAPE)?.takeIf { it.version == cfg.landscapeVersion }
            if (portrait == null && landscape == null) return false
            val size = s.abi.surfaceSize(s.renderer)
            val viewport = IntArray(4)
            if (size == null) GLES30.glGetIntegerv(GLES30.GL_VIEWPORT,viewport,0)
            val w = size?.width() ?: viewport[2]
            val h = size?.height() ?: viewport[3]
            val bounds = displayBounds(w,h)
            val (dispW,dispH) = bounds
            val now = SystemClock.uptimeMillis()
            val to = observe(s,cfg,now,w,h,bounds)
            val active = s.orientation.sample(now)
            val custom = if (to == WallpaperOrientation.PORTRAIT) portrait else landscape
            if (active == null && custom == null) return false
            val system = if (active != null && (portrait == null || landscape == null))
                s.abi.systemTexture(s.renderer,s.anyAnimator,s.pass?.glass,w,h) else null
            val target = s.computeEffectiveRenderTarget()
            val style = active?.style ?: cfg.style
            val frame = evaluateTransition(active?.progress ?: 1f,style,cfg.flowIntensity,cfg.blurPeak,target.radius)
            val handled = s.dualRenderer.render(w,h,to,frame,style,target.shadow,portrait,landscape,system,
                displayWidth = dispW, displayHeight = dispH)
            error = s.dualRenderer.lastError
            if (active != null) s.nextDualFrame()
            if (handled) s.dualDrawn(target)
            handled
        }.getOrElse { error = it.toString(); false }
    }
}
