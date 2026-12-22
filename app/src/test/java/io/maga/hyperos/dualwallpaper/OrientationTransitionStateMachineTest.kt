package io.maga.hyperos.dualwallpaper

import io.maga.hyperos.dualwallpaper.WallpaperOrientation.*
import org.junit.Assert.*
import org.junit.Test

class OrientationTransitionStateMachineTest {
    private val state = OrientationTransitionStateMachine()
    private fun see(o: WallpaperOrientation, ms: Long, visible: Boolean = true) =
        state.observe(o,ms,visible,1000,TransitionStyle.LIQUID_FLOW)

    @Test fun realRotationLeadIn() {
        see(PORTRAIT,0)
        see(LANDSCAPE,100)
        assertEquals(0f,state.sample(100)!!.progress,0f)
        assertEquals(.03f,state.sample(170)!!.progress,.0001f)
        assertEquals(.06f,state.sample(240)!!.progress,.0001f)
        assertEquals(.53f,state.sample(740)!!.progress,.0001f)
        assertNotNull(state.sample(1239))
        assertNull(state.sample(1240))
    }

    @Test fun snapThenReverse() {
        see(PORTRAIT,0)
        assertNull(state.sample(0))
        see(PORTRAIT,50)
        assertNull(state.sample(50))
        see(LANDSCAPE,100)
        see(LANDSCAPE,200)
        assertEquals(.53f,state.sample(740)!!.progress,.0001f)
        see(PORTRAIT,740)
        val a = state.sample(740)!!
        assertEquals(.47f,a.startProgress,.0001f)
        assertEquals(0L,a.leadInMs)
        assertEquals(.54f,state.sample(810)!!.progress,.0001f)
        assertEquals(LANDSCAPE,a.from)
        assertEquals(PORTRAIT,a.to)
        assertNull(state.sample(1270))
        assertEquals(PORTRAIT,state.currentOrientation)
    }
    @Test fun visibleGraceAndCap() {
        see(PORTRAIT,0)
        see(LANDSCAPE,1500,false)
        assertNotNull(state.sample(1500))
        see(PORTRAIT,1501,false)
        assertNull(state.sample(1501))
        see(LANDSCAPE,1600)
        see(PORTRAIT,1610)
        assertEquals(.85f,state.sample(1610)!!.progress,0f)
    }
    @Test fun manualPreviewAndInstant() {
        state.triggerPreviewTransition(LANDSCAPE,PORTRAIT,0,850,TransitionStyle.VORTEX_BLOOM)
        assertEquals(0L,state.sample(0)!!.leadInMs)
        assertEquals(.1f,state.sample(85)!!.progress,.0001f)
        assertEquals(.5f,state.sample(425)!!.progress,0f)
        assertNull(state.sample(850))
        state.observe(LANDSCAPE,900,true,850,TransitionStyle.INSTANT)
        assertNull(state.sample(900))
        assertEquals(LANDSCAPE,state.currentOrientation)
    }
}
