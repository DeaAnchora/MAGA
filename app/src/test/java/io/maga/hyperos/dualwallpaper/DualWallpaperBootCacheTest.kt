package io.maga.hyperos.dualwallpaper

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DualWallpaperBootCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun currentOrientationFirst() {
        val portrait = WallpaperOrientation.PORTRAIT
        val landscape = WallpaperOrientation.LANDSCAPE
        assertEquals(listOf(portrait, landscape), orientationSyncOrder(portrait))
        assertEquals(listOf(landscape, portrait), orientationSyncOrder(landscape))
    }

    @Test fun snapshotCanBeDisabledAndReplaced() {
        val file = File(temp.root, "de/config.properties")
        assertNull(readDirectBootConfigFile(file))
        val config = DualWallpaperConfig(enabled = true, portraitVersion = "af", landscapeVersion = "01")
        writeDirectBootConfigFile(file, config)
        assertEquals(config, readDirectBootConfigFile(file))
        val disabled = config.copy(enabled = false)
        writeDirectBootConfigFile(file, disabled)
        assertEquals(disabled, readDirectBootConfigFile(file))
        assertEquals(listOf(file.name), file.parentFile?.list()?.toList())
    }

    @Test fun failedWritePreservesSnapshot() {
        val file = File(temp.root, "config.properties")
        val config = DualWallpaperConfig(enabled = true)
        writeDirectBootConfigFile(file, config)
        assertThrows(IOException::class.java) {
            file.replaceBootFile { it.writeText("enabled=false"); throw IOException("interrupted") }
        }
        assertEquals(config, readDirectBootConfigFile(file))
        assertEquals(listOf(file.name), temp.root.list()?.toList())
    }

    @Test fun corruptSnapshotIsIgnored() {
        val file = temp.newFile("config.properties")
        for (text in listOf("", "garbage", "enabled=true\nstyle=\\uZZZZ")) {
            file.writeText(text)
            assertNull(readDirectBootConfigFile(file))
        }
    }

    @Test fun matchingLegacyImageMovesToDeviceStorage() {
        val ce = temp.newFolder("ce")
        val de = File(temp.root, "de")
        File(ce, "versions.properties").writeText("LANDSCAPE=abc")
        val source = File(ce, "landscape.jpg").apply { writeText("image") }
        assertTrue(migrateLegacyCachedImage(ce, de, WallpaperOrientation.LANDSCAPE, "abc"))
        assertEquals("image", File(de, "landscape.jpg").readText())
        assertFalse(source.exists())
    }

    @Test fun staleLegacyImageCannotReplaceDeviceImage() {
        val ce = temp.newFolder("ce")
        val de = temp.newFolder("de")
        File(ce, "versions.properties").writeText("PORTRAIT=abc\nLANDSCAPE=def")
        val source = File(ce, "portrait.jpg").apply { writeText("old") }
        val target = File(de, "portrait.jpg").apply { writeText("current") }
        assertFalse(migrateLegacyCachedImage(ce, de, WallpaperOrientation.PORTRAIT, "def"))
        assertEquals("current", target.readText())
        assertEquals("old", source.readText())
    }
}
