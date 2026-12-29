package io.maga.hyperos.a11yhide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityHidePolicyTest {
    @Test fun maskClientStateClearsA11yBitsAndPreservesVisualPreferences() {
        val preserved = AccessibilityHidePolicy.STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED or
            (1 shl 15)
        val hiddenBits = AccessibilityHidePolicy.STATE_FLAG_ACCESSIBILITY_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_TOUCH_EXPLORATION_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_DISPATCH_DOUBLE_TAP or
            AccessibilityHidePolicy.STATE_FLAG_REQUEST_MULTI_FINGER_GESTURES or
            (0x7F shl 5)

        assertEquals(0x0FFB, hiddenBits)
        assertEquals(preserved, AccessibilityHidePolicy.maskClientState(preserved or hiddenBits))
        assertEquals(0, AccessibilityHidePolicy.maskClientState(hiddenBits))
        assertEquals(preserved, AccessibilityHidePolicy.maskClientState(preserved))
        assertEquals(0, AccessibilityHidePolicy.maskClientState(0))

        // Every bit in 0, 1, 3..11 triggers hasHiddenStateFlags; bit 2 and bit 12 do not.
        assertFalse(AccessibilityHidePolicy.hasHiddenStateFlags(0))
        assertFalse(AccessibilityHidePolicy.hasHiddenStateFlags(AccessibilityHidePolicy.STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED))
        assertFalse(AccessibilityHidePolicy.hasHiddenStateFlags(AccessibilityHidePolicy.STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED))
        assertFalse(AccessibilityHidePolicy.hasHiddenStateFlags(preserved))
        for (bit in listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11)) {
            assertTrue("Bit $bit should be masked", AccessibilityHidePolicy.hasHiddenStateFlags(1 shl bit))
            assertEquals("Bit $bit should be cleared", 0, AccessibilityHidePolicy.maskClientState(1 shl bit))
        }
    }

    @Test fun maskAddClientResultMasksUpperStateAndZeroesRelevantEvents() {
        val clientState = AccessibilityHidePolicy.STATE_FLAG_ACCESSIBILITY_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_TOUCH_EXPLORATION_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED or
            (1 shl 6)
        val relevantEvents = 0x7FFFFFFF
        val raw = (clientState.toLong() shl 32) or (relevantEvents.toLong() and 0xFFFFFFFFL)

        val masked = AccessibilityHidePolicy.maskAddClientResult(raw)
        val outState = (masked ushr 32).toInt()
        val outEvents = (masked and 0xFFFFFFFFL).toInt()

        assertEquals(
            AccessibilityHidePolicy.STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED or
                AccessibilityHidePolicy.STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED,
            outState,
        )
        assertEquals(0, outEvents)

        // Handles high bit (bit 31) set in clientState and all-ones relevantEventTypes (-1).
        val negativeState = (1 shl 31) or AccessibilityHidePolicy.STATE_FLAG_ACCESSIBILITY_ENABLED
        val rawNeg = (negativeState.toLong() shl 32) or 0xFFFFFFFFL
        val maskedNeg = AccessibilityHidePolicy.maskAddClientResult(rawNeg)
        assertEquals(1 shl 31, (maskedNeg ushr 32).toInt())
        assertEquals(0, (maskedNeg and 0xFFFFFFFFL).toInt())
    }

    @Test fun needsAddClientMaskDetectsHiddenStateAndNonZeroEventsOnly() {
        // Zero and already-masked results with only preserved bits (bit 2, bit 12, bit 15, bit 31) need no masking.
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(0L))
        val preservedState = AccessibilityHidePolicy.STATE_FLAG_HIGH_TEXT_CONTRAST_ENABLED or
            AccessibilityHidePolicy.STATE_FLAG_AUDIO_DESCRIPTION_BY_DEFAULT_ENABLED or
            (1 shl 15)
        val preservedOnly = preservedState.toLong() shl 32
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(preservedOnly))

        val signBitOnly = (1 shl 31).toLong() shl 32
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(signBitOnly))
        val signAndPreserved = ((1 shl 31) or preservedState).toLong() shl 32
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(signAndPreserved))

        // Every hidden upper state bit (0, 1, 3..11) triggers masking even when low event bits are zero.
        for (bit in listOf(0, 1, 3, 4, 5, 6, 7, 8, 9, 10, 11)) {
            val raw = (1 shl bit).toLong() shl 32
            assertTrue("Upper bit $bit should require masking", AccessibilityHidePolicy.needsAddClientMask(raw))
            val masked = AccessibilityHidePolicy.maskAddClientResult(raw)
            assertFalse("Masked result for bit $bit should not require re-masking", AccessibilityHidePolicy.needsAddClientMask(masked))
        }

        // Non-zero low 32-bit relevantEventTypes triggers masking even when upper state bits are clean.
        for (events in listOf(1L, 0x00000020L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL)) {
            val rawCleanUpper = preservedOnly or events
            assertTrue("Non-zero events 0x${java.lang.Long.toHexString(events)} should require masking", AccessibilityHidePolicy.needsAddClientMask(rawCleanUpper))
            val masked = AccessibilityHidePolicy.maskAddClientResult(rawCleanUpper)
            assertEquals(preservedOnly, masked)
            assertFalse(AccessibilityHidePolicy.needsAddClientMask(masked))
        }

        // Bit 31 sign bit combined with hidden bit or non-zero events triggers masking and preserves bit 31.
        val rawSignAndHidden = (((1 shl 31) or AccessibilityHidePolicy.STATE_FLAG_ACCESSIBILITY_ENABLED).toLong() shl 32) or 0xFFFFFFFFL
        assertTrue(AccessibilityHidePolicy.needsAddClientMask(rawSignAndHidden))
        val maskedSign = AccessibilityHidePolicy.maskAddClientResult(rawSignAndHidden)
        assertEquals(signBitOnly, maskedSign)
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(maskedSign))

        val rawSignAndEvents = signBitOnly or 1L
        assertTrue(AccessibilityHidePolicy.needsAddClientMask(rawSignAndEvents))
        assertEquals(signBitOnly, AccessibilityHidePolicy.maskAddClientResult(rawSignAndEvents))
        assertFalse(AccessibilityHidePolicy.needsAddClientMask(AccessibilityHidePolicy.maskAddClientResult(rawSignAndEvents)))
    }

    @Test fun shouldHideUidProtectsSystemAndPrivilegedUidsAcrossUsers() {
        // Privileged primary-user UIDs must never be hidden.
        for (uid in listOf(-1, 0, 1000, 1001, 1002, 2000, 9999)) {
            assertFalse("UID $uid must not be hidden", AccessibilityHidePolicy.shouldHideUid(uid))
        }
        // Secondary / work / dual-app system UIDs (userId * 100000 + appId, where appId < 10000) must never be hidden.
        for (uid in listOf(1000000, 1001000, 1002000, 99900000, 99901000, 99902000)) {
            assertFalse("Secondary system UID $uid must not be hidden", AccessibilityHidePolicy.shouldHideUid(uid))
        }
        // Normal user app UIDs (primary, work profile user 10, MIUI dual-app user 999).
        for (uid in listOf(10000, 10256, 19999, 1010256, 99910256)) {
            assertTrue("App UID $uid should be eligible", AccessibilityHidePolicy.shouldHideUid(uid))
        }
    }

    @Test fun shouldHidePackagesEnforcesEnabledListAndForbiddenGuard() {
        val activeCfg = AccessibilityHideConfig(
            enabled = true,
            packages = setOf("com.emiratesnbd.android", "com.bank.other"),
        )
        val disabledCfg = activeCfg.copy(enabled = false)
        val emptyCfg = AccessibilityHideConfig(enabled = true, packages = emptySet())

        assertFalse(AccessibilityHidePolicy.shouldHidePackages(arrayOf("com.emiratesnbd.android"), disabledCfg))
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(arrayOf("com.emiratesnbd.android"), emptyCfg))
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(null, activeCfg))
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(emptyArray(), activeCfg))
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(arrayOf("com.other.app"), activeCfg))

        assertTrue(AccessibilityHidePolicy.shouldHidePackages(arrayOf("com.emiratesnbd.android"), activeCfg))
        assertEquals(
            "com.emiratesnbd.android",
            AccessibilityHidePolicy.findHiddenPackage(arrayOf("com.shared.helper", "com.emiratesnbd.android"), activeCfg),
        )

        // Even if an unnormalized config contains forbidden packages, policy must refuse to hide them.
        val unnormalizedPoisoned = AccessibilityHideConfig(
            enabled = true,
            packages = setOf("io.maga.hyperos", "android", "com.emiratesnbd.android"),
        )
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(arrayOf("io.maga.hyperos"), unnormalizedPoisoned))
        assertFalse(AccessibilityHidePolicy.shouldHidePackages(arrayOf("android"), unnormalizedPoisoned))
        assertFalse(AccessibilityHidePolicy.shouldHidePackage("io.maga.hyperos", unnormalizedPoisoned))
        assertFalse(AccessibilityHidePolicy.shouldHidePackage("android", unnormalizedPoisoned))
        assertTrue(AccessibilityHidePolicy.shouldHidePackage("com.emiratesnbd.android", unnormalizedPoisoned))
    }

    @Test fun settingsAuthorityAndSecureUriParsing() {
        assertTrue(AccessibilityHidePolicy.isSettingsAuthority("settings"))
        assertTrue(AccessibilityHidePolicy.isSettingsAuthority("0@settings"))
        assertTrue(AccessibilityHidePolicy.isSettingsAuthority("999@settings"))
        assertFalse(AccessibilityHidePolicy.isSettingsAuthority(null))
        assertFalse(AccessibilityHidePolicy.isSettingsAuthority(""))
        assertFalse(AccessibilityHidePolicy.isSettingsAuthority("com.android.settings"))
        assertFalse(AccessibilityHidePolicy.isSettingsAuthority("@settings"))
        assertFalse(AccessibilityHidePolicy.isSettingsAuthority("abc@settings"))

        assertTrue(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/secure"))
        assertTrue(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/secure/"))
        assertTrue(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/secure/accessibility_enabled"))
        assertTrue(AccessibilityHidePolicy.isSecureSettingsUri("content://0@settings/secure/enabled_accessibility_services?user=0"))

        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri(null))
        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri(""))
        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/global/accessibility_enabled"))
        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/system/accessibility_enabled"))
        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri("content://settings/secure_extra"))
        assertFalse(AccessibilityHidePolicy.isSecureSettingsUri("https://settings/secure/accessibility_enabled"))

        assertNull(AccessibilityHidePolicy.extractSecureKeyFromUri("content://settings/secure"))
        assertNull(AccessibilityHidePolicy.extractSecureKeyFromUri("content://settings/secure/"))
        assertNull(AccessibilityHidePolicy.extractSecureKeyFromUri("content://settings/secure/a/b"))
        assertNull(AccessibilityHidePolicy.extractSecureKeyFromUri("content://settings/global/accessibility_enabled"))
        assertEquals(
            "accessibility_enabled",
            AccessibilityHidePolicy.extractSecureKeyFromUri("content://settings/secure/accessibility_enabled"),
        )
        assertEquals(
            "enabled_accessibility_services",
            AccessibilityHidePolicy.extractSecureKeyFromUri("content://0@settings/secure/enabled_accessibility_services?foo=bar"),
        )
    }

    @Test fun fakeSecureValuesMatchAllNineKeys() {
        val expected = mapOf(
            "accessibility_enabled" to "0",
            "enabled_accessibility_services" to "",
            "touch_exploration_enabled" to "0",
            "touch_exploration_granted_accessibility_services" to "",
            "accessibility_button_targets" to "",
            "accessibility_shortcut_target_service" to "",
            "accessibility_qs_targets" to "",
            "notified_non_accessibility_category_services" to "",
            "com.xiaomi.aicr.ACCESSIBILITY_STATUS" to "0",
        )
        assertEquals(expected, AccessibilityHidePolicy.HIDDEN_SECURE_SETTINGS)
        for ((key, fake) in expected) {
            assertEquals("Unexpected fake value for $key", fake, AccessibilityHidePolicy.fakeSecureValue(key))
        }
        assertNull(AccessibilityHidePolicy.fakeSecureValue("android_id"))
        assertNull(AccessibilityHidePolicy.fakeSecureValue(""))
        assertNull(AccessibilityHidePolicy.fakeSecureValue(null))
    }

    @Test fun listSecureResultKeysAndEntrySanitization() {
        assertTrue(AccessibilityHidePolicy.LIST_SECURE_RESULT_KEYS.contains("result_settings_list"))
        assertTrue(AccessibilityHidePolicy.LIST_SECURE_RESULT_KEYS.contains("_result_list"))

        assertEquals(
            "accessibility_enabled=0",
            AccessibilityHidePolicy.sanitizeListSecureEntry("accessibility_enabled=1"),
        )
        assertEquals(
            "enabled_accessibility_services=",
            AccessibilityHidePolicy.sanitizeListSecureEntry("enabled_accessibility_services=li.songe.gkd/.a11y.A11yService"),
        )
        assertEquals(
            "notified_non_accessibility_category_services=",
            AccessibilityHidePolicy.sanitizeListSecureEntry("notified_non_accessibility_category_services=com.foo/.Bar"),
        )
        assertEquals(
            "com.xiaomi.aicr.ACCESSIBILITY_STATUS=0",
            AccessibilityHidePolicy.sanitizeListSecureEntry("com.xiaomi.aicr.ACCESSIBILITY_STATUS=1"),
        )
        // Non-hidden keys and malformed lines remain untouched.
        assertEquals(
            "android_id=deadbeef",
            AccessibilityHidePolicy.sanitizeListSecureEntry("android_id=deadbeef"),
        )
        assertEquals(
            "accessibility_enabled",
            AccessibilityHidePolicy.sanitizeListSecureEntry("accessibility_enabled"),
        )
        assertEquals("=1", AccessibilityHidePolicy.sanitizeListSecureEntry("=1"))
    }

    @Test fun extractQueriedSettingKeyHandlesPlaceholdersAndLiterals() {
        assertEquals(
            "enabled_accessibility_services",
            AccessibilityHidePolicy.extractQueriedSettingKey("name=?", arrayOf("enabled_accessibility_services")),
        )
        assertEquals(
            "accessibility_enabled",
            AccessibilityHidePolicy.extractQueriedSettingKey("name = ?", arrayOf("accessibility_enabled")),
        )
        assertEquals(
            "touch_exploration_enabled",
            AccessibilityHidePolicy.extractQueriedSettingKey("(name=?)", arrayOf("touch_exploration_enabled")),
        )
        assertEquals(
            "accessibility_qs_targets",
            AccessibilityHidePolicy.extractQueriedSettingKey("(( NAME = ? ))", arrayOf("accessibility_qs_targets")),
        )
        assertEquals(
            "accessibility_enabled",
            AccessibilityHidePolicy.extractQueriedSettingKey("name='accessibility_enabled'", null),
        )
        assertEquals(
            "accessibility_enabled",
            AccessibilityHidePolicy.extractQueriedSettingKey("name=\"accessibility_enabled\"", null),
        )
        assertEquals(
            "com.xiaomi.aicr.ACCESSIBILITY_STATUS",
            AccessibilityHidePolicy.extractQueriedSettingKey("(name = 'com.xiaomi.aicr.ACCESSIBILITY_STATUS')", emptyArray()),
        )

        // Multi-clause, unsupported operators, blank, or mismatched selectionArgs return null.
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey(null, arrayOf("accessibility_enabled")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("", arrayOf("accessibility_enabled")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("   ", arrayOf("accessibility_enabled")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=?", null))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=?", emptyArray()))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=?", arrayOf("")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=?", arrayOf<String?>(null)))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=?", arrayOf("a", "b")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=? AND value=?", arrayOf("accessibility_enabled", "1")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("(name=?) OR (name=?)", arrayOf("a", "b")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name LIKE ?", arrayOf("%accessibility%")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("value=?", arrayOf("1")))
        assertNull(AccessibilityHidePolicy.extractQueriedSettingKey("name=''", null))
    }
}
