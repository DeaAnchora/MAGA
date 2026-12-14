package io.maga.hyperos.pageblur

import android.view.WindowManager

object WallpaperPanPolicy {
    @JvmStatic fun computeLockedWallpaperXOffset(frameWidth: Int, parentWidth: Int): Int? {
        val available = frameWidth.toLong() - parentWidth
        return if (available > 0) (-((available + 1) / 2)).toInt() else null
    }

    @JvmStatic fun shouldLockWallpaperPan(
        globalSetting: String?, prefsReadable: Boolean, prefsEnabled: Boolean, prefsLockPan: Boolean,
    ): Boolean = when (globalSetting) {
        "1" -> true
        "0" -> false
        else -> !prefsReadable || (prefsEnabled && prefsLockPan)
    }

    @JvmStatic fun isTargetWallpaperWindow(isWallpaper: Boolean, windowType: Int, packageName: String?): Boolean =
        (isWallpaper || windowType == WindowManager.LayoutParams.TYPE_WALLPAPER) && packageName == WALLPAPER
}
