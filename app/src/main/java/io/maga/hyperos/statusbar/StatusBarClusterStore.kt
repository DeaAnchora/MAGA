package io.maga.hyperos.statusbar

import android.content.Context
import android.net.Uri
import android.provider.Settings
import java.util.concurrent.TimeUnit

/** One Global key so a SystemUI observer sees the entire config change together. */
object StatusBarClusterStore {
    const val KEY = "maga_statusbar_cluster"
    val uri: Uri get() = Settings.Global.getUriFor(KEY)

    fun read(context: Context): StatusBarClusterConfig =
        StatusBarClusterConfig.decode(Settings.Global.getString(context.contentResolver, KEY))

    @Synchronized
    fun write(context: Context, config: StatusBarClusterConfig): Boolean {
        val next = config.normalized()
        val raw = next.toJson().toString()
        if (read(context) == next) return true
        try {
            if (Settings.Global.putString(context.contentResolver, KEY, raw) && read(context) == next) return true
        } catch (_: SecurityException) {
            // Same permission/Root path as the toolbox settings. Only typed codec output is sent.
        }
        return runCatching {
            val child = ProcessBuilder("su", "-c", "settings put global $KEY '$raw'").start()
            try { child.waitFor(12, TimeUnit.SECONDS) && child.exitValue() == 0 && read(context) == next }
            finally { child.destroy() }
        }.getOrDefault(false)
    }
}
