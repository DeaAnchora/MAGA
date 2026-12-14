package io.maga.hyperos.pageblur

import android.view.WindowManager.LayoutParams.TYPE_WALLPAPER
import io.maga.hyperos.pageblur.WallpaperPanPolicy.computeLockedWallpaperXOffset
import io.maga.hyperos.pageblur.WallpaperPanPolicy.isTargetWallpaperWindow
import io.maga.hyperos.pageblur.WallpaperPanPolicy.shouldLockWallpaperPan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperPanPolicyTest {
    @Test fun `portrait centers the square surface and rounds half pixels away from zero`() {
        assertEquals(-565, computeLockedWallpaperXOffset(3010, 1880))
        assertEquals(-566, computeLockedWallpaperXOffset(3011, 1880))
        assertEquals(-1, computeLockedWallpaperXOffset(1881, 1880))
        assertEquals(-1073741824, computeLockedWallpaperXOffset(Int.MAX_VALUE, 0))
    }

    @Test fun `landscape phone and undersized surfaces preserve the original translation`() {
        assertNull(computeLockedWallpaperXOffset(3008, 3008))
        assertNull(computeLockedWallpaperXOffset(1200, 1200))
        assertNull(computeLockedWallpaperXOffset(1879, 1880))
        assertNull(computeLockedWallpaperXOffset(0, 1880))
        assertNull(computeLockedWallpaperXOffset(-1, 1880))
    }

    @Test fun `explicit global values override every preference combination`() {
        val flags = listOf(false, true)
        for (readable in flags) for (enabled in flags) for (lock in flags) {
            assertTrue(shouldLockWallpaperPan("1", readable, enabled, lock))
            assertFalse(shouldLockWallpaperPan("0", readable, enabled, lock))
        }
    }

    @Test fun `missing or invalid global values use both preferences or the boot default`() {
        for (global in listOf(null, "", "invalid")) {
            assertTrue(shouldLockWallpaperPan(global, false, false, false))
            assertTrue(shouldLockWallpaperPan(global, true, true, true))
            assertFalse(shouldLockWallpaperPan(global, true, true, false))
            assertFalse(shouldLockWallpaperPan(global, true, false, true))
            assertFalse(shouldLockWallpaperPan(global, true, false, false))
        }
    }

    @Test fun `only Xiaomi wallpaper windows qualify by flag or type`() {
        val pkg = "com.miui.miwallpaper"
        assertTrue(isTargetWallpaperWindow(true, 1, pkg))
        assertTrue(isTargetWallpaperWindow(false, TYPE_WALLPAPER, pkg))
        assertTrue(isTargetWallpaperWindow(true, TYPE_WALLPAPER, pkg))
        assertFalse(isTargetWallpaperWindow(false, 1, pkg))
        for (other in listOf(null, "", "android", "$pkg.preview")) {
            assertFalse(isTargetWallpaperWindow(true, TYPE_WALLPAPER, other))
            assertFalse(isTargetWallpaperWindow(false, TYPE_WALLPAPER, other))
        }
    }
}
