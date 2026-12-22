package io.maga.hyperos.lockclock

import io.maga.hyperos.lockclock.LockOrientation.*
import org.junit.Assert.*
import org.junit.Test

class LockscreenClockMathTest {
    private val config = LockscreenClockConfig(true, true, -24, -8, 30, 26)
    private val zero = PixelOffset(0,0)
    private val state = ChildLayoutOffsetState()
    private val target = PixelOffset(-10,20)

    @Test fun tabletGate() {
        assertTrue(isTabletSw(600))
        assertFalse(isTabletSw(599))
        assertEquals(zero, computePixelOffset(config, 500, 800, false, 599))
        assertEquals(PixelOffset(-120,-64), computePixelOffset(config.copy(tabletOnly=false), 500, 800, false, 360))
    }
    @Test fun boundsOverrideStaleConfiguration() {
        assertEquals(PixelOffset(-120,-64), computePixelOffset(config, 500, 800, true, 600))
        assertEquals(PixelOffset(240,130), computePixelOffset(config, 800, 500, false, 600))
        assertEquals(LANDSCAPE, resolveOrientation(500,500,true))
        assertEquals(PORTRAIT, resolveOrientation(800,0,false))
    }
    @Test fun disabledAndZeroBounds() {
        assertEquals(zero, computePixelOffset(config.copy(enabled=false), 500,800,false,800))
        assertEquals(zero, computePixelOffset(config, 0,800,false,800))
        assertEquals(zero, computePixelOffset(config, 800,0,true,800))
    }
    @Test fun snappingAndClamps() {
        assertEquals(0 to 0, snapOffsetPercent(-2,2))
        assertEquals(-3 to 3, snapOffsetPercent(-3,3))
        assertEquals(-45 to 65, snapOffsetPercent(-70,90))
        assertEquals(45 to -20, snapOffsetPercent(46,-21))
        assertEquals(1 to -1, snapOffsetPercent(1,-1,0))
    }
    @Test fun initialSyncAndRepeatedUpdatesAreIdempotent() {
        assertEquals(target, state.syncCurrent(100,200,target))
        repeat(10) { assertEquals(zero, state.syncCurrent(90,220,target)) }
    }
    @Test fun oemLayoutResetsBaseAndReappliesBeforeDraw() {
        assertEquals(target, state.onOemLayout(100,200,target))
        assertEquals(target, state.onOemLayout(100,200,target))
        assertEquals(target, state.onOemLayout(75,50,target))
        assertEquals(zero, state.syncCurrent(65,70,target))
        assertEquals(target, state.syncCurrent(120,300,target))
        assertEquals(zero, state.syncCurrent(110,320,target))
    }
    @Test fun liveDeltaAndDisableRollback() {
        state.onOemLayout(100,200,target)
        assertEquals(PixelOffset(35,-29), state.syncCurrent(90,220,PixelOffset(25,-9)))
        assertEquals(PixelOffset(-25,9), state.syncCurrent(125,191,zero))
        assertEquals(zero, state.syncCurrent(100,200,zero))
    }
}
