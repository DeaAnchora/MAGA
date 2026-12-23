package io.maga.hyperos.dualwallpaper

import android.app.BroadcastOptions
import android.content.*
import android.os.Bundle
import android.provider.Settings
import io.maga.hyperos.core.ConfigStore
import io.maga.hyperos.pageblur.WALLPAPER

internal object DualWallpaperStore {
    private fun prefs(c: Context) = c.getSharedPreferences(DUAL_WALLPAPER_PREFS, Context.MODE_PRIVATE)
    fun hasLocalConfig(c: Context): Boolean = prefs(c).all.isNotEmpty()
    fun read(c: Context): DualWallpaperConfig {
        val local = prefs(c)
        if (local.all.isNotEmpty()) return DualWallpaperConfig.from(local)
        val global = runCatching {
            Settings.Global.getString(c.contentResolver, GLOBAL_DUAL_WALLPAPER_CONFIG)
        }.getOrNull()
        return DualWallpaperConfig.fromJsonString(global) ?: DualWallpaperConfig()
    }
    fun write(c: Context, config: DualWallpaperConfig) {
        config.write(prefs(c))
        val appContext = c.applicationContext ?: c
        val json = config.toJsonString()
        ConfigStore.APP_WRITER.execute {
            runCatching {
                if (ConfigStore.hasWritePermission(appContext)) {
                    Settings.Global.putString(appContext.contentResolver, GLOBAL_DUAL_WALLPAPER_CONFIG, json)
                }
            }
        }
        send(c,ACTION_DUAL_WALLPAPER_CHANGED,config)
    }
    fun send(c: Context, action: String, config: DualWallpaperConfig? = null, reply: ((Bundle?) -> Unit)? = null) {
        val intent = Intent(action).setPackage(WALLPAPER)
        if (config != null) {
            intent.putExtra("config",config.bundle())
            for (o in WallpaperOrientation.entries) if (config.version(o).isNotEmpty()) {
                runCatching { c.grantUriPermission(WALLPAPER,DualWallpaperAssets.assetUri(o),Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
        val receiver = reply?.let { callback -> object: BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                callback(if (resultCode == DUAL_ACK) getResultExtras(false) else null)
            }
        } }
        c.sendOrderedBroadcast(intent,null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
            receiver,null,0,null,null)
    }
}
