package io.maga.hyperos.vpnhide

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.TransportInfo
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.util.SparseArray
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure system_server hooks for hiding VPN / tun0 state from selected apps.
 * Zero injection into target application processes, zero polling, zero routing interference.
 */
class VpnHideHooks(private val loader: ClassLoader) {
    private val warned = ConcurrentHashMap.newKeySet<String>()
    // UID -> matched hidden package name, or "" when resolved as not hidden.
    private val uidCache = ConcurrentHashMap<Int, String>()
    private val interceptCount = AtomicInteger(0)
    private val connectivityHooked = AtomicBoolean(false)
    private val inCsHook = ThreadLocal.withInitial { false }

    @Volatile private var initialized = false
    @Volatile private var appContext: Context? = null
    @Volatile private var config: VpnHideConfig = VpnHideConfig.DEFAULT

    @Volatile private var connectivityReady = false
    @Volatile private var vpnManagerReady = false
    @Volatile private var connectivityHookCount = 0
    @Volatile private var vpnManagerHookCount = 0

    @Volatile private var lastPackage = ""
    @Volatile private var lastChannel = ""
    @Volatile private var lastTimestamp = 0L

    // Cached reflection handles for NetworkCapabilities & NetworkInfo
    @Volatile private var ncCopyCtor: Constructor<*>? = null
    @Volatile private var ncGetTransportTypesMethod: Method? = null
    @Volatile private var ncGetUnderlyingNetworksMethod: Method? = null
    @Volatile private var ncRemoveTransportTypeMethod: Method? = null
    @Volatile private var ncAddTransportTypeMethod: Method? = null
    @Volatile private var ncAddCapabilityMethod: Method? = null
    @Volatile private var ncSetTransportInfoMethod: Method? = null
    @Volatile private var ncSetUnderlyingNetworksMethod: Method? = null
    @Volatile private var ncSetOwnerUidMethod: Method? = null
    @Volatile private var ncSetAdministratorUidsMethod: Method? = null
    @Volatile private var ncSetUidsMethod: Method? = null
    @Volatile private var lpCopyCtor: Constructor<*>? = null
    @Volatile private var niCopyCtor: Constructor<*>? = null

    // Cached reflection handles for ConnectivityService & helpers
    @Volatile private var csGetNaiForNetworkMethod: Method? = null
    @Volatile private var csGetDefaultNetworkForUidMethod: Method? = null
    @Volatile private var csGetVpnForUidMethod: Method? = null
    @Volatile private var csLinkPropertiesRestrictedMethod: Method? = null
    @Volatile private var csGetFilteredNetworkInfoMethod: Method? = null
    @Volatile private var csNetworkForNetIdField: Field? = null

    @Volatile private var naiClassCached: Class<*>? = null
    @Volatile private var naiIsVpnMethod: Method? = null
    @Volatile private var naiIsValidatedMethod: Method? = null
    @Volatile private var naiNetworkField: Field? = null
    @Volatile private var naiNcField: Field? = null
    @Volatile private var naiLpField: Field? = null
    @Volatile private var naiNiField: Field? = null
    @Volatile private var naiDeclaredUnderlyingField: Field? = null
    @Volatile private var naiCreatorUidField: Field? = null

    @Volatile private var nriClassCached: Class<*>? = null
    @Volatile private var nriUidField: Field? = null
    @Volatile private var nriPidField: Field? = null
    @Volatile private var nriGetRequestForCallbackMethod: Method? = null
    @Volatile private var nrGetRequestorPackageNameMethod: Method? = null

    // Cached reflection handles for VpnManagerService & Vpn / VpnConfig
    @Volatile private var vmsVpnsField: Field? = null
    @Volatile private var vpnClassCached: Class<*>? = null
    @Volatile private var vpnOwnerUidField: Field? = null
    @Volatile private var vpnPackageField: Field? = null
    @Volatile private var vpnConfigUserField: Field? = null

    private var observerRegistered = false
    private var receiversRegistered = false

    init {
        resolveFrameworkMethods()
        installVpnManagerHooks()
        tryInstallConnectivityFromLoader(loader)
        if (!connectivityHooked.get()) {
            installSystemServiceManagerBootstrap()
        }
        installServiceManagerBootstrap()
    }

    private fun resolveFrameworkMethods() {
        runCatching {
            val nc = NetworkCapabilities::class.java
            ncCopyCtor = nc.getDeclaredConstructor(NetworkCapabilities::class.java).apply { isAccessible = true }
            ncGetTransportTypesMethod = findMethod(nc, "getTransportTypes")
            ncGetUnderlyingNetworksMethod = findMethod(nc, "getUnderlyingNetworks")
            ncRemoveTransportTypeMethod = findMethod(nc, "removeTransportType", Int::class.javaPrimitiveType!!)
            ncAddTransportTypeMethod = findMethod(nc, "addTransportType", Int::class.javaPrimitiveType!!)
            ncAddCapabilityMethod = findMethod(nc, "addCapability", Int::class.javaPrimitiveType!!)
            ncSetTransportInfoMethod = findMethod(nc, "setTransportInfo", TransportInfo::class.java)
            ncSetUnderlyingNetworksMethod = findMethod(nc, "setUnderlyingNetworks", List::class.java)
            ncSetOwnerUidMethod = findMethod(nc, "setOwnerUid", Int::class.javaPrimitiveType!!)
            ncSetAdministratorUidsMethod = findMethod(nc, "setAdministratorUids", IntArray::class.java)
            ncSetUidsMethod = findMethod(nc, "setUids", Set::class.java)
        }.onFailure { warnOnce("resolve-nc-methods", it) }

        runCatching {
            lpCopyCtor = LinkProperties::class.java
                .getDeclaredConstructor(LinkProperties::class.java)
                .apply { isAccessible = true }
        }.onFailure { warnOnce("resolve-lp-ctor", it) }

        @Suppress("DEPRECATION")
        runCatching {
            niCopyCtor = NetworkInfo::class.java
                .getDeclaredConstructor(NetworkInfo::class.java)
                .apply { isAccessible = true }
        }.onFailure { warnOnce("resolve-ni-ctor", it) }
    }

    private fun tryInstallConnectivityFromLoader(targetLoader: ClassLoader?): Boolean {
        if (targetLoader == null || connectivityHooked.get()) return connectivityHooked.get()
        val csClass = runCatching {
            Class.forName(CONNECTIVITY_SERVICE_APEX_CLASS, false, targetLoader)
        }.getOrNull() ?: runCatching {
            Class.forName(CONNECTIVITY_SERVICE_LEGACY_CLASS, false, targetLoader)
        }.getOrNull() ?: return false
        installConnectivityHooks(csClass.classLoader ?: targetLoader, csClass)
        return true
    }

    private fun installSystemServiceManagerBootstrap() {
        runCatching {
            val ssmClass = Class.forName(SYSTEM_SERVICE_MANAGER_CLASS, false, loader)
            hookAllSafe(ssmClass, "loadClassFromLoader", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (connectivityHooked.get() || param.hasThrowable()) return
                    val className = param.args.getOrNull(0) as? String
                    val loadedClass = param.result as? Class<*>
                    if (className?.contains("Connectivity") != true &&
                        loadedClass?.name?.contains("Connectivity") != true
                    ) {
                        return
                    }
                    if (!tryInstallConnectivityFromLoader(loadedClass?.classLoader)) {
                        tryInstallConnectivityFromLoader(param.args.getOrNull(1) as? ClassLoader)
                    }
                }
            })

            hookAllSafe(ssmClass, "startServiceFromJar", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (connectivityHooked.get() || param.hasThrowable()) return
                    val className = param.args.getOrNull(0) as? String
                    val jarPath = param.args.getOrNull(1) as? String
                    if (className?.contains("Connectivity") != true &&
                        jarPath?.contains("service-connectivity") != true
                    ) {
                        return
                    }
                    tryInstallConnectivityFromLoader(param.result?.javaClass?.classLoader)
                }
            })
        }.onFailure { warnOnce("bootstrap-ssm", it) }
    }

    private fun installServiceManagerBootstrap() {
        runCatching {
            val smClass = Class.forName(SERVICE_MANAGER_CLASS, false, loader)
            hookAllSafe(smClass, "addService", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.getOrNull(0) != "connectivity") return
                    val binder = param.args.getOrNull(1) ?: return
                    if (!initialized) {
                        extractContext(binder)?.let(::ensureStarted)
                    }
                    if (!connectivityHooked.get()) {
                        val binderClass = binder.javaClass
                        if (binderClass.name == CONNECTIVITY_SERVICE_APEX_CLASS ||
                            binderClass.name == CONNECTIVITY_SERVICE_LEGACY_CLASS ||
                            binderClass.name.endsWith(".ConnectivityService")
                        ) {
                            installConnectivityHooks(binderClass.classLoader ?: loader, binderClass)
                        } else {
                            tryInstallConnectivityFromLoader(binderClass.classLoader)
                        }
                    }
                }
            })
        }.onFailure { warnOnce("bootstrap-servicemanager", it) }
    }

    private fun installConnectivityHooks(csLoader: ClassLoader, csClass: Class<*>) {
        if (!connectivityHooked.compareAndSet(false, true)) return
        runCatching {
            cacheConnectivityServiceHandles(csClass)

            runCatching {
                XposedBridge.hookAllConstructors(csClass, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable() && !initialized) {
                            extractContext(param.thisObject)?.let(::ensureStarted)
                        }
                    }
                })
            }.onFailure { warnOnce("hook-cs-ctor", it) }

            var hooked = 0

            // 1. getActiveNetwork() & getActiveNetworkForUidInternal(int uid, boolean ignoreBlocked) -> Network
            val activeNetHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        if (param.args.isNotEmpty()) {
                            val reqUid = param.args.getOrNull(0) as? Int ?: return@withCsGuard
                            if (callingUid != reqUid) return@withCsGuard
                        }
                        val pkg = matchedHiddenPackage(callingUid) ?: return@withCsGuard
                        val net = param.result as? Network ?: return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard
                        val nai = getNetworkAgentInfoForNetwork(cs, net) ?: return@withCsGuard
                        if (!isVpnNai(nai)) return@withCsGuard
                        if (VpnHidePolicy.isVpnOwnerUid(callingUid, getNaiOwnerUid(nai))) return@withCsGuard

                        val physical = resolveUnderlyingPhysicalNai(cs, nai, callingUid)
                        val physicalNet = physical?.let(::getNaiNetwork)
                        param.result = physicalNet
                        recordIntercept(pkg, "CS.getActiveNetwork")
                        if (config.debug) {
                            Log.d(VPN_HIDE_TAG, "getActiveNetwork replaced pkg=$pkg net=$net -> $physicalNet")
                        }
                    }
                }
            }
            hooked += hookAllSafe(csClass, "getActiveNetworkForUidInternal", activeNetHook)
            hooked += hookAllSafe(csClass, "getActiveNetwork", activeNetHook)

            // 2. getAllNetworks() -> Network[]
            hooked += hookAllSafe(csClass, "getAllNetworks", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        val pkg = matchedHiddenPackage(callingUid) ?: return@withCsGuard
                        val rawNetworks = param.result as? Array<*> ?: return@withCsGuard
                        if (rawNetworks.isEmpty()) return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard

                        val filtered = ArrayList<Network>(rawNetworks.size)
                        for (item in rawNetworks) {
                            val net = item as? Network ?: continue
                            val nai = getNetworkAgentInfoForNetwork(cs, net)
                            if (nai != null &&
                                isVpnNai(nai) &&
                                !VpnHidePolicy.isVpnOwnerUid(callingUid, getNaiOwnerUid(nai))
                            ) {
                                continue
                            }
                            filtered.add(net)
                        }
                        if (filtered.size < rawNetworks.size) {
                            param.result = filtered.toTypedArray()
                            recordIntercept(pkg, "CS.getAllNetworks")
                            if (config.debug) {
                                Log.d(VPN_HIDE_TAG, "getAllNetworks filtered pkg=$pkg ${rawNetworks.size} -> ${filtered.size}")
                            }
                        }
                    }
                }
            })

            // 3. getNetworkCapabilities(Network, String, String) -> NetworkCapabilities
            hooked += hookAllSafe(csClass, "getNetworkCapabilities", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        val pkgHint = param.args.getOrNull(1) as? String
                        val pkg = matchedHiddenPackage(callingUid, pkgHint) ?: return@withCsGuard
                        val nc = param.result as? NetworkCapabilities ?: return@withCsGuard
                        if (!nc.hasTransport(VpnHidePolicy.TRANSPORT_VPN)) return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard
                        val vpnNai = (param.args.getOrNull(0) as? Network)
                            ?.let { getNetworkAgentInfoForNetwork(cs, it) }
                            ?.takeIf(::isVpnNai)
                        val sanitized = sanitizeNetworkCapabilities(cs, nc, callingUid, vpnNai)
                        if (sanitized !== nc) {
                            param.result = sanitized
                            recordIntercept(pkg, "CS.getNetworkCapabilities")
                            if (config.debug) {
                                Log.d(VPN_HIDE_TAG, "getNetworkCapabilities sanitized pkg=$pkg")
                            }
                        }
                    }
                }
            })

            // 4. getDefaultNetworkCapabilitiesForUser(int, String, String) -> NetworkCapabilities[]
            hooked += hookAllSafe(csClass, "getDefaultNetworkCapabilitiesForUser", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        val pkgHint = param.args.getOrNull(1) as? String
                        val pkg = matchedHiddenPackage(callingUid, pkgHint) ?: return@withCsGuard
                        val rawCaps = param.result as? Array<*> ?: return@withCsGuard
                        if (rawCaps.isEmpty()) return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard

                        var changed = false
                        val out = arrayOfNulls<NetworkCapabilities>(rawCaps.size)
                        for (idx in rawCaps.indices) {
                            val item = rawCaps[idx] as? NetworkCapabilities
                            out[idx] = if (item != null && item.hasTransport(VpnHidePolicy.TRANSPORT_VPN)) {
                                val sanitized = sanitizeNetworkCapabilities(cs, item, callingUid, null)
                                if (sanitized !== item) {
                                    changed = true
                                    sanitized
                                } else {
                                    item
                                }
                            } else {
                                item
                            }
                        }
                        if (changed) {
                            param.result = out
                            recordIntercept(pkg, "CS.getDefaultCaps")
                            if (config.debug) {
                                Log.d(VPN_HIDE_TAG, "getDefaultNetworkCapabilitiesForUser sanitized pkg=$pkg")
                            }
                        }
                    }
                }
            })

            // 5. getLinkProperties(Network) & getActiveLinkProperties() -> LinkProperties
            val lpHook = object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        val pkg = matchedHiddenPackage(callingUid) ?: return@withCsGuard
                        val lp = param.result as? LinkProperties ?: return@withCsGuard
                        if (!VpnHidePolicy.isVpnInterfaceName(lp.interfaceName)) return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard

                        val vpnNai = (param.args.getOrNull(0) as? Network)
                            ?.let { getNetworkAgentInfoForNetwork(cs, it) }
                            ?.takeIf(::isVpnNai)
                            ?: findVpnNaiForUid(cs, callingUid)
                        if (vpnNai != null && VpnHidePolicy.isVpnOwnerUid(callingUid, getNaiOwnerUid(vpnNai))) {
                            return@withCsGuard
                        }
                        val replacement = resolveUnderlyingLinkProperties(
                            cs,
                            vpnNai,
                            callingUid,
                            Binder.getCallingPid(),
                        ) ?: LinkProperties()
                        param.result = replacement
                        recordIntercept(pkg, "CS.getLinkProperties")
                        if (config.debug) {
                            Log.d(
                                VPN_HIDE_TAG,
                                "getLinkProperties replaced pkg=$pkg iface=${lp.interfaceName} -> ${replacement.interfaceName}",
                            )
                        }
                    }
                }
            }
            hooked += hookAllSafe(csClass, "getLinkProperties", lpHook)
            hooked += hookAllSafe(csClass, "getActiveLinkProperties", lpHook)

            // 6. Legacy NetworkInfo methods
            // 6a. getNetworkInfo(int)
            for (method in csClass.declaredMethods) {
                if (method.name == "getNetworkInfo" &&
                    method.parameterCount == 1 &&
                    method.parameterTypes[0] == Int::class.javaPrimitiveType
                ) {
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                            val callingUid = Binder.getCallingUid()
                            val pkg = matchedHiddenPackage(callingUid) ?: return
                            val type = param.args.getOrNull(0) as? Int ?: return
                            if (VpnHidePolicy.isVpnNetworkType(type)) {
                                param.result = null
                                recordIntercept(pkg, "CS.getNetworkInfo(VPN)")
                            }
                        }
                    })
                    hooked++
                }
            }

            // 6b. getActiveNetworkInfo() & getNetworkInfoForUid(Network, int, boolean)
            val activeNiHook = object : XC_MethodHook() {
                @Suppress("DEPRECATION")
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    withCsGuard {
                        val callingUid = Binder.getCallingUid()
                        val pkg = matchedHiddenPackage(callingUid) ?: return@withCsGuard
                        val ni = param.result as? NetworkInfo ?: return@withCsGuard
                        if (!VpnHidePolicy.isVpnNetworkType(ni.type)) return@withCsGuard
                        val cs = param.thisObject ?: return@withCsGuard

                        val vpnNai = (param.args.getOrNull(0) as? Network)
                            ?.let { getNetworkAgentInfoForNetwork(cs, it) }
                            ?.takeIf(::isVpnNai)
                            ?: findVpnNaiForUid(cs, callingUid)
                        if (vpnNai != null && VpnHidePolicy.isVpnOwnerUid(callingUid, getNaiOwnerUid(vpnNai))) {
                            return@withCsGuard
                        }
                        val physical = resolveUnderlyingPhysicalNai(cs, vpnNai, callingUid)
                        param.result = physical?.let { extractSafeNetworkInfo(cs, it, callingUid) }
                        recordIntercept(pkg, "CS.getActiveNetworkInfo")
                    }
                }
            }
            hooked += hookAllSafe(csClass, "getActiveNetworkInfo", activeNiHook)
            hooked += hookAllSafe(csClass, "getNetworkInfoForUid", activeNiHook)

            // 6c. getAllNetworkInfo() -> NetworkInfo[]
            hooked += hookAllSafe(csClass, "getAllNetworkInfo", object : XC_MethodHook() {
                @Suppress("DEPRECATION")
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    val rawInfos = param.result as? Array<*> ?: return
                    if (rawInfos.isEmpty()) return
                    val filtered = ArrayList<NetworkInfo>(rawInfos.size)
                    for (item in rawInfos) {
                        val info = item as? NetworkInfo ?: continue
                        if (!VpnHidePolicy.isVpnNetworkType(info.type)) {
                            filtered.add(info)
                        }
                    }
                    if (filtered.size < rawInfos.size) {
                        param.result = filtered.toTypedArray()
                        recordIntercept(pkg, "CS.getAllNetworkInfo")
                    }
                }
            })

            // 7. callCallbackForRequest(NetworkRequestInfo, int, Bundle, int)
            for (method in findMethodsByName(csClass, "callCallbackForRequest")) {
                val params = method.parameterTypes
                if (params.size != 4 || params[2] != Bundle::class.java) continue
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                        val cfg = config
                        if (!cfg.enabled || cfg.packages.isEmpty()) return
                        withCsGuard {
                            val nri = param.args.getOrNull(0) ?: return@withCsGuard
                            val bundle = param.args.getOrNull(2) as? Bundle ?: return@withCsGuard
                            ensureNriHandles(nri.javaClass)
                            val nriUid = runCatching { nriUidField?.getInt(nri) }.getOrNull() ?: return@withCsGuard
                            val reqPkg = extractNriRequestorPackage(nri)
                            val pkg = matchedHiddenPackage(nriUid, reqPkg) ?: return@withCsGuard
                            val cs = param.thisObject ?: return@withCsGuard

                            val nc = runCatching {
                                bundle.getParcelable(KEY_NETWORK_CAPABILITIES, NetworkCapabilities::class.java)
                            }.getOrNull()
                            val lp = runCatching {
                                bundle.getParcelable(KEY_LINK_PROPERTIES, LinkProperties::class.java)
                            }.getOrNull()
                            val needsCapsSanitize = nc != null && nc.hasTransport(VpnHidePolicy.TRANSPORT_VPN)
                            val needsLpSanitize = lp != null && VpnHidePolicy.isVpnInterfaceName(lp.interfaceName)
                            if (!needsCapsSanitize && !needsLpSanitize) return@withCsGuard

                            val net = runCatching {
                                bundle.getParcelable(KEY_NETWORK, Network::class.java)
                            }.getOrNull()
                            val vpnNai = net?.let { getNetworkAgentInfoForNetwork(cs, it) }
                                ?.takeIf(::isVpnNai)
                                ?: findVpnNaiForUid(cs, nriUid)

                            var copyBundle: Bundle? = null

                            if (needsCapsSanitize && nc != null) {
                                val sanitized = sanitizeNetworkCapabilities(cs, nc, nriUid, vpnNai)
                                if (sanitized !== nc) {
                                    copyBundle = copyBundle ?: Bundle(bundle)
                                    copyBundle.putParcelable(KEY_NETWORK_CAPABILITIES, sanitized)
                                    recordIntercept(pkg, "CS.callbackCaps")
                                    if (cfg.debug) {
                                        Log.d(VPN_HIDE_TAG, "callCallbackForRequest sanitized caps pkg=$pkg")
                                    }
                                }
                            }

                            if (needsLpSanitize && lp != null) {
                                val ownerUid = vpnNai?.let(::getNaiOwnerUid) ?: Process.INVALID_UID
                                if (!VpnHidePolicy.isVpnOwnerUid(nriUid, ownerUid)) {
                                    val nriPid = runCatching { nriPidField?.getInt(nri) }.getOrNull() ?: -1
                                    val replacementLp = resolveUnderlyingLinkProperties(cs, vpnNai, nriUid, nriPid)
                                        ?: LinkProperties()
                                    copyBundle = copyBundle ?: Bundle(bundle)
                                    copyBundle.putParcelable(KEY_LINK_PROPERTIES, replacementLp)
                                    recordIntercept(pkg, "CS.callbackLp")
                                    if (cfg.debug) {
                                        Log.d(
                                            VPN_HIDE_TAG,
                                            "callCallbackForRequest replaced LP pkg=$pkg ${lp.interfaceName} -> ${replacementLp.interfaceName}",
                                        )
                                    }
                                }
                            }

                            if (copyBundle != null) {
                                param.args[2] = copyBundle
                            }
                        }
                    }
                })
                hooked++
            }

            connectivityHookCount = hooked
            connectivityReady = hooked > 0
            Log.i(VPN_HIDE_TAG, "ConnectivityService hooked (${csClass.name}, loader=${csLoader.javaClass.simpleName}, count=$hooked)")
        }.onFailure {
            connectivityHooked.set(false)
            warnOnce("install-connectivity-hooks", it)
        }
    }

    private fun installVpnManagerHooks() {
        runCatching {
            val vmsClass = Class.forName(VPN_MANAGER_SERVICE_CLASS, false, loader)
            vmsVpnsField = findDeclaredField(vmsClass, "mVpns")

            runCatching {
                XposedBridge.hookAllConstructors(vmsClass, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable()) {
                            extractContext(param.thisObject)?.let(::ensureStarted)
                        }
                    }
                })
            }.onFailure { warnOnce("hook-vms-ctor", it) }

            var hooked = 0

            // 1. getVpnConfig(int userId) -> VpnConfig
            hooked += hookAllSafe(vmsClass, "getVpnConfig", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    if (param.hasThrowable()) return
                    val result = param.result ?: return
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    val userPkg = extractVpnConfigUser(result)
                    if (userPkg == pkg) return
                    val userId = param.args.getOrNull(0) as? Int
                    if (isVpnOwnerInVms(param.thisObject, callingUid, userId)) return
                    param.result = null
                    recordIntercept(pkg, "VMS.getVpnConfig")
                }
            })

            // 2. getLegacyVpnInfo(int userId) -> LegacyVpnInfo
            hooked += hookAllSafe(vmsClass, "getLegacyVpnInfo", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    val userId = param.args.getOrNull(0) as? Int
                    if (isVpnOwnerInVms(param.thisObject, callingUid, userId)) return
                    param.result = null
                    recordIntercept(pkg, "VMS.getLegacyVpnInfo")
                }
            })

            // 3. isVpnLockdownEnabled(int userId) -> boolean
            hooked += hookAllSafe(vmsClass, "isVpnLockdownEnabled", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    val userId = param.args.getOrNull(0) as? Int
                    if (isVpnOwnerInVms(param.thisObject, callingUid, userId)) return
                    param.result = false
                    recordIntercept(pkg, "VMS.isLockdown")
                }
            })

            // 4. getAlwaysOnVpnPackage(int userId) -> String
            hooked += hookAllSafe(vmsClass, "getAlwaysOnVpnPackage", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    val userId = param.args.getOrNull(0) as? Int
                    if (isVpnOwnerInVms(param.thisObject, callingUid, userId)) return
                    param.result = null
                    recordIntercept(pkg, "VMS.getAlwaysOn")
                }
            })

            // 5. getProvisionedVpnProfileState(String packageName) -> VpnProfileState
            hooked += hookAllSafe(vmsClass, "getProvisionedVpnProfileState", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!initialized) extractContext(param.thisObject)?.let(::ensureStarted)
                    val callingUid = Binder.getCallingUid()
                    val pkg = matchedHiddenPackage(callingUid) ?: return
                    if (isVpnOwnerInVms(param.thisObject, callingUid, null)) return
                    param.result = null
                    recordIntercept(pkg, "VMS.getProfileState")
                }
            })

            vpnManagerHookCount = hooked
            vpnManagerReady = hooked > 0
        }.onFailure { warnOnce("install-vms-hooks", it) }
    }

    private fun cacheConnectivityServiceHandles(csClass: Class<*>) {
        csGetNaiForNetworkMethod = findMethod(csClass, "getNetworkAgentInfoForNetwork", Network::class.java)
        csGetDefaultNetworkForUidMethod = findMethod(csClass, "getDefaultNetworkForUid", Int::class.javaPrimitiveType!!)
        csGetVpnForUidMethod = findMethod(csClass, "getVpnForUid", Int::class.javaPrimitiveType!!)
        csLinkPropertiesRestrictedMethod = findMethod(
            csClass,
            "linkPropertiesRestrictedForCallerPermissions",
            LinkProperties::class.java,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
        )
        csGetFilteredNetworkInfoMethod = findMethodsByName(csClass, "getFilteredNetworkInfo")
            .firstOrNull { method ->
                val p = method.parameterTypes
                p.size == 3 &&
                    p[1] == Int::class.javaPrimitiveType &&
                    p[2] == Boolean::class.javaPrimitiveType
            }
            ?.apply { isAccessible = true }
        csNetworkForNetIdField = findDeclaredField(csClass, "mNetworkForNetId")
    }

    private fun ensureNaiHandles(clazz: Class<*>) {
        if (naiClassCached === clazz) return
        synchronized(this) {
            if (naiClassCached === clazz) return
            naiIsVpnMethod = findMethod(clazz, "isVPN")
            naiIsValidatedMethod = findMethod(clazz, "isValidated")
            naiNetworkField = findDeclaredField(clazz, "network")
            naiNcField = findDeclaredField(clazz, "networkCapabilities")
            naiLpField = findDeclaredField(clazz, "linkProperties")
            naiNiField = findDeclaredField(clazz, "networkInfo")
            naiDeclaredUnderlyingField = findDeclaredField(clazz, "declaredUnderlyingNetworks")
            naiCreatorUidField = findDeclaredField(clazz, "creatorUid")
                ?: findDeclaredField(clazz, "mCreatorUid")
            naiClassCached = clazz
        }
    }

    private fun ensureNriHandles(clazz: Class<*>) {
        if (nriClassCached === clazz) return
        synchronized(this) {
            if (nriClassCached === clazz) return
            nriUidField = findDeclaredField(clazz, "mUid")
            nriPidField = findDeclaredField(clazz, "mPid")
            nriGetRequestForCallbackMethod = findMethod(clazz, "getNetworkRequestForCallback")
            nriClassCached = clazz
        }
    }

    private fun extractNriRequestorPackage(nri: Any): String? {
        val request = runCatching { nriGetRequestForCallbackMethod?.invoke(nri) }.getOrNull() ?: return null
        val getter = nrGetRequestorPackageNameMethod
            ?: findMethod(request.javaClass, "getRequestorPackageName")?.also { nrGetRequestorPackageNameMethod = it }
        return runCatching { getter?.invoke(request) as? String }.getOrNull()
    }

    private fun getNetworkAgentInfoForNetwork(cs: Any, network: Network): Any? =
        runCatching { csGetNaiForNetworkMethod?.invoke(cs, network) }.getOrNull()

    private fun isVpnNai(nai: Any): Boolean {
        ensureNaiHandles(nai.javaClass)
        val byMethod = runCatching { naiIsVpnMethod?.invoke(nai) as? Boolean }.getOrNull()
        if (byMethod != null) return byMethod
        return getNaiNetworkCapabilities(nai)?.hasTransport(VpnHidePolicy.TRANSPORT_VPN) == true
    }

    private fun getNaiNetwork(nai: Any): Network? {
        ensureNaiHandles(nai.javaClass)
        return runCatching { naiNetworkField?.get(nai) as? Network }.getOrNull()
    }

    private fun getNaiNetworkCapabilities(nai: Any): NetworkCapabilities? {
        ensureNaiHandles(nai.javaClass)
        return runCatching { naiNcField?.get(nai) as? NetworkCapabilities }.getOrNull()
    }

    private fun getNaiLinkProperties(nai: Any): LinkProperties? {
        ensureNaiHandles(nai.javaClass)
        return runCatching { naiLpField?.get(nai) as? LinkProperties }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun getNaiNetworkInfo(nai: Any): NetworkInfo? {
        ensureNaiHandles(nai.javaClass)
        return runCatching { naiNiField?.get(nai) as? NetworkInfo }.getOrNull()
    }

    private fun getNaiOwnerUid(nai: Any): Int {
        ensureNaiHandles(nai.javaClass)
        val ncOwner = getNaiNetworkCapabilities(nai)?.ownerUid ?: Process.INVALID_UID
        if (ncOwner >= VpnHidePolicy.FIRST_APPLICATION_UID) return ncOwner
        return runCatching { naiCreatorUidField?.getInt(nai) }.getOrNull() ?: Process.INVALID_UID
    }

    private fun getOwnerUid(nc: NetworkCapabilities, vpnNai: Any?): Int {
        val ncOwner = nc.ownerUid
        if (ncOwner >= VpnHidePolicy.FIRST_APPLICATION_UID) return ncOwner
        return vpnNai?.let(::getNaiOwnerUid) ?: Process.INVALID_UID
    }

    private fun findVpnNaiForUid(cs: Any, uid: Int): Any? {
        runCatching { csGetVpnForUidMethod?.invoke(cs, uid) }.getOrNull()?.let { nai ->
            if (isVpnNai(nai)) return nai
        }
        val netIdMap = runCatching { csNetworkForNetIdField?.get(cs) as? SparseArray<*> }.getOrNull() ?: return null
        return runCatching {
            synchronized(netIdMap) {
                for (i in 0 until netIdMap.size()) {
                    val candidate = netIdMap.valueAt(i) ?: continue
                    if (isVpnNai(candidate)) return@synchronized candidate
                }
                null
            }
        }.getOrNull()
    }

    private fun resolveUnderlyingPhysicalNai(
        cs: Any,
        vpnNai: Any?,
        callingUid: Int,
        ncHint: NetworkCapabilities? = null,
    ): Any? {
        // 1. Check declaredUnderlyingNetworks on the VPN NetworkAgentInfo
        if (vpnNai != null) {
            ensureNaiHandles(vpnNai.javaClass)
            @Suppress("UNCHECKED_CAST")
            val declared = runCatching { naiDeclaredUnderlyingField?.get(vpnNai) as? Array<Network> }.getOrNull()
            if (declared != null) {
                for (net in declared) {
                    val candidate = getNetworkAgentInfoForNetwork(cs, net) ?: continue
                    if (!isVpnNai(candidate)) return candidate
                }
            }
        }

        // 2. Check NetworkCapabilities.getUnderlyingNetworks()
        val nc = vpnNai?.let(::getNaiNetworkCapabilities) ?: ncHint
        if (nc != null) {
            val underlying = getUnderlyingNetworks(nc)
            if (underlying != null) {
                for (net in underlying) {
                    val candidate = getNetworkAgentInfoForNetwork(cs, net) ?: continue
                    if (!isVpnNai(candidate)) return candidate
                }
            }
        }

        // 3. Check ConnectivityService.getDefaultNetworkForUid(callingUid)
        runCatching { csGetDefaultNetworkForUidMethod?.invoke(cs, callingUid) }.getOrNull()?.let { candidate ->
            if (!isVpnNai(candidate)) return candidate
        }

        // 4. Scan mNetworkForNetId for the best non-VPN internet-capable physical network
        val netIdMap = runCatching { csNetworkForNetIdField?.get(cs) as? SparseArray<*> }.getOrNull() ?: return null
        return runCatching {
            synchronized(netIdMap) {
                var best: Any? = null
                var bestScore = Int.MIN_VALUE
                for (i in 0 until netIdMap.size()) {
                    val candidate = netIdMap.valueAt(i) ?: continue
                    if (isVpnNai(candidate)) continue
                    val candidateNc = getNaiNetworkCapabilities(candidate) ?: continue
                    if (!candidateNc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                    var score = 0
                    val validated = runCatching { naiIsValidatedMethod?.invoke(candidate) as? Boolean }.getOrNull() == true
                    if (validated) score += 100
                    if (candidateNc.hasTransport(VpnHidePolicy.TRANSPORT_WIFI)) score += 20
                    else if (candidateNc.hasTransport(VpnHidePolicy.TRANSPORT_ETHERNET)) score += 15
                    else if (candidateNc.hasTransport(VpnHidePolicy.TRANSPORT_CELLULAR)) score += 10
                    if (score > bestScore) {
                        bestScore = score
                        best = candidate
                    }
                }
                best
            }
        }.getOrNull()
    }

    private fun sanitizeNetworkCapabilities(
        cs: Any,
        originalNc: NetworkCapabilities,
        callingUid: Int,
        vpnNai: Any?,
    ): NetworkCapabilities {
        if (!originalNc.hasTransport(VpnHidePolicy.TRANSPORT_VPN)) return originalNc
        val ownerUid = getOwnerUid(originalNc, vpnNai)
        if (VpnHidePolicy.isVpnOwnerUid(callingUid, ownerUid)) return originalNc

        val copy = runCatching { ncCopyCtor?.newInstance(originalNc) as? NetworkCapabilities }.getOrNull()
            ?: return originalNc

        val currentTransports = getTransportTypes(copy)
        runCatching { ncRemoveTransportTypeMethod?.invoke(copy, VpnHidePolicy.TRANSPORT_VPN) }

        val needsUnderlyingTransports = currentTransports.none { it != VpnHidePolicy.TRANSPORT_VPN }
        val underlyingTransports = if (needsUnderlyingTransports) {
            resolveUnderlyingPhysicalNai(cs, vpnNai, callingUid, originalNc)
                ?.let(::getNaiNetworkCapabilities)
                ?.let(::getTransportTypes)
        } else {
            null
        }

        val replacementTransports = VpnHidePolicy.computeReplacementTransports(
            currentTransports,
            underlyingTransports,
        )
        for (transport in replacementTransports) {
            if (!copy.hasTransport(transport)) {
                runCatching { ncAddTransportTypeMethod?.invoke(copy, transport) }
            }
        }

        runCatching { ncAddCapabilityMethod?.invoke(copy, VpnHidePolicy.NET_CAPABILITY_NOT_VPN) }

        val transportInfo = copy.transportInfo
        if (transportInfo != null && VpnHidePolicy.isVpnTransportInfoClassName(transportInfo.javaClass.name)) {
            runCatching { ncSetTransportInfoMethod?.invoke(copy, null) }
        }

        runCatching { ncSetUnderlyingNetworksMethod?.invoke(copy, null) }
        runCatching { ncSetOwnerUidMethod?.invoke(copy, Process.INVALID_UID) }
        runCatching { ncSetAdministratorUidsMethod?.invoke(copy, IntArray(0)) }
        runCatching { ncSetUidsMethod?.invoke(copy, null) }
        return copy
    }

    private fun resolveUnderlyingLinkProperties(
        cs: Any,
        vpnNai: Any?,
        callingUid: Int,
        callingPid: Int,
    ): LinkProperties? {
        val underlyingNai = resolveUnderlyingPhysicalNai(cs, vpnNai, callingUid) ?: return null
        val underlyingLp = getNaiLinkProperties(underlyingNai) ?: return null
        val restricted = runCatching {
            csLinkPropertiesRestrictedMethod?.invoke(cs, underlyingLp, callingPid, callingUid) as? LinkProperties
        }.getOrNull() ?: runCatching {
            lpCopyCtor?.newInstance(underlyingLp) as? LinkProperties
        }.getOrNull() ?: return null
        if (VpnHidePolicy.isVpnInterfaceName(restricted.interfaceName)) return null
        return restricted
    }

    @Suppress("DEPRECATION")
    private fun extractSafeNetworkInfo(cs: Any, physicalNai: Any, callingUid: Int): NetworkInfo? {
        val filtered = runCatching {
            csGetFilteredNetworkInfoMethod?.invoke(cs, physicalNai, callingUid, false) as? NetworkInfo
        }.getOrNull()
        if (filtered != null && !VpnHidePolicy.isVpnNetworkType(filtered.type)) {
            return filtered
        }
        val raw = getNaiNetworkInfo(physicalNai) ?: return null
        if (VpnHidePolicy.isVpnNetworkType(raw.type)) return null
        return runCatching { niCopyCtor?.newInstance(raw) as? NetworkInfo }.getOrNull()
    }

    private fun getTransportTypes(nc: NetworkCapabilities): IntArray {
        val direct = runCatching { ncGetTransportTypesMethod?.invoke(nc) as? IntArray }.getOrNull()
        if (direct != null) return direct
        val found = ArrayList<Int>(4)
        for (t in 0..10) {
            if (nc.hasTransport(t)) found.add(t)
        }
        return found.toIntArray()
    }

    @Suppress("UNCHECKED_CAST")
    private fun getUnderlyingNetworks(nc: NetworkCapabilities): List<Network>? =
        runCatching { ncGetUnderlyingNetworksMethod?.invoke(nc) as? List<Network> }.getOrNull()

    private fun extractVpnConfigUser(vpnConfig: Any): String? {
        val field = vpnConfigUserField
            ?: findDeclaredField(vpnConfig.javaClass, "user")?.also { vpnConfigUserField = it }
        return runCatching { field?.get(vpnConfig) as? String }.getOrNull()
    }

    private fun isVpnOwnerInVms(vms: Any?, callingUid: Int, userIdHint: Int?): Boolean {
        if (vms == null) return false
        val vpns = runCatching { vmsVpnsField?.get(vms) as? SparseArray<*> }.getOrNull() ?: return false
        val userId = userIdHint ?: (callingUid / VpnHidePolicy.PER_USER_RANGE)
        return runCatching {
            val vpn = synchronized(vpns) { vpns.get(userId) } ?: return@runCatching false
            ensureVpnHandles(vpn.javaClass)
            val ownerUid = runCatching { vpnOwnerUidField?.getInt(vpn) }.getOrNull() ?: Process.INVALID_UID
            if (VpnHidePolicy.isVpnOwnerUid(callingUid, ownerUid)) return@runCatching true
            val vpnPkg = runCatching { vpnPackageField?.get(vpn) as? String }.getOrNull()
            if (vpnPkg != null) {
                val ctx = appContext
                if (ctx != null) {
                    val callerPkgs = resolvePackagesForUid(ctx, callingUid)
                    if (callerPkgs != null && vpnPkg in callerPkgs) return@runCatching true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun ensureVpnHandles(clazz: Class<*>) {
        if (vpnClassCached === clazz) return
        synchronized(this) {
            if (vpnClassCached === clazz) return
            vpnOwnerUidField = findDeclaredField(clazz, "mOwnerUID")
            vpnPackageField = findDeclaredField(clazz, "mPackage")
            vpnClassCached = clazz
        }
    }

    private inline fun withCsGuard(block: () -> Unit) {
        if (inCsHook.get() == true) return
        inCsHook.set(true)
        try {
            block()
        } finally {
            inCsHook.set(false)
        }
    }

    private fun hookAllSafe(clazz: Class<*>, methodName: String, callback: XC_MethodHook): Int =
        runCatching { XposedBridge.hookAllMethods(clazz, methodName, callback).size }
            .onFailure { warnOnce("hook-$methodName", it) }
            .getOrDefault(0)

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

    private fun findMethod(startClass: Class<*>, name: String, vararg paramTypes: Class<*>): Method? {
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

    private fun findMethodsByName(startClass: Class<*>, name: String): List<Method> {
        val result = ArrayList<Method>()
        var cur: Class<*>? = startClass
        while (cur != null && cur != Any::class.java) {
            for (method in cur.declaredMethods) {
                if (method.name == name) result.add(method)
            }
            cur = cur.superclass
        }
        return result
    }

    private fun matchedHiddenPackage(callingUid: Int, callingPkgHint: String? = null): String? {
        val cfg = config
        if (!cfg.enabled || cfg.packages.isEmpty()) return null
        if (!VpnHidePolicy.shouldHideUid(callingUid)) return null

        if (callingPkgHint != null && VpnHidePolicy.shouldHidePackage(callingPkgHint, cfg)) {
            return callingPkgHint
        }

        uidCache[callingUid]?.let { cached ->
            return cached.ifEmpty { null }
        }

        val ctx = appContext ?: return null
        val pkgs = resolvePackagesForUid(ctx, callingUid) ?: return null
        val matched = VpnHidePolicy.findHiddenPackage(pkgs, cfg)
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

    private fun extractContext(owner: Any?): Context? = owner?.let {
        runCatching { XposedHelpers.getObjectField(it, "mContext") as? Context }.getOrNull()
    }

    @Synchronized
    private fun ensureStarted(context: Context) {
        if (initialized) return
        appContext = context
        val thread = HandlerThread("MAGA-vpn-hide", Process.THREAD_PRIORITY_BACKGROUND)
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
                            VpnHideStore.uri,
                            false,
                            observer,
                        )
                        reloadConfig(context, handler)
                        true
                    }.onFailure {
                        Log.w(VPN_HIDE_TAG, "Settings observer pending during boot: ${it.message}")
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
                            IntentFilter(ACTION_VPN_HIDE_PING),
                            null,
                            handler,
                            Context.RECEIVER_EXPORTED,
                        )
                        true
                    }.onFailure {
                        Log.w(VPN_HIDE_TAG, "Receivers pending during boot: ${it.message}")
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
            val next = VpnHideStore.read(context)
            config = next
            uidCache.clear()
            if (next.debug) {
                Log.d(VPN_HIDE_TAG, "Config reloaded: enabled=${next.enabled} packages=${next.packages.size}")
            }
        } catch (t: Throwable) {
            Log.w(VPN_HIDE_TAG, "Config reload deferred: ${t.message}")
            handler.postDelayed({ reloadConfig(context, handler) }, RETRY_DELAY_MS)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun handlePingBroadcast(receiver: BroadcastReceiver, intent: Intent) {
        if (intent.action != ACTION_VPN_HIDE_PING) return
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
                putBoolean("connectivityReady", connectivityReady)
                putBoolean("vpnManagerReady", vpnManagerReady)
                putInt("connectivityHookCount", connectivityHookCount)
                putInt("vpnManagerHookCount", vpnManagerHookCount)
                putBoolean("enabled", cfg.enabled)
                putInt("packageCount", cfg.packages.size)
                putInt("interceptCount", interceptCount.get())
                putString("lastPackage", lastPackage)
                putString("lastChannel", lastChannel)
                putLong("lastAt", lastTimestamp)
            },
        )
        receiver.resultCode = VPN_HIDE_ACK
    }

    private fun recordIntercept(pkg: String, channel: String) {
        interceptCount.incrementAndGet()
        lastPackage = pkg
        lastChannel = channel
        lastTimestamp = System.currentTimeMillis()
    }

    private fun warnOnce(label: String, error: Throwable) {
        if (warned.add(label)) {
            Log.w(VPN_HIDE_TAG, label, error)
        }
    }

    private companion object {
        const val MODULE_PACKAGE = "io.maga.hyperos"
        const val CONNECTIVITY_SERVICE_APEX_CLASS = "android.net.connectivity.com.android.server.ConnectivityService"
        const val CONNECTIVITY_SERVICE_LEGACY_CLASS = "com.android.server.ConnectivityService"
        const val VPN_MANAGER_SERVICE_CLASS = "com.android.server.VpnManagerService"
        const val SYSTEM_SERVICE_MANAGER_CLASS = "com.android.server.SystemServiceManager"
        const val SERVICE_MANAGER_CLASS = "android.os.ServiceManager"
        const val KEY_NETWORK = "Network"
        const val KEY_NETWORK_CAPABILITIES = "NetworkCapabilities"
        const val KEY_LINK_PROPERTIES = "LinkProperties"
        const val ACTION_USER_SWITCHED = "android.intent.action.USER_SWITCHED"
        const val MAX_UID_CACHE_SIZE = 512
        const val RETRY_DELAY_MS = 1000L
    }
}
