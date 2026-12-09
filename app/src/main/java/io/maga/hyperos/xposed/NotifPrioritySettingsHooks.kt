package io.maga.hyperos.xposed

import android.app.NotificationChannel
import android.content.Context
import android.os.UserHandle
import de.robv.android.xposed.*
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XposedHelpers.*
import io.maga.hyperos.notif.*
import io.maga.hyperos.notif.NotifPriorityStore.*
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

internal class NotifPrioritySettingsHooks(loader: ClassLoader) {
    private val warned = ConcurrentHashMap.newKeySet<String>()
    private fun warn(step: String, t: Throwable) {
        if (warned.add(step)) XposedBridge.log("MAGA/settings: $step (${t.javaClass.simpleName}: ${t.message})")
    }
    private fun guarded(step: String, action: () -> Unit) { try { action() } catch (t: Throwable) { warn(step,t) } }
    private fun call(o: Any,n: String,vararg args: Any?): Any? = callMethod(o,n,*args)
    private fun field(o: Any,n: String): Any = getObjectField(o,n) ?: error(n)
    private fun context(f: Any) = call(f,"getContext") as Context
    private fun pref(f: Any,k: String) = call(f,"findPreference",k)
    private data class Row(val view: Any,val group: Any,val order: Int)
    private fun parent(group: Any,p: Any): Any? {
        val count = try { call(group,"getPreferenceCount") as Int } catch (_: NoSuchMethodError) { return null }
        for(i in 0 until count) { val child=call(group,"getPreference",i) ?: continue; if(child===p)return group; parent(child,p)?.let{return it} };return null
    }
    private fun capture(f: Any,key: String): Row? {
        val v=pref(f,key) ?: return null
        val group=try {call(v,"getParent")}catch (_: NoSuchMethodError){null}
        return Row(v, group ?: parent(call(f,"getPreferenceScreen")!!,v) ?: return null,call(v,"getOrder") as Int)
    }
    private fun restore(f: Any,k: String,r: Row) {
        if(pref(f,k)==null) {call(r.view,"setOrder",r.order);check(call(r.group,"addPreference",r.view)==true)}
        check(pref(f,k)===r.view)
    }
    private data class App(val pkg:String,val uid:Int)
    private fun app(f: Any): App {
        val a=App(field(f,"mPkg") as String,getIntField(f,"mUid"));require(valid(a.pkg) && a.uid>=0 && UserHandle.getUserHandleForUid(a.uid)==UserHandle.getUserHandleForUid(0))
        val info=context(f).packageManager.getApplicationInfo(a.pkg,0)
        check(info.uid==a.uid && info.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED==0)
        return a
    }
    private fun hook(c:Class<*>,method:String,vararg types:Class<*>, before: ((MethodHookParam)->Unit)?=null,after: ((MethodHookParam)->Unit)?=null) {
        findAndHookMethod(c,method,*types,object:XC_MethodHook(){
            override fun beforeHookedMethod(p:MethodHookParam){guarded("$method/before"){before?.invoke(p)}}
            override fun afterHookedMethod(p:MethodHookParam){if(!p.hasThrowable())guarded("$method/after"){after?.invoke(p)}}
        })
    }
    init {
        for(prefix in listOf("com.android.settings.notification.","com.android.settings.notification.app.")) {
            guarded(prefix+"app"){installApp(loader.loadClass(prefix+"AppNotificationSettings"))}
            guarded(prefix+"channel"){installChannel(loader.loadClass(prefix+"ChannelNotificationSettings"))}
        }
    }
    private fun listener(v:Any,fn:(Any?)->Boolean){
        val setter=v.javaClass.methods.single{it.name=="setOnPreferenceChangeListener" && it.parameterCount==1};val type=setter.parameterTypes[0]
        setter.invoke(v,Proxy.newProxyInstance(type.classLoader,arrayOf(type)){proxy,m,args-> when(m.name){
            "onPreferenceChange" -> try {args?.get(0)===v && fn(args[1])}catch(t:Throwable){warn("change",t);false}
            "hashCode" -> System.identityHashCode(proxy); "equals" -> proxy===args?.get(0); "toString" -> "MAGA preference listener";else -> null
        }})
    }
    private fun appBanned(f: Any): Boolean? = try {
        getObjectField(f, "mAppRow")?.let { getBooleanField(it, "banned") }
    } catch (_: NoSuchFieldError) {
        null
    }

    private fun installApp(c: Class<*>) {
        val capturePriority: (MethodHookParam) -> Unit = { p ->
            p.setObjectExtra("row", capture(p.thisObject, "priority"))
        }
        val restorePriority: (MethodHookParam) -> Unit = restorePriority@{ p ->
            val row = p.getObjectExtra("row") as? Row ?: return@restorePriority
            val f = p.thisObject
            val ctx = context(f)
            if (!SecurePrefs.on(ctx, PIN) || call(f, "isIncludedInFilter", "priority") != true) {
                return@restorePriority
            }
            val a = app(f)
            val v = row.view
            restore(f, "priority", row)
            setObjectField(f, "mPriority", v)
            call(v, "setPersistent", false)
            call(v, "setChecked", a.pkg in SecurePrefs.pins(ctx))
            appBanned(f)?.let { call(v, "setEnabled", !it) }
            listener(v) { value ->
                value is Boolean && app(f) == a && SecurePrefs.on(ctx, PIN) &&
                    call(v, "isEnabled") == true && appBanned(f) != true &&
                    SecurePrefs.pin(ctx, a.pkg, value) // Settings.Secure write with readback
            }
        }
        for (method in listOf("setupPriority", "removeDefaultPrefs")) {
            guarded("${c.name}.$method/install") {
                hook(c, method, before = capturePriority, after = restorePriority)
            }
        }

        val resync: (MethodHookParam) -> Unit = { p ->
            val f = p.thisObject
            val ctx = context(f)
            if (SecurePrefs.on(ctx, PIN)) pref(f, "priority")?.let {
                call(it, "setChecked", app(f).pkg in SecurePrefs.pins(ctx))
            }
        }
        val bool = Boolean::class.javaPrimitiveType!!
        guarded("${c.name}.updateDependents(Z)/install") {
            hook(c, "updateDependents", bool, after = resync)
        }
        guarded("${c.name}.updateDependents(ZZ)/install") {
            hook(c, "updateDependents", bool, bool, after = resync)
        }
    }
    private data class Target(val app:App,val id:String,val conversation:String?)
    private fun target(f:Any):Target {val ch=field(f,"mChannel") as NotificationChannel;return Target(app(f),ch.id,ch.conversationId)}
    private fun fresh(f:Any,t:Target):NotificationChannel {
        val ctx=context(f);check(target(f)==t && SecurePrefs.on(ctx,IMPORTANCE) && call(f,"isIncludedInFilter","importance")==true)
        require(t.id.isNotBlank() && t.id!=NotificationChannel.DEFAULT_CHANNEL_ID && t.conversation==null)
        val row=field(f,"mAppRow");check(!getBooleanField(row,"banned") && !getBooleanField(row,"lockedImportance"))
        val compat=findClass("com.android.server.notification.NotificationManagerServiceCompat",f.javaClass.classLoader)
        val stringType = String::class.java
        val intType = Int::class.javaPrimitiveType!!
        check(callStaticMethod(compat, "areNotificationsEnabledForPackage",
            arrayOf(stringType, intType), t.app.pkg, t.app.uid) == true)
        val ch = callMethod(field(f, "mBackend"), "getChannel",
            arrayOf(stringType, intType, stringType, stringType),
            t.app.pkg, t.app.uid, t.id, t.conversation) as NotificationChannel
        check(ch.id==t.id && ch.conversationId==t.conversation)
        val allowed=call(f,"isChannelBlocked",ch)==false && call(f,"isChannelConfigurable",ch)==true && call(f,"isChannelBlockable",ch)==true
        val locked = call(ch, "isImportanceLockedByCriticalDeviceFunction") == true ||
            isLockedByOptionalOemMethod(ch)
        check(NotificationPriorityPolicy.editable(ch.importance,true,allowed,locked));return ch
    }
    private fun importanceLabels(v: Any): Map<Int, CharSequence> {
        val values = call(v, "getEntryValues") as Array<*>
        val labels = call(v, "getEntries") as Array<*>
        check(values.size == 4 && labels.size == values.size)
        return values.indices.associate { i ->
            NotificationPriorityPolicy.choice(values[i]?.toString()) to (labels[i] as CharSequence)
        }.also { check(it.keys == setOf(1, 2, 3, 4)) }
    }

    private fun syncSummary(v: Any, label: CharSequence) {
        // A DropDownPreference shows the selected entry in its Spinner, and a
        // SummaryProvider (if present) owns the summary and rejects setSummary().
        if (generateSequence<Class<*>>(v.javaClass) { it.superclass }
                .any { it.simpleName == "DropDownPreference" }) return
        try {
            if (call(v, "getSummaryProvider") != null) return
        } catch (_: NoSuchMethodError) {
            // Older Preferences without SummaryProvider support use a plain summary.
        }
        call(v, "setSummary", label)
    }

    private fun installChannel(c: Class<*>) {
        hook(c, "onResume", after = resume@{ p ->
            val f = p.thisObject
            val v = pref(f, "importance") ?: return@resume
            if (getAdditionalInstanceField(v, "maga.restored") != true) return@resume
            try {
                val t = target(f)
                val ch = fresh(f, t)
                val intType = Int::class.javaPrimitiveType!!
                val lock = findMethodExact(NotificationChannel::class.java, "lockFields", intType)
                val labels = importanceLabels(v)
                call(v, "setPersistent", false)
                call(v, "setValue", ch.importance.toString())
                syncSummary(v, labels.getValue(ch.importance))
                listener(v) change@{ value ->
                    val n = NotificationPriorityPolicy.choice(value)
                    if (n < 1 || call(v, "isEnabled") != true) return@change false
                    val updated = fresh(f, t)
                    updated.importance = n
                    lock.invoke(updated, 4)
                    callMethod(field(f, "mBackend"), "updateChannel",
                        arrayOf(String::class.java, intType, NotificationChannel::class.java),
                        t.app.pkg, t.app.uid, updated)
                    val verified = fresh(f, t)
                    if (verified.importance != n) return@change false
                    setObjectField(f, "mChannel", verified)
                    guarded("sync backupImportance") { setIntField(f, "mBackupImportance", n) }
                    guarded("sync updateDependents") {
                        callMethod(f, "updateDependents", arrayOf(Boolean::class.javaPrimitiveType!!), false)
                    }
                    syncSummary(v, labels.getValue(n))
                    true // The preference commits the selected value after this callback.
                }
                setObjectField(f, "mImportance", v)
                call(v, "setVisible", true)
            } catch (t: Throwable) {
                // Fail closed for ineligible channels or if a required platform API is unavailable.
                guarded("onResume/hide importance") { call(v, "setVisible", false) }
                throw t
            }
        })
        hook(c,"removeDefaultPrefs",before={it.setObjectExtra("row",capture(it.thisObject,"importance"))},after={p->
            val f=p.thisObject;val r=p.getObjectExtra("row") as? Row
            if(r!=null && SecurePrefs.on(context(f),IMPORTANCE) && call(f,"isIncludedInFilter","importance")==true){
                call(r.view,"setVisible",false);setAdditionalInstanceField(r.view,"maga.restored",true);restore(f,"importance",r)
            }
        })
    }
}

/** The OEM accessor is absent on some Android versions, unlike the critical-device lock. */
internal fun isLockedByOptionalOemMethod(channel: Any): Boolean {
    val method = try {
        channel.javaClass.getMethod("isImportanceLockedByOEM")
    } catch (_: NoSuchMethodException) {
        return false
    }
    return method.invoke(channel) == true
}
