package io.maga.hyperos.a11yhide

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityHideConfigTest {
    private val defaults = AccessibilityHideConfig.DEFAULT

    @Test fun defaultsAndHelpers() {
        assertEquals(
            AccessibilityHideConfig(
                enabled = false,
                packages = emptySet(),
                hideInstalledThirdParty = true,
                debug = false,
            ),
            defaults,
        )
        assertFalse(defaults.isActive())
        assertEquals("未启用", defaults.summaryText())
    }

    @Test fun validatesAndForbidsProtectedPackages() {
        for (valid in listOf(
            "com.emiratesnbd.android",
            "com.eg.android.AlipayGphone",
            "cn.12306.app",
            "org.a",
            "com.bank_1.app_2",
        )) {
            assertTrue("Expected valid: $valid", AccessibilityHideConfig.isValidPackageToken(valid))
            assertTrue("Expected allowed: $valid", AccessibilityHideConfig.isAllowedPackage(valid))
        }

        for (invalid in listOf(
            null,
            "",
            "   ",
            "singleword",
            ".leading.dot",
            "trailing.dot.",
            "double..dot",
            "com.bank app",
            "com.bank;rm -rf /",
            "com.bank'quote",
            "123.starts.digit",
            "a." + "x".repeat(260),
        )) {
            assertFalse("Expected invalid: $invalid", AccessibilityHideConfig.isValidPackageToken(invalid))
            assertFalse("Expected disallowed: $invalid", AccessibilityHideConfig.isAllowedPackage(invalid))
        }

        assertFalse(AccessibilityHideConfig.isAllowedPackage("io.maga.hyperos"))
        assertFalse(AccessibilityHideConfig.isAllowedPackage("android"))
        assertFalse(AccessibilityHideConfig.isAllowedPackage(" io.maga.hyperos "))
        assertFalse(AccessibilityHideConfig.isAllowedPackage(" android "))
    }

    @Test fun normalizesSortsAndStripsForbiddenPackages() {
        val raw = AccessibilityHideConfig(
            enabled = true,
            packages = setOf(
                "com.zeta.bank",
                " com.alpha.bank ",
                "io.maga.hyperos",
                "android",
                "bad name",
                "",
                "com.emiratesnbd.android",
            ),
            hideInstalledThirdParty = false,
            debug = true,
        )
        val normalized = raw.normalized()
        assertEquals(
            listOf("com.alpha.bank", "com.emiratesnbd.android", "com.zeta.bank"),
            normalized.packages.toList(),
        )
        assertTrue(normalized.isActive())
        assertEquals("已对 3 个应用隐匿", normalized.summaryText())

        // withPackage ignores forbidden tokens and preserves sorted order.
        val toggled = defaults
            .withPackage("com.zeta.bank", true)
            .withPackage("io.maga.hyperos", true)
            .withPackage("android", true)
            .withPackage("com.emiratesnbd.android", true)
        assertEquals(listOf("com.emiratesnbd.android", "com.zeta.bank"), toggled.packages.toList())
        assertEquals(listOf("com.emiratesnbd.android"), toggled.withPackage("com.zeta.bank", false).packages.toList())
    }

    @Test fun summaryTextReflectsEnabledAndSelectionCount() {
        assertEquals("未启用", defaults.summaryText())
        assertEquals(
            "未启用 · 已选 2 个应用",
            defaults.copy(packages = setOf("com.a.bank", "com.b.bank")).summaryText(),
        )
        assertEquals(
            "已启用 · 未选择应用",
            defaults.copy(enabled = true).summaryText(),
        )
        assertEquals(
            "已对 1 个应用隐匿",
            defaults.copy(enabled = true, packages = setOf("com.emiratesnbd.android")).summaryText(),
        )
    }

    @Test fun jsonRoundTripIsDeterministicAndStrict() {
        val cfg = AccessibilityHideConfig(
            enabled = true,
            packages = setOf("com.zeta.app", "com.emiratesnbd.android", "com.alpha.app"),
            hideInstalledThirdParty = false,
            debug = true,
        )
        val json = cfg.toJson()
        val arr = json.getJSONArray("packages")
        assertEquals(listOf("com.alpha.app", "com.emiratesnbd.android", "com.zeta.app"), (0 until arr.length()).map { arr.getString(it) })

        val raw = json.toString()
        assertEquals(cfg.normalized(), AccessibilityHideConfig.decode(raw))
        assertEquals(cfg.normalized(), AccessibilityHideConfig.fromJsonStrict(JSONObject(raw)))
    }

    @Test fun lenientDecodeHandlesInvalidJsonAndStripsForbidden() {
        val wrongEnabled = defaults.toJson().put("enabled", "true").toString()
        val wrongPackages = defaults.toJson().put("packages", "com.a.b").toString()
        val nonStringPkg = defaults.toJson().put("packages", JSONArray().put(123)).toString()
        val wrongHideInstalled = defaults.toJson().put("hideInstalledThirdParty", 1).toString()
        val wrongDebug = defaults.toJson().put("debug", "false").toString()

        for (bad in listOf(null, "", "   ", "{", "{}", "not-json", wrongEnabled, wrongPackages, nonStringPkg, wrongHideInstalled, wrongDebug)) {
            assertEquals(defaults, AccessibilityHideConfig.decode(bad))
        }

        // Lenient decode strips forbidden/invalid entries while preserving valid ones and defaulting optional booleans.
        val minimal = JSONObject()
            .put("enabled", true)
            .put("packages", JSONArray().put("com.emiratesnbd.android").put("android").put("io.maga.hyperos").put("bad pkg"))
            .toString()
        assertEquals(
            AccessibilityHideConfig(
                enabled = true,
                packages = setOf("com.emiratesnbd.android"),
                hideInstalledThirdParty = true,
                debug = false,
            ),
            AccessibilityHideConfig.decode(minimal),
        )
    }

    @Test fun strictFromJsonRejectsMalformedAndForbiddenInputs() {
        val badPairs: List<Pair<String, Any?>> = listOf(
            "enabled" to "true",
            "enabled" to 1,
            "enabled" to JSONObject.NULL,
            "hideInstalledThirdParty" to "true",
            "hideInstalledThirdParty" to 0,
            "debug" to "false",
            "packages" to "com.emiratesnbd.android",
            "packages" to JSONObject.NULL,
            "packages" to JSONArray().put(42),
            "packages" to JSONArray().put(""),
            "packages" to JSONArray().put("   "),
            "packages" to JSONArray().put("bad package"),
            "packages" to JSONArray().put("io.maga.hyperos"),
            "packages" to JSONArray().put("android"),
        )
        for ((key, value) in badPairs) {
            assertThrows("Expected rejection for $key=$value", IllegalArgumentException::class.java) {
                AccessibilityHideConfig.fromJsonStrict(defaults.toJson().put(key, value))
            }
        }
        for (missing in listOf("enabled", "packages", "hideInstalledThirdParty", "debug")) {
            assertThrows("Expected rejection when missing $missing", IllegalArgumentException::class.java) {
                AccessibilityHideConfig.fromJsonStrict(defaults.toJson().apply { remove(missing) })
            }
        }
    }
}
