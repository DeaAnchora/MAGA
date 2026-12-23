package io.maga.hyperos.pageblur.xposed

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WallpaperAbiCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private val sampleSymbols = WallpaperSymbolMap(
        engineInstallMethod = "a",
        desktopFactoryMethod = "b",
        getEffectMethod = "i",
        scrollSettingMethod = "p",
        setScrollSpanMethod = "y",
        suppressOffsetsMethod = "e",
        imageUpdateJobClass = "com.miui.miwallpaper.utils.f",
        imageSourceField = "C",
        panCheckMethod = "c0",
        cropStepCalcMethod = "e0",
        cropStepField = "z",
        pagesField = "A",
        drawFrameMethod = "M",
        idleTeardownField = "p",
        cacheReleaseField = "v",
        setKeyguardLockedMethod = "M",
        shaderInstanceMethod = "p",
        shaderIdMethod = "y",
    )

    @Test fun roundTripPreservesAllSymbolsAndNullableEntries() {
        val apk = temp.newFile("MiWallpaper.apk").apply { writeText("apk-v1") }
        val fp = WallpaperAbiCache.fingerprintFor(apk)!!
        val cacheFile = File(temp.root, "de/no_backup/maga_wallpaper_abi_cache.properties")

        assertTrue(WallpaperAbiCache.write(cacheFile, fp, sampleSymbols))
        assertTrue(cacheFile.isFile)
        assertEquals(sampleSymbols, WallpaperAbiCache.read(cacheFile, fp))

        val partial = sampleSymbols.copy(panCheckMethod = null, cropStepField = null, imageUpdateJobClass = null)
        assertTrue(WallpaperAbiCache.write(cacheFile, fp, partial))
        assertEquals(partial, WallpaperAbiCache.read(cacheFile, fp))
        assertEquals(listOf(cacheFile.name), cacheFile.parentFile?.list()?.toList())
    }

    @Test fun invalidatesOnFingerprintChanges() {
        val apk = temp.newFile("MiWallpaper.apk").apply { writeText("apk-v1") }
        val fp = WallpaperAbiCache.fingerprintFor(apk)!!
        val cacheFile = File(temp.root, "cache.properties")
        assertTrue(WallpaperAbiCache.write(cacheFile, fp, sampleSymbols))

        assertNull("Size change must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(apkSize = fp.apkSize + 1)))
        assertNull("Mtime change must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(apkLastModified = fp.apkLastModified + 1000)))
        assertNull("Path change must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(apkPath = fp.apkPath + ".alt")))
        assertNull("Schema bump must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(schemaVersion = fp.schemaVersion + 1)))
        assertNull("Split metadata change must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(splitMeta = "split.apk:10:20")))
        assertNull("Oat metadata change must invalidate", WallpaperAbiCache.read(cacheFile, fp.copy(oatMeta = "app.vdex:10:20")))
        assertEquals(sampleSymbols, WallpaperAbiCache.read(cacheFile, fp))
    }

    @Test fun corruptEmptyAndMalformedCacheFilesAreIgnored() {
        val apk = temp.newFile("MiWallpaper.apk").apply { writeText("apk-v1") }
        val fp = WallpaperAbiCache.fingerprintFor(apk)!!
        val cacheFile = temp.newFile("cache.properties")

        for (content in listOf(
            "",
            "garbage",
            "schemaVersion=${fp.schemaVersion}\napkPath=${fp.apkPath}\napkSize=${fp.apkSize}\napkLastModified=${fp.apkLastModified}",
            "cacheMarker=1\nschemaVersion=bad\napkPath=${fp.apkPath}",
            "cacheMarker=1\nschemaVersion=${fp.schemaVersion}\napkPath=${fp.apkPath}\napkSize=${fp.apkSize}\napkLastModified=${fp.apkLastModified}\nsym.panCheck=bad value",
            "cacheMarker=1\nschemaVersion=\\uZZZZ",
        )) {
            cacheFile.writeText(content)
            assertNull("Corrupt content should return null: $content", WallpaperAbiCache.read(cacheFile, fp))
        }
    }

    @Test fun invalidateDeletesCacheFile() {
        val apk = temp.newFile("MiWallpaper.apk").apply { writeText("apk-v1") }
        val fp = WallpaperAbiCache.fingerprintFor(apk)!!
        val cacheFile = File(temp.root, "sub/cache.properties")
        assertTrue(WallpaperAbiCache.write(cacheFile, fp, sampleSymbols))
        assertTrue(cacheFile.exists())

        WallpaperAbiCache.invalidate(cacheFile)
        assertFalse(cacheFile.exists())
        // Idempotent when already deleted.
        WallpaperAbiCache.invalidate(cacheFile)
    }
}
