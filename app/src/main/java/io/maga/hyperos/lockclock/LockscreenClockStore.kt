package io.maga.hyperos.lockclock

import android.app.BroadcastOptions
import android.content.*
import android.os.Bundle
import android.provider.Settings
import java.util.concurrent.TimeUnit

object LockscreenClockStore {
    val uri get() = Settings.Global.getUriFor(LOCK_CLOCK_SETTINGS_KEY)
    fun read(context: Context) = LockscreenClockConfig.decode(
        Settings.Global.getString(context.contentResolver, LOCK_CLOCK_SETTINGS_KEY))

    @Synchronized
    fun write(context: Context, config: LockscreenClockConfig): Boolean {
        val next = config.normalized()
        val raw = next.toJson().toString()
        if (read(context) != next) {
            val saved = try {
                Settings.Global.putString(context.contentResolver, LOCK_CLOCK_SETTINGS_KEY, raw)
            } catch (_: SecurityException) {
                // Only the fixed key and typed booleans/integers from our codec enter the command.
                runCatching {
                    val child = ProcessBuilder("su", "-c", "settings put global $LOCK_CLOCK_SETTINGS_KEY '$raw'").start()
                    try { child.waitFor(12, TimeUnit.SECONDS) && child.exitValue() == 0 }
                    finally { child.destroy() }
                }.getOrDefault(false)
            }
            if (!saved || read(context) != next) return false
        }
        // A failed fast-path broadcast must not undo a committed observer update.
        runCatching { send(context, Intent(ACTION_LOCK_CLOCK_CHANGED).putExtra("config", next.toBundle()), null) }
        return true
    }

    fun ping(context: Context, onResult: (Bundle?) -> Unit) {
        val reply = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onResult(if (resultCode == LOCK_CLOCK_ACK) getResultExtras(false) else null)
            }
        }
        runCatching { send(context, Intent(ACTION_LOCK_CLOCK_PING), reply) }.onFailure { onResult(null) }
    }

    private fun send(context: Context, intent: Intent, receiver: BroadcastReceiver?) {
        context.sendOrderedBroadcast(intent.setPackage("com.android.systemui"), null,
            BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(), receiver, null, 0, null, null)
    }
}
