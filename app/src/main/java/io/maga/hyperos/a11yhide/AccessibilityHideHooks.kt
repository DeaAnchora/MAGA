package io.maga.hyperos.a11yhide

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.AttributionSource
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.database.ContentObserver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import android.os.RemoteCallbackList
import android.os.RemoteException
import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure system_server hooks for hiding accessibility / UiAutomation state from selected apps.
 * Zero injection into target application processes, zero polling, zero heartbeats.
 */
class AccessibilityHideHooks(private val loader: ClassLoader) {
    private val warned = ConcurrentHashMap.newKeySet<String>()
    private val deoptimizedMembers = ConcurrentHashMap.newKeySet<Member>()
    // UID -> matched hidden package name, or "" when resolved as not hidden.
    private val uidCache = ConcurrentHashMap<Int, String>()
    private val interceptCount = AtomicInteger(0)

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var config: AccessibilityHideConfig = AccessibilityHideConfig.DEFAULT

    @Volatile private var amsReady = false
    @Volatile private var onTransactReady = false
    @Volatile private var awmReady = false
    @Volatile private var settingsReady = false
    @Volatile private var pmReady = false
    @Volatile private var amsHookCount = 0
    @Volatile private var backstopHookCount = 0
    @Volatile private var awmHookCount = 0
    @Volatile private var settingsHookCount = 0
    @Volatile private var pmHookCount = 0
    @Volatile private var deoptCount = 0

    @Volatile private var lastPackage = ""
    @Volatile private var lastChannel = ""
    @Volatile private var lastTimestamp = 0L

    private val deoptimizeMethodHandle: Method? by lazy {
        runCatching {
            XposedBridge::class.java
                .getDeclaredMethod("deoptimizeMethod", Member::class.java)
                .apply { isAccessible = true }
        }.onFailure { warnOnce("resolve-deoptimize-method", it) }.getOrNull()
    }

    // Cached reflection handles for hot paths
    @Volatile private var transportOuterField: Field? = null
    @Volatile private var transportGetProviderMethod: Method? = null
    @Volatile private var setStateMethod: Method? = null
    @Volatile private var notifyServicesStateChangedMethod: Method? = null
    @Volatile private var clientClassCached: Class<*>? = null
    @Volatile private var clientUidField: Field? = null
    @Volatile private var clientPackagesField: Field? = null
    @Volatile private var remoteConnClassCached: Class<*>? = null
    @Volatile private var remoteConnUidField: Field? = null
    @Volatile private var remoteConnPkgField: Field? = null
    @Volatile private var sliceGetListMethod: Method? = null
    @Volatile private var sliceConstructor: Constructor<*>? = null

    private var observerRegistered = false
    private var receiversRegistered = false

    init {
        resolveClientCallbackMethods()
        installAmsHooks()
        installAwmHooks()
        installSettingsProviderHooks()
        installPmHooks()
        Log.i(
            A11Y_HIDE_TAG,
            "Initialized hooks: amsHookCount=$amsHookCount onTransactReady=$onTransactReady " +
                "backstopHookCount=$backstopHookCount awmHookCount=$awmHookCount " +
                "settingsHookCount=$settingsHookCount pmHookCount=$pmHookCount deoptCount=$deoptCount",
        )
    }

    private fun resolveClientCallbackMethods() {
        runCatching {
            val clientInterface = Class.forName(I_A11Y_CLIENT_CLASS, false, loader)
            setStateMethod = clientInterface.getMethod("setState", Int::class.javaPrimitiveType)
            notifyServicesStateChangedMethod =
                clientInterface.getMethod("notifyServicesStateChanged", Long::class.javaPrimitiveType)
        }.onFailure { warnOnce("resolve-a11y-client-methods", it) }
    }

    private fun installAmsHooks() {
        runCatching {
            val amsClass = Class.forName(AMS_CLASS, false, loader)
            runCatching {
                XposedBridge.hookAllConstructors(amsClass, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable()) {
                            extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        }
                    }
                })
            }.onFailure { warnOnce("hook-ams-ctor", it) }

            var hooked = 0

            // 1. addClient(IAccessibilityManagerClient, int) -> long (IntPair(clientState, relevantEventTypes))
            hooked += hookAllSafe(
                amsClass,
                "addClient",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        if (param.hasThrowable()) return
                        val raw = param.result as? Long ?: return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        val masked = AccessibilityHidePolicy.maskAddClientResult(raw)
                        param.result = masked
                        recordIntercept(pkg, "AMS.addClient")
                        if (config.debug) {
                            Log.d(
                                A11Y_HIDE_TAG,
                                "addClient masked pkg=$pkg raw=0x${java.lang.Long.toHexString(raw)} -> 0x${java.lang.Long.toHexString(masked)}",
                            )
                        }
                    }
                },
                deoptimize = true,
            )

            // 2. sendStateToClients(int clientState, RemoteCallbackList<IAccessibilityManagerClient> clients)
            hooked += hookAllSafe(
                amsClass,
                "sendStateToClients",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return
                        val clientState = param.args.getOrNull(0) as? Int ?: return
                        if (!AccessibilityHidePolicy.hasHiddenStateFlags(clientState)) return
                        val clients = param.args.getOrNull(1) as? RemoteCallbackList<*> ?: return
                        val invokeSetState = setStateMethod ?: return

                        val maskedState = AccessibilityHidePolicy.maskClientState(clientState)
                        val count = try {
                            clients.beginBroadcast()
                        } catch (e: IllegalStateException) {
                            warnOnce("sendState-beginBroadcast", e)
                            return
                        }
                        try {
                            for (i in 0 until count) {
                                val callback = clients.getBroadcastItem(i) ?: continue
                                val cookie = clients.getBroadcastCookie(i)
                                val hiddenPkg = matchClientCookie(cookie, cfg)
                                val targetState = if (hiddenPkg != null) {
                                    recordIntercept(hiddenPkg, "AMS.sendState")
                                    if (config.debug) {
                                        Log.d(
                                            A11Y_HIDE_TAG,
                                            "sendState masked pkg=$hiddenPkg 0x${Integer.toHexString(clientState)} -> 0x${Integer.toHexString(maskedState)}",
                                        )
                                    }
                                    maskedState
                                } else {
                                    clientState
                                }
                                invokeRemoteSafe(invokeSetState, callback, targetState)
                            }
                        } finally {
                            clients.finishBroadcast()
                        }
                        param.result = null
                    }
                },
                deoptimize = true,
            )

            // 3. notifyClientsOfServicesStateChange(RemoteCallbackList<IAccessibilityManagerClient> clients, long uiChanges)
            hooked += hookAllSafe(
                amsClass,
                "notifyClientsOfServicesStateChange",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return
                        val clients = param.args.getOrNull(0) as? RemoteCallbackList<*> ?: return
                        val uiChanges = param.args.getOrNull(1) as? Long ?: return
                        val invokeNotify = notifyServicesStateChangedMethod ?: return

                        val count = try {
                            clients.beginBroadcast()
                        } catch (e: IllegalStateException) {
                            warnOnce("notifyServices-beginBroadcast", e)
                            return
                        }
                        try {
                            for (i in 0 until count) {
                                val cookie = clients.getBroadcastCookie(i)
                                val hiddenPkg = matchClientCookie(cookie, cfg)
                                if (hiddenPkg != null) {
                                    recordIntercept(hiddenPkg, "AMS.notifyServices")
                                    if (config.debug) {
                                        Log.d(A11Y_HIDE_TAG, "notifyServices skipped pkg=$hiddenPkg")
                                    }
                                    continue
                                }
                                val callback = clients.getBroadcastItem(i) ?: continue
                                invokeRemoteSafe(invokeNotify, callback, uiChanges)
                            }
                        } finally {
                            clients.finishBroadcast()
                        }
                        param.result = null
                    }
                },
                deoptimize = true,
            )

            // 4. getEnabledAccessibilityServiceList(int feedbackType, int userId) -> List
            hooked += hookAllSafe(
                amsClass,
                "getEnabledAccessibilityServiceList",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = Collections.emptyList<Any>()
                        recordIntercept(pkg, "AMS.getEnabledList")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "getEnabledAccessibilityServiceList emptied pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 5. getInstalledAccessibilityServiceList(int userId) -> ParceledListSlice<AccessibilityServiceInfo>
            hooked += hookAllSafe(
                amsClass,
                "getInstalledAccessibilityServiceList",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        if (param.hasThrowable()) return
                        val cfg = config
                        if (!cfg.hideInstalledThirdParty) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        val result = param.result ?: return
                        val filteredResult = filterInstalledServicesResult(result)
                        if (filteredResult !== result) {
                            param.result = filteredResult
                        }
                        recordIntercept(pkg, "AMS.getInstalledList")
                        if (cfg.debug) {
                            Log.d(
                                A11Y_HIDE_TAG,
                                "getInstalledAccessibilityServiceList filtered pkg=$pkg changed=${filteredResult !== result}",
                            )
                        }
                    }
                },
                deoptimize = true,
            )

            // 6. getAccessibilityShortcutTargets(...) -> List<String>
            hooked += hookAllSafe(
                amsClass,
                "getAccessibilityShortcutTargets",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = Collections.emptyList<String>()
                        recordIntercept(pkg, "AMS.shortcutTargets")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "getAccessibilityShortcutTargets emptied pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 6b. getAccessibilityShortcutTargetsInternal(...) -> List<String>
            hooked += hookAllSafe(
                amsClass,
                "getAccessibilityShortcutTargetsInternal",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val method = param.method as? Method ?: return
                        if (!List::class.java.isAssignableFrom(method.returnType)) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = Collections.emptyList<String>()
                        recordIntercept(pkg, "AMS.shortcutTargetsInternal")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "getAccessibilityShortcutTargetsInternal emptied pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 6c. getRawShortcutSetting(...) -> String
            hooked += hookAllSafe(
                amsClass,
                "getRawShortcutSetting",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val method = param.method as? Method ?: return
                        if (method.returnType != String::class.java) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = ""
                        recordIntercept(pkg, "AMS.rawShortcutSetting")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "getRawShortcutSetting emptied pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 7. isAccessibilityButtonShown() -> boolean
            hooked += hookAllSafe(
                amsClass,
                "isAccessibilityButtonShown",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = false
                        recordIntercept(pkg, "AMS.a11yButton")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "isAccessibilityButtonShown forced false pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 8. getRecommendedTimeoutMillis() -> long
            hooked += hookAllSafe(
                amsClass,
                "getRecommendedTimeoutMillis",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val method = param.method as? Method ?: return
                        if (method.returnType != Long::class.javaPrimitiveType) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = 0L
                        recordIntercept(pkg, "AMS.timeout")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "getRecommendedTimeoutMillis zeroed pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 9. computeRelevantEventTypesLocked(AccessibilityUserState, Client) -> int
            hooked += hookAllSafe(
                amsClass,
                "computeRelevantEventTypesLocked",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val method = param.method as? Method ?: return
                        if (method.parameterCount != 2 || method.returnType != Int::class.javaPrimitiveType) return
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return
                        val client = param.args.getOrNull(1) ?: return
                        val pkg = matchClientCookie(client, cfg) ?: return
                        param.result = 0
                        recordIntercept(pkg, "AMS.relevantEvents")
                        if (cfg.debug) {
                            Log.d(A11Y_HIDE_TAG, "computeRelevantEventTypesLocked zeroed pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            // 10. sendAccessibilityEvent(AccessibilityEvent, int)
            hooked += hookAllSafe(
                amsClass,
                "sendAccessibilityEvent",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        val method = param.method as? Method
                        param.result = if (method?.returnType == Boolean::class.javaPrimitiveType) false else null
                        recordIntercept(pkg, "AMS.sendEvent")
                        if (config.debug) {
                            Log.d(A11Y_HIDE_TAG, "sendAccessibilityEvent dropped pkg=$pkg")
                        }
                    }
                },
                deoptimize = true,
            )

            amsHookCount = hooked
            amsReady = hooked > 0

            // Deoptimize hot AMS callers and Client constructors to prevent ART JIT inlining of hooked callees.
            deoptimizeAllMethods(amsClass, "scheduleUpdateClientsIfNeededLocked")
            deoptimizeAllMethods(amsClass, "sendStateToAllClients")
            runCatching { Class.forName(AMS_CLIENT_CLASS, false, loader) }
                .onSuccess(::deoptimizeAllConstructors)
                .onFailure { warnOnce("deopt-ams-client-class", it) }

            installAmsOnTransactHook(amsClass)
            installAmsBackstopHooks(amsClass)
        }.onFailure { warnOnce("install-ams-hooks", it) }
    }

    private fun installAmsOnTransactHook(amsClass: Class<*>) {
        runCatching {
            val stubClass = Class.forName(I_A11Y_MANAGER_STUB_CLASS, false, loader)
            val onTransactMethod = stubClass.getDeclaredMethod(
                "onTransact",
                Int::class.javaPrimitiveType,
                Parcel::class.java,
                Parcel::class.java,
                Int::class.javaPrimitiveType,
            )

            val descriptor = readStaticStringField(stubClass, "DESCRIPTOR") ?: DEFAULT_A11Y_DESCRIPTOR
            val txAddClient = readStaticIntField(stubClass, "TRANSACTION_addClient")
            val txGetEnabled = readStaticIntField(stubClass, "TRANSACTION_getEnabledAccessibilityServiceList")
            if (txAddClient == null) {
                warnOnce("onTransact-missing-tx-addClient", NoSuchFieldException("TRANSACTION_addClient"))
            }
            if (txGetEnabled == null) {
                warnOnce(
                    "onTransact-missing-tx-getEnabled",
                    NoSuchFieldException("TRANSACTION_getEnabledAccessibilityServiceList"),
                )
            }
            if (txAddClient == null && txGetEnabled == null) {
                deoptimizeMember(onTransactMethod)
                return
            }

            XposedBridge.hookMethod(onTransactMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (txGetEnabled == null) return
                    val code = param.args.getOrNull(0) as? Int ?: return
                    if (code != txGetEnabled) return
                    if (!amsClass.isInstance(param.thisObject)) return
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    val data = param.args.getOrNull(1) as? Parcel ?: return
                    val reply = param.args.getOrNull(2) as? Parcel ?: return

                    val startPos = data.dataPosition()
                    val replyStartPos = reply.dataPosition()
                    val replyStartSize = reply.dataSize()
                    var handled = false
                    try {
                        data.enforceInterface(descriptor)
                        val feedbackType = data.readInt()
                        val userId = data.readInt()
                        val remaining = data.dataAvail()
                        if (remaining == 0) {
                            reply.writeNoException()
                            reply.writeTypedList(Collections.emptyList<Parcelable>())
                            param.result = true
                            handled = true
                            recordIntercept(pkg, "AMS.onTransact.getEnabledList")
                            if (config.debug) {
                                Log.d(
                                    A11Y_HIDE_TAG,
                                    "onTransact.getEnabledList emptied pkg=$pkg feedbackType=$feedbackType userId=$userId",
                                )
                            }
                        } else {
                            warnOnce(
                                "onTransact-getEnabledList-dataAvail",
                                IllegalStateException("Unexpected getEnabledList dataAvail=$remaining"),
                            )
                        }
                    } catch (t: Throwable) {
                        warnOnce("onTransact-getEnabledList", t)
                    } finally {
                        if (!handled) {
                            runCatching { data.setDataPosition(startPos) }
                            runCatching { reply.setDataPosition(replyStartPos) }
                            runCatching { reply.setDataSize(replyStartSize) }
                        }
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (txAddClient == null) return
                    val code = param.args.getOrNull(0) as? Int ?: return
                    if (code != txAddClient) return
                    if (!amsClass.isInstance(param.thisObject)) return
                    if (param.hasThrowable() || param.result != true) return
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val reply = param.args.getOrNull(2) as? Parcel ?: return
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return

                    val endPos = reply.dataPosition()
                    if (endPos < 12) return
                    try {
                        reply.setDataPosition(0)
                        val excCode = reply.readInt()
                        if (excCode != 0) return
                        val raw = reply.readLong()
                        if (AccessibilityHidePolicy.needsAddClientMask(raw)) {
                            val masked = AccessibilityHidePolicy.maskAddClientResult(raw)
                            reply.setDataPosition(0)
                            reply.writeNoException()
                            reply.writeLong(masked)
                            recordIntercept(pkg, "AMS.onTransact.addClient")
                            if (config.debug) {
                                Log.d(
                                    A11Y_HIDE_TAG,
                                    "onTransact.addClient masked pkg=$pkg raw=0x${java.lang.Long.toHexString(raw)} -> 0x${java.lang.Long.toHexString(masked)}",
                                )
                            }
                        }
                    } catch (t: Throwable) {
                        warnOnce("onTransact-addClient", t)
                    } finally {
                        runCatching { reply.setDataPosition(endPos) }
                    }
                }
            })
            deoptimizeMember(onTransactMethod)
            onTransactReady = true
        }.onFailure { warnOnce("install-ams-ontransact-hook", it) }
    }

    private fun installAmsBackstopHooks(amsClass: Class<*>) {
        var hooked = 0

        // Inner callee backstop for addClient: AccessibilityManagerService.getClientStateLocked(AccessibilityUserState)
        hooked += hookAllSafe(
            amsClass,
            "getClientStateLocked",
            object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    val raw = param.result as? Int ?: return
                    if (!AccessibilityHidePolicy.hasHiddenStateFlags(raw)) return
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    val masked = AccessibilityHidePolicy.maskClientState(raw)
                    param.result = masked
                    recordIntercept(pkg, "AMS.getClientStateLocked")
                    if (config.debug) {
                        Log.d(
                            A11Y_HIDE_TAG,
                            "AMS.getClientStateLocked masked pkg=$pkg 0x${Integer.toHexString(raw)} -> 0x${Integer.toHexString(masked)}",
                        )
                    }
                }
            },
            deoptimize = true,
        )

        // Inner callee backstop for addClient: AccessibilityUserState.getClientStateLocked(boolean, int)
        runCatching {
            val ausClass = Class.forName(AUS_CLASS, false, loader)
            hooked += hookAllSafe(
                ausClass,
                "getClientStateLocked",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable()) return
                        val raw = param.result as? Int ?: return
                        if (!AccessibilityHidePolicy.hasHiddenStateFlags(raw)) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        val masked = AccessibilityHidePolicy.maskClientState(raw)
                        param.result = masked
                        recordIntercept(pkg, "AUS.getClientStateLocked")
                        if (config.debug) {
                            Log.d(
                                A11Y_HIDE_TAG,
                                "AUS.getClientStateLocked masked pkg=$pkg 0x${Integer.toHexString(raw)} -> 0x${Integer.toHexString(masked)}",
                            )
                        }
                    }
                },
                deoptimize = true,
            )
        }.onFailure { warnOnce("install-aus-backstop", it) }

        // Inner callee backstop for getEnabledAccessibilityServiceList: UiAutomationManager.suppressingAccessibilityServicesLocked()
        runCatching {
            val uamClass = Class.forName(UAM_CLASS, false, loader)
            hooked += hookAllSafe(
                uamClass,
                "suppressingAccessibilityServicesLocked",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val method = param.method as? Method
                        if (method != null && method.returnType != Boolean::class.javaPrimitiveType) return
                        val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                        param.result = true
                        recordIntercept(pkg, "UAM.suppressA11yServices")
                        if (config.debug) {
                            Log.d(
                                A11Y_HIDE_TAG,
                                "UiAutomationManager.suppressingAccessibilityServicesLocked forced true pkg=$pkg",
                            )
                        }
                    }
                },
                deoptimize = true,
            )
        }.onFailure { warnOnce("install-uam-backstop", it) }

        backstopHookCount = hooked
    }

    private fun installAwmHooks() {
        runCatching {
            val awmClass = Class.forName(AWM_CLASS, false, loader)
            val hooked = hookAllSafe(awmClass, "getConnectionLocked", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable()) return
                    val cfg = config
                    if (!cfg.enabled || cfg.packages.isEmpty()) return
                    val conn = param.result ?: return
                    ensureRemoteConnFields(conn.javaClass)
                    val uid = runCatching { remoteConnUidField?.getInt(conn) }.getOrNull() ?: return
                    val pkgName = runCatching { remoteConnPkgField?.get(conn) as? String }.getOrNull()
                    val pkg = matchedHiddenPackage(uid, pkgName) ?: return
                    param.result = null
                    recordIntercept(pkg, "AWM.getConnection")
                    if (cfg.debug) {
                        Log.d(A11Y_HIDE_TAG, "AWM.getConnectionLocked blocked pkg=$pkg uid=$uid")
                    }
                }
            })
            awmHookCount = hooked
            awmReady = hooked > 0
        }.onFailure { warnOnce("install-awm-hooks", it) }
    }

    private fun installPmHooks() {
        runCatching {
            val computerEngineClass = Class.forName(PM_COMPUTER_ENGINE_CLASS, false, loader)
            val candidates = computerEngineClass.declaredMethods.filter { method ->
                method.name == "queryIntentServicesInternal" &&
                    method.parameterCount >= 5 &&
                    method.parameterTypes[0] == Intent::class.java &&
                    method.parameterTypes[4] == Int::class.javaPrimitiveType &&
                    List::class.java.isAssignableFrom(method.returnType)
            }
            val targets = candidates.ifEmpty {
                computerEngineClass.declaredMethods.filter { method ->
                    method.name == "queryIntentServicesInternal" &&
                        method.parameterCount >= 1 &&
                        method.parameterTypes[0] == Intent::class.java &&
                        List::class.java.isAssignableFrom(method.returnType)
                }
            }
            var hooked = 0
            for (method in targets) {
                val filterUidIdx = if (method.parameterCount >= 5 &&
                    method.parameterTypes[4] == Int::class.javaPrimitiveType
                ) {
                    4
                } else {
                    -1
                }
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable()) return
                        val cfg = config
                        if (!cfg.enabled || !cfg.hideInstalledThirdParty || cfg.packages.isEmpty()) return
                        val intent = param.args.getOrNull(0) as? Intent ?: return
                        if (intent.action != ACTION_ACCESSIBILITY_SERVICE) return

                        val callingUid = if (filterUidIdx in param.args.indices) {
                            (param.args[filterUidIdx] as? Int)?.takeIf { it >= 0 } ?: Binder.getCallingUid()
                        } else {
                            Binder.getCallingUid()
                        }
                        val pkg = matchedHiddenPackage(callingUid) ?: return
                        val rawList = param.result as? List<*> ?: return
                        if (rawList.isEmpty()) return

                        val filtered = rawList.filter(::isSystemResolveInfo)
                        if (filtered.size < rawList.size) {
                            param.result = filtered
                            recordIntercept(pkg, "PM.queryA11yServices")
                            if (cfg.debug) {
                                Log.d(
                                    A11Y_HIDE_TAG,
                                    "PM.queryIntentServicesInternal filtered pkg=$pkg ${rawList.size} -> ${filtered.size}",
                                )
                            }
                        }
                    }
                })
                hooked++
            }
            pmHookCount = hooked
            pmReady = hooked > 0
        }.onFailure { warnOnce("install-pm-hooks", it) }
    }

    private fun installSettingsProviderHooks() {
        runCatching {
            val transportClass = Class.forName(CP_TRANSPORT_CLASS, false, loader)
            transportOuterField = runCatching {
                transportClass.declaredFields
                    .firstOrNull { ContentProvider::class.java.isAssignableFrom(it.type) }
                    ?.apply { isAccessible = true }
            }.getOrNull()
            transportGetProviderMethod = runCatching {
                transportClass.declaredMethods
                    .firstOrNull {
                        it.name == "getContentProvider" &&
                            it.parameterCount == 0 &&
                            ContentProvider::class.java.isAssignableFrom(it.returnType)
                    }
                    ?.apply { isAccessible = true }
            }.getOrNull()

            var hooked = 0

            // Hook ContentProvider$Transport.call(...)
            for (method in transportClass.declaredMethods) {
                if (method.name != "call") continue
                val params = method.parameterTypes
                if (params.size < 5) continue
                if (params[params.size - 1] != Bundle::class.java) continue
                val argIdx = params.size - 2
                val methodIdx = params.size - 3
                val authorityIdx = params.size - 4
                if (params[argIdx] != String::class.java ||
                    params[methodIdx] != String::class.java ||
                    params[authorityIdx] != String::class.java
                ) {
                    continue
                }
                val attrSourceIdx = if (params[0] == AttributionSource::class.java) 0 else -1

                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) maybeInitFromTransport(param.thisObject)
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return

                        val callMethod = param.args[methodIdx] as? String ?: return
                        if (callMethod != METHOD_GET_SECURE) return
                        val authority = param.args[authorityIdx] as? String
                        if (authority != null && !AccessibilityHidePolicy.isSettingsAuthority(authority)) return

                        val key = param.args[argIdx] as? String ?: return
                        val fakeValue = AccessibilityHidePolicy.fakeSecureValue(key) ?: return
                        if (!isSettingsProvider(param.thisObject)) return

                        val pkgHint = extractAttributionPackage(param.args, attrSourceIdx)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid(), pkgHint) ?: return

                        // Deliberately omit _track_generation so client NameValueCache never binds
                        // to real global generation counters.
                        param.result = Bundle(1).apply { putString("value", fakeValue) }
                        recordIntercept(pkg, "Settings.Secure.$key")
                        if (cfg.debug) {
                            Log.d(A11Y_HIDE_TAG, "Settings GET_secure pkg=$pkg key=$key -> '$fakeValue'")
                        }
                    }

                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable()) return
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return

                        val callMethod = param.args[methodIdx] as? String ?: return
                        if (callMethod != METHOD_LIST_SECURE) return
                        val authority = param.args[authorityIdx] as? String
                        if (authority != null && !AccessibilityHidePolicy.isSettingsAuthority(authority)) return
                        if (!isSettingsProvider(param.thisObject)) return

                        val pkgHint = extractAttributionPackage(param.args, attrSourceIdx)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid(), pkgHint) ?: return
                        val original = param.result as? Bundle ?: return

                        val sanitized = sanitizeListSecureBundle(original)
                        param.result = sanitized
                        recordIntercept(pkg, "Settings.Secure.LIST")
                        if (cfg.debug) {
                            Log.d(A11Y_HIDE_TAG, "Settings LIST_secure sanitized pkg=$pkg")
                        }
                    }
                })
                hooked++
            }

            // Hook ContentProvider$Transport.query(...)
            for (method in transportClass.declaredMethods) {
                if (method.name != "query") continue
                val params = method.parameterTypes
                val uriIdx = params.indexOf(Uri::class.java)
                if (uriIdx < 0) continue
                val attrSourceIdx = if (params.isNotEmpty() && params[0] == AttributionSource::class.java) 0 else -1
                val bundleIdx = (uriIdx + 1 until params.size).firstOrNull { params[it] == Bundle::class.java } ?: -1
                val selectionIdx = if (bundleIdx < 0) {
                    (uriIdx + 1 until params.size).firstOrNull { params[it] == String::class.java } ?: -1
                } else {
                    -1
                }
                val selectionArgsIdx = if (selectionIdx >= 0 &&
                    selectionIdx + 1 < params.size &&
                    params[selectionIdx + 1] == Array<String>::class.java
                ) {
                    selectionIdx + 1
                } else {
                    -1
                }

                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!initialized) maybeInitFromTransport(param.thisObject)
                        if (param.hasThrowable()) return
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return

                        val uri = param.args[uriIdx] as? Uri ?: return
                        if (!AccessibilityHidePolicy.isSettingsAuthority(uri.authority)) return
                        val uriStr = uri.toString()
                        if (!AccessibilityHidePolicy.isSecureSettingsUri(uriStr)) return

                        val uriKey = AccessibilityHidePolicy.extractSecureKeyFromUri(uriStr)
                        val queryKey = if (uriKey == null) {
                            extractQuerySettingKey(param.args, bundleIdx, selectionIdx, selectionArgsIdx)
                        } else {
                            null
                        }
                        val effectiveKey = uriKey ?: queryKey
                        val effectiveFake = AccessibilityHidePolicy.fakeSecureValue(effectiveKey)
                        // Specific single-key query for a non-hidden key can exit untouched.
                        if (effectiveKey != null && effectiveFake == null) return

                        if (!isSettingsProvider(param.thisObject)) return
                        val pkgHint = extractAttributionPackage(param.args, attrSourceIdx)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid(), pkgHint) ?: return
                        val cursor = param.result as? Cursor ?: return

                        val rewritten = rewriteSecureCursor(cursor, effectiveKey) ?: return
                        param.result = rewritten.first
                        runCatching { cursor.close() }
                        if (rewritten.second || effectiveFake != null) {
                            recordIntercept(pkg, "Settings.Query.${effectiveKey ?: "secure"}")
                            if (cfg.debug) {
                                Log.d(
                                    A11Y_HIDE_TAG,
                                    "Settings query rewritten pkg=$pkg key=${effectiveKey ?: "*"} uri=$uriStr",
                                )
                            }
                        }
                    }
                })
                hooked++
            }

            settingsHookCount = hooked
            settingsReady = hooked > 0
        }.onFailure { warnOnce("install-settings-hooks", it) }
    }

    private fun hookAllSafe(
        clazz: Class<*>,
        methodName: String,
        callback: XC_MethodHook,
        deoptimize: Boolean = false,
    ): Int =
        runCatching {
            val unhooks = XposedBridge.hookAllMethods(clazz, methodName, callback)
            if (deoptimize) {
                for (unhook in unhooks) {
                    deoptimizeMember(unhook.hookedMethod)
                }
            }
            unhooks.size
        }
            .onFailure { warnOnce("hook-$methodName", it) }
            .getOrDefault(0)

    private fun deoptimizeMember(member: Member?): Boolean {
        val target = member ?: return false
        if (Modifier.isAbstract(target.modifiers) || Modifier.isNative(target.modifiers)) return false
        val handle = deoptimizeMethodHandle ?: return false
        if (!deoptimizedMembers.add(target)) return false
        return runCatching {
            val result = handle.invoke(null, target)
            if (result != false) {
                deoptCount++
                true
            } else {
                false
            }
        }.onFailure {
            warnOnce("deopt-${target.declaringClass.name}.${target.name}", it)
        }.getOrDefault(false)
    }

    private fun deoptimizeAllMethods(clazz: Class<*>, methodName: String) {
        runCatching {
            for (method in clazz.declaredMethods) {
                if (method.name == methodName) {
                    deoptimizeMember(method)
                }
            }
        }.onFailure { warnOnce("deopt-methods-$methodName", it) }
    }

    private fun deoptimizeAllConstructors(clazz: Class<*>) {
        runCatching {
            for (ctor in clazz.declaredConstructors) {
                deoptimizeMember(ctor)
            }
        }.onFailure { warnOnce("deopt-ctors-${clazz.name}", it) }
    }

    private fun readStaticIntField(clazz: Class<*>, fieldName: String): Int? =
        runCatching {
            clazz.getDeclaredField(fieldName).apply { isAccessible = true }.getInt(null)
        }.getOrNull()

    private fun readStaticStringField(clazz: Class<*>, fieldName: String): String? =
        runCatching {
            clazz.getDeclaredField(fieldName).apply { isAccessible = true }.get(null) as? String
        }.getOrNull() ?: runCatching {
            clazz.getField(fieldName).get(null) as? String
        }.getOrNull()

    private fun filterInstalledServicesResult(result: Any): Any {
        if (result is List<*>) {
            val filtered = result.filter(::isSystemAccessibilityService)
            return if (filtered.size == result.size) result else filtered
        }
        return runCatching {
            val getList = sliceGetListMethod ?: result.javaClass.getMethod("getList").also {
                sliceGetListMethod = it
            }
            val rawList = getList.invoke(result) as? List<*> ?: return result
            val filtered = rawList.filter(::isSystemAccessibilityService)
            if (filtered.size == rawList.size) return result
            val ctor = sliceConstructor ?: result.javaClass.getConstructor(List::class.java).also {
                sliceConstructor = it
            }
            ctor.newInstance(filtered)
        }.onFailure { warnOnce("filter-installed-slice", it) }.getOrDefault(result)
    }

    private fun isSystemAccessibilityService(item: Any?): Boolean {
        val info = item as? AccessibilityServiceInfo ?: return true
        val appInfo = info.resolveInfo?.serviceInfo?.applicationInfo ?: return false
        val flags = appInfo.flags
        return (flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
            (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    private fun isSystemResolveInfo(item: Any?): Boolean {
        val resolveInfo = item as? ResolveInfo ?: return true
        val appInfo = resolveInfo.serviceInfo?.applicationInfo ?: return false
        val flags = appInfo.flags
        return (flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
            (flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }

    private fun sanitizeListSecureBundle(original: Bundle): Bundle {
        val copy = Bundle(original)
        copy.remove("_track_generation")
        copy.remove("_generation")
        copy.remove("_generation_index")
        for ((key, fake) in AccessibilityHidePolicy.HIDDEN_SECURE_SETTINGS) {
            if (copy.containsKey(key)) {
                copy.putString(key, fake)
            }
        }
        for (listKey in AccessibilityHidePolicy.LIST_SECURE_RESULT_KEYS) {
            val resultList = runCatching { copy.getStringArrayList(listKey) }.getOrNull()
            if (resultList != null && resultList.isNotEmpty()) {
                val sanitizedList = ArrayList<String>(resultList.size)
                for (entry in resultList) {
                    sanitizedList.add(AccessibilityHidePolicy.sanitizeListSecureEntry(entry))
                }
                copy.putStringArrayList(listKey, sanitizedList)
            }
        }
        return copy
    }

    private fun extractQuerySettingKey(
        args: Array<Any?>,
        bundleIdx: Int,
        selectionIdx: Int,
        selectionArgsIdx: Int,
    ): String? {
        if (bundleIdx in args.indices) {
            val queryArgs = args[bundleIdx] as? Bundle ?: return null
            val selection = runCatching {
                queryArgs.getString(ContentResolver.QUERY_ARG_SQL_SELECTION)
            }.getOrNull()
            val selectionArgs = runCatching {
                queryArgs.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS)
            }.getOrNull()
            return AccessibilityHidePolicy.extractQueriedSettingKey(selection, selectionArgs)
        }
        if (selectionIdx in args.indices) {
            val selection = args[selectionIdx] as? String
            @Suppress("UNCHECKED_CAST")
            val selectionArgs = if (selectionArgsIdx in args.indices) {
                args[selectionArgsIdx] as? Array<String>
            } else {
                null
            }
            return AccessibilityHidePolicy.extractQueriedSettingKey(selection, selectionArgs)
        }
        return null
    }

    private fun rewriteSecureCursor(cursor: Cursor, uriKey: String?): Pair<MatrixCursor, Boolean>? =
        runCatching {
            val colNames = cursor.columnNames ?: return null
            val nameCol = cursor.getColumnIndex("name")
            val valueCol = cursor.getColumnIndex("value")
            val matrix = MatrixCursor(colNames, cursor.count.coerceAtLeast(0))
            var replaced = false
            if (cursor.moveToFirst()) {
                do {
                    val rowKey = if (nameCol >= 0) cursor.getString(nameCol) else uriKey
                    val fake = AccessibilityHidePolicy.fakeSecureValue(rowKey)
                    if (fake != null) replaced = true
                    val row = arrayOfNulls<Any>(colNames.size)
                    for (c in colNames.indices) {
                        row[c] = if (c == valueCol && fake != null) {
                            fake
                        } else {
                            readCursorCell(cursor, c)
                        }
                    }
                    matrix.addRow(row)
                } while (cursor.moveToNext())
            }
            matrix to replaced
        }.onFailure { warnOnce("rewrite-secure-cursor", it) }.getOrNull()

    private fun readCursorCell(cursor: Cursor, colIndex: Int): Any? = when (cursor.getType(colIndex)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(colIndex)
        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(colIndex)
        Cursor.FIELD_TYPE_STRING -> cursor.getString(colIndex)
        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(colIndex)
        else -> cursor.getString(colIndex)
    }

    private fun matchClientCookie(cookie: Any?, cfg: AccessibilityHideConfig): String? {
        if (cookie == null) return null
        ensureClientFields(cookie.javaClass)
        val uid = runCatching { clientUidField?.getInt(cookie) }.getOrNull() ?: return null
        if (!AccessibilityHidePolicy.shouldHideUid(uid)) return null

        val pkgNames = runCatching {
            @Suppress("UNCHECKED_CAST")
            clientPackagesField?.get(cookie) as? Array<String>
        }.getOrNull()
        if (pkgNames != null && pkgNames.isNotEmpty()) {
            return AccessibilityHidePolicy.findHiddenPackage(pkgNames, cfg)
        }
        return matchedHiddenPackage(uid)
    }

    private fun ensureClientFields(clazz: Class<*>) {
        if (clientClassCached === clazz) return
        synchronized(this) {
            if (clientClassCached === clazz) return
            clientUidField = findDeclaredField(clazz, "mUid")
            clientPackagesField = findDeclaredField(clazz, "mPackageNames")
            clientClassCached = clazz
        }
    }

    private fun ensureRemoteConnFields(clazz: Class<*>) {
        if (remoteConnClassCached === clazz) return
        synchronized(this) {
            if (remoteConnClassCached === clazz) return
            remoteConnUidField = findDeclaredField(clazz, "mUid")
            remoteConnPkgField = findDeclaredField(clazz, "mPackageName")
            remoteConnClassCached = clazz
        }
    }

    private fun findDeclaredField(startClass: Class<*>, name: String): Field? {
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

    private fun invokeRemoteSafe(method: Method, target: Any, arg: Any) {
        try {
            method.invoke(target, arg)
        } catch (e: InvocationTargetException) {
            val cause = e.targetException
            if (cause !is RemoteException) {
                warnOnce("remote-callback-${method.name}", cause ?: e)
            }
        } catch (t: Throwable) {
            warnOnce("remote-invoke-${method.name}", t)
        }
    }

    private fun matchedHiddenPackage(callingUid: Int, callingPkgHint: String? = null): String? {
        val cfg = config
        if (!cfg.enabled || cfg.packages.isEmpty()) return null
        if (!AccessibilityHidePolicy.shouldHideUid(callingUid)) return null

        if (callingPkgHint != null && AccessibilityHidePolicy.shouldHidePackage(callingPkgHint, cfg)) {
            return callingPkgHint
        }

        uidCache[callingUid]?.let { cached ->
            return cached.ifEmpty { null }
        }

        val ctx = appContext ?: return null
        val pkgs = resolvePackagesForUid(ctx, callingUid) ?: return null
        val matched = AccessibilityHidePolicy.findHiddenPackage(pkgs, cfg)
        if (uidCache.size > MAX_UID_CACHE_SIZE) {
            uidCache.clear()
        }
        uidCache[callingUid] = matched.orEmpty()
        return matched
    }

    private fun resolvePackagesForUid(context: Context, uid: Int): Array<String>? {
        val token = Binder.clearCallingIdentity()
        return try {
            runCatching { context.packageManager.getPackagesForUid(uid) }.getOrNull()
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun extractAttributionPackage(args: Array<Any?>, attrSourceIdx: Int): String? {
        if (attrSourceIdx < 0 || attrSourceIdx >= args.size) return null
        val source = args[attrSourceIdx] as? AttributionSource ?: return null
        return source.packageName
    }

    private fun getOuterProvider(transport: Any?): ContentProvider? {
        if (transport == null) return null
        transportOuterField?.let { field ->
            return runCatching { field.get(transport) as? ContentProvider }.getOrNull()
        }
        transportGetProviderMethod?.let { method ->
            return runCatching { method.invoke(transport) as? ContentProvider }.getOrNull()
        }
        return null
    }

    private fun isSettingsProviderClass(clazz: Class<*>?): Boolean {
        var cur = clazz
        while (cur != null && cur != Any::class.java) {
            if (cur.name == SETTINGS_PROVIDER_CLASS) return true
            cur = cur.superclass
        }
        return false
    }

    private fun isSettingsProvider(transport: Any?): Boolean =
        isSettingsProviderClass(getOuterProvider(transport)?.javaClass)

    private fun maybeInitFromTransport(transport: Any?) {
        val provider = getOuterProvider(transport) ?: return
        if (!isSettingsProviderClass(provider.javaClass)) return
        provider.context?.let(::ensureStarted)
    }

    private fun extractAmsContext(owner: Any?): Context? = owner?.let {
        runCatching { XposedHelpers.getObjectField(it, "mContext") as? Context }.getOrNull()
    }

    @Synchronized
    private fun ensureStarted(context: Context) {
        if (initialized) return
        appContext = context
        val thread = HandlerThread("MAGA-a11y-hide", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        val handler = Handler(thread.looper)
        initialized = true
        handler.post { setupRuntime(context, handler) }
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
                            AccessibilityHideStore.uri,
                            false,
                            observer,
                        )
                        reloadConfig(context, handler)
                        true
                    }.onFailure {
                        Log.w(A11Y_HIDE_TAG, "Settings observer pending during boot: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!receiversRegistered) {
                    receiversRegistered = runCatching {
                        val pkgFilter = IntentFilter().apply {
                            addAction(Intent.ACTION_PACKAGE_ADDED)
                            addAction(Intent.ACTION_PACKAGE_REMOVED)
                            addAction(Intent.ACTION_PACKAGE_REPLACED)
                            addDataScheme("package")
                        }
                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    uidCache.clear()
                                }
                            },
                            pkgFilter,
                            null,
                            handler,
                            Context.RECEIVER_NOT_EXPORTED,
                        )

                        val userFilter = IntentFilter(ACTION_USER_SWITCHED).apply {
                            addAction(Intent.ACTION_USER_UNLOCKED)
                            addAction(Intent.ACTION_BOOT_COMPLETED)
                        }
                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    reloadConfig(context, handler)
                                }
                            },
                            userFilter,
                            null,
                            handler,
                            Context.RECEIVER_NOT_EXPORTED,
                        )

                        context.registerReceiver(
                            object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    handlePingBroadcast(this, intent)
                                }
                            },
                            IntentFilter(ACTION_A11Y_HIDE_PING),
                            null,
                            handler,
                            Context.RECEIVER_EXPORTED,
                        )
                        true
                    }.onFailure {
                        Log.w(A11Y_HIDE_TAG, "Receivers pending during boot: ${it.message}")
                    }.getOrDefault(false)
                }

                if (!observerRegistered || !receiversRegistered) {
                    handler.postDelayed(this, RETRY_DELAY_MS)
                }
            }
        }
        handler.post(retry)
    }

    private fun reloadConfig(context: Context, handler: Handler) {
        val token = Binder.clearCallingIdentity()
        try {
            val next = AccessibilityHideStore.read(context)
            config = next
            uidCache.clear()
            if (next.debug) {
                Log.d(
                    A11Y_HIDE_TAG,
                    "Config reloaded: enabled=${next.enabled} packages=${next.packages.size} hideInstalled=${next.hideInstalledThirdParty}",
                )
            }
        } catch (t: Throwable) {
            Log.w(A11Y_HIDE_TAG, "Config reload deferred: ${t.message}")
            handler.postDelayed({ reloadConfig(context, handler) }, RETRY_DELAY_MS)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun handlePingBroadcast(receiver: BroadcastReceiver, intent: Intent) {
        if (intent.action != ACTION_A11Y_HIDE_PING) return
        if (!receiver.isOrderedBroadcast ||
            receiver.sentFromPackage != MODULE_PACKAGE ||
            receiver.sentFromUid < 0 ||
            receiver.sentFromUid == Process.myUid()
        ) {
            return
        }
        val cfg = config
        receiver.setResultExtras(
            Bundle().apply {
                putBoolean("amsReady", amsReady)
                putBoolean("onTransactReady", onTransactReady)
                putBoolean("awmReady", awmReady)
                putBoolean("settingsReady", settingsReady)
                putBoolean("pmReady", pmReady)
                putInt("amsHookCount", amsHookCount)
                putInt("backstopHookCount", backstopHookCount)
                putInt("awmHookCount", awmHookCount)
                putInt("settingsHookCount", settingsHookCount)
                putInt("pmHookCount", pmHookCount)
                putInt("deoptCount", deoptCount)
                putBoolean("enabled", cfg.enabled)
                putInt("packageCount", cfg.packages.size)
                putInt("interceptCount", interceptCount.get())
                putString("lastPackage", lastPackage)
                putString("lastChannel", lastChannel)
                putLong("lastAt", lastTimestamp)
            },
        )
        receiver.resultCode = A11Y_HIDE_ACK
    }

    private fun recordIntercept(pkg: String, channel: String) {
        interceptCount.incrementAndGet()
        lastPackage = pkg
        lastChannel = channel
        lastTimestamp = System.currentTimeMillis()
    }

    private fun warnOnce(label: String, error: Throwable) {
        if (warned.add(label)) {
            Log.w(A11Y_HIDE_TAG, label, error)
        }
    }

    private companion object {
        const val MODULE_PACKAGE = "io.maga.hyperos"
        const val AMS_CLASS = "com.android.server.accessibility.AccessibilityManagerService"
        const val AMS_CLIENT_CLASS = "com.android.server.accessibility.AccessibilityManagerService\$Client"
        const val AUS_CLASS = "com.android.server.accessibility.AccessibilityUserState"
        const val UAM_CLASS = "com.android.server.accessibility.UiAutomationManager"
        const val I_A11Y_MANAGER_STUB_CLASS = "android.view.accessibility.IAccessibilityManager\$Stub"
        const val DEFAULT_A11Y_DESCRIPTOR = "android.view.accessibility.IAccessibilityManager"
        const val AWM_CLASS = "com.android.server.accessibility.AccessibilityWindowManager"
        const val PM_COMPUTER_ENGINE_CLASS = "com.android.server.pm.ComputerEngine"
        const val ACTION_ACCESSIBILITY_SERVICE = "android.accessibilityservice.AccessibilityService"
        const val I_A11Y_CLIENT_CLASS = "android.view.accessibility.IAccessibilityManagerClient"
        const val CP_TRANSPORT_CLASS = "android.content.ContentProvider\$Transport"
        const val SETTINGS_PROVIDER_CLASS = "com.android.providers.settings.SettingsProvider"
        const val METHOD_GET_SECURE = "GET_secure"
        const val METHOD_LIST_SECURE = "LIST_secure"
        const val ACTION_USER_SWITCHED = "android.intent.action.USER_SWITCHED"
        const val MAX_UID_CACHE_SIZE = 512
        const val RETRY_DELAY_MS = 1000L
    }
}
