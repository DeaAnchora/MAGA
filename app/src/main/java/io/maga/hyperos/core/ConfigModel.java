package io.maga.hyperos.core;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class ConfigModel {
    @Override public boolean equals(Object other) {
        return other instanceof ConfigModel m
                && java.util.Objects.equals(schemaVersion, m.schemaVersion)
                && java.util.Objects.equals(tabletHomeBigSingleIcon, m.tabletHomeBigSingleIcon)
                && java.util.Objects.equals(tabletHomeFolderFreeResize, m.tabletHomeFolderFreeResize)
                && java.util.Objects.equals(tabletHomeHideBigIconTitle, m.tabletHomeHideBigIconTitle)
                && java.util.Objects.equals(tabletHomeUnifiedCornerEnabled, m.tabletHomeUnifiedCornerEnabled)
                && java.util.Objects.equals(tabletHomeCornerRadiusDp, m.tabletHomeCornerRadiusDp)
                && java.util.Objects.equals(tabletHomeIconGlassBorder, m.tabletHomeIconGlassBorder)
                && java.util.Objects.equals(tabletHomeIconGlassStyle, m.tabletHomeIconGlassStyle)
                && java.util.Objects.equals(enabled, m.enabled)
                && java.util.Objects.equals(autoEnabled, m.autoEnabled)
                && java.util.Objects.equals(imeRestore, m.imeRestore)
                && java.util.Objects.equals(fallbackModeWithoutA11y, m.fallbackModeWithoutA11y)
                && java.util.Objects.equals(manualModes, m.manualModes)
                && java.util.Objects.equals(autoCache, m.autoCache);
    }
    @Override public int hashCode() {
        return java.util.Objects.hash(schemaVersion, tabletHomeBigSingleIcon, tabletHomeFolderFreeResize,
                tabletHomeHideBigIconTitle, tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp,
                tabletHomeIconGlassBorder, tabletHomeIconGlassStyle, enabled,
                autoEnabled, imeRestore, fallbackModeWithoutA11y,
                manualModes, autoCache);
    }

    public static final int SCHEMA_VERSION = 2;

    public enum Mode {
        AUTO("自动识别"), HIDE_BAR("隐藏小白条"), TRANSPARENT_BG("隐藏白条背景"), NORMAL("保持正常");
        public final String label;
        Mode(String label) { this.label = label; }
        public static Mode parse(String value, Mode fallback) {
            try { return valueOf(value); } catch (RuntimeException e) { return fallback; }
        }
        public Mode next() { return values()[(ordinal() + 1) % values().length]; }
    }

    public static final class AutoCacheEntry {
        @Override public boolean equals(Object other) {
            return other instanceof AutoCacheEntry m
                    && java.util.Objects.equals(hasBottomTabBar, m.hasBottomTabBar)
                    && java.util.Objects.equals(keepDefault, m.keepDefault)
                    && java.util.Objects.equals(detectedAt, m.detectedAt)
                    && java.util.Objects.equals(detail, m.detail)
                    && java.util.Objects.equals(windowAdapted, m.windowAdapted)
                    && java.util.Objects.equals(navHiddenByApp, m.navHiddenByApp);
        }
        @Override public int hashCode() {
            return java.util.Objects.hash(hasBottomTabBar, keepDefault, detectedAt,
                    detail, windowAdapted, navHiddenByApp);
        }

        public final boolean hasBottomTabBar;
        public final boolean keepDefault;
        public final long detectedAt;
        public final String detail;
        public final Boolean windowAdapted, navHiddenByApp;
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail) {
            this(hasBottomTabBar, detectedAt, detail, null, null);
        }
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail,
                              Boolean windowAdapted, Boolean navHiddenByApp) {
            this(hasBottomTabBar, detectedAt, detail, windowAdapted, navHiddenByApp, false);
        }
        public AutoCacheEntry(boolean hasBottomTabBar, long detectedAt, String detail,
                              Boolean windowAdapted, Boolean navHiddenByApp, boolean keepDefault) {
            this.hasBottomTabBar = hasBottomTabBar;
            this.keepDefault = keepDefault;
            this.detectedAt = detectedAt;
            this.detail = detail == null ? "" : detail;
            this.windowAdapted = windowAdapted;
            this.navHiddenByApp = navHiddenByApp;
        }
    }

    public final int schemaVersion;
    public final boolean tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle;
    public final boolean tabletHomeUnifiedCornerEnabled, tabletHomeIconGlassBorder;
    public static final int ICON_GLASS_STYLE_FROSTED = 1, ICON_GLASS_STYLE_FOLDER_FRAME = 2, ICON_GLASS_STYLE_CRISP_RIM = 3;
    public final int tabletHomeCornerRadiusDp, tabletHomeIconGlassStyle;
    public final boolean enabled, autoEnabled, imeRestore;
    public final Mode fallbackModeWithoutA11y;
    public final Map<String, Mode> manualModes;
    public final Map<String, AutoCacheEntry> autoCache;

    private ConfigModel(boolean big, boolean resize, boolean hideTitle, boolean unified, int radius, boolean glass, int style,
                        int schemaVersion, boolean enabled, boolean autoEnabled, Mode fallback, boolean imeRestore,
                        Map<String, Mode> manual, Map<String, AutoCacheEntry> cache) {
        this.schemaVersion = schemaVersion;
        tabletHomeBigSingleIcon = big;
        tabletHomeFolderFreeResize = resize;
        tabletHomeHideBigIconTitle = hideTitle;
        tabletHomeUnifiedCornerEnabled = unified;
        tabletHomeCornerRadiusDp = Math.max(10, Math.min(36, radius));
        tabletHomeIconGlassBorder = glass;
        tabletHomeIconGlassStyle = style >= 1 && style <= 3 ? style : ICON_GLASS_STYLE_FROSTED;
        this.enabled = enabled;
        this.autoEnabled = autoEnabled;
        this.imeRestore = imeRestore;
        this.fallbackModeWithoutA11y = fallback == null || fallback == Mode.AUTO ? Mode.NORMAL : fallback;
        Map<String, Mode> cleaned = new LinkedHashMap<>();
        manual.forEach((pkg, mode) -> { if (pkg != null && !pkg.isEmpty() && mode != null && mode != Mode.AUTO) cleaned.put(pkg, mode); });
        this.manualModes = Collections.unmodifiableMap(cleaned);
        this.autoCache = Collections.unmodifiableMap(new LinkedHashMap<>(cache));
    }

    public static ConfigModel defaults() {
        return new ConfigModel(false, false, false, false, 24, false, ICON_GLASS_STYLE_FROSTED, SCHEMA_VERSION, true, true, Mode.NORMAL, true, Collections.emptyMap(), Collections.emptyMap());
    }

    public Mode configuredMode(String pkg) { return manualModes.getOrDefault(pkg, Mode.AUTO); }
    public ConfigModel tabletHome(boolean big, boolean resize, boolean hideTitle) {
        return tabletHome(big, resize, hideTitle, tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder);
    }
    public ConfigModel tabletHome(boolean big, boolean resize, boolean hideTitle, boolean unified, int radius, boolean glass) {
        return tabletHome(big, resize, hideTitle, unified, radius, glass, tabletHomeIconGlassStyle);
    }
    public ConfigModel tabletHome(boolean big, boolean resize, boolean hideTitle, boolean unified, int radius, boolean glass, int style) {
        return new ConfigModel(big, resize, hideTitle, unified, radius, glass, style, schemaVersion, enabled, autoEnabled,
                fallbackModeWithoutA11y, imeRestore, manualModes, autoCache);
    }

    public ConfigModel controls(boolean enabled, boolean autoEnabled, Mode fallback, boolean imeRestore) {
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallback, imeRestore, manualModes, autoCache);
    }
    public ConfigModel withMode(String pkg, Mode mode) {
        Map<String, Mode> next = new LinkedHashMap<>(manualModes);
        if (mode == Mode.AUTO) next.remove(pkg); else next.put(pkg, mode);
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, next, autoCache);
    }
    public ConfigModel withCache(String pkg, AutoCacheEntry entry) {
        Map<String, AutoCacheEntry> next = new LinkedHashMap<>(autoCache);
        next.put(pkg, entry);
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, next);
    }
    public ConfigModel withoutCache(String pkg) {
        if (!autoCache.containsKey(pkg)) return this;
        Map<String, AutoCacheEntry> next = new LinkedHashMap<>(autoCache);
        next.remove(pkg);
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, next);
    }
    public ConfigModel clearCache() {
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manualModes, Collections.emptyMap());
    }

    ConfigModel withAppData(Map<String, Mode> manual, Map<String, AutoCacheEntry> cache) {
        return new ConfigModel(tabletHomeBigSingleIcon, tabletHomeFolderFreeResize, tabletHomeHideBigIconTitle,
                tabletHomeUnifiedCornerEnabled, tabletHomeCornerRadiusDp, tabletHomeIconGlassBorder, tabletHomeIconGlassStyle,
                schemaVersion, enabled, autoEnabled, fallbackModeWithoutA11y, imeRestore, manual, cache);
    }

    static boolean needsSchemaMigration(String input) {
        if (input == null || input.isEmpty()) return false;
        try { return new JSONObject(input).optInt("schemaVersion", 1) < SCHEMA_VERSION; }
        catch (JSONException e) { return false; }
    }

    public static ConfigModel fromJson(String input) {
        if (input == null || input.isEmpty()) return defaults();
        try {
            return fromJsonObject(new JSONObject(input));
        } catch (JSONException e) { return defaults(); }
    }

    static ConfigModel fromJsonObject(JSONObject json) {
        Map<String, Mode> manual = new LinkedHashMap<>();
        JSONObject m = json.optJSONObject("manualModes");
        if (m != null) for (Iterator<String> it = m.keys(); it.hasNext();) {
            String pkg = it.next();
            Mode mode = Mode.parse(m.optString(pkg), Mode.AUTO);
            if (mode != Mode.AUTO) manual.put(pkg, mode);
        }
        Map<String, AutoCacheEntry> cache = new LinkedHashMap<>();
        JSONObject a = json.optJSONObject("autoCache");
        if (a != null) for (Iterator<String> it = a.keys(); it.hasNext();) {
            String pkg = it.next();
            JSONObject entry = a.optJSONObject(pkg);
            if (entry != null && entry.opt("hasBottomTabBar") instanceof Boolean) {
                cache.put(pkg, new AutoCacheEntry(entry.optBoolean("hasBottomTabBar"),
                        entry.optLong("detectedAt", 0), entry.optString("detail", ""),
                        optionalBoolean(entry, "windowAdapted"), optionalBoolean(entry, "navHiddenByApp"),
                        Boolean.TRUE.equals(optionalBoolean(entry, "keepDefault"))));
            }
        }
        int parsedSchema = json.optInt("schemaVersion", 1);
        Mode fallback = parsedSchema < SCHEMA_VERSION ? Mode.NORMAL
                : Mode.parse(json.optString("fallbackModeWithoutA11y"), Mode.NORMAL);
        return new ConfigModel(Boolean.TRUE.equals(json.opt("tabletHomeBigSingleIcon")),
                Boolean.TRUE.equals(json.opt("tabletHomeFolderFreeResize")),
                Boolean.TRUE.equals(json.opt("tabletHomeHideBigIconTitle")),
                Boolean.TRUE.equals(json.opt("tabletHomeUnifiedCornerEnabled")),
                json.optInt("tabletHomeCornerRadiusDp", 24),
                Boolean.TRUE.equals(json.opt("tabletHomeIconGlassBorder")),
                json.opt("tabletHomeIconGlassStyle") instanceof Integer style ? style : ICON_GLASS_STYLE_FROSTED,
                Math.max(parsedSchema, SCHEMA_VERSION), json.optBoolean("enabled", true),
                json.optBoolean("autoEnabled", true), fallback, json.optBoolean("imeRestore", true), manual, cache);
    }

    private static Boolean optionalBoolean(JSONObject json, String key) {
        return json.opt(key) instanceof Boolean value ? value : null;
    }

    public String toJson() {
        try { return toJsonObject().toString(); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }

    JSONObject toJsonObject() throws JSONException {
        JSONObject m = new JSONObject(), a = new JSONObject();
        for (Map.Entry<String, Mode> e : manualModes.entrySet()) m.put(e.getKey(), e.getValue().name());
        for (Map.Entry<String, AutoCacheEntry> e : autoCache.entrySet()) {
            AutoCacheEntry v = e.getValue();
            JSONObject entry = new JSONObject().put("hasBottomTabBar", v.hasBottomTabBar)
                    .put("detectedAt", v.detectedAt).put("detail", v.detail);
            if (v.windowAdapted != null) entry.put("windowAdapted", v.windowAdapted);
            if (v.navHiddenByApp != null) entry.put("navHiddenByApp", v.navHiddenByApp);
            if (v.keepDefault) entry.put("keepDefault", true);
            a.put(e.getKey(), entry);
        }
        return new JSONObject().put("schemaVersion", schemaVersion).put("enabled", enabled).put("autoEnabled", autoEnabled)
                .put("fallbackModeWithoutA11y", fallbackModeWithoutA11y.name()).put("imeRestore", imeRestore)
                .put("tabletHomeUnifiedCornerEnabled", tabletHomeUnifiedCornerEnabled)
                .put("tabletHomeCornerRadiusDp", tabletHomeCornerRadiusDp)
                .put("tabletHomeIconGlassStyle", tabletHomeIconGlassStyle)
                .put("tabletHomeIconGlassBorder", tabletHomeIconGlassBorder)
                .put("tabletHomeBigSingleIcon", tabletHomeBigSingleIcon)
                .put("tabletHomeFolderFreeResize", tabletHomeFolderFreeResize)
                .put("tabletHomeHideBigIconTitle", tabletHomeHideBigIconTitle)
                .put("manualModes", m).put("autoCache", a);
    }
}
