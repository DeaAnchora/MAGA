package io.maga.hyperos.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Objects;

public final class ConfigBackup {
    public static final String FORMAT = "hyperbar-opt-backup";
    public static final int CURRENT_BACKUP_VERSION = 1;
    public static final int MAX_BACKUP_BYTES = 2 * 1024 * 1024;
    private static final String[] CONFIG_KEYS = {"schemaVersion", "enabled", "autoEnabled",
            "fallbackModeWithoutA11y", "imeRestore", "manualModes", "autoCache",
            "tabletHomeBigSingleIcon", "tabletHomeFolderFreeResize", "tabletHomeHideBigIconTitle",
            "tabletHomeUnifiedCornerEnabled", "tabletHomeCornerRadiusDp", "tabletHomeIconGlassBorder", "tabletHomeIconGlassStyle"};
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("uuuuMMdd-HHmm", Locale.ROOT);
    private static final String TOO_LARGE = "备份文件超过 2 MB";

    private ConfigBackup() {}

    public enum ImportMode { REPLACE, MERGE_KEEP_LOCAL }

    /** Bare configs have no backup metadata: version 0, empty app version, time 0. */
    public record ParsedBackup(ConfigModel config, int backupVersion, String appVersion,
                               long exportedAt, boolean wrappedFormat) {}

    public static String defaultFileName(long nowMillis) {
        return "HyperBarOpt-config-" + FILE_DATE.format(Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault())) + ".json";
    }

    public static String export(ConfigModel config, String appVersion, long nowMillis) {
        try {
            String raw = new JSONObject().put("format", FORMAT)
                    .put("backupVersion", CURRENT_BACKUP_VERSION)
                    .put("appVersion", Objects.requireNonNull(appVersion))
                    .put("exportedAt", nowMillis)
                    .put("config", config.toJsonObject()).toString(2);
            checkSize(raw);
            return raw;
        } catch (JSONException e) {
            throw new IllegalStateException("无法生成配置备份", e);
        }
    }

    public static ParsedBackup parse(String raw) {
        if (raw == null) throw new IllegalArgumentException("备份文件为空");
        checkSize(raw);
        // Accept a UTF-8 BOM, but count it against the byte limit.
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        if (raw.trim().isEmpty()) throw new IllegalArgumentException("备份文件为空");
        JSONObject root;
        try {
            new JsonSyntax(raw).check();
            root = new JSONObject(raw);
        } catch (JSONException e) {
            throw new IllegalArgumentException("备份文件不是有效的 JSON 对象", e);
        }

        boolean wrapped = root.has("format");
        JSONObject config = root;
        int version = 0;
        String appVersion = "";
        long exportedAt = 0;
        if (wrapped) {
            if (!FORMAT.equals(root.opt("format"))) throw new IllegalArgumentException("不是 HyperBarOpt 配置备份格式");
            Object value = root.opt("backupVersion");
            if (!isInteger(value) || ((Number) value).longValue() < 1
                    || ((Number) value).longValue() > CURRENT_BACKUP_VERSION) {
                throw new IllegalArgumentException("备份版本（backupVersion）无效或不受支持");
            }
            version = ((Number) value).intValue();
            config = root.optJSONObject("config");
            if (config == null || config.length() == 0) throw new IllegalArgumentException("备份中的 config 必须是非空 JSON 对象");
            if (root.opt("appVersion") instanceof String source) appVersion = source;
            if (isInteger(root.opt("exportedAt"))) exportedAt = ((Number) root.opt("exportedAt")).longValue();
        } else {
            boolean hasConfigKey = false;
            for (String key : CONFIG_KEYS) hasConfigKey |= root.has(key);
            if (!hasConfigKey) throw new IllegalArgumentException("文件不包含 HyperBarOpt 配置字段");
        }
        validateAppData(config);
        return new ParsedBackup(ConfigModel.fromJsonObject(config), version, appVersion, exportedAt, wrapped);
    }

    // toolboxTheme belongs to the MAGA envelope, not the legacy HyperBar model.
    static io.maga.hyperos.toolbox.ToolboxThemeStore.Config toolboxTheme(JSONObject root) {
        if (!root.has("toolboxTheme")) return null;
        JSONObject section = root.optJSONObject("toolboxTheme");
        if (section == null || !(section.opt("mode") instanceof Integer mode) || mode < 0 || mode > 2
                || !(section.opt("normalSidebar") instanceof Boolean sidebar))
            throw badType("toolboxTheme", "模式 0–2 和布尔型 normalSidebar");
        return new io.maga.hyperos.toolbox.ToolboxThemeStore.Config(mode, sidebar);
    }

    static void checkSyntax(String raw) { new JsonSyntax(raw).check(); }
    private static void checkSize(String raw) {
        if (raw.length() > MAX_BACKUP_BYTES || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES) {
            throw new IllegalArgumentException(TOO_LARGE);
        }
    }

    private static boolean isInteger(Object value) {
        return value instanceof Integer || value instanceof Long;
    }

    private static void validateAppData(JSONObject config) {
        for (String key : new String[]{"tabletHomeUnifiedCornerEnabled", "tabletHomeIconGlassBorder"}) {
            if (config.has(key) && !(config.opt(key) instanceof Boolean)) throw badType(key, "布尔值");
        }
        if (config.has("tabletHomeIconGlassStyle") && !isInteger(config.opt("tabletHomeIconGlassStyle")))
            throw badType("tabletHomeIconGlassStyle", "??");
        if (config.has("tabletHomeCornerRadiusDp") && !isInteger(config.opt("tabletHomeCornerRadiusDp")))
            throw badType("tabletHomeCornerRadiusDp", "整数");
        JSONObject manual = config.optJSONObject("manualModes");
        if (manual == null && config.has("manualModes")) throw badType("manualModes", "JSON 对象");
        if (manual != null) manual.keys().forEachRemaining(pkg -> {
            if (!(manual.opt(pkg) instanceof String)) throw badType("manualModes 中的应用模式", "字符串");
        });

        JSONObject cache = config.optJSONObject("autoCache");
        if (cache == null && config.has("autoCache")) throw badType("autoCache", "JSON 对象");
        if (cache != null) cache.keys().forEachRemaining(pkg -> {
            JSONObject entry = cache.optJSONObject(pkg);
            if (entry == null) throw badType("autoCache 中的应用记录", "JSON 对象");
            if (!(entry.opt("hasBottomTabBar") instanceof Boolean)) throw badType("autoCache.hasBottomTabBar", "布尔值");
            if (entry.has("detectedAt") && !isInteger(entry.opt("detectedAt"))) throw badType("autoCache.detectedAt", "整数时间戳");
            if (entry.has("detail") && !(entry.opt("detail") instanceof String)) throw badType("autoCache.detail", "字符串");
            for (String key : new String[]{"windowAdapted", "navHiddenByApp", "keepDefault"}) {
                if (entry.has(key) && !(entry.opt(key) instanceof Boolean)) throw badType("autoCache." + key, "布尔值");
            }
        });
    }

    private static IllegalArgumentException badType(String field, String expected) {
        return new IllegalArgumentException("配置字段损坏：" + field + " 必须是" + expected);
    }

    public static ConfigModel apply(ConfigModel current, ConfigModel incoming, ImportMode mode) {
        Objects.requireNonNull(incoming);
        return switch (mode) {
            case REPLACE -> incoming;
            case MERGE_KEEP_LOCAL -> {
                var manual = new LinkedHashMap<>(current.manualModes);
                incoming.manualModes.forEach(manual::putIfAbsent);
                var cache = new LinkedHashMap<>(current.autoCache);
                incoming.autoCache.forEach((pkg, entry) -> cache.merge(pkg, entry,
                        (local, imported) -> imported.detectedAt > local.detectedAt ? imported : local));
                yield current.withAppData(manual, cache);
            }
        };
    }

    // Android and desktop org.json accept different non-JSON extensions. Check the grammar
    // first (including trailing content), with a depth limit before calling either parser.
    private static final class JsonSyntax {
        private final String text;
        private int pos;

        JsonSyntax(String text) { this.text = text; }

        void check() {
            space();
            require(peek() == '{');
            value(0);
            space();
            require(pos == text.length());
        }

        private void value(int depth) {
            require(depth <= 64);
            space();
            switch (peek()) {
                case '{', '[' -> {
                    boolean object = take('{');
                    if (!object) pos++;
                    char end = object ? '}' : ']';
                    space();
                    if (take(end)) return;
                    do {
                        space();
                        if (object) {
                            string();
                            space();
                            require(take(':'));
                        }
                        value(depth + 1);
                        space();
                    } while (take(','));
                    require(take(end));
                }
                case '"' -> string();
                case 't' -> literal("true");
                case 'f' -> literal("false");
                case 'n' -> literal("null");
                default -> number();
            }
        }

        private void string() {
            require(take('"'));
            boolean needsLowSurrogate = false;
            while (pos < text.length() && peek() != '"') {
                char c = text.charAt(pos++);
                require(c >= 0x20);
                if (c == '\\') {
                    require(pos < text.length());
                    c = text.charAt(pos++);
                    if (c == 'u') {
                        int unicode = 0;
                        for (int i = 0; i < 4; i++) {
                            char hex = peek();
                            require(digit(hex) || hex >= 'a' && hex <= 'f' || hex >= 'A' && hex <= 'F');
                            unicode = unicode * 16 + Character.digit(hex, 16);
                            pos++;
                        }
                        c = (char) unicode;
                    } else {
                        require("\"\\/bfnrt".indexOf(c) >= 0);
                    }
                }
                require(needsLowSurrogate == Character.isLowSurrogate(c));
                needsLowSurrogate = Character.isHighSurrogate(c);
            }
            require(!needsLowSurrogate && take('"'));
        }

        private void number() {
            take('-');
            if (!take('0')) digits();
            if (take('.')) digits();
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                digits();
            }
        }

        private void digits() {
            require(digit(peek()));
            do { pos++; } while (digit(peek()));
        }

        private static boolean digit(char c) { return c >= '0' && c <= '9'; }
        private void literal(String value) {
            require(text.startsWith(value, pos));
            pos += value.length();
        }
        private void space() {
            while (peek() == ' ' || peek() == '\t' || peek() == '\r' || peek() == '\n') pos++;
        }
        private char peek() { return pos < text.length() ? text.charAt(pos) : '\0'; }
        private boolean take(char c) {
            if (peek() != c) return false;
            pos++;
            return true;
        }
        private static void require(boolean valid) {
            if (!valid) throw new IllegalArgumentException("备份文件不是有效的 JSON 对象，或嵌套层级过深");
        }
    }
}
