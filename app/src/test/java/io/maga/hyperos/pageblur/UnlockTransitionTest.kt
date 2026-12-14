package io.maga.hyperos.pageblur

import org.junit.Assert.*
import org.junit.Test

class UnlockTransitionTest {
    private val clear = RenderTarget(0f, 1f)
    private val blurred = RenderTarget(76f, 0f)

    @Test fun ambientEntryLocksUnlockedController() {
        assertTrue(shouldLockForAmbientMode(true, false, 0L))
    }

    @Test fun ambientEntryResetsGraceWhileLocked() {
        assertTrue(shouldLockForAmbientMode(true, true, 1500L))
    }

    @Test fun ambientEntryKeepsExistingLockWithoutGrace() {
        assertFalse(shouldLockForAmbientMode(true, true, 0L))
    }

    @Test fun ambientExitNeverRequestsLock() {
        for (locked in listOf(false, true)) {
            for (grace in listOf(0L, 1500L)) {
                assertFalse(shouldLockForAmbientMode(false, locked, grace))
            }
        }
    }

    @Test fun nonPositiveElapsedStartsAtClearFrame() {
        assertSame(clear, blendUnlockTarget(clear, blurred, -1L))
        assertSame(clear, blendUnlockTarget(clear, blurred, 0L))
    }

    @Test fun fastFirstFrameStaysNearClear() {
        val next = blendUnlockTarget(clear, blurred, unlockElapsedMs(1000L, 1008L, 1008L))
        assertTrue(next.radius in 6f..7f)
        assertTrue(next.shadow < 1f)
    }

    @Test fun warmFramesKeepOriginalStart() {
        for (delay in 0L..UNLOCK_MAX_HEADSTART_MS) {
            val first = 1000L + delay
            assertEquals(1000L, unlockEffectiveStartMs(1000L, first))
            assertEquals(delay, unlockElapsedMs(1000L, first, first))
            assertEquals(130L, unlockElapsedMs(1000L, first, 1130L))
        }
    }

    @Test fun coldFramesEaseToTargetOverRemainingDuration() {
        for (delay in listOf(450L, 627L)) {
            val first = 1000L + delay
            val remaining = UNLOCK_FADE_DURATION_MS - UNLOCK_MAX_HEADSTART_MS
            assertEquals(225L, remaining)
            var previous = clear
            for (offset in listOf(0L, 16L, 95L, 180L, 224L)) {
                val elapsed = unlockElapsedMs(1000L, first, first + offset)
                assertEquals(UNLOCK_MAX_HEADSTART_MS + offset, elapsed)
                val frame = blendUnlockTarget(clear, blurred, elapsed)
                assertTrue(frame.radius > previous.radius && frame.radius < blurred.radius)
                assertTrue(frame.shadow < previous.shadow && frame.shadow > blurred.shadow)
                previous = frame
            }
            val end = unlockElapsedMs(1000L, first, first + remaining)
            assertSame(blurred, blendUnlockTarget(clear, blurred, end))
        }
    }

    @Test fun hiddenFramesDoNotConsumeFade() {
        for (now in listOf(1300L, 1600L)) {
            assertEquals(UNLOCK_MAX_HEADSTART_MS, unlockElapsedMs(1000L, 0L, now))
        }
    }

    @Test fun expiryFollowsEffectiveStartAfterVisibility() {
        assertEquals(2200L, unlockExpiresAtMs(1000L, 0L))
        assertEquals(1660L, unlockExpiresAtMs(1000L, 1020L))
        assertEquals(2252L, unlockExpiresAtMs(1000L, 1627L))
    }

    @Test fun negativeHeadStartIsTreatedAsZero() {
        assertEquals(0L, unlockElapsedMs(1000L, 1450L, 1450L, -1L))
    }

    @Test fun clockSkewClampsElapsedToZero() {
        assertEquals(0L, unlockElapsedMs(1000L, 0L, 999L))
        assertEquals(0L, unlockElapsedMs(1000L, 1005L, 999L))
    }

    @Test fun radiusAndShadowFollowMonotonicCubicEaseOut() {
        val samples = listOf(65L to .578125f, 130L to .875f, 195L to .984375f)
        var previous = clear
        for ((elapsed, eased) in samples) {
            val frame = blendUnlockTarget(clear, blurred, elapsed)
            assertEquals(eased * blurred.radius, frame.radius, .0001f)
            assertEquals(1f - eased, frame.shadow, .0001f)
            assertTrue(frame.radius > previous.radius && frame.radius < blurred.radius)
            assertTrue(frame.shadow < previous.shadow && frame.shadow > blurred.shadow)
            previous = frame
        }
    }

    @Test fun easeOutClampsAtBothEnds() {
        assertEquals(0f, unlockEaseOut(-.5f), 0f)
        assertEquals(1f, unlockEaseOut(1.5f), 0f)
    }

    @Test fun durationBoundaryReturnsExactTarget() {
        val to = RenderTarget(46.37f, .12f)
        assertSame(to, blendUnlockTarget(clear, to, UNLOCK_FADE_DURATION_MS))
        assertSame(to, blendUnlockTarget(clear, to, 800L))
        assertSame(to, blendUnlockTarget(clear, to, 120L, durationMs = 120L))
    }

    @Test fun twoClearTargetsSkipTheAnimation() {
        assertSame(clear, blendUnlockTarget(RenderTarget(.5f, .6f), clear, 0L))
        val to = RenderTarget(.8f, .9f)
        assertSame(to, blendUnlockTarget(clear, to, 80L))
        assertNotEquals(clear, blendUnlockTarget(blurred, clear, 80L))
    }

    @Test fun swipeTowardClearRetargetsTheFadeWithoutRestartOrOvershoot() {
        val config = Config(curve = Curve.LINEAR)
        var previous = blendUnlockTarget(clear, blurred, 130L)
        for (step in 1..16) {
            val target = renderTarget(config, 1f - step / 16f, blurred.radius, blurred.shadow)
            val frame = blendUnlockTarget(clear, target, 130L + 8L * step)
            assertTrue(frame.radius in clear.radius..target.radius)
            assertTrue(frame.shadow in target.shadow..clear.shadow)
            assertTrue(previous.radius - frame.radius in 0f..6f)
            assertTrue(frame.shadow - previous.shadow in 0f..0.08f)
            previous = frame
        }
        assertEquals(clear, previous)
    }
}
