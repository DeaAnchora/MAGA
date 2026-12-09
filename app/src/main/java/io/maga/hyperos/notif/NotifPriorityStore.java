package io.maga.hyperos.notif;

import java.util.*;
import java.util.regex.Pattern;

/** Only canonical package identifiers, never labels, shell arguments or user IDs. */
public final class NotifPriorityStore {
    public static final String PIN="maga_notif_pin_enabled", IMPORTANCE="maga_notif_importance_enabled", LIST="maga_notif_pin_v1";
    private static final String NAME="(?:android|[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+)";
    private static final Pattern ID=Pattern.compile(NAME);
    private static final Pattern ITEM=Pattern.compile("\"("+NAME+")\"");
    private NotifPriorityStore() {}
    public static boolean valid(String name) { return name!=null && name.length()<=255 && ID.matcher(name).matches(); }
    public static Set<String> parse(String json) {
        if(json==null) return Set.of();
        String s=json.trim();
        if(s.length()<2 || s.length()>100000 || s.charAt(0)!='[' || s.charAt(s.length()-1)!=']') throw new IllegalArgumentException("无效的置顶列表");
        String body=s.substring(1,s.length()-1).trim(); TreeSet<String> names=new TreeSet<>();
        if(!body.isEmpty()) for(String part: body.split(",",-1)) {
            var m=ITEM.matcher(part.trim()); if(!m.matches() || !valid(m.group(1))) throw new IllegalArgumentException("无效的包名");
            names.add(m.group(1));
        }
        return Collections.unmodifiableSet(names);
    }
    public static String encode(Collection<String> pins) {
        var join=new StringJoiner(",","[","]"); for(String p:new TreeSet<>(pins)) { if(!valid(p)) throw new IllegalArgumentException("无效的包名"); join.add("\""+p+"\""); } return join.toString();
    }
    public static Set<String> change(Set<String> current,String pkg,boolean pin) {
        if(!valid(pkg)) throw new IllegalArgumentException("无效的包名"); var copy=new TreeSet<>(current);
        if(pin) copy.add(pkg); else copy.remove(pkg); return Collections.unmodifiableSet(copy);
    }
}
