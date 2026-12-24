package io.maga.hyperos.assistant

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

class AssistantShortcutHooks(private val loader: ClassLoader) {
    private val warned = ConcurrentHashMap.newKeySet<String>()
    private val dispatchLock = Any()
    private val visRepairLock = Any()

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var workerHandler: Handler? = null
    @Volatile private var config: AssistantShortcutConfig = AssistantShortcutConfig.DEFAULT
    @Volatile private var cachedNavDoubleClick: String? = null
    @Volatile private var cachedNavLongPress: String? = null
    @Volatile private var powerHookReady = false
    @Volatile private var serviceHookReady = false

    @Volatile private var lastDispatchElapsed = 0L
    @Volatile private var lastVisRepairElapsed = 0L
    @Volatile private var visRepairCount = 0
    @Volatile private var lastTriggerLabel = ""
    @Volatile private var lastActionLabel = ""
    @Volatile private var lastMethod = ""
    @Volatile private var lastOk = false
    @Volatile private var lastTimestamp = 0L

    private var observerRegistered = false
    private var receiverRegistered = false

    init {
        installShortcutHook()
        installActivityManagerHook()
    }

    private fun installShortcutHook() {
        runCatching {
            val shortcutClass = Class.forName(SHORTCUT_UTILS_CLASS, false, loader)
            val target = resolveTriggerFunctionMethod(shortcutClass)
                ?: throw NoSuchMethodException("$SHORTCUT_UTILS_CLASS.triggerFunction")
            XposedBridge.hookMethod(target, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) {
                        extractContext(param.thisObject)?.let(::ensureStarted)
                    }
                    val cfg = config
                    if (!cfg.anyEnabled()) return

                    val function = param.args.getOrNull(0) as? String
                    val action = param.args.getOrNull(1) as? String
                    val extras = param.args.getOrNull(2) as? Bundle
                    val powerExtra = runCatching {
                        extras?.getString(EXTRA_LONG_PRESS_POWER_FUNCTION)
                    }.getOrNull()

                    when (val decision = AssistantTriggerPolicy.evaluateShortcutTrigger(cfg, function, action, powerExtra)) {
                        ShortcutDecision.PassThrough -> return
                        ShortcutDecision.SwallowPowerUp -> {
                            if (cfg.debug) {
                                Log.d(ASSISTANT_SHORTCUT_TAG, "Swallow power_up: action=$action function=$function")
                            }
                            param.result = true
                        }
                        ShortcutDecision.RedirectToGoogleSearch -> {
                            appContext?.let(::ensureVoiceInteractionAligned)
                            if (cfg.debug) {
                                Log.d(ASSISTANT_SHORTCUT_TAG, "Redirect shortcut: $action/$function -> $FUNC_LAUNCH_GOOGLE_SEARCH")
                            }
                            param.args[0] = FUNC_LAUNCH_GOOGLE_SEARCH
                            recordTelemetry(
                                source = TriggerSource.POWER_LONG_PRESS,
                                action = ScreenTriggerAction.GEMINI_OVERLAY,
                                method = "ShortCutActionsUtils.launch_google_search",
                                ok = true,
                            )
                        }
                        is ShortcutDecision.DispatchScreen -> {
                            if (cfg.debug) {
                                Log.d(ASSISTANT_SHORTCUT_TAG, "Intercept shortcut: $action/$function -> ${decision.action.name}")
                            }
                            param.result = true
                            if (tryClaimDispatchSlot()) {
                                postDispatch(decision.action, decision.source)
                            }
                        }
                    }
                }
            })
            powerHookReady = true
        }.onFailure { warnOnce("install-shortcut-hook", it) }
    }

    private fun installActivityManagerHook() {
        runCatching {
            val amsClass = Class.forName(AMS_CLASS, false, loader)
            runCatching {
                XposedBridge.hookAllConstructors(amsClass, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable()) {
                            extractContext(param.thisObject)?.let(::ensureStarted)
                        }
                    }
                })
            }.onFailure { warnOnce("install-ams-ctor", it) }

            val hookedMethods = resolveStartServiceMethods(amsClass)
            if (hookedMethods.isEmpty()) {
                throw NoSuchMethodException("$AMS_CLASS.startService")
            }
            for ((method, intentIndex, callingPackageIndex) in hookedMethods) {
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) {
                            extractContext(param.thisObject)?.let(::ensureStarted)
                        }
                        val cfg = config
                        if (!cfg.gesturePillLongPress && !cfg.gesturePillDoubleTap) return

                        val callingPackage = param.args[callingPackageIndex] as? String ?: return
                        if (callingPackage != PKG_HOME && callingPackage != PKG_SYSTEMUI) return

                        val service = param.args[intentIndex] as? Intent ?: return
                        val component = service.component
                        val targetPackage = component?.packageName ?: service.`package`
                        if (targetPackage != PKG_VOICE_ASSIST) return

                        val targetClass = component?.className
                        val startFrom = runCatching { service.getStringExtra(EXTRA_START_FROM) }.getOrNull()
                        val functionKey = runCatching { service.getStringExtra(EXTRA_FUNCTION_KEY) }.getOrNull()

                        if (cfg.debug) {
                            Log.d(
                                ASSISTANT_SHORTCUT_TAG,
                                "VoiceService startService: caller=$callingPackage target=$targetPackage/$targetClass " +
                                    "action=${service.action} startFrom=$startFrom functionKey=$functionKey " +
                                    "navDoubleClick=$cachedNavDoubleClick navLongPress=$cachedNavLongPress",
                            )
                        }

                        val decision = AssistantTriggerPolicy.evaluateVoiceServiceStart(
                            config = cfg,
                            callingPackage = callingPackage,
                            targetPackage = targetPackage,
                            targetClass = targetClass,
                            startFrom = startFrom,
                            functionKey = functionKey,
                            navDoubleClickSetting = cachedNavDoubleClick,
                            navLongPressSetting = cachedNavLongPress,
                        )
                        if (decision is ServiceDecision.Intercept) {
                            param.result = component ?: ComponentName(PKG_VOICE_ASSIST, CLS_VOICE_SERVICE)
                            if (tryClaimDispatchSlot()) {
                                postDispatch(decision.action, decision.source)
                            } else if (cfg.debug) {
                                Log.d(ASSISTANT_SHORTCUT_TAG, "Suppressed duplicate trigger within cooldown: ${decision.source}")
                            }
                        }
                    }
                })
            }
            serviceHookReady = true
        }.onFailure { warnOnce("install-ams-hook", it) }
    }

    private fun resolveTriggerFunctionMethod(shortcutClass: Class<*>): Method? {
        runCatching {
            return shortcutClass.getDeclaredMethod(
                "triggerFunction",
                String::class.java,
                String::class.java,
                Bundle::class.java,
                Boolean::class.javaPrimitiveType,
                String::class.java,
            )
        }
        val candidates = shortcutClass.declaredMethods.filter { it.name == "triggerFunction" }
        return candidates.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 5 && p[0] == String::class.java && p[1] == String::class.java &&
                p[2] == Bundle::class.java && p[3] == Boolean::class.javaPrimitiveType && p[4] == String::class.java
        } ?: candidates.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 4 && p[0] == String::class.java && p[1] == String::class.java &&
                p[2] == Bundle::class.java && p[3] == Boolean::class.javaPrimitiveType
        }
    }

    private data class StartServiceTarget(val method: Method, val intentIndex: Int, val callingPackageIndex: Int)

    private fun resolveStartServiceMethods(amsClass: Class<*>): List<StartServiceTarget> {
        val iAppThread = runCatching { Class.forName(I_APPLICATION_THREAD_CLASS, false, loader) }.getOrNull()
        if (iAppThread != null) {
            val exact = runCatching {
                amsClass.getDeclaredMethod(
                    "startService",
                    iAppThread,
                    Intent::class.java,
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                    String::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
            }.getOrNull()
            if (exact != null) return listOf(StartServiceTarget(exact, intentIndex = 1, callingPackageIndex = 4))
        }
        return amsClass.declaredMethods
            .filter { it.name == "startService" }
            .mapNotNull { method ->
                val params = method.parameterTypes
                val intentIdx = params.indexOf(Intent::class.java)
                if (intentIdx < 0) return@mapNotNull null
                val callingPkgIdx = findCallingPackageIndex(params, intentIdx)
                if (callingPkgIdx < 0) null else StartServiceTarget(method, intentIdx, callingPkgIdx)
            }
    }

    private fun findCallingPackageIndex(params: Array<Class<*>>, intentIdx: Int): Int {
        // Expected public Binder signatures:
        // 7-param: (IApplicationThread, Intent, String resolvedType, boolean requireFg, String callingPkg, String featureId, int userId)
        // 6-param: (IApplicationThread, Intent, String resolvedType, boolean requireFg, String callingPkg, int userId)
        // 5-param: (IApplicationThread, Intent, String resolvedType, String callingPkg, int userId)
        val boolIdx = params.indexOfFirst { it == Boolean::class.javaPrimitiveType }
        if (boolIdx > intentIdx && boolIdx + 1 < params.size && params[boolIdx + 1] == String::class.java) {
            return boolIdx + 1
        }
        val stringIndices = params.indices.filter { it > intentIdx && params[it] == String::class.java }
        return if (stringIndices.size >= 2) stringIndices[1] else -1
    }

    private fun extractContext(owner: Any?): Context? = owner?.let {
        runCatching { XposedHelpers.getObjectField(it, "mContext") as? Context }.getOrNull()
    }

    @Synchronized
    private fun ensureStarted(context: Context) {
        if (initialized) return
        appContext = context
        val thread = HandlerThread("MagaAssistant", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        val handler = Handler(thread.looper)
        workerHandler = handler
        initialized = true
        handler.post { setupRuntime(context, handler) }
    }

    private fun setupRuntime(context: Context, handler: Handler) {
        val retry = object : Runnable {
            override fun run() {
                if (!observerRegistered) {
                    observerRegistered = runCatching {
                        val cr = context.contentResolver
                        val observer = object : ContentObserver(handler) {
                            override fun onChange(selfChange: Boolean) {
                                reloadConfig(context, handler)
                            }
                        }
                        cr.registerContentObserver(AssistantShortcutStore.uri, false, observer)
                        cr.registerContentObserver(Settings.Secure.getUriFor("NavDoubleClick"), false, observer)
                        cr.registerContentObserver(Settings.Secure.getUriFor("NavLongPress"), false, observer)
                        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_ASSISTANT), false, observer)
                        cr.registerContentObserver(Settings.Secure.getUriFor(KEY_VOICE_INTERACTION_SERVICE), false, observer)
                        reloadConfig(context, handler)
                        true
                    }.onFailure {
                        Log.w(ASSISTANT_SHORTCUT_TAG, "Settings observer pending during boot: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!receiverRegistered) {
                    receiverRegistered = runCatching {
                        val userFilter = IntentFilter(ACTION_USER_SWITCHED).apply {
                            addAction(Intent.ACTION_USER_UNLOCKED)
                            addAction(Intent.ACTION_BOOT_COMPLETED)
                        }
                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    reloadConfig(context, handler)
                                    if (intent.action == Intent.ACTION_USER_UNLOCKED ||
                                        intent.action == Intent.ACTION_BOOT_COMPLETED
                                    ) {
                                        ensureVoiceInteractionAligned(context)
                                        handler.postDelayed(
                                            { ensureVoiceInteractionAligned(context) },
                                            VIS_BOOT_RECHECK_DELAY_MS,
                                        )
                                    }
                                }
                            },
                            userFilter,
                            null,
                            handler,
                            Context.RECEIVER_NOT_EXPORTED,
                        )

                        val controlFilter = IntentFilter(ACTION_ASSISTANT_PING).apply {
                            addAction(ACTION_ASSISTANT_TEST)
                        }
                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    handleControlBroadcast(this, intent)
                                }
                            },
                            controlFilter,
                            null,
                            handler,
                            Context.RECEIVER_EXPORTED,
                        )
                        true
                    }.onFailure {
                        Log.w(ASSISTANT_SHORTCUT_TAG, "Control receiver pending during boot: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!observerRegistered || !receiverRegistered) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                }
            }
        }
        handler.post(retry)
    }

    private fun reloadConfig(context: Context, handler: Handler) {
        runCatching {
            val cr = context.contentResolver
            config = AssistantShortcutStore.read(context)
            cachedNavDoubleClick = Settings.Secure.getString(cr, "NavDoubleClick")
            cachedNavLongPress = Settings.Secure.getString(cr, "NavLongPress")
            ensureVoiceInteractionAligned(context)
        }.onFailure {
            Log.w(ASSISTANT_SHORTCUT_TAG, "Config reload deferred: ${it.message}")
            handler.postDelayed({ reloadConfig(context, handler) }, RETRY_DELAY_MS)
        }
    }

    private fun ensureVoiceInteractionAligned(context: Context): Boolean {
        val cfg = config
        if (!cfg.anyEnabled() && !cfg.restrictXiaoAiBackground) return false
        val token = Binder.clearCallingIdentity()
        return try {
            if (cfg.restrictXiaoAiBackground) {
                ensureVoiceTriggerSuppressed(context)
            }
            if (!cfg.anyEnabled()) return false
            runCatching {
                val cr = context.contentResolver
                val assistant = Settings.Secure.getString(cr, KEY_ASSISTANT)
                val vis = Settings.Secure.getString(cr, KEY_VOICE_INTERACTION_SERVICE)
                val candidate = AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = cfg,
                    assistant = assistant,
                    voiceInteractionService = vis,
                    assistantIsVoiceInteractionService = true,
                ) ?: return false

                val isVis = isValidVoiceInteractionService(context, candidate)
                val target = AssistantTriggerPolicy.shouldRepairVoiceInteractionService(
                    config = cfg,
                    assistant = assistant,
                    voiceInteractionService = vis,
                    assistantIsVoiceInteractionService = isVis,
                ) ?: return false

                synchronized(visRepairLock) {
                    val now = SystemClock.elapsedRealtime()
                    if (lastVisRepairElapsed > 0L && now - lastVisRepairElapsed < VIS_REPAIR_COOLDOWN_MS) {
                        return false
                    }
                    val currentVis = Settings.Secure.getString(cr, KEY_VOICE_INTERACTION_SERVICE)
                    if (currentVis?.trim() == target) {
                        return false
                    }
                    lastVisRepairElapsed = now
                    val wrote = Settings.Secure.putString(cr, KEY_VOICE_INTERACTION_SERVICE, target)
                    if (!wrote) {
                        return false
                    }
                    visRepairCount++
                    Log.i(
                        ASSISTANT_SHORTCUT_TAG,
                        "Restored voice_interaction_service=$target (was=$currentVis)",
                    )
                    true
                }
            }.onFailure { warnOnce("vis-repair", it) }.getOrDefault(false)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun ensureVoiceTriggerSuppressed(context: Context) {
        runCatching {
            val cr = context.contentResolver
            var changed = false
            if (Settings.Global.getString(cr, KEY_VOICE_TRIGGER_ENABLED) != "0") {
                if (Settings.Global.putString(cr, KEY_VOICE_TRIGGER_ENABLED, "0")) changed = true
            }
            if (Settings.Secure.getString(cr, KEY_GLOBAL_VOICE_TRIGGER_ENABLED) != "0") {
                if (Settings.Secure.putString(cr, KEY_GLOBAL_VOICE_TRIGGER_ENABLED, "0")) changed = true
            }
            if (Settings.Secure.getString(cr, KEY_DISABLE_VOICETRIGGER) != "1") {
                if (Settings.Secure.putString(cr, KEY_DISABLE_VOICETRIGGER, "1")) changed = true
            }
            if (changed && config.debug) {
                Log.d(ASSISTANT_SHORTCUT_TAG, "Aligned XiaoAi voice trigger settings to restricted state")
            }
        }.onFailure { warnOnce("xiaoai-voice-trigger-align", it) }
    }

    private fun isValidVoiceInteractionService(context: Context, candidate: String): Boolean {
        val cn = ComponentName.unflattenFromString(candidate) ?: return false
        val pm = context.packageManager
        val info = runCatching {
            pm.getServiceInfo(cn, PackageManager.ComponentInfoFlags.of(0L))
        }.getOrNull() ?: return false
        if (info.permission != PERM_BIND_VOICE_INTERACTION) return false
        if (info.applicationInfo?.enabled == false) return false
        val state = runCatching { pm.getComponentEnabledSetting(cn) }.getOrNull() ?: return false
        return when (state) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> info.enabled
            else -> false
        }
    }

    private fun handleControlBroadcast(receiver: BroadcastReceiver, intent: Intent) {
        if (!receiver.isOrderedBroadcast ||
            receiver.sentFromPackage != MODULE_PACKAGE ||
            receiver.sentFromUid < 0 ||
            receiver.sentFromUid == Process.myUid()
        ) {
            return
        }
        when (intent.action) {
            ACTION_ASSISTANT_PING -> {
                receiver.setResultExtras(
                    Bundle().apply {
                        putBoolean("powerHookReady", powerHookReady)
                        putBoolean("serviceHookReady", serviceHookReady)
                        putString("lastTrigger", lastTriggerLabel)
                        putString("lastAction", lastActionLabel)
                        putString("lastMethod", lastMethod)
                        putBoolean("lastOk", lastOk)
                        putLong("lastAt", lastTimestamp)
                        putInt("visRepairCount", visRepairCount)
                    },
                )
                receiver.resultCode = ASSISTANT_ACK
            }
            ACTION_ASSISTANT_TEST -> {
                val actionName = intent.getStringExtra(EXTRA_TEST_ACTION)
                val action = ScreenTriggerAction.entries.firstOrNull { it.name == actionName }
                    ?: ScreenTriggerAction.GEMINI_OVERLAY
                val source = if (action == ScreenTriggerAction.CIRCLE_TO_SEARCH) {
                    TriggerSource.PILL_LONG_PRESS
                } else {
                    TriggerSource.PILL_DOUBLE_TAP
                }
                val (ok, method) = dispatchAssist(action, source)
                receiver.setResultExtras(
                    Bundle().apply {
                        putBoolean("dispatched", ok)
                        putString("method", method)
                        putString("action", action.label)
                    },
                )
                receiver.resultCode = ASSISTANT_ACK
            }
        }
    }

    private fun tryClaimDispatchSlot(): Boolean = synchronized(dispatchLock) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastDispatchElapsed < DISPATCH_COOLDOWN_MS) {
            false
        } else {
            lastDispatchElapsed = now
            true
        }
    }

    private fun postDispatch(action: ScreenTriggerAction, source: TriggerSource) {
        val handler = workerHandler
        if (handler != null) {
            handler.post { dispatchAssist(action, source) }
        } else {
            dispatchAssist(action, source)
        }
    }

    private fun dispatchAssist(action: ScreenTriggerAction, source: TriggerSource): Pair<Boolean, String> {
        val token = Binder.clearCallingIdentity()
        val result = try {
            if (appContext?.let(::ensureVoiceInteractionAligned) == true) {
                SystemClock.sleep(VIS_REBIND_SETTLE_MS)
            }
            when (action) {
                ScreenTriggerAction.CIRCLE_TO_SEARCH -> {
                    val bundle = Bundle().apply {
                        putInt("omni.entry_point", 1)
                        putLong("invocation_time_ms", SystemClock.elapsedRealtime())
                        putInt("invocation_type", INVOCATION_TYPE_GESTURE)
                        putBoolean("micts_trigger", true)
                        putInt("android.intent.extra.ASSIST_INPUT_DEVICE_ID", -1)
                        putInt("android.intent.extra.ASSIST_DISPLAY_ID", 0)
                    }
                    // Primary path for China ROM Android 17: showSessionForActiveService accepts omni.entry_point.
                    val primaryOk = runCatching { invokeVoiceInteractionActiveService(bundle) }
                        .onFailure { warnOnce("vims-omni", it) }
                        .getOrDefault(false)
                    if (primaryOk) {
                        true to "VIMS.showSessionForActiveService(omni)"
                    } else {
                        val fallbackOk = runCatching { invokeStatusBarStartAssist(bundle) }
                            .onFailure { warnOnce("sb-omni-fallback", it) }
                            .getOrDefault(false)
                        if (fallbackOk) {
                            true to "StatusBarInternal.startAssist(omni-fallback)"
                        } else {
                            false to "dispatch_failed"
                        }
                    }
                }
                ScreenTriggerAction.GEMINI_OVERLAY -> {
                    val bundle = Bundle().apply {
                        putInt("android.intent.extra.ASSIST_INPUT_DEVICE_ID", -1)
                        putInt(
                            "invocation_type",
                            if (source == TriggerSource.POWER_LONG_PRESS) INVOCATION_TYPE_POWER else INVOCATION_TYPE_GESTURE,
                        )
                    }
                    val primaryOk = runCatching { invokeStatusBarStartAssist(bundle) }
                        .onFailure { warnOnce("sb-gemini", it) }
                        .getOrDefault(false)
                    if (primaryOk) {
                        true to "StatusBarInternal.startAssist(gemini)"
                    } else {
                        val fallbackOk = runCatching { invokeVoiceInteractionActiveService(bundle) }
                            .onFailure { warnOnce("vims-gemini-fallback", it) }
                            .getOrDefault(false)
                        if (fallbackOk) {
                            true to "VIMS.showSessionForActiveService(gemini-fallback)"
                        } else {
                            false to "dispatch_failed"
                        }
                    }
                }
            }
        } finally {
            Binder.restoreCallingIdentity(token)
        }

        recordTelemetry(source, action, result.second, result.first)
        if (config.debug) {
            Log.d(
                ASSISTANT_SHORTCUT_TAG,
                "dispatchAssist source=${source.name} action=${action.name} ok=${result.first} method=${result.second}",
            )
        }
        return result
    }

    private fun invokeVoiceInteractionActiveService(bundle: Bundle): Boolean {
        val smClass = Class.forName("android.os.ServiceManager", false, loader)
        val binder = smClass.getMethod("getService", String::class.java)
            .invoke(null, "voiceinteraction") as? IBinder ?: return false
        val stubClass = Class.forName("com.android.internal.app.IVoiceInteractionManagerService\$Stub", false, loader)
        val service = stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, binder) ?: return false

        val methods = service.javaClass.methods.filter { it.name == "showSessionForActiveService" }
        val fiveParam = methods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 5 && p[0] == Bundle::class.java &&
                p[1] == Int::class.javaPrimitiveType &&
                p[2] == String::class.java
        }
        if (fiveParam != null) {
            val res = fiveParam.invoke(service, bundle, SHOW_FLAGS_OMNI, ATTRIBUTION_TAG, null, null)
            return res as? Boolean ?: false
        }
        val fourParam = methods.firstOrNull { m ->
            val p = m.parameterTypes
            p.size == 4 && p[0] == Bundle::class.java && p[1] == Int::class.javaPrimitiveType
        }
        if (fourParam != null) {
            val res = fourParam.invoke(service, bundle, SHOW_FLAGS_OMNI, null, null)
            return res as? Boolean ?: false
        }
        return false
    }

    private fun invokeStatusBarStartAssist(bundle: Bundle): Boolean {
        val localServicesClass = Class.forName("com.android.server.LocalServices", false, loader)
        val sbInternalClass = Class.forName("com.android.server.statusbar.StatusBarManagerInternal", false, loader)
        val sbInternal = localServicesClass.getMethod("getService", Class::class.java)
            .invoke(null, sbInternalClass) ?: return false
        sbInternalClass.getMethod("startAssist", Bundle::class.java).invoke(sbInternal, bundle)
        return true
    }

    private fun recordTelemetry(
        source: TriggerSource,
        action: ScreenTriggerAction,
        method: String,
        ok: Boolean,
    ) {
        lastTriggerLabel = source.label
        lastActionLabel = action.label
        lastMethod = method
        lastOk = ok
        lastTimestamp = System.currentTimeMillis()
    }

    private fun warnOnce(label: String, error: Throwable) {
        if (warned.add(label)) {
            Log.w(ASSISTANT_SHORTCUT_TAG, label, error)
        }
    }

    private companion object {
        const val MODULE_PACKAGE = "io.maga.hyperos"
        const val SHORTCUT_UTILS_CLASS = "com.miui.server.input.util.ShortCutActionsUtils"
        const val AMS_CLASS = "com.android.server.am.ActivityManagerService"
        const val I_APPLICATION_THREAD_CLASS = "android.app.IApplicationThread"
        const val ACTION_USER_SWITCHED = "android.intent.action.USER_SWITCHED"
        const val KEY_ASSISTANT = "assistant"
        const val KEY_VOICE_INTERACTION_SERVICE = "voice_interaction_service"
        const val PERM_BIND_VOICE_INTERACTION = "android.permission.BIND_VOICE_INTERACTION"

        const val SHOW_FLAGS_OMNI = 7 // SHOW_WITH_ASSIST (1) | SHOW_WITH_SCREENSHOT (2) | SHOW_SOURCE_ASSIST_GESTURE (4)
        const val ATTRIBUTION_TAG = "hyperOS_home"
        const val INVOCATION_TYPE_GESTURE = 5
        const val INVOCATION_TYPE_POWER = 6
        const val DISPATCH_COOLDOWN_MS = 350L
        const val VIS_REPAIR_COOLDOWN_MS = 1500L
        const val VIS_BOOT_RECHECK_DELAY_MS = 3000L
        const val VIS_REBIND_SETTLE_MS = 150L
        const val RETRY_DELAY_MS = 1000L
    }
}
