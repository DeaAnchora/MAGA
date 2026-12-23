package io.maga.hyperos.pageblur

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PageBlurBootCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `snapshot round trips and can be atomically replaced`() {
        val file = File(temp.root, "de/maga_page_blur/config.properties")
        assertNull(readDirectBootPageBlurConfig(file))

        val initial = Config(
            enabled = true,
            maxRadius = 64,
            curve = Curve.EASE_OUT_CUBIC,
            pageBlurStates = "0101",
            blurBeyond = false,
            lockPan = false,
            smoothLight = false,
            debug = true,
            keepSpan = false,
            darkening = 55,
        )
        writeDirectBootPageBlurConfig(file, initial)
        assertEquals(initial, readDirectBootPageBlurConfig(file))

        val updated = initial.copy(enabled = false, maxRadius = 20, pageBlurStates = "111", keepSpan = true)
        writeDirectBootPageBlurConfig(file, updated)
        assertEquals(updated, readDirectBootPageBlurConfig(file))
        assertEquals(listOf(file.name), file.parentFile?.list()?.toList())
    }

    @Test fun `failed atomic write preserves existing snapshot and cleans temp files`() {
        val file = File(temp.root, "config.properties")
        val initial = Config(enabled = true, maxRadius = 80, pageBlurStates = "0110")
        writeDirectBootPageBlurConfig(file, initial)

        assertThrows(IOException::class.java) {
            file.replacePageBlurBootFile {
                it.writeText("enabled=false")
                throw IOException("interrupted")
            }
        }
        assertEquals(initial, readDirectBootPageBlurConfig(file))
        assertEquals(listOf(file.name), temp.root.list()?.toList())
    }

    @Test fun `corrupt or incomplete snapshot returns null`() {
        val file = temp.newFile("config.properties")
        for (text in listOf("", "garbage", "maxRadius=50", "enabled=true\ncurve=\\uZZZZ")) {
            file.writeText(text)
            assertNull("Expected null for text: $text", readDirectBootPageBlurConfig(file))
        }
    }
}
