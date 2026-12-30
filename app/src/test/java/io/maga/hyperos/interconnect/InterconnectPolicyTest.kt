package io.maga.hyperos.interconnect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterconnectPolicyTest {
    @Test
    fun resolveTargetRegionAutoFlipsCnAndGlobal() {
        assertEquals("global", InterconnectPolicy.resolveTargetRegion("cn", "auto"))
        assertEquals("global", InterconnectPolicy.resolveTargetRegion(" CN ", "AUTO"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("global", "auto"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("GLOBAL", "auto"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("eea", "auto"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("", "auto"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion(null, "auto"))
    }

    @Test
    fun resolveTargetRegionExplicitModesOverrideRealRegion() {
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("cn", "cn"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("global", " CN "))
        assertEquals("global", InterconnectPolicy.resolveTargetRegion("global", "global"))
        assertEquals("global", InterconnectPolicy.resolveTargetRegion("cn", " GLOBAL "))
        // Unknown mode falls back to auto flip.
        assertEquals("global", InterconnectPolicy.resolveTargetRegion("cn", "unknown"))
        assertEquals("cn", InterconnectPolicy.resolveTargetRegion("global", "unknown"))
    }

    @Test
    fun shouldSpoofPropertyMatchesOnlyBuildRegion() {
        assertTrue(InterconnectPolicy.shouldSpoofProperty("ro.miui.build.region"))
        assertFalse(InterconnectPolicy.shouldSpoofProperty("ro.miui.region"))
        assertFalse(InterconnectPolicy.shouldSpoofProperty("ro.miui.build.region "))
        assertFalse(InterconnectPolicy.shouldSpoofProperty("ro.product.mod_device"))
        assertFalse(InterconnectPolicy.shouldSpoofProperty(""))
        assertFalse(InterconnectPolicy.shouldSpoofProperty(null))
    }

    @Test
    fun patchServiceDataSetsBit5OnlyForTargetServices() {
        for (service in listOf("cast", "synergy", "car-cast")) {
            val data = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
            assertTrue(InterconnectPolicy.patchServiceData(service, data))
            assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x24, 0x05), data)
            // Idempotent when bit 5 is already set.
            assertTrue(InterconnectPolicy.patchServiceData(service, data))
            assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x24, 0x05), data)
        }

        // Exact 4-byte boundary with high bit set (signed byte).
        val boundary = byteArrayOf(0x00, 0x00, 0x00, 0x81.toByte())
        assertTrue(InterconnectPolicy.patchServiceData("cast", boundary))
        assertEquals(0xA1.toByte(), boundary[3])
    }

    @Test
    fun patchServiceDataRejectsOtherServicesAndShortOrNullArrays() {
        val untouched = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        assertFalse(InterconnectPolicy.patchServiceData("mishare", untouched))
        assertFalse(InterconnectPolicy.patchServiceData("CAST", untouched))
        assertFalse(InterconnectPolicy.patchServiceData("", untouched))
        assertFalse(InterconnectPolicy.patchServiceData(null, untouched))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), untouched)

        assertFalse(InterconnectPolicy.patchServiceData("cast", null))
        assertFalse(InterconnectPolicy.patchServiceData("cast", byteArrayOf()))
        assertFalse(InterconnectPolicy.patchServiceData("synergy", byteArrayOf(0x01, 0x02, 0x03)))
    }

    @Test
    fun sanitizeDeviceStatusLevelOnlyMapsDangerousWhenEnabled() {
        assertEquals(InterconnectPolicy.SAFE_SECURITY_LEVEL, InterconnectPolicy.sanitizeDeviceStatusLevel(1, true))
        assertEquals(4, InterconnectPolicy.sanitizeDeviceStatusLevel(4, true))
        assertEquals(0, InterconnectPolicy.sanitizeDeviceStatusLevel(0, true))
        assertEquals(2, InterconnectPolicy.sanitizeDeviceStatusLevel(2, true))
        assertEquals(3, InterconnectPolicy.sanitizeDeviceStatusLevel(3, true))

        assertEquals(1, InterconnectPolicy.sanitizeDeviceStatusLevel(1, false))
        assertEquals(4, InterconnectPolicy.sanitizeDeviceStatusLevel(4, false))
    }
}
