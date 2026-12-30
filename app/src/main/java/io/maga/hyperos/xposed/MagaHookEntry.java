package io.maga.hyperos.xposed;


import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MagaHookEntry implements IXposedHookLoadPackage, IXposedHookZygoteInit {
    public static volatile String MODULE_PATH = "";
    private interface Task { void run() throws Throwable; }
    private static final java.util.Set<String> installed=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static void attach(String name, Task task) {
        if(!installed.add(name)) return;
        try { task.run(); } catch(Throwable e){ Reflect.log("MAGA/"+name,e); }
    }
    @Override public void initZygote(IXposedHookZygoteInit.StartupParam startupParam) {
        if (startupParam != null && startupParam.modulePath != null) {
            MODULE_PATH = startupParam.modulePath;
        }
    }
    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam p) {
        ClassLoader cl=p.classLoader;
        if (io.maga.hyperos.interconnect.InterconnectHooks.isTargetPackage(p.packageName)) {
            String proc = p.processName != null ? p.processName : p.packageName;
            attach("interconnect:" + p.packageName + ":" + proc,
                    () -> io.maga.hyperos.interconnect.InterconnectHooks.handleLoadPackage(p, MODULE_PATH));
            return;
        }
        if ("com.miui.securitycenter".equals(p.packageName)) {
            if ("com.miui.securitycenter:ui".equals(p.processName))
                attach("toolbox-theme", () -> new io.maga.hyperos.toolbox.ToolboxThemeHooks(cl));
            return;
        }
        if(!p.packageName.equals(p.processName) && !("android".equals(p.packageName) && "system_server".equals(p.processName)))return;
        switch(p.packageName) {
            case "android" -> {
                attach("framework",()->new FrameworkHooks(cl));
                attach("home-wms", () -> new io.maga.hyperos.home.HomeWmsEndpoint(cl));
                attach("pageblur-wm", () -> new PageBlurFrameworkHooks(cl));
                attach("assistant-shortcut", () -> new io.maga.hyperos.assistant.AssistantShortcutHooks(cl));
                attach("a11y-hide", () -> new io.maga.hyperos.a11yhide.AccessibilityHideHooks(cl));
                attach("vpn-hide", () -> new io.maga.hyperos.vpnhide.VpnHideHooks(cl));
            }
            case "io.maga.hyperos" -> attach("self",()->XposedBridge.hookMethod(Reflect.method(cl.loadClass("io.maga.hyperos.core.MagaModuleProbe"),"isSelfHooked"),XC_MethodReplacement.returnConstant(true)));
            case "com.android.systemui" -> {
                attach("lockscreen-clock", () -> new io.maga.hyperos.lockclock.LockscreenClockHooks(cl));
                attach("bar-ui", () -> new SystemUiHooks(cl));
                attach("notif-ui", () -> new NotifPrioritySystemUiHooks(cl));
                attach("statusbar-cluster", () -> new io.maga.hyperos.statusbar.StatusBarClusterHooks(cl));
            }
            case "com.android.settings" -> attach("notif-settings",()->new NotifPrioritySettingsHooks(cl));
            case "com.miui.miwallpaper" -> attach("wallpaper",()->new io.maga.hyperos.pageblur.xposed.PageBlurMainHook().handleLoadPackage(p));
        }
    }
}
