package io.maga.hyperos.lockclock

import android.content.*
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import io.maga.hyperos.pageblur.MODULE
import java.util.WeakHashMap

class LockscreenClockHooks(loader: ClassLoader) {
    private val main = Handler(Looper.getMainLooper())
    private val sessions = linkedMapOf<ViewGroup, Session>()
    private val warned = mutableSetOf<String>()
    private var app: Context? = null
    private var config = LockscreenClockConfig.DEFAULT
    private val zero = PixelOffset(0, 0)

    init {
        val type = runCatching { loader.loadClass("com.android.keyguard.clock.KeyguardClockContainer") }.getOrNull()
        if (type == null) Log.w(LOCK_CLOCK_TAG, "KeyguardClockContainer unavailable") else {
            val bool = Boolean::class.javaPrimitiveType!!
            fun update(owner: Any) {
                val root = owner as? ViewGroup ?: return
                register(root.context)
                if (root.isAttachedToWindow) sessions.getOrPut(root) { Session(root) }.sync()
            }
            for (name in listOf("onFinishInflate", "onAttachedToWindow", "addClockView"))
                after(type, name, action = ::update)
            after(type, "addSecondaryClockToLayer", bool, action = ::update)
            after(type, "onConfigurationChanged", Configuration::class.java, action = ::update)
            after(type, "onDetachedFromWindow") { sessions.remove(it as ViewGroup)?.close() }
            guarded("optional template hook") {
                val controller = loader.loadClass("com.miui.clock.MiuiClockController")
                after(controller, "addClockView", loader.loadClass("com.miui.clock.module.ClockBean"), bool) { owner ->
                    val parent = field(owner, "mParent") ?: (field(owner, "mClockView") as? View)?.parent
                    sessions.values.filter {
                        it.root === parent || it.secondary === parent ||
                            field(it.root, "mMiuiClockController") === owner ||
                            field(it.root, "mMiuiSecondaryClockController") === owner
                    }.forEach { it.sync() }
                }
            }
        }
    }

    private fun guarded(label: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) {
            if (warned.add(label)) Log.w(LOCK_CLOCK_TAG, label, t)
        }
    }

    private fun after(type: Class<*>, name: String, vararg args: Class<*>, action: (Any) -> Unit) {
        guarded("install $name") {
            XposedHelpers.findAndHookMethod(type, name, *args, object : XC_MethodHook() {
                override fun afterHookedMethod(p: MethodHookParam) {
                    if (!p.hasThrowable() && Looper.myLooper() == main.looper) guarded(name) { action(p.thisObject) }
                }
            })
        }
    }

    private fun field(owner: Any?, name: String) = owner?.let {
        runCatching { XposedHelpers.getObjectField(it, name) }.getOrNull()
    }

    private fun applyConfig(next: LockscreenClockConfig) {
        config = next
        sessions.values.forEach { guarded("refresh") { it.sync() } }
    }

    private fun register(context: Context) {
        if (app != null) return
        val c = context.applicationContext ?: context
        app = c
        guarded("observer") {
            c.contentResolver.registerContentObserver(LockscreenClockStore.uri, false, object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = guarded("settings") { applyConfig(LockscreenClockStore.read(c)) }
            })
        }
        guarded("receiver") {
            val filter = IntentFilter(ACTION_LOCK_CLOCK_PING).apply { addAction(ACTION_LOCK_CLOCK_CHANGED) }
            c.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) = guarded("broadcast") broadcast@{
                    if (!isOrderedBroadcast || sentFromPackage != MODULE || sentFromUid < 0 ||
                        sentFromUid == Process.myUid()) return@broadcast
                    when (intent.action) {
                        ACTION_LOCK_CLOCK_CHANGED -> intent.getBundleExtra("config")?.let {
                            val incoming = LockscreenClockConfig.fromBundle(it)
                            // A queued broadcast can arrive after a newer observer notification.
                            val latest = LockscreenClockStore.read(c)
                            applyConfig(if (incoming == latest) incoming else latest)
                        }
                        ACTION_LOCK_CLOCK_PING -> {
                            val active = sessions.values.lastOrNull()
                            active?.sync()
                            setResultExtras(diagnostics(c, active))
                            resultCode = LOCK_CLOCK_ACK
                        }
                    }
                }
            }, filter, null, main, Context.RECEIVER_EXPORTED)
        }
        guarded("initial read") { config = LockscreenClockStore.read(c) }
    }

    private fun diagnostics(c: Context, session: Session?) = Bundle().apply {
        val root = session?.root
        val cfg = (root?.resources ?: c.resources).configuration
        val w = root?.width ?: 0
        val h = root?.height ?: 0
        val bean = field(field(root, "mMiuiClockController"), "mClockBean")
        putBoolean("attached", root?.isAttachedToWindow == true)
        putString("orientation", resolveOrientation(w, h, cfg.orientation == Configuration.ORIENTATION_LANDSCAPE).name)
        putInt("swDp", cfg.smallestScreenWidthDp)
        putBoolean("isTablet", isTabletSw(cfg.smallestScreenWidthDp))
        putInt("width", w)
        putInt("height", h)
        putBoolean("hasSecondary", (session?.secondary?.childCount ?: 0) > 0)
        putString("templateId", bean?.let { runCatching { XposedHelpers.callMethod(it, "getTemplateId") as? String }.getOrNull() })
        putInt("appliedDx", session?.target?.dx ?: 0)
        putInt("appliedDy", session?.target?.dy ?: 0)
    }

    private inner class Session(val root: ViewGroup) {
        var secondary: ViewGroup? = null
        var target = zero
        private val children = WeakHashMap<View, TrackedChild>()
        private val resized = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> guarded("resize") { sync() } }
        init { root.addOnLayoutChangeListener(resized) }

        private inner class TrackedChild : View.OnLayoutChangeListener {
            val state = ChildLayoutOffsetState()
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                guarded("child layout") {
                    if (children[v] === this && eligible(v)) shift(v, state.onOemLayout(l, t, target))
                }
            }
        }

        private fun eligible(v: View): Boolean {
            val parent = v.parent ?: return false
            return parent === root || parent === secondary || (v === field(root, "mLockScreenMagazineClockView") &&
                parent === field(root, "mKeyguardTranslationInfoLayer"))
        }

        private fun shift(v: View, delta: PixelOffset) {
            if (delta == zero) return
            v.offsetLeftAndRight(delta.dx)
            v.offsetTopAndBottom(delta.dy)
            v.invalidate()
            (v.parent as? View)?.invalidate()
        }

        private fun forget(v: View) {
            val child = children.remove(v) ?: return
            v.removeOnLayoutChangeListener(child)
            shift(v, child.state.syncCurrent(v.left, v.top, zero))
        }

        fun sync() {
            val layer = field(root, "mKeyguardSecondaryClockContainer") as? ViewGroup
                ?: runCatching { XposedHelpers.callMethod(root, "getSecondaryClockLayerView") as? ViewGroup }.getOrNull()
            if (layer !== secondary) {
                secondary?.removeOnLayoutChangeListener(resized)
                secondary = layer
                layer?.addOnLayoutChangeListener(resized)
            }
            val cfg = root.resources.configuration
            val next = computePixelOffset(config, root.width, root.height,
                cfg.orientation == Configuration.ORIENTATION_LANDSCAPE, cfg.smallestScreenWidthDp)
            if (config.debug && target != next) Log.d(LOCK_CLOCK_TAG, "${root.width}x${root.height} $next")
            target = next
            children.keys.toList().filter { !eligible(it) || next == zero }.forEach(::forget)
            if (next == zero) return
            fun track(v: View) {
                if (v === root || v === layer) return
                val child = children.getOrPut(v) { TrackedChild().also { v.addOnLayoutChangeListener(it) } }
                shift(v, child.state.syncCurrent(v.left, v.top, next))
            }
            for (container in listOfNotNull(root, layer)) {
                for (i in 0 until container.childCount) track(container.getChildAt(i))
            }
            val magazine = field(root, "mLockScreenMagazineClockView") as? View
            if (magazine?.parent != null && magazine.parent === field(root, "mKeyguardTranslationInfoLayer")) track(magazine)
        }

        fun close() {
            root.removeOnLayoutChangeListener(resized)
            secondary?.removeOnLayoutChangeListener(resized)
            children.keys.toList().forEach(::forget)
        }
    }
}
