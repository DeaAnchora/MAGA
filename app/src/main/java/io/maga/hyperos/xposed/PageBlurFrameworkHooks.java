package io.maga.hyperos.xposed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.Settings;
import android.view.WindowManager;
import java.lang.ref.WeakReference;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import static io.maga.hyperos.pageblur.ConfigKt.*;
import static io.maga.hyperos.pageblur.WallpaperPanPolicy.*;
import static io.maga.hyperos.xposed.Reflect.*;

final class PageBlurFrameworkHooks {
    private volatile WeakReference<Object> lastWallpaperWin = new WeakReference<>(null);
    private volatile boolean panLockActive;
    private volatile Context context;

    PageBlurFrameworkHooks(ClassLoader loader) throws ReflectiveOperationException {
        panLockActive = readLock(null);
        Class<?> window = Class.forName("com.android.server.wm.WindowState", false, loader);
        XposedBridge.hookMethod(method(window, "setWallpaperOffset", int.class, int.class, float.class),
                new XC_MethodHook() {
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        Object win = p.thisObject;
                        if (!(field(win, "mAttrs") instanceof WindowManager.LayoutParams attrs)) return;
                        String pkg = attrs.packageName;
                        if ((pkg == null || pkg.isEmpty()) && call(win, "getOwningPackage") instanceof String owner) pkg = owner;
                        if (!isTargetWallpaperWindow(yes(field(win, "mIsWallpaper")), attrs.type, pkg)) return;
                        if (lastWallpaperWin.get() != win) lastWallpaperWin = new WeakReference<>(win);
                        if (context == null) remember(field(win, "mWmService"));
                        if (!panLockActive) return;
                        if (call(win, "getFrame") instanceof Rect frame && call(win, "getParentFrame") instanceof Rect parent) {
                            Integer dx = computeLockedWallpaperXOffset(frame.width(), parent.width());
                            // Translate only the surface; the client still needs the original page progress.
                            if (dx != null) p.args[0] = dx;
                        }
                    }
                });
    }

    private static boolean readLock(String global) {
        if ("1".equals(global) || "0".equals(global)) return shouldLockWallpaperPan(global, false, false, false);
        try {
            XSharedPreferences prefs = new XSharedPreferences(MODULE, PREFS);
            return shouldLockWallpaperPan(global, prefs.getFile().canRead(),
                    prefs.getBoolean("enabled", true), prefs.getBoolean("lockPan", true));
        } catch (Throwable ignored) {
            return shouldLockWallpaperPan(global, false, false, false);
        }
    }

    private synchronized void remember(Object wm) {
        if (context != null || !(field(wm, "mContext") instanceof Context ctx)) return;
        HandlerThread thread = new HandlerThread("MAGA-pageblur-wm");
        thread.start();
        Handler io = new Handler(thread.getLooper());
        context = ctx;
        io.post(() -> {
            try {
                ctx.getContentResolver().registerContentObserver(Settings.Global.getUriFor(GLOBAL_LOCK_PAN),
                        false, new ContentObserver(io) {
                            @Override public void onChange(boolean selfChange) { reload(wm); }
                        });
            } catch (Throwable e) { log("pageblur settings observer", e); }
            try {
                IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
                filter.addAction("android.intent.action.USER_SWITCHED");
                ctx.registerReceiver(new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent intent) { reload(wm); }
                }, filter, null, io);
            } catch (Throwable e) { log("pageblur user observer", e); }
            reload(wm);
        });
    }

    private void reload(Object wm) {
        String global = null;
        try { global = Settings.Global.getString(context.getContentResolver(), GLOBAL_LOCK_PAN); }
        catch (Throwable e) { log("pageblur settings read", e); }
        boolean active = readLock(global);
        if (active == panLockActive) return;
        panLockActive = active;
        Handler handler = field(wm, "mH") instanceof Handler h ? h : new Handler(Looper.getMainLooper());
        handler.post(() -> {
            Object lock = field(wm, "mGlobalLock");
            if (lock == null) return;
            synchronized (lock) {
                Object win = lastWallpaperWin.get();
                if (win == null) return;
                Object dc = call(win, "getDisplayContent");
                Object controller = field(dc, "mWallpaperController");
                if (controller == null) return;
                call(controller, "updateWallpaperOffset", win);
                call(wm, "requestTraversal");
            }
        });
    }
}
