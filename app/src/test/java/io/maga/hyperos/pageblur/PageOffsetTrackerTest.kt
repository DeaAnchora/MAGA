package io.maga.hyperos.pageblur

import org.junit.Assert.*
import org.junit.Test

class PageOffsetTrackerTest {
    private val tracker = PageOffsetTracker()
    private fun move(x: Float) = tracker.onOffset(x, -1f)
    private fun rest(x: Float) {
        assertEquals(x, move(x).settleCandidateX)
        assertTrue(tracker.onSettled(x))
    }

    @Test fun authoritativeSteps() {
        for (pages in 2..4) {
            val step = 1f / (pages - 1)
            for (x in listOf(0f, .25f, .5f, 1f)) {
                assertEquals(OffsetUpdate(x / step, pages, null), tracker.onOffset(x, step))
            }
        }
    }

    @Test fun twoPageSwipeDoesNotReportGuess() {
        assertEquals(OffsetUpdate(0f, null, null), move(0f))
        assertEquals(OffsetUpdate(.5f, null, .5f), move(.5f))
        assertEquals(OffsetUpdate(1f, null, null), move(1f))
        assertFalse(tracker.onSettled(0f))
        assertFalse(tracker.onSettled(1f))
        assertNull(tracker.detectedPages)
    }

    @Test fun midpointPromotesToThree() {
        assertEquals(.5f, move(.5f).page)
        rest(.5f)
        assertEquals(1f, tracker.page)
        assertEquals(3, tracker.detectedPages)
        assertFalse(tracker.onSettled(.5f))
        for (x in listOf(0f, .25f, .5f, .75f, 1f)) assertEquals(x * 2, move(x).page)
    }

    @Test fun thirdsPromoteToFour() {
        rest(.33333334f)
        assertEquals(4, tracker.detectedPages)
        assertEquals(1f, tracker.page)
        assertEquals(2f, move(.6666667f).page)
        assertFalse(tracker.onSettled(.6666667f))
        assertEquals(4, tracker.detectedPages)
    }

    @Test fun quarterRefinesMidpoint() {
        rest(.5f)
        assertEquals(3, tracker.detectedPages)
        rest(.25f)
        assertEquals(5, tracker.detectedPages)
        assertEquals(2f, move(.5f).page)
        assertFalse(tracker.onSettled(.5f))
    }

    @Test fun dragPauseRejected() {
        move(.427f)
        assertFalse(tracker.onSettled(.427f))
        assertNull(tracker.detectedPages)
        assertEquals(.427f, tracker.page)
    }

    @Test fun laterStepSupersedesRests() {
        rest(.25f)
        assertEquals(OffsetUpdate(1f, 3, null), tracker.onOffset(.5f, .5f))
        assertFalse(tracker.onSettled(.25f))
        assertEquals(3, tracker.detectedPages)
    }

    @Test fun missingStepRetainsAuthority() {
        tracker.onOffset(0f, 1f / 3)
        assertEquals(OffsetUpdate(1.5f, 4, null), move(.5f))
        assertEquals(OffsetUpdate(3f, 4, null), tracker.onOffset(1f, 0f))
    }

    @Test fun staticCenterIsNotMotion() {
        assertEquals(OffsetUpdate(null, null, null), tracker.onOffset(.5f, 0f))
        assertNull(tracker.onOffset(.504f, 0f).page)
    }

    @Test fun zeroStepMotionAndReset() {
        assertEquals(0f, tracker.onOffset(0f, 0f).page)
        assertEquals(OffsetUpdate(.3f, null, .3f), tracker.onOffset(.3f, 0f))
        assertEquals(1f, tracker.onOffset(1f, 0f).page)
        tracker.clearPage()
        assertNull(tracker.onOffset(.5f, 0f).page)
    }

    @Test fun invalidFramesPreserveState() {
        rest(.5f)
        val unchanged = OffsetUpdate(1f, 3, null)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(unchanged, move(bad))
            assertEquals(unchanged, tracker.onOffset(.25f, bad))
            assertFalse(tracker.onSettled(bad))
        }
        assertEquals(unchanged, tracker.onOffset(.25f, .0001f))
        assertEquals(unchanged, tracker.onOffset(.25f, 1.1f))
    }

    @Test fun clampOnlyWithoutStep() {
        assertEquals(0f, move(-.1f).page)
        assertEquals(1f, move(1.1f).page)
        assertEquals(2.2f, tracker.onOffset(1.1f, .5f).page)
    }

    @Test fun incompatibleStopsResetHistory() {
        rest(.25f)
        rest(1f / 3)
        assertEquals(4, tracker.detectedPages)
        rest(.5f)
        assertEquals(7, tracker.detectedPages)
    }
}
