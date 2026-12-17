package io.maga.hyperos.statusbar

import android.content.Context
import android.database.ContentObserver
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.View.MeasureSpec
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers

/** HyperOS 4: home, keyguard and both control-center header variants include system_icons. */
class StatusBarClusterHooks(loader: ClassLoader) {
    private val containerType = loader.loadClass("$SYS.statusbar.views.MiuiStatusBatteryContainer")
    private val iconType = loader.loadClass("$SYS.statusbar.views.MiuiStatusIconContainer")
    private val batteryType = loader.loadClass("$SYS.statusbar.views.MiuiBatteryMeterView")
    private val displayableType = loader.loadClass("$SYS.statusbar.StatusIconDisplayable")
    private val darkDispatcher = loader.loadClass("$SYS.plugins.DarkIconDispatcher")
    private val darkDispatcherExt = loader.loadClass("$SYS.statusbar.DarkIconDispatcherExt")
    private val batterySlot = XposedHelpers.findField(containerType, "mBattery")
    private val iconsSlot = XposedHelpers.findField(containerType, "mStatusIcon")
    private val privacyState = XposedHelpers.findField(containerType, "mPrivacyState")
    private val hideBattery = XposedHelpers.findField(containerType, "mIsHideBattery")
    private val ignoredSlots = XposedHelpers.findField(iconType, "ignoredSlots")
    private val main = Handler(Looper.getMainLooper())
    private val sessions = mutableMapOf<ViewGroup, Session>()
    private val byIcons = mutableMapOf<ViewGroup, Session>()
    private val byBattery = mutableMapOf<View, Session>()
    private val warnings = mutableSetOf<String>()
    private var radios: StatusBarClusterRadios? = null
    private var context: Context? = null
    private var config = StatusBarClusterConfig.DEFAULT
    private var queued = false
    private val loadSettings = Runnable { readSettings() }
    private val refresh = Runnable {
        queued = false
        refreshSessions()
    }
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = readSettings()
    }

    private class Session(val host: String, val container: ViewGroup, val icons: ViewGroup, val battery: View) {
        var cluster: CombinedStatusClusterView? = null
        var failed = false
        var slots: Set<String> = emptySet()
        val clips = mutableMapOf<View, Rect?>()
    }

    init {
        val int = Int::class.javaPrimitiveType!!
        val bool = Boolean::class.javaPrimitiveType!!
        val scopeWidth = "$TAG:measureWidth"
        val scopeSlots = "$TAG:ignoredSlots"
        // Let OEM measure/layout the real battery. Only lend its layout slot the cluster's width
        // during this container's measure pass; never write mBattery, visibility, alpha, or ID.
        hook(containerType, "onMeasure", int, int, callback = object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val s = sessions[p.thisObject] ?: return
                val cluster = s.cluster ?: return
                guarded(s, "measure") {
                    val bounds = p.args[0] as Int
                    val width = if (MeasureSpec.getMode(bounds) == MeasureSpec.UNSPECIFIED) bounds
                        else MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(bounds) - s.container.paddingStart -
                            s.container.paddingEnd).coerceAtLeast(0), MeasureSpec.AT_MOST)
                    val height = p.args[1] as Int
                    cluster.measure(width, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(height),
                        if (MeasureSpec.getMode(height) == MeasureSpec.UNSPECIFIED) MeasureSpec.UNSPECIFIED else MeasureSpec.AT_MOST))
                    if (showInSlot(s)) {
                        val lp = s.battery.layoutParams
                        p.setObjectExtra(scopeWidth, lp.width)
                        lp.width = cluster.measuredWidth
                    }
                }
            }
            override fun afterHookedMethod(p: MethodHookParam) {
                val original = p.getObjectExtra(scopeWidth) as? Int ?: return
                // Always unwind, including when OEM onMeasure threw.
                sessions[p.thisObject]?.battery?.layoutParams?.width = original
            }
        })
        after(containerType, "onLayout", bool, int, int, int, int) { p ->
            val s = sessions[p.thisObject] ?: return@after
            if (s.cluster != null) guarded(s, "layout") { layoutCluster(s) }
        }
        // Both passes consult ignoredSlots. The list additions exist only on the OEM call stack;
        // no isIconVisible/performRemove override and no changes to OEM visibility or Folme state.
        val scopedIcons = object : XC_MethodHook() {
            override fun beforeHookedMethod(p: MethodHookParam) {
                val s = byIcons[p.thisObject] ?: return
                if (s.slots.isEmpty()) return
                guarded(s, "icon slots") {
                    @Suppress("UNCHECKED_CAST")
                    val list = ignoredSlots.get(s.icons) as MutableList<String>
                    val added = s.slots.filterNot(list::contains)
                    if (added.isNotEmpty()) {
                        p.setObjectExtra(scopeSlots, list to added)
                        list.addAll(added)
                    }
                }
            }
            override fun afterHookedMethod(p: MethodHookParam) {
                @Suppress("UNCHECKED_CAST")
                val scope = p.getObjectExtra(scopeSlots) as? Pair<MutableList<String>, List<String>> ?: return
                scope.second.forEach { scope.first.remove(it) }
            }
        }
        hook(iconType, "onMeasure", int, int, callback = scopedIcons)
        hook(iconType, "onLayout", bool, int, int, int, int, callback = scopedIcons)
        after(iconType, "onViewAdded", View::class.java) { p ->
            val s = byIcons[p.thisObject] ?: return@after
            if (s.slots.isNotEmpty()) guarded(s, "added icon") { syncClips(s) }
        }
        after(iconType, "onViewRemoved", View::class.java) { p ->
            byIcons[p.thisObject]?.let { s -> guarded(s, "removed icon") { unclip(s, p.args[0] as View) } }
        }
        after(batteryType, "onBatteryLevelChanged", int, bool, bool, callback = ::batteryChanged)
        after(batteryType, "onChargeStateChanged", bool, bool, callback = ::batteryChanged)
        after(batteryType, "onPowerSaveChanged", bool, callback = ::batteryChanged)
        after(batteryType, "onBatteryStyleChanged", int, callback = ::batteryChanged)
        after(batteryType, "onDarkChangedInternal", callback = ::tintChanged)
        after(batteryType, "onLightDarkTintChanged", int, int, bool, callback = ::tintChanged)
        // Register discovery last: an unsupported ROM cannot create a session with half-installed hooks.
        after(containerType, "onFinishInflate") { p ->
            val container = p.thisObject as ViewGroup
            container.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    runCatching { attach(container) }.onFailure { warn("attach", it) }
                }
                override fun onViewDetachedFromWindow(v: View) = detach(container)
            })
        }
        Log.i(TAG, "HyperOS 4 home/keyguard/control-center hooks registered")
    }

    private fun attach(container: ViewGroup) {
        if (container.display?.displayId != 0 || container in sessions) return
        // The home XML also includes a second system_icons at status_bar_start_side_content.
        // Do not mount there, in standalone island views, or in previews outside these hosts.
        val id = runCatching { container.resources.getResourceEntryName(container.id) }.getOrNull()
        var parent = container.parent as? View
        var host: String? = null
        while (parent != null) {
            val simpleName = parent.javaClass.name.substringAfterLast('.')
            if (supportsClusterHost(simpleName, id)) { host = simpleName; break }
            parent = parent.parent as? View
        }
        host ?: return
        val battery = batterySlot.get(container) as? View ?: return
        val icons = iconsSlot.get(container) as? ViewGroup ?: return
        if (!batteryType.isInstance(battery) || !iconType.isInstance(icons) ||
            battery.parent !== container || icons.parent !== container) return
        val s = Session(host, container, icons, battery)
        if (context == null) {
            val app = container.context.applicationContext ?: container.context
            val source = StatusBarClusterRadios(app, ::queue, ::warn)
            app.contentResolver.registerContentObserver(StatusBarClusterStore.uri, false, observer)
            context = app
            radios = source
        }
        sessions[container] = s
        byIcons[icons] = s
        byBattery[battery] = s
        // The attach listener may run while ViewGroup is dispatching attach to its children.
        // Never add a child or start radio callbacks inside that traversal.
        main.removeCallbacks(loadSettings)
        main.post(loadSettings)
    }

    private fun detach(container: ViewGroup) {
        val s = sessions.remove(container) ?: return
        byIcons.remove(s.icons)
        byBattery.remove(s.battery)
        release(s)
        if (sessions.isEmpty()) radios?.stop()
    }

    private fun readSettings() {
        val next = runCatching { context?.let(StatusBarClusterStore::read) }
            .onFailure { warn("settings", it) }.getOrNull() ?: return
        if (config != next) sessions.values.toList().forEach {
            if (it.failed) release(it)
            it.failed = false
        }
        config = next
        refreshSessions()
    }

    private fun queue() {
        if (config.enabled && !queued && sessions.isNotEmpty()) queued = main.post(refresh)
    }

    private fun refreshSessions() {
        if (!config.enabled || sessions.isEmpty()) {
            sessions.values.toList().forEach(::release)
            radios?.stop()
            return
        }
        val source = radios ?: return
        val radio = runCatching {
            source.start()
            source.snapshot()
        }.onFailure { warn("radio snapshot", it) }.getOrNull() ?: return
        for (s in sessions.values.toList()) if (!s.failed) guarded(s, "refresh") {
            val state = radio.copy(
                battery = XposedHelpers.getIntField(s.battery, "mLevel"),
                charging = XposedHelpers.getBooleanField(s.battery, "mCharging"),
                powerSave = XposedHelpers.getBooleanField(s.battery, "mPowerSave"),
            ).normalized()
            val cluster = s.cluster ?: mount(s)
            cluster.setConfig(config)
            cluster.setState(state)
            val next = replacedClusterSlots(state.mergesWifi(config.networkSlotMode))
            if (s.slots != next) {
                s.slots = next
                syncClips(s)
                s.icons.requestLayout()
            }
            updateTint(s)
        }
    }

    private fun mount(s: Session): CombinedStatusClusterView {
        val cluster = CombinedStatusClusterView(s.container.context).apply {
            // Must not get a touch target or become the global focus during a panel gesture.
            isClickable = false
            isFocusable = false
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            visibility = View.INVISIBLE
            onDrawFailure = { error -> main.post { if (s.cluster === this) fail(s, "draw", error) } }
        }
        s.cluster = cluster
        s.container.addView(cluster, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        Log.i(TAG, "Attached to ${s.host}")
        return cluster
    }

    private fun showInSlot(s: Session): Boolean = clusterOccupiesBatterySlot(
        nativeGone = s.battery.visibility == View.GONE,
        oemHidesSlot = hideBattery.getBoolean(s.container),
        privacyOwnsSlot = (privacyState.get(s.container) as? Enum<*>)?.name in PRIVACY_STATES,
    )

    private fun layoutCluster(s: Session) {
        val cluster = s.cluster ?: return
        // INVISIBLE alone isn't a release signal. If OEM removed the slot for an island/privacy
        // transition, hide only this view; the native icons remain clipped and excluded from measure.
        val show = showInSlot(s)
        setClip(s, s.battery)
        if (show) {
            val battery = s.battery
            val left = battery.left + (battery.width - cluster.measuredWidth) / 2
            val top = battery.top + (battery.height - cluster.measuredHeight) / 2
            cluster.layout(left, top, left + cluster.measuredWidth, top + cluster.measuredHeight)
        }
        val visibility = if (show) View.VISIBLE else View.INVISIBLE
        if (cluster.visibility != visibility) cluster.visibility = visibility
        if (show) updateTint(s)
    }

    private fun syncClips(s: Session) {
        val keep = hashSetOf(s.battery)
        for (i in 0 until s.icons.childCount) {
            val child = s.icons.getChildAt(i)
            if (displayableType.isInstance(child) && XposedHelpers.callMethod(child, "getSlot") in s.slots) keep += child
        }
        s.clips.keys.toList().filterNot(keep::contains).forEach { unclip(s, it) }
        keep.forEach { setClip(s, it) }
    }

    private fun setClip(s: Session, view: View) {
        val current = view.clipBounds
        if (!s.clips.containsKey(view) || current?.isEmpty != true) s.clips[view] = current
        if (current?.isEmpty != true) view.clipBounds = EMPTY_CLIP
    }

    private fun unclip(s: Session, view: View) {
        if (!s.clips.containsKey(view)) return
        val original = s.clips.remove(view)
        if (view.clipBounds?.isEmpty == true) view.clipBounds = original
    }

    private fun release(s: Session) {
        val cluster = s.cluster ?: return
        s.slots = emptySet()
        s.cluster = null
        cluster.onDrawFailure = null
        s.clips.keys.toList().forEach { view ->
            runCatching { unclip(s, view) }.onFailure { warn("restore clip", it) }
        }
        runCatching { s.container.removeView(cluster) }.onFailure { warn("remove cluster", it) }
        s.icons.requestLayout()
        s.container.requestLayout()
    }

    private fun batteryChanged(p: XC_MethodHook.MethodHookParam) {
        if (byBattery[p.thisObject] != null) queue()
    }

    private fun tintChanged(p: XC_MethodHook.MethodHookParam) {
        val s = byBattery[p.thisObject] ?: return
        if (s.cluster != null) guarded(s, "tint") { updateTint(s) }
    }

    private fun updateTint(s: Session) {
        val cluster = s.cluster ?: return
        val battery = s.battery
        val mark = if (cluster.width > 0 && cluster.visibility == View.VISIBLE) cluster else battery
        val areas = XposedHelpers.getObjectField(battery, "mTintAreas") ?: arrayListOf<Rect>()
        val color = if (XposedHelpers.getBooleanField(battery, "mUseTint")) {
            val tint = XposedHelpers.getIntField(battery, "mTintColor")
            XposedHelpers.callStaticMethod(darkDispatcher, "getTint", areas, mark, tint) as Int
        } else {
            val intensity = XposedHelpers.getFloatField(battery, "mDarkIntensity")
            val dark = (XposedHelpers.callStaticMethod(darkDispatcherExt, "getDarkIntensity", areas, mark, intensity) as Float) > 0f
            XposedHelpers.getIntField(battery, if (dark) "mDarkColor" else "mLightColor")
        }
        cluster.setTintColor(if (Color.alpha(color) == 0) CombinedStatusClusterView.DARK_BAR_INK else color)
    }

    private fun after(type: Class<*>, name: String, vararg signature: Class<*>,
        callback: (XC_MethodHook.MethodHookParam) -> Unit) {
        hook(type, name, *signature, callback = object : XC_MethodHook() {
            override fun afterHookedMethod(p: MethodHookParam) {
                if (!p.hasThrowable() && Looper.myLooper() == main.looper) callback(p)
            }
        })
    }

    private fun hook(type: Class<*>, name: String, vararg signature: Class<*>, callback: XC_MethodHook) {
        XposedHelpers.findAndHookMethod(type, name, *signature, callback)
    }

    private inline fun guarded(s: Session, step: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { fail(s, step, t) }
    }

    private fun fail(s: Session, step: String, t: Throwable) {
        warn("${s.host}: $step", t)
        s.failed = true
        // Don't add/remove children while an OEM layout pass is iterating them.
        main.post { if (s.failed) release(s) }
    }

    @Synchronized private fun warn(step: String, t: Throwable) {
        if (warnings.add(step)) Log.w(TAG, step, t)
    }

    private companion object {
        const val SYS = "com.android.systemui"
        const val TAG = "MAGA/statusbar-cluster"
        val EMPTY_CLIP = Rect()
        val PRIVACY_STATES = setOf("START_SHOW_PRIVACY", "COMPLETE_SHOW_PRIVACY")
    }
}
