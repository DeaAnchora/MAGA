package io.maga.hyperos.interconnect

import android.app.AndroidAppHelper
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-package Xposed hooks for:
 * 1) Cross-region Xiaomi Interconnectivity & MiShare TapShare (`com.xiaomi.mi_connect_service`,
 *    `com.milink.service`, `com.xiaomi.mirror`, `com.miui.mishare.connectivity`).
 * 2) MiTrustService risk detection bypass (`com.xiaomi.trustservice` 2-layer server-side +
 *    `com.xiaomi.mirror` / `com.milink.service` client-side backstop).
 */
class InterconnectHooks private constructor(
    private val lpparam: XC_LoadPackage.LoadPackageParam,
    private val modulePath: String,
) {
    private val pkg: String = lpparam.packageName
    private val processName: String = lpparam.processName ?: lpparam.packageName
    private val loader: ClassLoader = lpparam.classLoader
    private val realBuildRegion: String = readSystemPropertyDirect(InterconnectPolicy.PROP_BUILD_REGION)

    private val warned = ConcurrentHashMap.newKeySet<String>()
    private val deoptimizedMembers = ConcurrentHashMap.newKeySet<Member>()
    private val hookedTrustImplClasses = ConcurrentHashMap.newKeySet<Class<*>>()
    private val interceptCount = AtomicInteger(0)

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var config: InterconnectConfig = InterconnectConfig.DEFAULT

    @Volatile private var javaHookCount = 0
    @Volatile private var deoptCount = 0
    @Volatile private var nativePatchResult = 0
    @Volatile private var nativeStatus = "not_applicable"
    @Volatile private var trustOnTransactReady = false
    @Volatile private var trustDirectBackstopReady = false
    @Volatile private var dexHookCount = 0

    @Volatile private var lastChannel = ""
    @Volatile private var lastTimestamp = 0L

    private var observerRegistered = false
    private var receiverRegistered = false

    private val deoptimizeMethodHandle: Method? by lazy {
        runCatching {
            XposedBridge::class.java
                .getDeclaredMethod("deoptimizeMethod", Member::class.java)
                .apply { isAccessible = true }
        }.onFailure { warnOnce("resolve-deoptimize-method", it) }.getOrNull()
    }

    init {
        tryReadInitialConfig()
        installContextBootstrapHooks()

        when (pkg) {
            PKG_MI_CONNECT -> {
                installSystemPropertiesHooks()
                if (supportsNativePatch()) {
                    nativeStatus = "pending"
                    installNativeLoadHooks()
                }
                installMiConnectHooks()
                if (supportsNativePatch() && config.regionUnlockEnabled) {
                    tryApplyNativePatch("startup")
                }
            }
            PKG_MILINK -> {
                installSystemPropertiesHooks()
                installMiLinkHooks()
            }
            PKG_MIRROR -> {
                installSystemPropertiesHooks()
                installMirrorHooks()
            }
            PKG_MISHARE -> {
                installSystemPropertiesHooks()
                installMiShareHooks()
            }
            PKG_TRUST_SERVICE -> {
                installTrustServiceHooks()
            }
        }

        findExistingContext()?.let(::ensureStarted)

        Log.i(
            INTERCONNECT_TAG,
            "Initialized pkg=$pkg proc=$processName realRegion='$realBuildRegion' " +
                "javaHooks=$javaHookCount dexHooks=$dexHookCount deopt=$deoptCount " +
                "native=$nativeStatus trustL1=$trustOnTransactReady trustL2=$trustDirectBackstopReady " +
                "cfg=[region=${config.regionUnlockEnabled}(${config.regionTargetMode})," +
                "tap=${config.mishareTapUnlockEnabled},trust=${config.disableTrustRiskEnabled}]",
        )
    }

    private fun effectiveTargetRegion(cfg: InterconnectConfig = config): String =
        InterconnectPolicy.resolveTargetRegion(realBuildRegion, cfg.regionTargetMode)

    private fun supportsNativePatch(): Boolean =
        pkg == PKG_MI_CONNECT && processName == PKG_MI_CONNECT

    private fun tryReadInitialConfig() {
        val ctx = findExistingContext()
        if (ctx != null) {
            runCatching {
                config = InterconnectStore.read(ctx)
            }.onFailure { warnOnce("initial-config-read", it) }
            return
        }
        // Only UID 1000 processes (e.g. mi_connect_service, mirror, trustservice) may query
        // Settings.Global via system context before Application.attachBaseContext runs.
        // Never pass systemContext into ensureStarted().
        if (Process.myUid() == Process.SYSTEM_UID) {
            val sysCtx = findSystemContext() ?: return
            runCatching {
                config = InterconnectStore.read(sysCtx)
            }.onFailure { warnOnce("initial-sys-config-read", it) }
        }
    }

    private fun findExistingContext(): Context? {
        runCatching { AndroidAppHelper.currentApplication() }.getOrNull()?.let { app ->
            if (runCatching { app.packageName }.getOrNull() == pkg) return app
        }
        return runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
            val app = atClass.getMethod("getApplication").invoke(currentAt) as? Application ?: return null
            if (runCatching { app.packageName }.getOrNull() == pkg) app else null
        }.getOrNull()
    }

    private fun findSystemContext(): Context? = runCatching {
        val atClass = Class.forName("android.app.ActivityThread")
        val currentAt = atClass.getMethod("currentActivityThread").invoke(null) ?: return null
        atClass.getMethod("getSystemContext").invoke(currentAt) as? Context
    }.getOrNull()

    private fun installContextBootstrapHooks() {
        runCatching {
            val attachMethod = android.content.ContextWrapper::class.java
                .getDeclaredMethod("attachBaseContext", Context::class.java)
            XposedBridge.hookMethod(attachMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val self = param.thisObject
                    if (self is Application) {
                        ensureStarted(self)
                    }
                }
            })
        }.onFailure { warnOnce("hook-contextwrapper-attachBaseContext", it) }

        runCatching {
            val onCreateMethod = Application::class.java.getDeclaredMethod("onCreate")
            XposedBridge.hookMethod(onCreateMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    (param.thisObject as? Context)?.let(::ensureStarted)
                }
            })
        }.onFailure { warnOnce("hook-app-onCreate", it) }
    }

    private fun installSystemPropertiesHooks() {
        runCatching {
            val spClass = Class.forName("android.os.SystemProperties", false, loader)
            val callback = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val key = param.args.getOrNull(0) as? String ?: return
                    if (!InterconnectPolicy.shouldSpoofProperty(key)) return
                    val cfg = config
                    if (!cfg.regionUnlockEnabled) return
                    val target = effectiveTargetRegion(cfg)
                    param.result = target
                    recordIntercept("SystemProperties.$key->$target")
                    if (cfg.debug) {
                        Log.d(INTERCONNECT_TAG, "[$processName] SystemProperties.get($key) -> $target")
                    }
                }
            }
            for (method in spClass.declaredMethods) {
                if (method.name != "get") continue
                val p = method.parameterTypes
                val isOneArg = p.size == 1 && p[0] == String::class.java
                val isTwoArg = p.size == 2 && p[0] == String::class.java && p[1] == String::class.java
                if (!isOneArg && !isTwoArg) continue
                XposedBridge.hookMethod(method, callback)
                deoptimizeMember(method)
                javaHookCount++
            }
        }.onFailure { warnOnce("install-system-properties", it) }
    }

    private fun installNativeLoadHooks() {
        // Hook ONLY Runtime.nativeLoad (explicit ClassLoader parameter, not @CallerSensitive).
        // Never hook System.loadLibrary or Runtime.loadLibrary0, whose @CallerSensitive
        // Reflection.getCallerClass() breaks native library lookup under LSPosed.
        val afterNativeLoad = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if (param.hasThrowable()) return
                // Runtime.nativeLoad returns null on success and an error string on failure.
                if (param.result != null) return
                val path = param.args.getOrNull(0) as? String ?: return
                if (!path.contains("micontinuity", ignoreCase = true)) return
                if (!config.regionUnlockEnabled) return
                tryApplyNativePatch("post-nativeLoad")
            }
        }

        runCatching {
            javaHookCount += hookAllSafe(Runtime::class.java, "nativeLoad", afterNativeLoad, deoptimize = false)
        }.onFailure { warnOnce("install-runtime-nativeLoad-hook", it) }
    }

    private fun tryApplyNativePatch(reason: String) {
        if (!supportsNativePatch()) return
        val cfg = config
        if (!cfg.regionUnlockEnabled) return
        val target = effectiveTargetRegion(cfg)
        val result = NativeRegionBridge.applyRegionPatch(modulePath, target)
        nativePatchResult = result
        nativeStatus = NativeRegionBridge.getStatus()
        if (result > 0) {
            recordIntercept("Native.GetBuildRegion->$target($result)")
            Log.i(
                INTERCONNECT_TAG,
                "[$processName] Native patch applied ($reason): target=$target count=$result status=$nativeStatus",
            )
        } else if (cfg.debug) {
            Log.d(
                INTERCONNECT_TAG,
                "[$processName] Native patch attempt ($reason): target=$target rc=$result status=$nativeStatus",
            )
        }
    }

    private fun installMiConnectHooks() {
        val propBuildRegionId = resolvePropBuildRegionId()

        // 1. DevRepoNative.getStringProperty(String, int) -> spoof PropBuildRegion
        runCatching {
            val devRepoClass = Class.forName(DEV_REPO_NATIVE_CLASS, false, loader)
            for (method in devRepoClass.declaredMethods) {
                if (method.name != "getStringProperty") continue
                val p = method.parameterTypes
                if (p.size == 2 && p[0] == String::class.java && p[1] == Int::class.javaPrimitiveType) {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val cfg = config
                            if (!cfg.regionUnlockEnabled) return
                            val targetPropId = propBuildRegionId ?: return
                            val propId = param.args.getOrNull(1) as? Int ?: return
                            if (propId != targetPropId) return
                            val target = effectiveTargetRegion(cfg)
                            param.result = target
                            recordIntercept("DevRepoNative.getStringProperty->$target")
                            if (cfg.debug) {
                                Log.d(INTERCONNECT_TAG, "[$processName] DevRepoNative.getStringProperty($propId) -> $target")
                            }
                        }
                    })
                    deoptimizeMember(method)
                    javaHookCount++
                }
            }
        }.onFailure { warnOnce("hook-devrepo-getStringProperty", it) }

        // 2. addServiceInfo on DevRepoNative, NetworkingServiceImpl, and DevRepoNativeWrapper
        val serviceInfoCallback = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cfg = config
                if (!cfg.regionUnlockEnabled) return
                val patchedName = patchAddServiceInfoArgs(param.args) ?: return
                recordIntercept("addServiceInfo.$patchedName")
                if (cfg.debug) {
                    val owner = param.method?.declaringClass?.simpleName.orEmpty()
                    Log.d(INTERCONNECT_TAG, "[$processName] $owner.addServiceInfo patched bit5 for $patchedName")
                }
            }
        }

        val addServiceTargets = listOf(
            DEV_REPO_NATIVE_CLASS,
            NETWORKING_SERVICE_IMPL_CLASS,
            DEV_REPO_NATIVE_WRAPPER_CLASS,
            DEV_REPO_NATIVE_WRAPPER_ALT_CLASS,
        )
        for (className in addServiceTargets) {
            val clazz = runCatching { Class.forName(className, false, loader) }.getOrNull() ?: continue
            javaHookCount += hookAllSafe(clazz, "addServiceInfo", serviceInfoCallback, deoptimize = true)
        }
    }

    private fun resolvePropBuildRegionId(): Int? = runCatching {
        val propTypeClass = Class.forName(PROPERTY_TYPE_CLASS, false, loader)
        val field = runCatching { propTypeClass.getDeclaredField("PropBuildRegion") }.getOrNull()
            ?: runCatching { propTypeClass.getField("PropBuildRegion") }.getOrNull()
            ?: return@runCatching null
        field.isAccessible = true
        when (val value = field.get(null)) {
            is Number -> value.toInt()
            is Enum<*> -> {
                for (getter in listOf("getValue", "value", "getId", "getCode")) {
                    val res = runCatching {
                        value.javaClass.getMethod(getter).invoke(value) as? Number
                    }.getOrNull()
                    if (res != null) return@runCatching res.toInt()
                }
                for (fName in listOf("value", "mValue", "id", "code")) {
                    val res = runCatching {
                        value.javaClass.getDeclaredField(fName).apply { isAccessible = true }.get(value) as? Number
                    }.getOrNull()
                    if (res != null) return@runCatching res.toInt()
                }
                value.ordinal
            }
            else -> null
        }
    }.onFailure { warnOnce("resolve-PropBuildRegion", it) }.getOrNull()

    private fun patchAddServiceInfoArgs(args: Array<Any?>): String? {
        // Case A: direct (..., String serviceName, ..., byte[] serviceData, ...)
        var matchedName: String? = null
        var matchedNameIdx = -1
        for (i in args.indices) {
            val s = args[i] as? String ?: continue
            if (InterconnectPolicy.isPatchableServiceName(s)) {
                matchedName = s
                matchedNameIdx = i
                break
            }
        }
        if (matchedName != null) {
            // Prefer a ByteArray argument appearing after serviceName, falling back to any ByteArray arg.
            for (i in (matchedNameIdx + 1) until args.size) {
                val bytes = args[i] as? ByteArray ?: continue
                if (InterconnectPolicy.patchServiceData(matchedName, bytes)) return matchedName
            }
            for (i in 0 until matchedNameIdx) {
                val bytes = args[i] as? ByteArray ?: continue
                if (InterconnectPolicy.patchServiceData(matchedName, bytes)) return matchedName
            }
        }

        // Case B: wrapper ServiceInfo object holding serviceName & serviceData byte[]
        for (arg in args) {
            if (arg == null || arg is String || arg is ByteArray || arg is Number || arg is Boolean) continue
            val simple = arg.javaClass.simpleName
            if (!simple.contains("ServiceInfo", ignoreCase = true)) continue
            val name = readStringMember(arg, listOf("getServiceName", "serviceName", "mServiceName")) ?: continue
            if (!InterconnectPolicy.isPatchableServiceName(name)) continue
            val bytes = readByteArrayMember(arg, listOf("getServiceData", "serviceData", "mServiceData")) ?: continue
            if (InterconnectPolicy.patchServiceData(name, bytes)) return name
        }
        return null
    }

    private fun readStringMember(obj: Any, candidates: List<String>): String? {
        for (name in candidates) {
            runCatching { obj.javaClass.getMethod(name).invoke(obj) as? String }.getOrNull()?.let { return it }
            runCatching {
                findDeclaredField(obj.javaClass, name)?.get(obj) as? String
            }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun readByteArrayMember(obj: Any, candidates: List<String>): ByteArray? {
        for (name in candidates) {
            runCatching { obj.javaClass.getMethod(name).invoke(obj) as? ByteArray }.getOrNull()?.let { return it }
            runCatching {
                findDeclaredField(obj.javaClass, name)?.get(obj) as? ByteArray
            }.getOrNull()?.let { return it }
        }
        return null
    }

    private fun installMiLinkHooks() {
        // 1. NfcTransportReceiver: hook all (int, int) -> boolean methods to return true
        runCatching {
            val nfcClass = Class.forName(NFC_TRANSPORT_RECEIVER_CLASS, false, loader)
            for (method in nfcClass.declaredMethods) {
                val p = method.parameterTypes
                if (p.size == 2 &&
                    p[0] == Int::class.javaPrimitiveType &&
                    p[1] == Int::class.javaPrimitiveType &&
                    method.returnType == Boolean::class.javaPrimitiveType
                ) {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val cfg = config
                            if (!cfg.regionUnlockEnabled) return
                            param.result = true
                            recordIntercept("NfcTransportReceiver.${method.name}")
                            if (cfg.debug) {
                                Log.d(INTERCONNECT_TAG, "[$processName] NfcTransportReceiver.${method.name} -> true")
                            }
                        }
                    })
                    deoptimizeMember(method)
                    javaHookCount++
                }
            }
        }.onFailure { warnOnce("hook-milink-nfc-receiver", it) }

        // 2. Client-side MiTrustService callback backstop (IMiDeviceStatusCallback.onResult)
        val apkPath = lpparam.appInfo?.sourceDir
        if (!apkPath.isNullOrBlank()) {
            val callbacks = InterconnectDexScanner.scanDeviceStatusCallbacksApk(apkPath)
            hookDeviceStatusCallbackTargets(callbacks, "MiLink.onResult")
        }
    }

    private fun installMirrorHooks() {
        val apkPath = lpparam.appInfo?.sourceDir ?: return
        val scan = InterconnectDexScanner.scanMirrorRiskApk(apkPath)

        // 1. Mirror static checkRemoteDeviceStatus handler: (String, Runnable, String, int, String)V
        for (target in scan.checkStatusMethods) {
            runCatching {
                val clazz = Class.forName(target.className, false, loader)
                val method = clazz.getDeclaredMethod(
                    target.methodName,
                    String::class.java,
                    Runnable::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                )
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = config
                        if (!cfg.disableTrustRiskEnabled) return
                        val rawLevel = param.args.getOrNull(3) as? Int ?: return
                        val sanitized = InterconnectPolicy.sanitizeDeviceStatusLevel(rawLevel, true)
                        if (sanitized != rawLevel) {
                            param.args[3] = sanitized
                            recordIntercept("Mirror.checkRemoteDeviceStatus($rawLevel->$sanitized)")
                            if (cfg.debug) {
                                Log.d(
                                    INTERCONNECT_TAG,
                                    "[$processName] ${target.className}.${target.methodName} level $rawLevel -> $sanitized",
                                )
                            }
                        }
                    }
                })
                deoptimizeMember(method)
                dexHookCount++
                javaHookCount++
            }.onFailure { warnOnce("hook-mirror-check-${target.className}.${target.methodName}", it) }
        }

        // 2. Mirror client IMiDeviceStatusCallback.onResult(String, int, String) backstop
        hookDeviceStatusCallbackTargets(scan.callbackOnResultMethods, "Mirror.onResult")
    }

    private fun hookDeviceStatusCallbackTargets(
        targets: List<InterconnectDexScanner.MethodTarget>,
        channelPrefix: String,
    ) {
        for (target in targets) {
            runCatching {
                val clazz = Class.forName(target.className, false, loader)
                val method = clazz.getDeclaredMethod(
                    target.methodName,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                )
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = config
                        if (!cfg.disableTrustRiskEnabled) return
                        val rawLevel = param.args.getOrNull(1) as? Int ?: return
                        val sanitized = InterconnectPolicy.sanitizeDeviceStatusLevel(rawLevel, true)
                        if (sanitized != rawLevel) {
                            param.args[1] = sanitized
                            recordIntercept("$channelPrefix($rawLevel->$sanitized)")
                            if (cfg.debug) {
                                Log.d(
                                    INTERCONNECT_TAG,
                                    "[$processName] ${target.className}.onResult level $rawLevel -> $sanitized",
                                )
                            }
                        }
                    }
                })
                deoptimizeMember(method)
                dexHookCount++
                javaHookCount++
            }.onFailure { warnOnce("hook-cb-${target.className}.${target.methodName}", it) }
        }
    }

    private fun installMiShareHooks() {
        val apkPath = lpparam.appInfo?.sourceDir ?: return
        val scan = InterconnectDexScanner.scanMiShareApk(apkPath)
        for (target in scan.tapShareMethods) {
            runCatching {
                val clazz = Class.forName(target.className, false, loader)
                val method = clazz.getDeclaredMethod(target.methodName)
                if (!Modifier.isStatic(method.modifiers) || method.returnType != Boolean::class.javaPrimitiveType) {
                    return@runCatching
                }
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = config
                        if (!cfg.regionUnlockEnabled || !cfg.mishareTapUnlockEnabled) return
                        param.result = true
                        recordIntercept("MiShare.tapShare(${target.className.substringAfterLast('.')}.${target.methodName})")
                        if (cfg.debug) {
                            Log.d(INTERCONNECT_TAG, "[$processName] ${target.className}.${target.methodName}() -> true")
                        }
                    }
                })
                deoptimizeMember(method)
                dexHookCount++
                javaHookCount++
            }.onFailure { warnOnce("hook-mishare-${target.className}.${target.methodName}", it) }
        }
    }

    /**
     * 2-layer obfuscation-proof hook inside `com.xiaomi.trustservice` strictly scoped to
     * `IMiDeviceStatusService.getDeviceStatus`. Does NOT touch IMiRemoteAuth, unifiedEncryptService,
     * FaceManagerProxy, PubCertRevise, or MiTrueDeviceSignatureService.
     */
    private fun installTrustServiceHooks() {
        val stubClass = runCatching { Class.forName(TRUST_STATUS_STUB_CLASS, false, loader) }
            .onFailure { warnOnce("resolve-trust-stub", it) }
            .getOrNull() ?: return
        val callbackInterface = runCatching { Class.forName(TRUST_CALLBACK_CLASS, false, loader) }
            .onFailure { warnOnce("resolve-trust-cb-interface", it) }
            .getOrNull()
        val callbackStubClass = runCatching { Class.forName(TRUST_CALLBACK_STUB_CLASS, false, loader) }
            .onFailure { warnOnce("resolve-trust-cb-stub", it) }
            .getOrNull()

        val asInterfaceMethod = callbackStubClass?.let {
            runCatching { it.getMethod("asInterface", IBinder::class.java) }.getOrNull()
        }
        val onResultMethod = callbackInterface?.let {
            runCatching {
                it.getMethod("onResult", String::class.java, Int::class.javaPrimitiveType, String::class.java)
            }.getOrNull()
        }

        // Layer 1: IMiDeviceStatusService$Stub.onTransact(int, Parcel, Parcel, int)
        runCatching {
            val descriptor = readStaticStringField(stubClass, "DESCRIPTOR") ?: DEFAULT_TRUST_DESCRIPTOR
            val txGetDeviceStatus = readStaticIntField(stubClass, "TRANSACTION_getDeviceStatus")
            val onTransact = stubClass.getDeclaredMethod(
                "onTransact",
                Int::class.javaPrimitiveType,
                Parcel::class.java,
                Parcel::class.java,
                Int::class.javaPrimitiveType,
            )
            if (txGetDeviceStatus != null && asInterfaceMethod != null && onResultMethod != null) {
                XposedBridge.hookMethod(onTransact, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cfg = config
                        if (!cfg.disableTrustRiskEnabled) return
                        val code = param.args.getOrNull(0) as? Int ?: return
                        if (code != txGetDeviceStatus) return
                        val data = param.args.getOrNull(1) as? Parcel ?: return
                        val reply = param.args.getOrNull(2) as? Parcel ?: return

                        val startPos = data.dataPosition()
                        val replyStartPos = reply.dataPosition()
                        val replyStartSize = reply.dataSize()
                        var handled = false
                        try {
                            data.enforceInterface(descriptor)
                            val deviceId = data.readString()
                            val cbBinder = data.readStrongBinder()
                            val mode = data.readInt()
                            val reportRisk = data.readInt() != 0
                            val remaining = data.dataAvail()
                            if (remaining == 0) {
                                if (cbBinder != null) {
                                    val callback = asInterfaceMethod.invoke(null, cbBinder)
                                    if (callback != null) {
                                        invokeOnResultSafe(
                                            onResultMethod,
                                            callback,
                                            deviceId ?: "",
                                            InterconnectPolicy.SAFE_SECURITY_LEVEL,
                                            "",
                                        )
                                    }
                                }
                                reply.writeNoException()
                                param.result = true
                                handled = true
                                recordIntercept("TrustService.onTransact")
                                if (cfg.debug) {
                                    Log.d(
                                        INTERCONNECT_TAG,
                                        "[$processName] TrustService.onTransact bypassed getDeviceStatus mode=$mode report=$reportRisk -> 4",
                                    )
                                }
                            } else {
                                warnOnce(
                                    "trust-onTransact-dataAvail",
                                    IllegalStateException("Unexpected getDeviceStatus dataAvail=$remaining"),
                                )
                            }
                        } catch (t: Throwable) {
                            warnOnce("trust-onTransact-exec", t)
                        } finally {
                            if (!handled) {
                                runCatching { data.setDataPosition(startPos) }
                                runCatching { reply.setDataPosition(replyStartPos) }
                                runCatching { reply.setDataSize(replyStartSize) }
                            }
                        }
                    }
                })
                deoptimizeMember(onTransact)
                trustOnTransactReady = true
                javaHookCount++
            }
        }.onFailure { warnOnce("install-trust-onTransact", it) }

        // Layer 2: remoteService.onBind(Intent) -> dynamically hook concrete Stub subclass getDeviceStatus
        runCatching {
            val remoteServiceClass = Class.forName(TRUST_REMOTE_SERVICE_CLASS, false, loader)
            val onBindMethod = remoteServiceClass.getDeclaredMethod("onBind", Intent::class.java)
            XposedBridge.hookMethod(onBindMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) {
                        (param.thisObject as? Context)?.let(::ensureStarted)
                    }
                    if (param.hasThrowable()) return
                    val binder = param.result ?: return
                    if (!stubClass.isInstance(binder)) return
                    val implClass = binder.javaClass
                    if (!hookedTrustImplClasses.add(implClass)) return
                    if (callbackInterface == null || onResultMethod == null) return

                    val getDeviceStatus = findMethodUpHierarchy(
                        implClass,
                        "getDeviceStatus",
                        String::class.java,
                        callbackInterface,
                        Int::class.javaPrimitiveType!!,
                        Boolean::class.javaPrimitiveType!!,
                    ) ?: return

                    XposedBridge.hookMethod(getDeviceStatus, object : XC_MethodHook() {
                        override fun beforeHookedMethod(innerParam: MethodHookParam) {
                            val cfg = config
                            if (!cfg.disableTrustRiskEnabled) return
                            val deviceId = innerParam.args.getOrNull(0) as? String ?: ""
                            val callback = innerParam.args.getOrNull(1)
                            if (callback != null) {
                                invokeOnResultSafe(
                                    onResultMethod,
                                    callback,
                                    deviceId,
                                    InterconnectPolicy.SAFE_SECURITY_LEVEL,
                                    "",
                                )
                            }
                            innerParam.result = null
                            recordIntercept("TrustService.direct")
                            if (cfg.debug) {
                                Log.d(INTERCONNECT_TAG, "[$processName] TrustService direct getDeviceStatus -> 4")
                            }
                        }
                    })
                    deoptimizeMember(getDeviceStatus)
                    trustDirectBackstopReady = true
                    javaHookCount++
                }
            })
            deoptimizeMember(onBindMethod)
            javaHookCount++
        }.onFailure { warnOnce("install-trust-onBind-backstop", it) }
    }

    private fun invokeOnResultSafe(
        onResultMethod: Method,
        callback: Any,
        deviceId: String,
        securityLevel: Int,
        extra: String,
    ) {
        try {
            onResultMethod.invoke(callback, deviceId, securityLevel, extra)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException
            if (cause !is RemoteException) {
                warnOnce("trust-callback-onResult", cause ?: e)
            }
        } catch (t: Throwable) {
            warnOnce("trust-callback-invoke", t)
        }
    }

    @Synchronized
    private fun ensureStarted(context: Context) {
        if (initialized) return
        val app = (context as? Application) ?: context.applicationContext ?: context
        if (runCatching { app.packageName }.getOrNull() != pkg) return
        appContext = app
        initialized = true

        // Synchronously load latest config as soon as Context is attached.
        reloadConfigSync(app)
        if (supportsNativePatch() && config.regionUnlockEnabled && nativePatchResult <= 0) {
            tryApplyNativePatch("context-ready")
        }

        val thread = HandlerThread("MAGA-interconnect", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        val handler = Handler(thread.looper)
        handler.post { setupRuntime(app, handler) }
    }

    private fun setupRuntime(context: Context, handler: Handler) {
        val retry = object : Runnable {
            override fun run() {
                if (!observerRegistered) {
                    observerRegistered = runCatching {
                        val observer = object : ContentObserver(handler) {
                            override fun onChange(selfChange: Boolean) {
                                reloadConfig(context, handler)
                            }
                        }
                        context.contentResolver.registerContentObserver(
                            InterconnectStore.uri,
                            false,
                            observer,
                        )
                        reloadConfig(context, handler)
                        true
                    }.onFailure {
                        Log.w(INTERCONNECT_TAG, "[$processName] Settings observer pending: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!receiverRegistered) {
                    receiverRegistered = runCatching {
                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    handlePingBroadcast(this, intent)
                                }
                            },
                            IntentFilter(ACTION_INTERCONNECT_PING),
                            null,
                            handler,
                            Context.RECEIVER_EXPORTED,
                        )
                        true
                    }.onFailure {
                        Log.w(INTERCONNECT_TAG, "[$processName] Ping receiver pending: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!observerRegistered || !receiverRegistered) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                }
            }
        }
        handler.post(retry)
    }

    private fun reloadConfigSync(context: Context) {
        val token = Binder.clearCallingIdentity()
        try {
            config = InterconnectStore.read(context)
        } catch (t: Throwable) {
            warnOnce("reload-config-sync", t)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun reloadConfig(context: Context, handler: Handler) {
        val token = Binder.clearCallingIdentity()
        try {
            val next = InterconnectStore.read(context)
            config = next
            if (supportsNativePatch()) {
                if (next.regionUnlockEnabled) {
                    tryApplyNativePatch("config-change")
                } else if (nativePatchResult > 0 && realBuildRegion.isNotEmpty()) {
                    val rc = NativeRegionBridge.applyRegionPatch(modulePath, realBuildRegion)
                    nativeStatus = NativeRegionBridge.getStatus()
                    Log.i(
                        INTERCONNECT_TAG,
                        "[$processName] Native region restored to real='$realBuildRegion' (rc=$rc status=$nativeStatus)",
                    )
                }
            }
            if (next.debug) {
                Log.d(
                    INTERCONNECT_TAG,
                    "[$processName] Config reloaded: region=${next.regionUnlockEnabled}(${next.regionTargetMode}) " +
                        "tap=${next.mishareTapUnlockEnabled} trust=${next.disableTrustRiskEnabled}",
                )
            }
        } catch (t: Throwable) {
            Log.w(INTERCONNECT_TAG, "[$processName] Config reload deferred: ${t.message}")
            handler.postDelayed({ reloadConfig(context, handler) }, RETRY_DELAY_MS)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun handlePingBroadcast(receiver: BroadcastReceiver, intent: Intent) {
        if (intent.action != ACTION_INTERCONNECT_PING) return
        if (!receiver.isOrderedBroadcast ||
            receiver.sentFromPackage != MODULE_PACKAGE ||
            receiver.sentFromUid < 0 ||
            receiver.sentFromUid == Process.myUid()
        ) {
            return
        }

        val cfg = config
        val extras = receiver.getResultExtras(true) ?: Bundle()

        // Merge across multiple processes within the same package (e.g. mi_connect_service + :idm).
        val prevProcesses = extras.getString("processes").orEmpty()
        val processSet = LinkedHashSet<String>()
        if (prevProcesses.isNotEmpty()) {
            prevProcesses.split(',').filter { it.isNotEmpty() }.forEach(processSet::add)
        }
        processSet.add(processName)

        val prevIntercepts = extras.getInt("interceptCount", 0)
        val combinedIntercepts = prevIntercepts + interceptCount.get()

        val prevNativePatched = extras.getBoolean("nativePatched", false)
        val thisNativePatched = nativePatchResult > 0
        val prevNativeStatus = extras.getString("nativeStatus").orEmpty()
        val mergedNativeStatus = when {
            thisNativePatched -> nativeStatus
            prevNativePatched -> prevNativeStatus
            prevNativeStatus.isNotEmpty() && (nativeStatus == "pending" || nativeStatus == "not_applicable") -> prevNativeStatus
            else -> nativeStatus
        }

        val prevLastAt = extras.getLong("lastAt", 0L)
        val useThisLast = lastTimestamp >= prevLastAt && lastChannel.isNotEmpty()

        extras.putString("packageName", pkg)
        extras.putString("processes", processSet.joinToString(","))
        extras.putInt("processCount", processSet.size)
        extras.putString("realRegion", realBuildRegion)
        extras.putString("targetRegion", effectiveTargetRegion(cfg))
        extras.putBoolean("regionUnlockEnabled", cfg.regionUnlockEnabled)
        extras.putBoolean("disableTrustRiskEnabled", cfg.disableTrustRiskEnabled)
        extras.putInt("javaHookCount", extras.getInt("javaHookCount", 0) + javaHookCount)
        extras.putInt("dexHookCount", extras.getInt("dexHookCount", 0) + dexHookCount)
        extras.putInt("deoptCount", extras.getInt("deoptCount", 0) + deoptCount)
        extras.putBoolean("nativePatched", prevNativePatched || thisNativePatched)
        extras.putInt("nativePatchResult", maxOf(extras.getInt("nativePatchResult", 0), nativePatchResult))
        extras.putString("nativeStatus", mergedNativeStatus)
        extras.putBoolean("trustOnTransactReady", extras.getBoolean("trustOnTransactReady", false) || trustOnTransactReady)
        extras.putBoolean("trustDirectBackstopReady", extras.getBoolean("trustDirectBackstopReady", false) || trustDirectBackstopReady)
        extras.putInt("interceptCount", combinedIntercepts)
        if (useThisLast) {
            extras.putString("lastChannel", lastChannel)
            extras.putLong("lastAt", lastTimestamp)
        }

        receiver.setResultExtras(extras)
        receiver.resultCode = INTERCONNECT_ACK
    }

    private fun recordIntercept(channel: String) {
        interceptCount.incrementAndGet()
        lastChannel = channel
        lastTimestamp = System.currentTimeMillis()
    }

    private fun hookAllSafe(
        clazz: Class<*>,
        methodName: String,
        callback: XC_MethodHook,
        deoptimize: Boolean,
    ): Int = runCatching {
        val unhooks = XposedBridge.hookAllMethods(clazz, methodName, callback)
        if (deoptimize) {
            for (unhook in unhooks) {
                deoptimizeMember(unhook.hookedMethod)
            }
        }
        unhooks.size
    }.onFailure { warnOnce("hook-${clazz.simpleName}.$methodName", it) }.getOrDefault(0)

    private fun deoptimizeMember(member: Member?): Boolean {
        val target = member ?: return false
        if (Modifier.isAbstract(target.modifiers) || Modifier.isNative(target.modifiers)) return false
        val handle = deoptimizeMethodHandle ?: return false
        if (!deoptimizedMembers.add(target)) return false
        return runCatching {
            val res = handle.invoke(null, target)
            if (res != false) {
                deoptCount++
                true
            } else {
                false
            }
        }.onFailure { warnOnce("deopt-${target.declaringClass.name}.${target.name}", it) }.getOrDefault(false)
    }

    private fun findDeclaredField(startClass: Class<*>, name: String): java.lang.reflect.Field? {
        var cur: Class<*>? = startClass
        while (cur != null && cur != Any::class.java) {
            try {
                return cur.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                cur = cur.superclass
            }
        }
        return null
    }

    private fun findMethodUpHierarchy(
        startClass: Class<*>,
        name: String,
        vararg paramTypes: Class<*>,
    ): Method? {
        var cur: Class<*>? = startClass
        while (cur != null && cur != Any::class.java) {
            try {
                return cur.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                cur = cur.superclass
            }
        }
        return null
    }

    private fun readStaticIntField(clazz: Class<*>, fieldName: String): Int? = runCatching {
        clazz.getDeclaredField(fieldName).apply { isAccessible = true }.getInt(null)
    }.getOrNull()

    private fun readStaticStringField(clazz: Class<*>, fieldName: String): String? = runCatching {
        clazz.getDeclaredField(fieldName).apply { isAccessible = true }.get(null) as? String
    }.getOrNull() ?: runCatching {
        clazz.getField(fieldName).get(null) as? String
    }.getOrNull()

    private fun readSystemPropertyDirect(key: String): String = runCatching {
        val spClass = Class.forName("android.os.SystemProperties", false, loader)
        val get = spClass.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    private fun warnOnce(label: String, error: Throwable) {
        if (warned.add(label)) {
            Log.w(INTERCONNECT_TAG, "[$processName] $label", error)
        }
    }

    companion object {
        private const val MODULE_PACKAGE = "io.maga.hyperos"
        private const val DEV_REPO_NATIVE_CLASS = "com.xiaomi.continuity.networking.service.DevRepoNative"
        private const val NETWORKING_SERVICE_IMPL_CLASS = "com.xiaomi.continuity.networking.service.NetworkingServiceImpl"
        private const val DEV_REPO_NATIVE_WRAPPER_CLASS = "com.xiaomi.continuity.networking.service.DevRepoNativeWrapper"
        private const val DEV_REPO_NATIVE_WRAPPER_ALT_CLASS = "com.xiaomi.continuity.networking.DevRepoNativeWrapper"
        private const val PROPERTY_TYPE_CLASS = "com.xiaomi.continuity.networking.PropertyType"
        private const val NFC_TRANSPORT_RECEIVER_CLASS = "com.miui.circulate.nfc.relay.NfcTransportReceiver"

        private const val TRUST_STATUS_STUB_CLASS = "com.xiaomi.trustservice.IMiDeviceStatusService\$Stub"
        private const val DEFAULT_TRUST_DESCRIPTOR = "com.xiaomi.trustservice.IMiDeviceStatusService"
        private const val TRUST_CALLBACK_CLASS = "com.xiaomi.trustservice.IMiDeviceStatusCallback"
        private const val TRUST_CALLBACK_STUB_CLASS = "com.xiaomi.trustservice.IMiDeviceStatusCallback\$Stub"
        private const val TRUST_REMOTE_SERVICE_CLASS = "com.xiaomi.trustservice.remoteservice.remoteService"

        private const val RETRY_DELAY_MS = 1000L

        @JvmStatic
        fun isTargetPackage(packageName: String?): Boolean =
            packageName != null && packageName in INTERCONNECT_SCOPE_PACKAGES

        @JvmStatic
        fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam, modulePath: String) {
            if (!isTargetPackage(lpparam.packageName)) return
            InterconnectHooks(lpparam, modulePath)
        }
    }
}
