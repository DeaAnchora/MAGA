package io.maga.hyperos.pageblur.xposed

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

internal data class WallpaperSymbolMap(
    val engineInstallMethod: String? = null,
    val desktopFactoryMethod: String? = null,
    val getEffectMethod: String? = null,
    val scrollSettingMethod: String? = null,
    val setScrollSpanMethod: String? = null,
    val suppressOffsetsMethod: String? = null,
    val imageUpdateJobClass: String? = null,
    val imageSourceField: String? = null,
    val panCheckMethod: String? = null,
    val cropStepCalcMethod: String? = null,
    val cropStepField: String? = null,
    val pagesField: String? = null,
    val drawFrameMethod: String? = null,
    val idleTeardownField: String? = null,
    val cacheReleaseField: String? = null,
    val setKeyguardLockedMethod: String? = null,
    val shaderInstanceMethod: String? = null,
    val shaderIdMethod: String? = null,
) {
    fun isEmpty(): Boolean = resolvedCount() == 0

    fun resolvedCount(): Int = allEntries().count { it.second != null }

    fun allEntries(): List<Pair<String, String?>> = listOf(
        KEY_ENGINE_INSTALL to engineInstallMethod,
        KEY_DESKTOP_FACTORY to desktopFactoryMethod,
        KEY_GET_EFFECT to getEffectMethod,
        KEY_SCROLL_SETTING to scrollSettingMethod,
        KEY_SET_SCROLL_SPAN to setScrollSpanMethod,
        KEY_SUPPRESS_OFFSETS to suppressOffsetsMethod,
        KEY_IMAGE_UPDATE_JOB to imageUpdateJobClass,
        KEY_IMAGE_SOURCE to imageSourceField,
        KEY_PAN_CHECK to panCheckMethod,
        KEY_CROP_STEP_CALC to cropStepCalcMethod,
        KEY_CROP_STEP to cropStepField,
        KEY_PAGES to pagesField,
        KEY_DRAW_FRAME to drawFrameMethod,
        KEY_IDLE_TEARDOWN to idleTeardownField,
        KEY_CACHE_RELEASE to cacheReleaseField,
        KEY_SET_KEYGUARD_LOCKED to setKeyguardLockedMethod,
        KEY_SHADER_INSTANCE to shaderInstanceMethod,
        KEY_SHADER_ID to shaderIdMethod,
    )

    companion object {
        const val KEY_ENGINE_INSTALL = "engineInstall"
        const val KEY_DESKTOP_FACTORY = "desktopFactory"
        const val KEY_GET_EFFECT = "getEffect"
        const val KEY_SCROLL_SETTING = "scrollSetting"
        const val KEY_SET_SCROLL_SPAN = "setScrollSpan"
        const val KEY_SUPPRESS_OFFSETS = "suppressOffsets"
        const val KEY_IMAGE_UPDATE_JOB = "imageUpdateJob"
        const val KEY_IMAGE_SOURCE = "imageSource"
        const val KEY_PAN_CHECK = "panCheck"
        const val KEY_CROP_STEP_CALC = "cropStepCalc"
        const val KEY_CROP_STEP = "cropStep"
        const val KEY_PAGES = "pages"
        const val KEY_DRAW_FRAME = "drawFrame"
        const val KEY_IDLE_TEARDOWN = "idleTeardown"
        const val KEY_CACHE_RELEASE = "cacheRelease"
        const val KEY_SET_KEYGUARD_LOCKED = "setKeyguardLocked"
        const val KEY_SHADER_INSTANCE = "shaderInstance"
        const val KEY_SHADER_ID = "shaderId"
    }
}

internal data class ApkFingerprint(
    val schemaVersion: Int = WallpaperAbiCache.SCHEMA_VERSION,
    val apkPath: String,
    val apkSize: Long,
    val apkLastModified: Long,
    val splitMeta: String = "",
    val oatMeta: String = "",
)

internal object WallpaperAbiCache {
    const val SCHEMA_VERSION = 1
    const val CACHE_RELATIVE_PATH = "no_backup/maga_wallpaper_abi_cache.properties"

    private const val PROP_MARKER = "cacheMarker"
    private const val PROP_SCHEMA = "schemaVersion"
    private const val PROP_APK_PATH = "apkPath"
    private const val PROP_APK_SIZE = "apkSize"
    private const val PROP_APK_MTIME = "apkLastModified"
    private const val PROP_SPLIT_META = "splitMeta"
    private const val PROP_OAT_META = "oatMeta"
    private const val SYM_PREFIX = "sym."

    fun cacheFileFor(deviceProtectedDataDir: String?): File? {
        val dir = deviceProtectedDataDir?.takeIf { it.isNotBlank() } ?: return null
        return File(dir, CACHE_RELATIVE_PATH)
    }

    fun fingerprintFor(apkFile: File, splitFiles: List<File> = emptyList()): ApkFingerprint? {
        if (!apkFile.isFile) return null
        val splits = splitFiles
            .filter { it.isFile }
            .sortedBy { it.path }
            .joinToString("|") { "${it.path}:${it.length()}:${it.lastModified()}" }
        val oats = WallpaperDexScanner.findVdexFilesForApk(apkFile)
            .sortedBy { it.path }
            .joinToString("|") { "${it.path}:${it.length()}:${it.lastModified()}" }
        return ApkFingerprint(
            schemaVersion = SCHEMA_VERSION,
            apkPath = apkFile.path,
            apkSize = apkFile.length(),
            apkLastModified = apkFile.lastModified(),
            splitMeta = splits,
            oatMeta = oats,
        )
    }

    fun read(cacheFile: File, expected: ApkFingerprint): WallpaperSymbolMap? = runCatching {
        if (!cacheFile.isFile) return null
        val props = Properties().apply {
            cacheFile.inputStream().use { load(it) }
        }
        if (props.getProperty(PROP_MARKER) != "1") return null
        if (props.getProperty(PROP_SCHEMA)?.toIntOrNull() != expected.schemaVersion) return null
        if (props.getProperty(PROP_APK_PATH) != expected.apkPath) return null
        if (props.getProperty(PROP_APK_SIZE)?.toLongOrNull() != expected.apkSize) return null
        if (props.getProperty(PROP_APK_MTIME)?.toLongOrNull() != expected.apkLastModified) return null
        if (props.getProperty(PROP_SPLIT_META, "") != expected.splitMeta) return null
        if (props.getProperty(PROP_OAT_META, "") != expected.oatMeta) return null

        fun sym(key: String): String? {
            val raw = props.getProperty(SYM_PREFIX + key) ?: return null
            if (raw.isBlank() || raw.any { it.isWhitespace() || it.isISOControl() }) {
                throw IllegalArgumentException("Corrupt cached symbol for $key")
            }
            return raw
        }

        WallpaperSymbolMap(
            engineInstallMethod = sym(WallpaperSymbolMap.KEY_ENGINE_INSTALL),
            desktopFactoryMethod = sym(WallpaperSymbolMap.KEY_DESKTOP_FACTORY),
            getEffectMethod = sym(WallpaperSymbolMap.KEY_GET_EFFECT),
            scrollSettingMethod = sym(WallpaperSymbolMap.KEY_SCROLL_SETTING),
            setScrollSpanMethod = sym(WallpaperSymbolMap.KEY_SET_SCROLL_SPAN),
            suppressOffsetsMethod = sym(WallpaperSymbolMap.KEY_SUPPRESS_OFFSETS),
            imageUpdateJobClass = sym(WallpaperSymbolMap.KEY_IMAGE_UPDATE_JOB),
            imageSourceField = sym(WallpaperSymbolMap.KEY_IMAGE_SOURCE),
            panCheckMethod = sym(WallpaperSymbolMap.KEY_PAN_CHECK),
            cropStepCalcMethod = sym(WallpaperSymbolMap.KEY_CROP_STEP_CALC),
            cropStepField = sym(WallpaperSymbolMap.KEY_CROP_STEP),
            pagesField = sym(WallpaperSymbolMap.KEY_PAGES),
            drawFrameMethod = sym(WallpaperSymbolMap.KEY_DRAW_FRAME),
            idleTeardownField = sym(WallpaperSymbolMap.KEY_IDLE_TEARDOWN),
            cacheReleaseField = sym(WallpaperSymbolMap.KEY_CACHE_RELEASE),
            setKeyguardLockedMethod = sym(WallpaperSymbolMap.KEY_SET_KEYGUARD_LOCKED),
            shaderInstanceMethod = sym(WallpaperSymbolMap.KEY_SHADER_INSTANCE),
            shaderIdMethod = sym(WallpaperSymbolMap.KEY_SHADER_ID),
        )
    }.getOrNull()

    fun write(cacheFile: File, fingerprint: ApkFingerprint, symbols: WallpaperSymbolMap): Boolean = runCatching {
        val props = Properties().apply {
            setProperty(PROP_MARKER, "1")
            setProperty(PROP_SCHEMA, fingerprint.schemaVersion.toString())
            setProperty(PROP_APK_PATH, fingerprint.apkPath)
            setProperty(PROP_APK_SIZE, fingerprint.apkSize.toString())
            setProperty(PROP_APK_MTIME, fingerprint.apkLastModified.toString())
            setProperty(PROP_SPLIT_META, fingerprint.splitMeta)
            setProperty(PROP_OAT_META, fingerprint.oatMeta)
            for ((key, value) in symbols.allEntries()) {
                if (value != null) setProperty(SYM_PREFIX + key, value)
            }
        }
        val parent = cacheFile.absoluteFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmp = File.createTempFile("${cacheFile.name}.", ".tmp", parent)
        try {
            tmp.outputStream().use { props.store(it, "MAGA MiWallpaper ABI cache") }
            try {
                Files.move(tmp.toPath(), cacheFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), cacheFile.toPath(), REPLACE_EXISTING)
            }
        } finally {
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun invalidate(cacheFile: File) {
        runCatching { if (cacheFile.exists()) cacheFile.delete() }
    }
}
