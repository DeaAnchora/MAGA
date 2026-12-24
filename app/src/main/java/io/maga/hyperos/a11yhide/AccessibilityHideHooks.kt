package io.maga.hyperos.a11yhide

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.AttributionSource
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.database.ContentObserver
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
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
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure system_server hooks for hiding accessibility / UiAutomation state from selected apps.
 * Zero injection into target application processes, zero polling, zero heartbeats.
 */
class AccessibilityHideHooks(private val loader: ClassLoader) {
    private val warned = ConcurrentHashMap.newKeySet<String>()
    // UID -> matched hidden package name, or "" when resolved as not hidden.
    private val uidCache = ConcurrentHashMap<Int, String>()
    private val interceptCount = AtomicInteger(0)

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var config: AccessibilityHideConfig = AccessibilityHideConfig.DEFAULT

    @Volatile private var amsReady = false
    @Volatile private var settingsReady = false
    @Volatile private var amsHookCount = 0
    @Volatile private var settingsHookCount = 0

    @Volatile private var lastPackage = ""
    @Volatile private var lastChannel = ""
    @Volatile private var lastTimestamp = 0L

    // Cached reflection handles for hot paths
    @Volatile private var transportOuterField: Field? = null
    @Volatile private var transportGetProviderMethod: Method? = null
    @Volatile private var setStateMethod: Method? = null
    @Volatile private var notifyServicesStateChangedMethod: Method? = null
    @Volatile private var clientClassCached: Class<*>? = null
    @Volatile private var clientUidField: Field? = null
    @Volatile private var clientPackagesField: Field? = null
    @Volatile private var sliceGetListMethod: Method? = null
    @Volatile private var sliceConstructor: Constructor<*>? = null

    private var observerRegistered = false
    private var receiversRegistered = false

    init {
        resolveClientCallbackMethods()
        installAmsHooks()
        installSettingsProviderHooks()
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
            hooked += hookAllSafe(amsClass, "addClient", object : XC_MethodHook() {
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
            })

            // 2. sendStateToClients(int clientState, RemoteCallbackList<IAccessibilityManagerClient> clients)
            hooked += hookAllSafe(amsClass, "sendStateToClients", object : XC_MethodHook() {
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
            })

            // 3. notifyClientsOfServicesStateChange(RemoteCallbackList<IAccessibilityManagerClient> clients, long uiChanges)
            hooked += hookAllSafe(amsClass, "notifyClientsOfServicesStateChange", object : XC_MethodHook() {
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
            })

            // 4. getEnabledAccessibilityServiceList(int feedbackType, int userId) -> List
            hooked += hookAllSafe(amsClass, "getEnabledAccessibilityServiceList", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    param.result = Collections.emptyList<Any>()
                    recordIntercept(pkg, "AMS.getEnabledList")
                }
            })

            // 5. getInstalledAccessibilityServiceList(int userId) -> ParceledListSlice<AccessibilityServiceInfo>
            hooked += hookAllSafe(amsClass, "getInstalledAccessibilityServiceList", object : XC_MethodHook() {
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
                }
            })

            // 6. getAccessibilityShortcutTargets(...) -> List<String>
            hooked += hookAllSafe(amsClass, "getAccessibilityShortcutTargets", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    param.result = Collections.emptyList<String>()
                    recordIntercept(pkg, "AMS.shortcutTargets")
                }
            })

            // 7. isAccessibilityButtonShown() -> boolean
            hooked += hookAllSafe(amsClass, "isAccessibilityButtonShown", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    param.result = false
                    recordIntercept(pkg, "AMS.a11yButton")
                }
            })

            // 8. getRecommendedTimeoutMillis() -> long
            hooked += hookAllSafe(amsClass, "getRecommendedTimeoutMillis", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractAmsContext(param.thisObject)?.let(::ensureStarted)
                    val method = param.method as? Method ?: return
                    if (method.returnType != Long::class.javaPrimitiveType) return
                    val pkg = matchedHiddenPackage(Binder.getCallingUid()) ?: return
                    param.result = 0L
                    recordIntercept(pkg, "AMS.timeout")
                }
            })

            amsHookCount = hooked
            amsReady = hooked > 0
        }.onFailure { warnOnce("install-ams-hooks", it) }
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
                        val uriFake = AccessibilityHidePolicy.fakeSecureValue(uriKey)
                        // Specific single-key query for a non-hidden key can exit untouched.
                        if (uriKey != null && uriFake == null) return

                        if (!isSettingsProvider(param.thisObject)) return
                        val pkgHint = extractAttributionPackage(param.args, attrSourceIdx)
                        val pkg = matchedHiddenPackage(Binder.getCallingUid(), pkgHint) ?: return
                        val cursor = param.result as? Cursor ?: return

                        val rewritten = rewriteSecureCursor(cursor, uriKey) ?: return
                        param.result = rewritten.first
                        runCatching { cursor.close() }
                        if (rewritten.second || uriFake != null) {
                            recordIntercept(pkg, "Settings.Query.${uriKey ?: "secure"}")
                            if (cfg.debug) {
                                Log.d(A11Y_HIDE_TAG, "Settings query rewritten pkg=$pkg uri=$uriStr")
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

    private fun hookAllSafe(clazz: Class<*>, methodName: String, callback: XC_MethodHook): Int =
        runCatching { XposedBridge.hookAllMethods(clazz, methodName, callback).size }
            .onFailure { warnOnce("hook-$methodName", it) }
            .getOrDefault(0)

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
        val resultList = runCatching { copy.getStringArrayList("_result_list") }.getOrNull()
        if (resultList != null && resultList.isNotEmpty()) {
            val sanitizedList = ArrayList<String>(resultList.size)
            for (entry in resultList) {
                val eq = entry.indexOf('=')
                if (eq > 0) {
                    val key = entry.substring(0, eq)
                    val fake = AccessibilityHidePolicy.fakeSecureValue(key)
                    sanitizedList.add(if (fake != null) "$key=$fake" else entry)
                } else {
                    sanitizedList.add(entry)
                }
            }
            copy.putStringArrayList("_result_list", sanitizedList)
        }
        return copy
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

    private fun isSettingsProvider(transport: Any?): Boolean =
        getOuterProvider(transport)?.javaClass?.name == SETTINGS_PROVIDER_CLASS

    private fun maybeInitFromTransport(transport: Any?) {
        val provider = getOuterProvider(transport) ?: return
        if (provider.javaClass.name != SETTINGS_PROVIDER_CLASS) return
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
                putBoolean("settingsReady", settingsReady)
                putInt("amsHookCount", amsHookCount)
                putInt("settingsHookCount", settingsHookCount)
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
