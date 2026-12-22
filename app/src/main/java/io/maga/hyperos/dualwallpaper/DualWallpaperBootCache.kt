package io.maga.hyperos.dualwallpaper

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

internal fun orientationSyncOrder(preferred: WallpaperOrientation): List<WallpaperOrientation> =
    listOf(preferred, preferred.opposite())

internal fun File.replaceBootFile(write: (File) -> Unit) {
    val dir = absoluteFile.parentFile
    dir?.mkdirs()
    val tmp = File.createTempFile("$name.", ".tmp", dir)
    try {
        write(tmp)
        Files.move(tmp.toPath(), toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        tmp.delete()
    }
}

internal fun readDirectBootConfigFile(file: File): DualWallpaperConfig? = runCatching {
    val properties = Properties().apply { file.inputStream().use { load(it) } }
    if (properties.containsKey("enabled")) DualWallpaperConfig.fromProperties(properties) else null
}.getOrNull()

internal fun writeDirectBootConfigFile(file: File, config: DualWallpaperConfig) = file.replaceBootFile { tmp ->
    tmp.outputStream().use { config.toProperties().store(it, null) }
}

internal fun File.wallpaperImage(o: WallpaperOrientation) = File(this, "${o.name.lowercase()}.jpg")

// The caller owns the target index and records the version only on success.
internal fun migrateLegacyCachedImage(
    legacyDir: File, targetDir: File, orientation: WallpaperOrientation, expectedVersion: String
): Boolean = runCatching {
    if (expectedVersion.isEmpty() || legacyDir.canonicalFile == targetDir.canonicalFile) return false
    val versions = Properties()
    File(legacyDir, "versions.properties").inputStream().use { versions.load(it) }
    if (versions.getProperty(orientation.name) != expectedVersion) return false
    val source = legacyDir.wallpaperImage(orientation)
    val size = source.length()
    if (!source.isFile || size == 0L) return false
    targetDir.wallpaperImage(orientation).replaceBootFile { tmp ->
        val copied = source.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        check(copied == size && tmp.length() == size)
    }
    runCatching { source.delete() }
    true
}.getOrDefault(false)
