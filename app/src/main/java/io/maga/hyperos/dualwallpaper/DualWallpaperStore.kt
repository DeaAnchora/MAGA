package io.maga.hyperos.dualwallpaper

import android.app.BroadcastOptions
import android.content.*
import android.os.Bundle
import io.maga.hyperos.pageblur.WALLPAPER

internal object DualWallpaperStore {
    @Suppress("DEPRECATION")
    private fun prefs(c: Context) = runCatching {
        c.getSharedPreferences(DUAL_WALLPAPER_PREFS,Context.MODE_WORLD_READABLE)
    }.getOrElse { c.getSharedPreferences(DUAL_WALLPAPER_PREFS,Context.MODE_PRIVATE) }
    fun read(c: Context) = DualWallpaperConfig.from(prefs(c))
    fun write(c: Context, config: DualWallpaperConfig) {
        config.write(prefs(c))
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
