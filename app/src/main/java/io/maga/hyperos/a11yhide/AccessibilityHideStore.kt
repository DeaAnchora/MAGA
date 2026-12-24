package io.maga.hyperos.a11yhide

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import java.util.concurrent.TimeUnit

object AccessibilityHideStore {
    private val STRICT_PACKAGE_REGEX = Regex("^[a-zA-Z0-9._]+$")

    val uri: Uri get() = Settings.Global.getUriFor(A11Y_HIDE_SETTINGS_KEY)

    fun read(context: Context): AccessibilityHideConfig =
        AccessibilityHideConfig.decode(
            Settings.Global.getString(context.contentResolver, A11Y_HIDE_SETTINGS_KEY),
        )

    @Synchronized
    fun write(context: Context, config: AccessibilityHideConfig): Boolean {
        val normalized = config.normalized()
        val raw = normalized.toJson().toString()
        if (read(context) == normalized) return true
        try {
            if (Settings.Global.putString(context.contentResolver, A11Y_HIDE_SETTINGS_KEY, raw) &&
                read(context) == normalized
            ) {
                return true
            }
        } catch (_: SecurityException) {
            // Fall through to root settings command; raw only contains validated JSON tokens.
        }
        if (raw.contains('\'')) return false
        return runSu("settings put global $A11Y_HIDE_SETTINGS_KEY '$raw'") && read(context) == normalized
    }

    fun ping(context: Context, onResult: (Bundle?) -> Unit) {
        val reply = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onResult(if (resultCode == A11Y_HIDE_ACK) getResultExtras(false) else null)
            }
        }
        runCatching {
            context.sendOrderedBroadcast(
                Intent(ACTION_A11Y_HIDE_PING).setPackage("android"),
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
     * Force-stops validated packages in a single root shell invocation so changes apply
     * immediately to running apps without triggering repeated root toasts.
     */
    fun forceStopPackages(packages: Collection<String>): Int {
        val targets = packages
            .asSequence()
            .map { it.trim() }
            .filter {
                it.isNotEmpty() &&
                    STRICT_PACKAGE_REGEX.matches(it) &&
                    AccessibilityHideConfig.isAllowedPackage(it)
            }
            .distinct()
            .sorted()
            .toList()
        if (targets.isEmpty()) return 0

        val script = targets.joinToString("\n") { pkg ->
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
