package io.maga.hyperos.dualwallpaper

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

internal data class WallpaperSlot(val bitmap: Bitmap, val version: String) {
    val width = bitmap.width
    val height = bitmap.height
}

internal class WallpaperAssetCache(private val app: Context, private val onSlotUpdated: () -> Unit) {
    private val io = Executors.newSingleThreadExecutor { Thread(it,"MAGA-wallpaper-io") }
    private val deContext by lazy { runCatching { app.createDeviceProtectedStorageContext() }.getOrDefault(app) }
    private val dir by lazy { File(deContext.noBackupFilesDir, "maga_dual_wp") }
    private val index by lazy { File(dir, "versions.properties") }
    private val indexLock = Any()
    private val versions = Properties()
    private var initialized = false
    private val slots = ConcurrentHashMap<WallpaperOrientation, WallpaperSlot>()
    private val errors = ConcurrentHashMap<WallpaperOrientation, String>()
    @Volatile private var snapshotError: String? = null
    val error get() = snapshotError ?: errors.values.firstOrNull()
    fun slot(o: WallpaperOrientation) = slots[o]

    fun readDirectBootConfig(): DualWallpaperConfig? = runCatching {
        if (deContext.isDeviceProtectedStorage) readDirectBootConfigFile(File(dir, "config.properties")) else null
    }.getOrNull()

    private fun loadIndexLocked() {
        if (initialized) return
        runCatching { index.inputStream().use { versions.load(it) } }.onFailure { versions.clear() }
        initialized = true
    }

    fun cached(o: WallpaperOrientation, version: String): Boolean = synchronized(indexLock) {
        if (version.isEmpty() || (!initialized && !deContext.isDeviceProtectedStorage)) return false
        loadIndexLocked()
        versions.getProperty(o.name) == version
    }

    private fun recordVersion(o: WallpaperOrientation, version: String) = synchronized(indexLock) {
        loadIndexLocked()
        if (version.isEmpty() && !versions.containsKey(o.name)) return@synchronized
        val next = versions.clone() as Properties
        if (version.isEmpty()) next.remove(o.name) else next.setProperty(o.name, version)
        index.replaceBootFile { tmp -> tmp.outputStream().use { next.store(it, null) } }
        versions.clear()
        versions.putAll(next)
    }

    private fun loadBitmap(o: WallpaperOrientation, version: String, file: File, legacyDir: File?,
                           allowProviderFetch: Boolean): Bitmap? {
        fun decodeLocal() = runCatching { DualWallpaperAssets.decode(3008) { file.inputStream() } }.getOrNull()
        if (cached(o, version) && file.isFile) decodeLocal()?.let { return it }
        if (!allowProviderFetch) return null
        if (legacyDir != null && migrateLegacyCachedImage(legacyDir, dir, o, version)) {
            recordVersion(o, version)
            decodeLocal()?.let { return it }
        }
        var decoded: Bitmap? = null
        file.replaceBootFile { tmp ->
            requireNotNull(app.contentResolver.openInputStream(DualWallpaperAssets.assetUri(o))).use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            decoded = DualWallpaperAssets.decode(3008) { tmp.inputStream() }
        }
        recordVersion(o, version)
        return requireNotNull(decoded)
    }

    fun sync(config: DualWallpaperConfig, preferred: WallpaperOrientation, allowProviderFetch: Boolean,
             persistConfig: Boolean) = io.execute {
        // A failed DE context creation can leave us with the CE app context.
        if (!allowProviderFetch && !deContext.isDeviceProtectedStorage) return@execute
        if (persistConfig) {
            snapshotError = runCatching { writeDirectBootConfigFile(File(dir, "config.properties"), config) }
                .exceptionOrNull()?.toString()?.take(180)
        }
        val legacyDir = if (allowProviderFetch) runCatching {
            File(app.noBackupFilesDir, "maga_dual_wp").takeUnless { it == dir }
        }.getOrNull() else null
        for (o in orientationSyncOrder(preferred)) {
            val version = config.version(o)
            runCatching {
                val file = dir.wallpaperImage(o)
                if (version.isEmpty()) {
                    if (slots.remove(o) != null) onSlotUpdated()
                    check(!file.exists() || file.delete())
                    runCatching { legacyDir?.wallpaperImage(o)?.delete() }
                    recordVersion(o, version)
                } else if (slot(o)?.version != version) {
                    val bitmap = loadBitmap(o, version, file, legacyDir, allowProviderFetch)
                    if (bitmap != null) {
                        // Do not recycle the previous bitmap: a GL worker may still be uploading it.
                        slots[o] = WallpaperSlot(bitmap, version)
                        onSlotUpdated()
                    }
                }
                errors.remove(o)
            }.onFailure { errors[o] = it.toString().take(180) }
        }
    }
}
