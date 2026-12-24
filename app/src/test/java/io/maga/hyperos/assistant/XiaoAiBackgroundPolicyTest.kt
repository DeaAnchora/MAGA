package io.maga.hyperos.assistant

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaoAiBackgroundPolicyTest {
    @Test fun appOpsOutputParsingCoversMiuiAndAospFormats() {
        assertEquals("allow", XiaoAiBackgroundPolicy.parseAppOpMode("MIUIOP(10008): allow"))
        assertEquals("ignore", XiaoAiBackgroundPolicy.parseAppOpMode("MIUIOP(10008): ignore; rejectTime=+3m2s ago"))
        assertEquals("ignore", XiaoAiBackgroundPolicy.parseAppOpMode("RUN_ANY_IN_BACKGROUND: ignore"))
        assertEquals(
            "ignore",
            XiaoAiBackgroundPolicy.parseAppOpMode("RUN_ANY_IN_BACKGROUND: ignore; time=+2026-12-24 12:34:56"),
        )
        assertEquals("allow", XiaoAiBackgroundPolicy.parseAppOpMode("RECORD_AUDIO_HOTWORD: allow"))
        assertEquals("allow", XiaoAiBackgroundPolicy.parseAppOpMode("Uid mode: RUN_ANY_IN_BACKGROUND: allow"))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode("No operations.\nDefault mode: allow"))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode("No operations."))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode(""))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode("   \n  "))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode("Error: No UID for com.foo in user 0"))
        assertEquals("default", XiaoAiBackgroundPolicy.parseAppOpMode("RUN_IN_BACKGROUND: default"))

        // Package mode overrides Uid mode when non-default; Uid mode applies when package mode is default.
        assertEquals(
            "ignore",
            XiaoAiBackgroundPolicy.parseAppOpMode(
                "Uid mode: RUN_ANY_IN_BACKGROUND: allow\nRUN_ANY_IN_BACKGROUND: ignore",
            ),
        )
        assertEquals(
            "ignore",
            XiaoAiBackgroundPolicy.parseAppOpMode(
                "Uid mode: RUN_ANY_IN_BACKGROUND: ignore\nRUN_ANY_IN_BACKGROUND: default; time=+1m ago",
            ),
        )
    }

    @Test fun deviceIdleWhitelistParsingIsExact() {
        val sample = """
            system-excidle,com.android.providers.downloads,10042
            system,com.miui.voiceassist,10123
            user,com.google.android.googlequicksearchbox,10234
            user,com.miui.voiceassistProxy,10235
        """.trimIndent()

        val parsed = XiaoAiBackgroundPolicy.parseDeviceIdleWhitelist(sample)
        assertTrue(PKG_VOICE_ASSIST in parsed)
        assertTrue(PKG_GOOGLE_SEARCH in parsed)
        assertTrue(PKG_VOICE_ASSIST_PROXY in parsed)
        assertFalse(PKG_VOICE_TRIGGER in parsed)
        assertFalse(PKG_MIBRAIN_SPEECH in parsed)

        // Ensure voiceassistProxy never false-matches voiceassist.
        val onlyProxy = "user,com.miui.voiceassistProxy,10235\n"
        assertFalse(XiaoAiBackgroundPolicy.isInDeviceIdleWhitelist(onlyProxy, PKG_VOICE_ASSIST))
        assertTrue(XiaoAiBackgroundPolicy.isInDeviceIdleWhitelist(onlyProxy, PKG_VOICE_ASSIST_PROXY))
    }

    @Test fun standbyBucketIntToNameMapping() {
        assertEquals("active", XiaoAiBackgroundPolicy.standbyBucketIntToName(5))
        assertEquals("active", XiaoAiBackgroundPolicy.standbyBucketIntToName(10))
        assertEquals("working_set", XiaoAiBackgroundPolicy.standbyBucketIntToName(20))
        assertEquals("frequent", XiaoAiBackgroundPolicy.standbyBucketIntToName(30))
        assertEquals("rare", XiaoAiBackgroundPolicy.standbyBucketIntToName(40))
        assertEquals("restricted", XiaoAiBackgroundPolicy.standbyBucketIntToName(45))
        assertEquals("rare", XiaoAiBackgroundPolicy.standbyBucketIntToName(-1))
        assertEquals("active", XiaoAiBackgroundPolicy.standbyBucketIntToName(0, fallback = "active"))

        assertEquals(5, XiaoAiBackgroundPolicy.parseStandbyBucket("5\n"))
        assertEquals(40, XiaoAiBackgroundPolicy.parseStandbyBucket("com.miui.voicetrigger: 40"))
        assertEquals(-1, XiaoAiBackgroundPolicy.parseStandbyBucket("Error: Unknown package"))
    }

    @Test fun protectedAssistantPackageValidationAndRejection() {
        assertEquals(
            PKG_GOOGLE_SEARCH,
            XiaoAiBackgroundPolicy.extractProtectedAssistantPackage(
                "$PKG_GOOGLE_SEARCH/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            ),
        )
        assertEquals(
            "com.example.assist",
            XiaoAiBackgroundPolicy.extractProtectedAssistantPackage("com.example.assist/.CustomVis"),
        )
        assertEquals(
            PKG_GOOGLE_SEARCH,
            XiaoAiBackgroundPolicy.extractProtectedAssistantPackage(PKG_GOOGLE_SEARCH),
        )

        // Explicitly reject XiaoAi packages, Gemini shell app, empty strings, and shell metacharacters.
        for (rejected in listOf(
            null,
            "",
            "   ",
            "$PKG_VOICE_ASSIST/com.xiaomi.voiceassistant.AssistInteractionService",
            PKG_VOICE_ASSIST,
            PKG_VOICE_TRIGGER,
            PKG_VOICE_ASSIST_PROXY,
            PKG_MIBRAIN_SPEECH,
            PKG_GEMINI_SHELL,
            "$PKG_GEMINI_SHELL/.MainActivity",
            "com.evil;rm -rf /",
            "com.evil && id",
            "com.evil$(id)",
            "..",
            ".hidden",
        )) {
            assertNull("Expected rejection for: $rejected", XiaoAiBackgroundPolicy.extractProtectedAssistantPackage(rejected))
        }
    }

    @Test fun snapshotJsonRoundTripPreservesNullSettingsAndAllPackages() {
        val snapshot = XiaoAiBackgroundSnapshot(
            capturedAtMs = 1766578800000L,
            voiceTriggerSettings = VoiceTriggerSettingsState(
                voiceTriggerEnabled = "1",
                globalVoiceTriggerEnabled = null,
                disableVoiceTrigger = null,
            ),
            xiaoAiPackages = listOf(
                PackagePolicyState(
                    packageName = PKG_VOICE_ASSIST,
                    inDeviceIdleWhitelist = true,
                    standbyBucket = 5,
                    runInBackgroundMode = "allow",
                    runAnyInBackgroundMode = "allow",
                    autoStartMode = "allow",
                ),
                PackagePolicyState(
                    packageName = PKG_VOICE_TRIGGER,
                    inDeviceIdleWhitelist = false,
                    standbyBucket = 10,
                    runInBackgroundMode = "allow",
                    runAnyInBackgroundMode = "allow",
                    autoStartMode = "default",
                    hotwordMode = "allow",
                ),
            ),
            protectedAssistantPackage = PKG_GOOGLE_SEARCH,
            protectedAssistantState = PackagePolicyState(
                packageName = PKG_GOOGLE_SEARCH,
                inDeviceIdleWhitelist = false,
                standbyBucket = 20,
                runInBackgroundMode = "allow",
                runAnyInBackgroundMode = "allow",
                autoStartMode = "ignore",
            ),
        )

        val raw = snapshot.toJson().toString()
        val decoded = XiaoAiBackgroundSnapshot.decode(raw)
        assertNotNull(decoded)
        assertEquals(snapshot, decoded)
        assertEquals("1", decoded!!.voiceTriggerSettings.voiceTriggerEnabled)
        assertNull(decoded.voiceTriggerSettings.globalVoiceTriggerEnabled)
        assertNull(decoded.voiceTriggerSettings.disableVoiceTrigger)
        assertEquals("allow", decoded.xiaoAiPackages[1].hotwordMode)
        assertEquals("ignore", decoded.protectedAssistantState!!.autoStartMode)

        // Null/blank/corrupt JSON returns null safely.
        assertNull(XiaoAiBackgroundSnapshot.decode(null))
        assertNull(XiaoAiBackgroundSnapshot.decode(""))
        assertNull(XiaoAiBackgroundSnapshot.decode("{not-json"))
        assertNull(XiaoAiBackgroundSnapshot.decode(JSONObject().put("version", 99).toString()))
    }

    @Test fun applyScriptSafetyInvariantsAndExactCommands() {
        val script = XiaoAiBackgroundPolicy.buildApplyScript(
            installedXiaoAiPackages = listOf(
                PKG_VOICE_ASSIST,
                PKG_VOICE_TRIGGER,
                PKG_VOICE_ASSIST_PROXY,
                PKG_MIBRAIN_SPEECH,
                "com.evil.injected; reboot",
            ),
            protectedAssistantComponentOrPkg = "$PKG_GOOGLE_SEARCH/com.google.android.voiceinteraction.GsaVoiceInteractionService",
        )

        // CRITICAL SAFETY INVARIANTS: never disable/uninstall/hide or touch gesture shortcut keys or bard shell.
        for (forbidden in listOf(
            "pm disable",
            "pm disable-user",
            "pm uninstall",
            "pm hide",
            "long_press_power_key",
            "NavLongPress",
            "NavDoubleClick",
            "long_press_home_key",
            PKG_GEMINI_SHELL,
            "com.evil.injected",
        )) {
            assertFalse("Apply script must NEVER contain '$forbidden'", script.contains(forbidden))
        }

        // Voice trigger settings restricted.
        assertTrue(script.contains("settings put global voice_trigger_enabled 0"))
        assertTrue(script.contains("settings put secure global_voice_trigger_enabled 0"))
        assertTrue(script.contains("settings put secure disable_voicetrigger 1"))

        // Every XiaoAi package restricted & stopped.
        for (pkg in XiaoAiBackgroundPolicy.XIAOAI_PACKAGES) {
            assertTrue(script.contains("dumpsys deviceidle whitelist -$pkg"))
            assertTrue(script.contains("cmd appops set $pkg RUN_IN_BACKGROUND ignore"))
            assertTrue(script.contains("cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore"))
            assertTrue(script.contains("cmd appops set $pkg 10008 ignore"))
            assertTrue(script.contains("am set-standby-bucket $pkg restricted"))
            assertTrue(script.contains("am force-stop $pkg"))
        }
        assertTrue(script.contains("cmd appops set $PKG_VOICE_TRIGGER RECORD_AUDIO_HOTWORD ignore"))

        // Active Google default assistant is protected.
        assertTrue(script.contains("dumpsys deviceidle whitelist +$PKG_GOOGLE_SEARCH"))
        assertTrue(script.contains("cmd appops set $PKG_GOOGLE_SEARCH RUN_IN_BACKGROUND allow"))
        assertTrue(script.contains("cmd appops set $PKG_GOOGLE_SEARCH RUN_ANY_IN_BACKGROUND allow"))
        assertTrue(script.contains("cmd appops set $PKG_GOOGLE_SEARCH 10008 allow"))
        assertTrue(script.contains("am set-standby-bucket $PKG_GOOGLE_SEARCH active"))
        assertTrue(script.contains(XIAOAI_APPLY_DONE_MARKER))

        // XiaoAi itself must NEVER be protected as third-party assistant.
        val xiaoAiAsAssistantScript = XiaoAiBackgroundPolicy.buildApplyScript(
            installedXiaoAiPackages = listOf(PKG_VOICE_ASSIST),
            protectedAssistantComponentOrPkg = "$PKG_VOICE_ASSIST/com.xiaomi.voiceassistant.AssistInteractionService",
        )
        assertFalse(xiaoAiAsAssistantScript.contains("dumpsys deviceidle whitelist +$PKG_VOICE_ASSIST"))
        assertFalse(xiaoAiAsAssistantScript.contains("cmd appops set $PKG_VOICE_ASSIST 10008 allow"))
    }

    @Test fun restoreScriptFromSnapshotAndFallbackSafety() {
        val snapshot = XiaoAiBackgroundSnapshot(
            capturedAtMs = 1000L,
            voiceTriggerSettings = VoiceTriggerSettingsState(
                voiceTriggerEnabled = "1",
                globalVoiceTriggerEnabled = null,
                disableVoiceTrigger = "0",
            ),
            xiaoAiPackages = listOf(
                PackagePolicyState(PKG_VOICE_ASSIST, true, 5, "allow", "allow", "allow"),
                PackagePolicyState(PKG_VOICE_TRIGGER, false, 10, "allow", "allow", "default", "allow"),
                PackagePolicyState(PKG_VOICE_ASSIST_PROXY, false, 40, "default", "default", "default"),
            ),
            protectedAssistantPackage = PKG_GOOGLE_SEARCH,
            protectedAssistantState = PackagePolicyState(PKG_GOOGLE_SEARCH, false, 20, "allow", "allow", "ignore"),
        )

        val restoreScript = XiaoAiBackgroundPolicy.buildRestoreScript(snapshot)
        for (forbidden in listOf(
            "pm disable",
            "pm uninstall",
            "pm hide",
            "long_press_power_key",
            "NavLongPress",
            "NavDoubleClick",
            "long_press_home_key",
        )) {
            assertFalse("Restore script must NEVER contain '$forbidden'", restoreScript.contains(forbidden))
        }
        assertTrue(restoreScript.contains("settings put global voice_trigger_enabled 1"))
        assertTrue(restoreScript.contains("settings delete secure global_voice_trigger_enabled"))
        assertTrue(restoreScript.contains("settings put secure disable_voicetrigger 0"))
        assertTrue(restoreScript.contains("dumpsys deviceidle whitelist +$PKG_VOICE_ASSIST"))
        assertTrue(restoreScript.contains("am set-standby-bucket $PKG_VOICE_ASSIST active"))
        assertTrue(restoreScript.contains("dumpsys deviceidle whitelist -$PKG_VOICE_TRIGGER"))
        assertTrue(restoreScript.contains("cmd appops set $PKG_VOICE_TRIGGER RECORD_AUDIO_HOTWORD allow"))
        assertTrue(restoreScript.contains("am set-standby-bucket $PKG_VOICE_ASSIST_PROXY rare"))
        assertTrue(restoreScript.contains("dumpsys deviceidle whitelist -$PKG_GOOGLE_SEARCH"))
        assertTrue(restoreScript.contains("cmd appops set $PKG_GOOGLE_SEARCH 10008 ignore"))
        assertTrue(restoreScript.contains("am set-standby-bucket $PKG_GOOGLE_SEARCH working_set"))
        assertTrue(restoreScript.contains(XIAOAI_RESTORE_DONE_MARKER))

        // Fallback restore (no snapshot, e.g. restored from backup).
        val fallbackScript = XiaoAiBackgroundPolicy.buildRestoreScript(
            snapshot = null,
            installedXiaoAiPackages = XiaoAiBackgroundPolicy.XIAOAI_PACKAGES,
        )
        assertTrue(fallbackScript.contains("settings put secure disable_voicetrigger 0"))
        assertTrue(fallbackScript.contains("dumpsys deviceidle whitelist +$PKG_VOICE_ASSIST"))
        assertTrue(fallbackScript.contains("am set-standby-bucket $PKG_VOICE_ASSIST active"))
        assertTrue(fallbackScript.contains("am set-standby-bucket $PKG_VOICE_TRIGGER rare"))
        assertTrue(fallbackScript.contains("cmd appops set $PKG_VOICE_TRIGGER RECORD_AUDIO_HOTWORD default"))
        assertTrue(fallbackScript.contains("cmd appops set $PKG_VOICE_ASSIST 10008 default"))
        assertTrue(fallbackScript.contains(XIAOAI_RESTORE_DONE_MARKER))
    }

    @Test fun parseInspectOutputRecognizesBaselineRestrictedAndNoRoot() {
        val baselineOutput = """
            ===UID===
            0
            ===SETTINGS===
            global/voice_trigger_enabled=1
            secure/global_voice_trigger_enabled=null
            secure/disable_voicetrigger=0
            ===WHITELIST===
            system,com.miui.voiceassist,10123
            ===PS===
            512000 com.miui.voiceassist
            204800 com.miui.voiceassist:core
            266240 com.miui.voicetrigger
            102400 com.google.android.googlequicksearchbox
            ===PACKAGES===
            ---PKG:com.miui.voiceassist---
            BUCKET:5
            OP_RUN_IN_BG_BEGIN
            RUN_IN_BACKGROUND: allow
            OP_RUN_ANY_BG_BEGIN
            RUN_ANY_IN_BACKGROUND: allow
            OP_AUTOSTART_BEGIN
            MIUIOP(10008): allow
            ---ENDPKG---
            ---PKG:com.miui.voicetrigger---
            BUCKET:10
            OP_RUN_IN_BG_BEGIN
            RUN_IN_BACKGROUND: allow
            OP_RUN_ANY_BG_BEGIN
            RUN_ANY_IN_BACKGROUND: allow
            OP_AUTOSTART_BEGIN
            MIUIOP(10008): default
            OP_HOTWORD_BEGIN
            RECORD_AUDIO_HOTWORD: allow
            ---ENDPKG---
            ---PKG:com.google.android.googlequicksearchbox---
            BUCKET:20
            OP_RUN_IN_BG_BEGIN
            RUN_IN_BACKGROUND: allow
            OP_RUN_ANY_BG_BEGIN
            RUN_ANY_IN_BACKGROUND: allow
            OP_AUTOSTART_BEGIN
            MIUIOP(10008): ignore
            ---ENDPKG---
        """.trimIndent()

        val baseline = XiaoAiBackgroundPolicy.parseInspectOutput(
            output = baselineOutput,
            protectedAssistantComponentOrPkg = "$PKG_GOOGLE_SEARCH/com.google.android.voiceinteraction.GsaVoiceInteractionService",
            hasSnapshot = false,
        )
        assertTrue(baseline.hasRoot)
        assertEquals(3, baseline.runningProcesses.processCount)
        assertEquals(960, baseline.runningProcesses.totalRssMb)
        assertFalse(baseline.voiceTriggersDisabled)
        assertFalse(baseline.voiceAssistRestricted)
        assertFalse(baseline.protectedAssistantGuarded)
        assertTrue(baseline.needsRecalibration)
        assertNull(baseline.voiceTriggerSettings.globalVoiceTriggerEnabled)

        val snap = baseline.toSnapshot(12345L)
        assertEquals(2, snap.xiaoAiPackages.size)
        assertEquals(PKG_GOOGLE_SEARCH, snap.protectedAssistantPackage)
        assertEquals("ignore", snap.protectedAssistantState!!.autoStartMode)

        val restrictedOutput = """
            ===UID===
            0
            ===SETTINGS===
            global/voice_trigger_enabled=0
            secure/global_voice_trigger_enabled=0
            secure/disable_voicetrigger=1
            ===WHITELIST===
            user,com.google.android.googlequicksearchbox,10234
            ===PS===
            102400 com.google.android.googlequicksearchbox
            ===PACKAGES===
            ---PKG:com.miui.voiceassist---
            BUCKET:45
            OP_RUN_IN_BG_BEGIN
            RUN_IN_BACKGROUND: ignore
            OP_RUN_ANY_BG_BEGIN
            RUN_ANY_IN_BACKGROUND: ignore
            OP_AUTOSTART_BEGIN
            MIUIOP(10008): ignore
            ---ENDPKG---
            ---PKG:com.google.android.googlequicksearchbox---
            BUCKET:10
            OP_RUN_IN_BG_BEGIN
            RUN_IN_BACKGROUND: allow
            OP_RUN_ANY_BG_BEGIN
            RUN_ANY_IN_BACKGROUND: allow
            OP_AUTOSTART_BEGIN
            MIUIOP(10008): allow
            ---ENDPKG---
        """.trimIndent()

        val restricted = XiaoAiBackgroundPolicy.parseInspectOutput(
            output = restrictedOutput,
            protectedAssistantComponentOrPkg = PKG_GOOGLE_SEARCH,
            hasSnapshot = true,
        )
        assertTrue(restricted.hasRoot)
        assertTrue(restricted.hasSnapshot)
        assertEquals(0, restricted.runningProcesses.processCount)
        assertEquals(0, restricted.runningProcesses.totalRssMb)
        assertTrue(restricted.voiceTriggersDisabled)
        assertTrue(restricted.voiceAssistRestricted)
        assertTrue(restricted.xiaoAiFullyRestricted)
        assertTrue(restricted.protectedAssistantGuarded)
        assertFalse(restricted.needsRecalibration)

        val noRoot = XiaoAiBackgroundPolicy.parseInspectOutput(
            output = "===UID===\n2000\n",
            protectedAssistantComponentOrPkg = PKG_GOOGLE_SEARCH,
        )
        assertFalse(noRoot.hasRoot)
        assertFalse(noRoot.needsRecalibration)
    }
}
