package io.maga.hyperos.pageblur

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties

internal fun File.replacePageBlurBootFile(write: (File) -> Unit) {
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

internal fun readDirectBootPageBlurConfig(file: File): Config? = runCatching {
    if (!file.isFile) return null
    val properties = Properties().apply { file.inputStream().use { load(it) } }
    if (properties.containsKey("enabled")) Config.fromProperties(properties) else null
}.getOrNull()

internal fun writeDirectBootPageBlurConfig(file: File, config: Config) = file.replacePageBlurBootFile { tmp ->
    tmp.outputStream().use { config.toProperties().store(it, null) }
}
