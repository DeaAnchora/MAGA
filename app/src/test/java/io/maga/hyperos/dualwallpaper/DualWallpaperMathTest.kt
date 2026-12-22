package io.maga.hyperos.dualwallpaper

import org.junit.Assert.*
import org.junit.Test

class DualWallpaperMathTest {
    @Test fun brightnessMapsShadowRatioWithoutBlackout() {
        assertEquals(1f, shadowBrightnessGain(1f), 1e-6f)
        assertEquals(.9f, shadowBrightnessGain(0f), 1e-6f)
        assertEquals(.95f, shadowBrightnessGain(.5f), 1e-6f)
        assertEquals(.9f, shadowBrightnessGain(-2f), 1e-6f)
        assertEquals(1f, shadowBrightnessGain(3f), 1e-6f)
        assertEquals(1f, shadowBrightnessGain(Float.NaN), 1e-6f)
    }

    @Test fun saturationLiftIncreasesAsShadowRatioFalls() {
        assertEquals(1f, shadowSaturationGain(1f), 1e-6f)
        assertEquals(1.1f, shadowSaturationGain(0f), 1e-6f)
        assertEquals(1.05f, shadowSaturationGain(.5f), 1e-6f)
        assertEquals(1.1f, shadowSaturationGain(-2f), 1e-6f)
        assertEquals(1f, shadowSaturationGain(3f), 1e-6f)
        assertEquals(1f, shadowSaturationGain(Float.NaN), 1e-6f)
    }

    @Test fun visibleSurfaceMapping() {
        assertEquals(VisibleSurfaceRect(0,0,1880,3008,0f,0f,1f,1f),
            computeVisibleSurfaceRect(1880,3008,1880,3008))
        assertEquals(VisibleSurfaceRect(0,0,3008,1880,0f,0f,1f,1f),
            computeVisibleSurfaceRect(3008,1880,3008,1880))
        assertEquals(VisibleSurfaceRect(940,0,1880,3008,.25f,0f,.5f,1f),
            computeVisibleSurfaceRect(3760,3008,1880,3008))
    }

    @Test fun fixedPortraitBufferInLandscape() {
        val vis = computeVisibleSurfaceRect(1880,3008,3008,1880)
        assertEquals(0,vis.x)
        assertEquals(916,vis.y)
        assertEquals(1880,vis.width)
        assertEquals(1175,vis.height)
        assertEquals(0f,vis.offsetX,0f)
        assertEquals(1f,vis.scaleX,0f)
        assertEquals(.3046875f,vis.offsetY,1e-6f)
        assertEquals(.390625f,vis.scaleY,1e-6f)
        val top = (.6953125f-vis.offsetY)/vis.scaleY
        assertEquals(1f,top,1e-6f) // FBO top
        assertEquals(0f,1f-top,1e-6f) // Bitmap top
    }

    @Test fun invalidSurfaceDimensions() {
        assertEquals(VisibleSurfaceRect(0,0,1,1,0f,0f,1f,1f),computeVisibleSurfaceRect(-2,0,20,10))
        assertEquals(VisibleSurfaceRect(0,0,20,10,0f,0f,1f,1f),computeVisibleSurfaceRect(20,10,0,20))
    }

    @Test fun centerCrop() {
        val identity = UvCrop(1f,1f,0f,0f)
        assertEquals(identity,computeCenterCropUv(0,1,2,3))
        assertEquals(identity,computeCenterCropUv(1880,3008,1880,3008))
        assertEquals(UvCrop(.5f,1f,.25f,0f),computeCenterCropUv(20,10,10,10))
        assertEquals(UvCrop(1f,.5f,0f,.25f),computeCenterCropUv(10,20,10,10))
        val uv = computeCenterCropUv(3008,1880,1880,3008)
        assertEquals(1880f/3008,uv.scaleX*3008/(uv.scaleY*1880),.00001f)
        assertEquals(1f,uv.scaleX+2*uv.offsetX,.00001f)
    }
    @Test fun envelopesAndEndpoints() {
        for (style in TransitionStyle.entries) {
            fun at(t: Float) = evaluateTransition(t,style,100,100,12f)
            val end = TransitionFrame(1f,1f,12f,0f,0f,0f,0f,false)
            assertEquals(end,at(1f))
            if (style == TransitionStyle.INSTANT) { assertEquals(end,at(.4f)); continue }
            assertEquals(end.copy(active=true,progress=0f,mixFactor=0f),at(0f))
            assertTrue(at(.07f).blurRadius > 12f)
            assertEquals(0f,at(.07f).flowStrength,0f)
            assertEquals(56f,at(.5f).blurRadius,0f)
            assertEquals(.5f,at(.5f).mixFactor,.0001f)
            assertTrue(at(.5f).chromaticStrength > 0f && at(.5f).colorGlow > 0f)
            assertEquals(12f,at(.999f).blurRadius,.001f)
            assertEquals(100f,evaluateTransition(.5f,style,160,150,100f).blurRadius,0f)
        }
    }
}
