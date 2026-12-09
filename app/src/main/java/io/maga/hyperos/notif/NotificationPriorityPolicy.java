package io.maga.hyperos.notif;

import java.util.Set;

public final class NotificationPriorityPolicy {
    private NotificationPriorityPolicy() {}
    public static boolean enabled(String stored) { return stored==null || "1".equals(stored); }
    public static boolean editable(int importance,boolean primary, boolean allowed,boolean locked) {
        return importance>=1 && importance<=4 && primary && allowed && !locked;
    }
    public static int choice(Object value) {
        return value instanceof String s && s.length()==1 && s.charAt(0)>='1' && s.charAt(0)<='4' ? s.charAt(0)-'0' : -1;
    }
    /** Zero means delegate to the original comparator, not an equality result. */
    public static int order(Object left,Object right,String a,String b,Set<String> pins) {
        if(left==null || left!=right || a==null || b==null) return 0;
        return Boolean.compare(pins.contains(b),pins.contains(a));
    }

    public static boolean shouldForceAmbient(boolean importanceEnabled, int importance,
            boolean rankingAmbient) {
        if (!importanceEnabled || importance == 0 || importance == -1000) return false;
        return rankingAmbient || importance == 1;
    }

    /** Override only within the same section; zero delegates to the original comparator. */
    public static int orderPinned(Object leftSection, Object rightSection,
            boolean leftPinned, boolean rightPinned) {
        if (leftSection == null || leftSection != rightSection) return 0;
        return Boolean.compare(rightPinned, leftPinned);
    }
}
