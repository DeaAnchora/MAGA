package io.maga.hyperos.pageblur

import android.content.Context
import android.provider.Settings
import io.maga.hyperos.core.ConfigStore

object PageBlurStore {
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun hasLocalConfig(c: Context): Boolean = prefs(c).all.isNotEmpty()

    fun read(c: Context): Config {
        val local = prefs(c)
        if (local.all.isNotEmpty()) return Config.from(local)
        val global = runCatching {
            Settings.Global.getString(c.contentResolver, GLOBAL_PAGE_BLUR_CONFIG)
        }.getOrNull()
        Config.fromJsonString(global)?.let { return it }
        val lockPanGlobal = runCatching {
            Settings.Global.getString(c.contentResolver, GLOBAL_LOCK_PAN)
        }.getOrNull()
        return if (lockPanGlobal == "0") Config(lockPan = false) else Config()
    }

    fun write(c: Context, config: Config) {
        config.write(prefs(c))
        syncGlobal(c, config)
    }

    fun syncGlobal(c: Context, config: Config) {
        val appContext = c.applicationContext ?: c
        val lockPan = if (config.enabled && config.lockPan) "1" else "0"
        val json = config.toJsonString()
        ConfigStore.APP_WRITER.execute {
            runCatching {
                if (ConfigStore.hasWritePermission(appContext)) {
                    val cr = appContext.contentResolver
                    Settings.Global.putString(cr, GLOBAL_LOCK_PAN, lockPan)
                    Settings.Global.putString(cr, GLOBAL_PAGE_BLUR_CONFIG, json)
                }
            }
        }
    }
}
