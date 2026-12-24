package io.maga.hyperos.assistant

import android.content.Context
import android.provider.Settings
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object XiaoAiBackgroundController {
    private const val PREFS_NAME = "maga_xiaoai_bg_snapshot"
    private const val KEY_SNAPSHOT_JSON = "baseline_snapshot_json"
    private const val KEY_ASSISTANT = "assistant"
    private const val INSPECT_TIMEOUT_SECONDS = 12L
    private const val MUTATE_TIMEOUT_SECONDS = 18L

    data class ActionResult(
        val ok: Boolean,
        val status: XiaoAiBackgroundStatus?,
        val message: String,
    )

    private data class ShellResult(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasSnapshot(context: Context): Boolean = loadSnapshot(context) != null

    fun loadSnapshot(context: Context): XiaoAiBackgroundSnapshot? =
        XiaoAiBackgroundSnapshot.decode(prefs(context).getString(KEY_SNAPSHOT_JSON, null))

    @Synchronized
    fun saveSnapshotIfAbsent(context: Context, snapshot: XiaoAiBackgroundSnapshot): Boolean {
        if (hasSnapshot(context)) return true
        return prefs(context).edit()
            .putString(KEY_SNAPSHOT_JSON, snapshot.toJson().toString())
            .commit()
    }

    @Synchronized
    fun clearSnapshot(context: Context) {
        prefs(context).edit().remove(KEY_SNAPSHOT_JSON).commit()
    }

    fun inspect(context: Context): XiaoAiBackgroundStatus {
        val app = context.applicationContext
        val rawAssistant = runCatching {
            Settings.Secure.getString(app.contentResolver, KEY_ASSISTANT)
        }.getOrNull()
        val protectedPkg = XiaoAiBackgroundPolicy.extractProtectedAssistantPackage(rawAssistant)
        val snapshotExists = hasSnapshot(app)
        val script = XiaoAiBackgroundPolicy.buildInspectScript(protectedPkg)
        val result = runRootScript(script, INSPECT_TIMEOUT_SECONDS)
        if (result.exitCode != 0) {
            return XiaoAiBackgroundStatus(
                hasRoot = false,
                hasSnapshot = snapshotExists,
                protectedAssistantPackage = protectedPkg,
                error = result.stderr.trim().ifEmpty { "未获取 Root 权限" },
            )
        }
        return XiaoAiBackgroundPolicy.parseInspectOutput(
            output = result.stdout,
            protectedAssistantComponentOrPkg = protectedPkg,
            hasSnapshot = snapshotExists,
        )
    }

    @Synchronized
    fun applyRestriction(context: Context): ActionResult {
        val app = context.applicationContext
        val before = inspect(app)
        if (!before.hasRoot) {
            return ActionResult(
                ok = false,
                status = before,
                message = "未获取 Root 权限，无法精简超级小爱后台",
            )
        }
        if (!hasSnapshot(app)) {
            val captured = before.toSnapshot(System.currentTimeMillis())
            if (!saveSnapshotIfAbsent(app, captured)) {
                return ActionResult(
                    ok = false,
                    status = before,
                    message = "无法保存开启前快照，已取消修改以防无法还原",
                )
            }
        }
        val protectedToApply = before.protectedAssistantPackage?.takeIf { before.protectedAssistantInstalled }
        val script = XiaoAiBackgroundPolicy.buildApplyScript(
            installedXiaoAiPackages = before.installedXiaoAiPackages,
            protectedAssistantComponentOrPkg = protectedToApply,
        )
        val exec = runRootScript(script, MUTATE_TIMEOUT_SECONDS)
        val after = runCatching { inspect(app) }.getOrNull()
        if (exec.exitCode != 0 || !exec.stdout.contains(XIAOAI_APPLY_DONE_MARKER)) {
            return ActionResult(
                ok = false,
                status = after,
                message = "应用超级小爱后台精简失败，请检查 Root 授权",
            )
        }
        val msg = if (after?.protectedAssistantGuarded == true) {
            "已精简超级小爱后台并护航默认助理"
        } else {
            "已精简超级小爱后台"
        }
        return ActionResult(ok = true, status = after, message = msg)
    }

    @Synchronized
    fun restoreFromSnapshot(context: Context): ActionResult {
        val app = context.applicationContext
        val snapshot = loadSnapshot(app)
        val before = inspect(app)
        if (!before.hasRoot) {
            return ActionResult(
                ok = false,
                status = before,
                message = "未获取 Root 权限，无法恢复后台策略",
            )
        }
        val script = XiaoAiBackgroundPolicy.buildRestoreScript(
            snapshot = snapshot,
            installedXiaoAiPackages = before.installedXiaoAiPackages,
        )
        val exec = runRootScript(script, MUTATE_TIMEOUT_SECONDS)
        if (exec.exitCode != 0 || !exec.stdout.contains(XIAOAI_RESTORE_DONE_MARKER)) {
            val afterFail = runCatching { inspect(app) }.getOrNull()
            return ActionResult(
                ok = false,
                status = afterFail,
                message = "恢复后台策略失败，请检查 Root 授权",
            )
        }
        clearSnapshot(app)
        val after = runCatching { inspect(app) }.getOrNull()
        val msg = if (snapshot != null) {
            "已按快照恢复超级小爱与默认助理后台策略"
        } else {
            "已重置超级小爱后台默认策略"
        }
        return ActionResult(ok = true, status = after, message = msg)
    }

    private fun runRootScript(script: String, timeoutSeconds: Long): ShellResult = runCatching {
        val process = ProcessBuilder("su", "-c", script).start()
        val stdoutBuilder = StringBuilder()
        val stderrBuilder = StringBuilder()
        val outThread = Thread {
            runCatching {
                BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        stdoutBuilder.append(buf, 0, n)
                    }
                }
            }
        }
        val errThread = Thread {
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8)).use { reader ->
                    val buf = CharArray(2048)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        stderrBuilder.append(buf, 0, n)
                    }
                }
            }
        }
        outThread.start()
        errThread.start()
        try {
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(500)
                errThread.join(500)
                ShellResult(-1, stdoutBuilder.toString(), "Root 命令执行超时")
            } else {
                outThread.join(1000)
                errThread.join(1000)
                ShellResult(process.exitValue(), stdoutBuilder.toString(), stderrBuilder.toString())
            }
        } finally {
            process.destroy()
        }
    }.getOrElse { err ->
        ShellResult(-1, "", err.message.orEmpty())
    }
}
