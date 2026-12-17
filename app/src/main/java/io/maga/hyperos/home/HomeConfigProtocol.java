package io.maga.hyperos.home;

public final class HomeConfigProtocol {
    private HomeConfigProtocol() {}
    // NDK transactions must be <= LAST_CALL_TRANSACTION (0xffffff).
    public static final int QUERY = 0x4d4751, REPORT = 0x4d4752;
    public static final int MAGIC = 0x4d414741, VERSION = 2, REPLY_BYTES = 64, LEASE = 5000;
    public static final String HOME = "com.miui.home", APP = "io.maga.hyperos";
    public static final String TOKEN = "android.view.IWindowManager";

    public static boolean allowed(int code, int uid, int pid, String[] packages, String process) {
        if (uid < 10000 || pid <= 0 || packages == null || packages.length != 1 || process == null
                || !process.equals(packages[0])) return false;
        return (code == QUERY && APP.equals(process)) || ((code == QUERY || code == REPORT) && HOME.equals(process));
    }

    // Snapshot field a occupies the original four bytes: off, keep title, hide title.
    public static final int ICON_OFF = 0, ICON_KEEP_TITLE = 1, ICON_HIDE_TITLE = 2;

    public static boolean validIconMode(int a) { return a >= ICON_OFF && a <= ICON_HIDE_TITLE; }

    public record Snapshot(long revision, boolean tablet, int iconMode, boolean folder,
                           int cornerRadiusDp, int glass) {
        public Snapshot(long revision, boolean tablet, int mode, boolean folder, int radius, boolean border) {
            this(revision, tablet, mode, folder, radius, border ? 1 : 0);
        }
        public boolean iconGlassBorder() { return glass != 0; }
        public Snapshot(long revision, boolean tablet, int mode, boolean folder) {
            this(revision, tablet, mode, folder, 0, false);
        }
        public static Snapshot update(Snapshot old, io.maga.hyperos.core.ConfigModel m) {
            int mode = !m.tabletHomeBigSingleIcon ? ICON_OFF : m.tabletHomeHideBigIconTitle ? ICON_HIDE_TITLE : ICON_KEEP_TITLE;
            int radius = m.tabletHomeUnifiedCornerEnabled ? m.tabletHomeCornerRadiusDp : 0;
            int glass = mode != ICON_OFF && m.tabletHomeIconGlassBorder ? m.tabletHomeIconGlassStyle : 0;
            if (old != null && old.tablet && old.iconMode == mode && old.folder == m.tabletHomeFolderFreeResize
                    && old.cornerRadiusDp == radius && old.glass == glass) return old;
            return new Snapshot(old == null ? 1 : old.revision + 1, true, mode, m.tabletHomeFolderFreeResize, radius, glass);
        }
        public Snapshot(long revision, boolean tablet, boolean big, boolean hideTitle, boolean folder) {
            this(revision, tablet, !big ? ICON_OFF : (hideTitle ? ICON_HIDE_TITLE : ICON_KEEP_TITLE), folder);
        }
        public Snapshot {
            if (!validIconMode(iconMode)) throw new IllegalArgumentException("iconMode");
            if (!tablet) iconMode = ICON_OFF;
            folder &= tablet;
            if (cornerRadiusDp != 0 && (cornerRadiusDp < 10 || cornerRadiusDp > 36))
                throw new IllegalArgumentException("cornerRadiusDp");
            if (!tablet) cornerRadiusDp = 0;
            if (glass < 0 || glass > 3) throw new IllegalArgumentException("glass");
            if (iconMode == ICON_OFF) glass = 0;
        }
    }
    // Module version: major*10000 + minor*100 + patch. Mask bits: supported, image hit, A active, B active.
    public record Beat(long at, int module, int flags, int iconCode, int folderCode) {
        public boolean online(long now) { return module > 0 && at >= 0 && now >= at && now - at < LEASE; }
        public boolean valid() {
            return module > 0 && (flags & ~15) == 0 && ((flags & 12) == 0 || (flags & 3) == 3)
                    && ((flags & 4) == 0 || iconCode == 0) && ((flags & 8) == 0 || folderCode == 0);
        }
    }
}
