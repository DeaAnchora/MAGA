package io.maga.hyperos.notif;

import android.content.Context;
import android.os.Process;
import android.provider.Settings;
import java.util.Set;
import static io.maga.hyperos.notif.NotifPriorityStore.*;

public final class SecurePrefs {
    private SecurePrefs() {}
    public static boolean primary() { return Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(0)); }
    public static boolean on(Context c,String key) { return primary() && NotificationPriorityPolicy.enabled(Settings.Secure.getString(c.getContentResolver(),key)); }
    public static Set<String> pins(Context c) { return primary()?parse(Settings.Secure.getString(c.getContentResolver(),LIST)):Set.of(); }
    public static synchronized boolean put(Context c,String key,String value) {
        if(!primary()) return false;
        if(LIST.equals(key)) parse(value); else if(!(PIN.equals(key)||IMPORTANCE.equals(key)) || !("0".equals(value)||"1".equals(value))) return false;
        var r=c.getContentResolver(); return Settings.Secure.putString(r,key,value) && value.equals(Settings.Secure.getString(r,key));
    }
    public static synchronized boolean pin(Context c,String pkg,boolean yes) { return put(c,LIST,encode(change(pins(c),pkg,yes))); }
}
