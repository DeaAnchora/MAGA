package io.maga.hyperos.interconnect

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import java.util.concurrent.TimeUnit

object InterconnectStore {
    val uri: Uri get() = Settings.Global.getUriFor(INTERCONNECT_SETTINGS_KEY)

    fun read(context: Context): InterconnectConfig =
        InterconnectConfig.decode(
            Settings.Global.getString(context.contentResolver, INTERCONNECT_SETTINGS_KEY),
        )

    @Synchronized
    fun write(context: Context, config: InterconnectConfig): Boolean {
        val normalized = config.normalized()
        val raw = normalized.toJson().toString()
        if (read(context) == normalized) return true
        try {
            if (Settings.Global.putString(context.contentResolver, INTERCONNECT_SETTINGS_KEY, raw) &&
                read(context) == normalized
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command; raw only contains validated JSON tokens.
        }
        if (raw.contains('\'')) return false
        return runSu("settings put global $INTERCONNECT_SETTINGS_KEY '$raw'") && read(context) == normalized
    }

    fun readRealBuildRegion(): String = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        val get = sp.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, InterconnectPolicy.PROP_BUILD_REGION, "") as? String).orEmpty().trim()
    }.getOrDefault("")

    fun pingPackage(context: Context, targetPackage: String, onResult: (Bundle?) -> Unit) {
        val reply = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onResult(if (resultCode == INTERCONNECT_ACK) getResultExtras(false) else null)
            }
        }
        runCatching {
            context.sendOrderedBroadcast(
                Intent(ACTION_INTERCONNECT_PING).setPackage(targetPackage),
                null,
                BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                reply,
                null,
                0,
                null,
                null,
            )
        }.onFailure { onResult(null) }
    }

    /**
     * Force-stops all 5 interconnect & trust packages in a single root shell invocation so
     * native/Java hooks reload cleanly with the latest settings.
     */
    fun forceStopInterconnectServices(): Int {
        val script = INTERCONNECT_SCOPE_PACKAGES.joinToString("\n") { pkg ->
            "am force-stop $pkg && echo MAGA_STOPPED:$pkg"
        }
        return runCatching {
            val child = ProcessBuilder("su", "-c", script)
                .redirectErrorStream(true)
                .start()
            try {
                val output = child.inputStream.bufferedReader().use { it.readText() }
                if (!child.waitFor(20, TimeUnit.SECONDS)) {
                    child.destroyForcibly()
                    return@runCatching 0
                }
                output.lineSequence().count { it.startsWith("MAGA_STOPPED:") }
            } finally {
                child.destroy()
            }
        }.getOrDefault(0)
    }

    private fun runSu(command: String): Boolean = runCatching {
        val child = ProcessBuilder("su", "-c", command).start()
        try {
            child.waitFor(12, TimeUnit.SECONDS) && child.exitValue() == 0
        } finally {
            child.destroy()
        }
    }.getOrDefault(false)
}
