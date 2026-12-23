package io.maga.hyperos.pageblur.xposed

import org.junit.Assert.*
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class WallpaperDexScannerTest {
    @get:Rule val temp = TemporaryFolder()

    private val kpadApk: File? = System.getenv("MAGA_TEST_MIWALLPAPER_APK")
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)

    @Test fun scansRealMiWallpaperKpadApk() {
        val apk = kpadApk
        Assume.assumeTrue("Set MAGA_TEST_MIWALLPAPER_APK to run real MiWallpaper APK test", apk != null && apk.isFile)

        val startNs = System.nanoTime()
        val symbols = WallpaperDexScanner.scanApk(apk!!)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertNotNull("Expected non-null symbol map from real MiWallpaper APK", symbols)
        val map = symbols!!
        println("WallpaperDexScanner K Pad: scanMs=${elapsedMs}ms, resolved=${map.resolvedCount()}/18, map=$map")

        assertEquals("a", map.engineInstallMethod)
        assertEquals("b", map.desktopFactoryMethod)
        assertEquals("i", map.getEffectMethod)
        assertEquals("p", map.scrollSettingMethod)
        assertEquals("y", map.setScrollSpanMethod)
        assertEquals("e", map.suppressOffsetsMethod)
        assertEquals("com.miui.miwallpaper.utils.f", map.imageUpdateJobClass)
        assertEquals("C", map.imageSourceField)
        assertEquals("c0", map.panCheckMethod)
        assertEquals("e0", map.cropStepCalcMethod)
        assertEquals("A", map.pagesField)
        assertEquals("z", map.cropStepField)
        assertEquals("M", map.drawFrameMethod)
        assertEquals("p", map.idleTeardownField)
        assertEquals("v", map.cacheReleaseField)
        assertEquals("M", map.setKeyguardLockedMethod)
        assertEquals("p", map.shaderInstanceMethod)
        assertEquals("y", map.shaderIdMethod)
        assertEquals(18, map.resolvedCount())
    }

    @Test fun vdexFallbackScansRealDexStrippedApk() {
        val apk = kpadApk
        Assume.assumeTrue("Set MAGA_TEST_MIWALLPAPER_APK to run real MiWallpaper VDEX fallback test", apk != null && apk.isFile)

        val rawDex = ZipFile(apk!!).use { zip ->
            val entry = zip.getEntry("classes.dex")
            assertNotNull(entry)
            zip.getInputStream(entry).use { it.readBytes() }
        }

        val appDir = temp.newFolder("MiWallpaper")
        val strippedApk = File(appDir, "MiWallpaper.apk")
        ZipOutputStream(strippedApk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00))
            zos.closeEntry()
        }

        val vdexFile = File(appDir, "oat/arm64/MiWallpaper.vdex").apply {
            parentFile?.mkdirs()
            val prefix = "vdex027\u0000noise_dex\n039\u0000bad_header".toByteArray(Charsets.US_ASCII)
            val suffix = ByteArray(64) { 0x5A }
            writeBytes(prefix + rawDex + suffix)
        }
        assertTrue(vdexFile.isFile)

        val symbols = WallpaperDexScanner.scanApk(strippedApk)
        assertNotNull("Expected VDEX fallback to resolve symbols for dex-stripped APK", symbols)
        val map = symbols!!
        assertEquals(18, map.resolvedCount())
        assertEquals("a", map.engineInstallMethod)
        assertEquals("com.miui.miwallpaper.utils.f", map.imageUpdateJobClass)
        assertEquals("c0", map.panCheckMethod)
        assertEquals("e0", map.cropStepCalcMethod)
        assertEquals("M", map.setKeyguardLockedMethod)
        assertEquals("y", map.shaderIdMethod)
    }

    @Test fun vdexExtractorFindsValidEmbeddedDexSlicesAndSkipsCorruptMagic() {
        val fakeDex1 = buildSyntheticMinimalDexHeader(totalSize = 0x90)
        val fakeDex2 = buildSyntheticMinimalDexHeader(totalSize = 0xA4)
        val corruptMagic = "dex\n039\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(0x70) { 0x11 }
        val payload = ByteArray(19) { 0x7F } + corruptMagic + fakeDex1 + ByteArray(13) + fakeDex2 + ByteArray(7)

        val slices = WallpaperDexScanner.extractDexSlicesFromVdex(payload)
        assertEquals(2, slices.size)
        assertEquals(0x90, slices[0].length)
        assertEquals(0xA4, slices[1].length)
    }

    @Test fun findVdexPrefersMatchingApkBaseName() {
        val appDir = temp.newFolder("AppRoot")
        val apk = File(appDir, "MiWallpaper.apk").apply { writeBytes(ByteArray(4)) }
        val oat = File(appDir, "oat/arm64").apply { mkdirs() }
        val other = File(oat, "Other.vdex").apply { writeBytes(ByteArray(4)) }
        val matching = File(oat, "MiWallpaper.vdex").apply { writeBytes(ByteArray(4)) }

        assertEquals(listOf(matching), WallpaperDexScanner.findVdexFilesForApk(apk))
        assertTrue(other.isFile)
    }

    @Test fun scanCorruptOrDexlessApkReturnsNullSafely() {
        val badApk = temp.newFile("broken.apk").apply { writeText("not a zip") }
        assertNull(WallpaperDexScanner.scanApk(badApk))

        val emptyZip = temp.newFile("empty.apk")
        ZipOutputStream(emptyZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("resources.arsc"))
            zos.write(ByteArray(16))
            zos.closeEntry()
        }
        assertNull(WallpaperDexScanner.scanApk(emptyZip))
    }

    private fun buildSyntheticMinimalDexHeader(totalSize: Int): ByteArray {
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n039\u0000".toByteArray(Charsets.US_ASCII))
        buf.putInt(0x20, totalSize) // file_size
        buf.putInt(0x24, 0x70) // header_size
        buf.putInt(0x28, 0x12345678) // endian_tag
        buf.putInt(0x3C, 0x70) // string_ids_off
        buf.putInt(0x44, 0x70) // type_ids_off
        buf.putInt(0x64, 0) // class_defs_off
        return buf.array()
    }
}
