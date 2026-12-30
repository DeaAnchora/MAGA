package io.maga.hyperos.interconnect

import android.util.Log
import java.io.File

/**
 * Safe JNI bridge for loading `libmaga_interconnect.so` inside hooked Xiaomi interconnect
 * service processes and invoking HyperOS 4/3 native `GetBuildRegion()` patching.
 */
object NativeRegionBridge {
    private const val LIB_BASENAME = "maga_interconnect"
    private const val LIB_FILENAME = "libmaga_interconnect.so"

    @Volatile private var loaded = false
    @Volatile private var loadSource = "none"
    @Volatile private var lastLoadError = ""

    @JvmStatic
    private external fun nativeApplyRegionPatch(targetRegion: String): Int

    @JvmStatic
    private external fun nativeGetStatus(): String

    fun isLoaded(): Boolean = loaded

    fun ensureLoaded(modulePath: String?): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            val errors = ArrayList<String>(3)

            if (!modulePath.isNullOrBlank()) {
                val moduleFile = File(modulePath)
                val parent = moduleFile.parentFile
                if (parent != null) {
                    val extracted = File(parent, "lib/arm64/$LIB_FILENAME")
                    if (extracted.isFile && extracted.canRead()) {
                        if (tryLoadAbsolute(extracted.absolutePath, "extracted", errors)) {
                            return true
                        }
                    }
                }
                val apkLibPath = "$modulePath!/lib/arm64-v8a/$LIB_FILENAME"
                if (tryLoadAbsolute(apkLibPath, "apk", errors)) {
                    return true
                }
            }

            try {
                System.loadLibrary(LIB_BASENAME)
                loaded = true
                loadSource = "system"
                lastLoadError = ""
                return true
            } catch (t: Throwable) {
                errors += "loadLibrary:${t.javaClass.simpleName}:${t.message}"
            }

            lastLoadError = errors.joinToString("; ").take(160)
            Log.w(INTERCONNECT_TAG, "Failed to load $LIB_FILENAME ($lastLoadError)")
            return false
        }
    }

    private fun tryLoadAbsolute(path: String, source: String, errors: MutableList<String>): Boolean {
        return try {
            System.load(path)
            loaded = true
            loadSource = source
            lastLoadError = ""
            true
        } catch (t: Throwable) {
            errors += "$source:${t.javaClass.simpleName}:${t.message}"
            false
        }
    }

    /**
     * Applies (or updates) native region patch on `libmicontinuity.so`.
     * Returns >0 when patched, 0 when `libmicontinuity.so` is not yet loaded, <0 on error/no match.
     */
    fun applyRegionPatch(modulePath: String?, targetRegion: String): Int {
        if (!ensureLoaded(modulePath)) return -1
        return try {
            nativeApplyRegionPatch(targetRegion)
        } catch (t: Throwable) {
            lastLoadError = "${t.javaClass.simpleName}:${t.message}".take(120)
            Log.w(INTERCONNECT_TAG, "nativeApplyRegionPatch failed", t)
            -2
        }
    }

    fun getStatus(): String {
        if (!loaded) {
            return if (lastLoadError.isEmpty()) "not_loaded" else "not_loaded:$lastLoadError"
        }
        return try {
            "${nativeGetStatus()}($loadSource)"
        } catch (t: Throwable) {
            "error:${t.javaClass.simpleName}"
        }
    }
}
