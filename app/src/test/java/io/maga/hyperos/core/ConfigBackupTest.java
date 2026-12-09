package io.maga.hyperos.core;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Map;

import static io.maga.hyperos.core.ConfigBackup.ImportMode.MERGE_KEEP_LOCAL;
import static io.maga.hyperos.core.ConfigBackup.ImportMode.REPLACE;
import static io.maga.hyperos.core.ConfigModel.Mode;
import static org.junit.Assert.*;

public class ConfigBackupTest {
    private static final long NOW = 1796559000000L;
    private static final String APP_VERSION = "1.1.3";

    @Test public void wrappedRoundTripPreservesCompleteConfigAndMetadata() throws Exception {
        String detail = "底部栏：\"发现\" / '推荐'\n第二行\\路径 🚀";
        var original = ConfigModel.defaults().controls(false, false, Mode.HIDE_BAR, false)
                .withMode("example.one", Mode.NORMAL).withMode("example.two", Mode.TRANSPARENT_BG)
                .withCache("example.one", new ConfigModel.AutoCacheEntry(false, NOW, detail, Boolean.FALSE, Boolean.TRUE, true))
                .withCache("example.two", new ConfigModel.AutoCacheEntry(true, 101, "传统记录"))
                .withCache("example.three", new ConfigModel.AutoCacheEntry(true, 102, "已适配", Boolean.TRUE, Boolean.FALSE));

        String raw = ConfigBackup.export(original, APP_VERSION, NOW);
        assertTrue(raw.startsWith("{\n  "));
        assertTrue(raw.contains("\n  \"config\": {\n    "));
        assertEquals(ConfigBackup.FORMAT, new JSONObject(raw).getString("format"));
        var parsed = ConfigBackup.parse(raw);
        assertTrue(parsed.wrappedFormat());
        assertEquals(ConfigBackup.CURRENT_BACKUP_VERSION, parsed.backupVersion());
        assertEquals(APP_VERSION, parsed.appVersion());
        assertEquals(NOW, parsed.exportedAt());
        assertEquals(original.toJson(), parsed.config().toJson());
        assertEquals(detail, parsed.config().autoCache.get("example.one").detail);
        assertNull(parsed.config().autoCache.get("example.two").windowAdapted);
    }

    @Test public void bareConfigIsAcceptedAndKeepsSchemaTwoFallback() {
        var original = ConfigModel.defaults().controls(true, false, Mode.TRANSPARENT_BG, true)
                .withMode("example", Mode.HIDE_BAR);
        var parsed = ConfigBackup.parse("\uFEFF \n" + original.toJson() + "\r\n");
        assertFalse(parsed.wrappedFormat());
        assertEquals(0, parsed.backupVersion());
        assertEquals("", parsed.appVersion());
        assertEquals(0, parsed.exportedAt());
        assertEquals(original.toJson(), parsed.config().toJson());
        assertFalse(ConfigBackup.parse("{\"enabled\":false}").config().enabled);
    }

    @Test public void rejectsNullAndWhitespace() {
        for (String raw : new String[]{null, "", " \t\r\n", "\uFEFF\n"}) rejects(raw, "为空");
    }

    @Test public void rejectsInvalidJsonAndNonObjects() {
        for (String raw : new String[]{"{", "[]", "null", "true", "\"test\"", "{\"enabled\":true}{}",
                "{\"enabled\":true} not JSON", "{enabled:true}", "{'enabled':true}", "{\"enabled\":true,}",
                "{\"enabled\"=true}", "{\"enabled\":01}", "{\"enabled\":1.}", "{\"enabled\":/*comment*/true}",
                "{\"manualModes\":{\"pkg\":\"\\x\"}}", "{\"manualModes\":{\"pkg\":\"\\uD800\"}}"}) {
            rejects(raw, "JSON");
        }
    }

    @Test public void rejectsExcessiveNesting() {
        rejects("{\"enabled\":" + "[".repeat(80) + "0" + "]".repeat(80) + "}", "层级");
    }

    @Test public void rejectsUnrelatedBareJson() {
        rejects("{}", "不包含");
        rejects("{\"foo\":\"bar\"}", "不包含");
    }

    @Test public void refusesWrongFormatEvenWhenCoreKeysExist() {
        rejects("{\"format\":\"other\",\"enabled\":true}", "格式");
        rejects("{\"format\":null,\"enabled\":true}", "格式");
    }

    @Test public void rejectsUnsupportedOrNonIntegerBackupVersion() {
        for (String version : new String[]{"null", "-1", "0", "2", "1.0", "1.5", "1e0", "\"1\"", "true", "9223372036854775808"}) {
            rejects(wrapped(version, "{\"enabled\":true}"), "版本");
        }
        rejects("{\"format\":\"hyperbar-opt-backup\",\"config\":{\"enabled\":true}}", "版本");
    }

    @Test public void rejectsEmptyMissingOrNonObjectWrappedConfig() {
        for (String config : new String[]{"{}", "null", "[]", "\"{}\""}) rejects(wrapped("1", config), "config");
        rejects("{\"format\":\"hyperbar-opt-backup\",\"backupVersion\":1}", "config");
    }

    @Test public void rejectsDamagedManualAndCacheTypesInBothFormats() {
        for (String damaged : new String[]{"null", "[]", "true", "\"{}\""}) {
            rejectsBareAndWrapped("{\"manualModes\":" + damaged + "}", "manualModes");
            rejectsBareAndWrapped("{\"autoCache\":" + damaged + "}", "autoCache");
        }
        rejectsBareAndWrapped("{\"manualModes\":{\"pkg\":true}}", "manualModes");
        rejectsBareAndWrapped("{\"autoCache\":{\"pkg\":[]}}", "autoCache");
        rejectsBareAndWrapped("{\"autoCache\":{\"pkg\":{}}}", "hasBottomTabBar");
        rejectsBareAndWrapped("{\"autoCache\":{\"pkg\":{\"hasBottomTabBar\":\"true\"}}}", "hasBottomTabBar");
        for (String[] field : new String[][]{{"detectedAt", "1.2"}, {"detail", "[]"},
                {"windowAdapted", "\"true\""}, {"navHiddenByApp", "null"}, {"keepDefault", "1"}}) {
            rejectsBareAndWrapped("{\"autoCache\":{\"pkg\":{\"hasBottomTabBar\":true,\"" + field[0] + "\":"
                    + field[1] + "}}}", field[0]);
        }
    }

    @Test public void sizeLimitCountsUtf8BytesAndAcceptsExactLimit() {
        String config = "{\"enabled\":true,\"other\":\"\"}";
        int padding = ConfigBackup.MAX_BACKUP_BYTES - config.length();
        String exact = config.substring(0, config.length() - 2) + "中".repeat(padding / 3)
                + "a".repeat(padding % 3) + "\"}";
        assertTrue(ConfigBackup.parse(exact).config().enabled);
        rejects(exact + " ", "超过 2 MB");
        rejects(" ".repeat(ConfigBackup.MAX_BACKUP_BYTES + 1), "超过 2 MB");
    }

    @Test public void replaceTakesAllIncomingControlsAndApplicationData() {
        var local = ConfigModel.defaults().withMode("local", Mode.NORMAL).withCache("local", entry(500, "local"));
        var incoming = ConfigModel.defaults().controls(false, false, Mode.HIDE_BAR, false)
                .withMode("imported", Mode.TRANSPARENT_BG).withCache("imported", entry(20, "imported"));
        var result = ConfigBackup.apply(local, incoming, REPLACE);
        assertEquals(incoming.toJson(), result.toJson());
        assertFalse(result.manualModes.containsKey("local"));
        assertFalse(result.autoCache.containsKey("local"));
    }

    @Test public void mergeKeepsLocalControlsAndManualButUnionsCacheByNewestTime() {
        var local = ConfigModel.defaults().controls(false, true, Mode.TRANSPARENT_BG, false)
                .withMode("both", Mode.NORMAL).withMode("local", Mode.HIDE_BAR)
                .withCache("local", entry(20, "local only"))
                .withCache("localNewer", entry(21, "local newer"))
                .withCache("incomingNewer", entry(10, "outdated local"))
                .withCache("tie", entry(17, "local tie"));
        var incoming = ConfigModel.defaults().controls(true, false, Mode.HIDE_BAR, true)
                .withMode("both", Mode.TRANSPARENT_BG).withMode("imported", Mode.NORMAL)
                .withCache("imported", entry(1, "imported only"))
                .withCache("localNewer", entry(12, "outdated import"))
                .withCache("incomingNewer", entry(22, "import newer"))
                .withCache("tie", entry(17, "import tie"));
        var result = ConfigBackup.apply(local, incoming, MERGE_KEEP_LOCAL);
        assertFalse(result.enabled);
        assertTrue(result.autoEnabled);
        assertFalse(result.imeRestore);
        assertEquals(Mode.TRANSPARENT_BG, result.fallbackModeWithoutA11y);
        assertEquals(Map.of("both", Mode.NORMAL, "local", Mode.HIDE_BAR, "imported", Mode.NORMAL), result.manualModes);
        assertEquals(Map.of("local", local.autoCache.get("local"), "localNewer", local.autoCache.get("localNewer"),
                "incomingNewer", incoming.autoCache.get("incomingNewer"), "tie", local.autoCache.get("tie"),
                "imported", incoming.autoCache.get("imported")), result.autoCache);
        assertFalse(local.manualModes.containsKey("imported"));
        assertFalse(incoming.autoCache.containsKey("local"));
    }

    @Test public void migratesSchemaOneAndNormalizesModesAndSparseCache() {
        String raw = """
                {"schemaVersion":1,"enabled":false,"fallbackModeWithoutA11y":"TRANSPARENT_BG",
                 "manualModes":{"example":"HIDE_BAR","auto":"AUTO","unknown":"UNKNOWN"},
                 "autoCache":{"example":{"hasBottomTabBar":true}}}
                """;
        for (String variant : new String[]{raw, wrapped("1", raw)}) {
            var config = ConfigBackup.parse(variant).config();
            assertEquals(2, config.schemaVersion);
            assertFalse(config.enabled);
            assertEquals(Mode.NORMAL, config.fallbackModeWithoutA11y);
            assertEquals(Map.of("example", Mode.HIDE_BAR), config.manualModes);
            assertTrue(config.autoCache.get("example").hasBottomTabBar);
            assertEquals(0, config.autoCache.get("example").detectedAt);
        }
    }

    @Test public void suggestedFileNameUsesSortableTimestampAndJsonExtension() {
        assertTrue(ConfigBackup.defaultFileName(NOW).matches("HyperBarOpt-config-\\d{8}-\\d{4}\\.json"));
    }

    private static ConfigModel.AutoCacheEntry entry(long time, String detail) {
        return new ConfigModel.AutoCacheEntry(false, time, detail);
    }

    private static String wrapped(String version, String config) {
        return "{\"format\":\"hyperbar-opt-backup\",\"backupVersion\":" + version + ",\"config\":" + config + "}";
    }

    private static void rejectsBareAndWrapped(String config, String message) {
        rejects(config, message);
        rejects(wrapped("1", config), message);
    }

    private static void rejects(String raw, String message) {
        var error = assertThrows(IllegalArgumentException.class, () -> ConfigBackup.parse(raw));
        assertTrue(error.getMessage(), error.getMessage().contains(message));
    }
}
