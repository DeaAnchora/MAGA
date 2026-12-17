package io.maga.hyperos.home;

import android.content.Context;
import android.database.ContentObserver;
import android.os.*;
import android.util.Log;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import io.maga.hyperos.core.ConfigStore;
import static io.maga.hyperos.home.HomeConfigProtocol.*;

public final class HomeWmsEndpoint {
    private volatile Context context;
    private volatile Snapshot snapshot;
    private final AtomicReference<Beat> last = new AtomicReference<>(new Beat(0,0,0,0,0));

    public HomeWmsEndpoint(ClassLoader loader) throws Exception {
        XposedBridge.hookAllConstructors(loader.loadClass("com.android.server.wm.WindowManagerService"), new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable()) start((Context) XposedHelpers.getObjectField(p.thisObject, "mContext"));
            }
        });
        var method = loader.loadClass("android.view.IWindowManager$Stub").getDeclaredMethod(
                "onTransact", int.class, Parcel.class, Parcel.class, int.class);
        XposedBridge.hookMethod(method, new XC_MethodHook() {
            @Override protected void beforeHookedMethod(MethodHookParam p) {
                int code = (int)p.args[0];
                if (code != QUERY && code != REPORT) return;
                p.setResult(false);
                if (((int)p.args[3] & IBinder.FLAG_ONEWAY) != 0 || p.args[2] == null) return;
                try {
                    int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
                    Context c = context;
                    if (c == null || pid <= 0 || uid < 10000) return;
                    String[] packages = c.getPackageManager().getPackagesForUid(uid);
                    if (packages == null || packages.length != 1 || !(HOME.equals(packages[0]) || APP.equals(packages[0]))) return;
                    if (!allowed(code, uid, pid, packages, process(pid))) return;
                    p.setResult(handle(code, (Parcel)p.args[1], (Parcel)p.args[2]));
                } catch (Exception ignored) { /* Invalid Parcel or caller exited. Never dispatch to WMS. */ }
            }
        });
    }

    private static String process(int pid) throws Exception {
        try (var f = new FileInputStream("/proc/" + pid + "/cmdline")) {
            byte[] bytes = new byte[64];
            int n = f.read(bytes);
            for (int i=0; i<n; i++) if (bytes[i]==0) return new String(bytes,0,i,StandardCharsets.UTF_8);
            return null;
        }
    }

    private boolean handle(int code, Parcel in, Parcel out) {
        in.enforceInterface(TOKEN);
        if (in.dataAvail() != (code == REPORT ? 24 : 8) || in.readInt()!=MAGIC || in.readInt()!=VERSION) return false;
        Snapshot s = snapshot;
        if (s == null) return false;
        if (code == REPORT) {
            Beat next = new Beat(SystemClock.elapsedRealtime(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
            if (!next.valid()) return false;
            last.updateAndGet(old -> old.at() > next.at() ? old : next);
        }
        Beat b = last.get();
        out.writeInt(MAGIC); out.writeInt(VERSION);
        out.writeLong(s.revision()); out.writeInt(LEASE);
        out.writeBoolean(s.tablet()); out.writeInt(s.iconMode()); out.writeBoolean(s.folder());
        out.writeInt(s.cornerRadiusDp()); out.writeInt(s.glass());
        out.writeLong(b.at()); out.writeInt(b.module()); out.writeInt(b.flags());
        out.writeInt(b.iconCode()); out.writeInt(b.folderCode());
        return out.dataSize() == REPLY_BYTES;
    }

    private synchronized void start(Context c) {
        if (context != null || c == null) return;
        context = c;
        HandlerThread t = new HandlerThread("MagaHome");
        t.start();
        Handler h = new Handler(t.getLooper());
        h.post(() -> {
            try {
                String traits = (String)XposedHelpers.callStaticMethod(Class.forName("android.os.SystemProperties"), "get", "ro.build.characteristics");
                boolean tablet = java.util.Arrays.asList(traits.split(",")).contains("tablet");
                if (!tablet) { snapshot = new Snapshot(1,false,ICON_OFF,false); return; }
                var observer = new ContentObserver(h) {
                    final Runnable retry = () -> onChange(false);
                    @Override public void onChange(boolean self) {
                        h.removeCallbacks(retry);
                        try {
                            var m = ConfigStore.read(c).model;
                            Snapshot next = Snapshot.update(snapshot, m);
                            if (next != snapshot) snapshot = next;
                        } catch (Exception e) { h.postDelayed(retry, 1000); Log.w("MagaHome","Config unavailable",e); }
                    }
                };
                c.getContentResolver().registerContentObserver(ConfigStore.CONFIG_URI,false,observer);
                observer.onChange(false);
            } catch (Throwable e) { Log.w("MagaHome","Observer unavailable",e); }
        });
    }
}
