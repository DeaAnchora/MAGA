package io.maga.hyperos.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.maga.hyperos.R
import io.maga.hyperos.core.ConfigStore
import io.maga.hyperos.core.MagaModuleProbe
import io.maga.hyperos.ui.MagaStyle.Tone

internal class ToolboxEnvironment(private val host: AppCompatActivity, private val onChanged: () -> Unit) {
    var granting = false
        private set

    val hasWritePermission: Boolean get() = ConfigStore.hasWritePermission(host)
    val selfHooked: Boolean get() = MagaModuleProbe.isSelfHooked()
    val adbGrant get() = "adb shell pm grant ${host.packageName} android.permission.WRITE_SECURE_SETTINGS"

    fun grant() {
        if (granting || hasWritePermission) return
        granting = true
        onChanged()
        root({ ConfigStore.grantWithRoot(host.applicationContext) && hasWritePermission }) { granted ->
            granting = false
            toast(if (granted) "写入权限已授予" else "授权未完成，请检查 Root 或使用 ADB")
            onChanged()
        }
    }

    fun root(command: () -> Boolean, done: (Boolean) -> Unit) {
        ConfigStore.APP_WRITER.execute {
            val ok = runCatching(command).getOrDefault(false)
            host.runOnUiThread { if (!host.isFinishing && !host.isDestroyed) done(ok) }
        }
    }

    fun copy(label: String, text: String) {
        host.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun toast(message: String) = Toast.makeText(host, message, Toast.LENGTH_LONG).show()
}

internal class ToolsPage(
    private val host: AppCompatActivity,
    private val ui: MagaStyle,
    private val environment: ToolboxEnvironment,
    private val backup: BackupActions,
    private val hyperBar: HyperBarPanel,
) {
    private val content = ui.column(16)
    val view = ui.scroll(content)
    private val self = ui.pill("", Tone.NEUTRAL)
    private val permission = ui.pill("", Tone.NEUTRAL)
    private val grant = ui.button("一键 Root 授权", ui.accentSoft, ui.accentText, click = environment::grant)
    private val restartButtons = mutableListOf<Button>()
    private var restarting = false

    init {
        ui.stack(content, ui.heading("工具", 30), 4)
        ui.stack(content, ui.note("备份、组件维护与环境检查"), 6)
        buildBackup()
        buildRestart()
        buildDiagnostics()
        refresh()
    }

    private fun buildBackup() = with(ui.card(content, 16)) {
        ui.stack(this, ui.heading("全局配置备份与恢复"))
        ui.stack(this, ui.note("以 JSON 保存模块配置。导入可预览后选择合并或覆盖，兼容旧版 HyperBarOpt 备份。"), 7)
        ui.stack(this, ui.button("导出全部配置", ui.accentSoft, ui.accentText, click = backup::chooseExport), 12)
        ui.stack(this, ui.button("导入全部配置", click = backup::chooseImport), 6)
    }

    private fun buildRestart() = with(ui.card(content)) {
        ui.stack(this, ui.heading("系统组件快速重启"))
        ui.stack(this, ui.note("需要 Root。重启可能短暂打断当前界面，请先保存正在进行的操作。"), 7)
        for (component in Component.entries) {
            val button = ui.button("重启${component.label}\n${component.pkg}", side = 10) { confirmRestart(component) }
            restartButtons += button
            ui.stack(this, button, 6)
        }
    }

    private fun buildDiagnostics() = with(ui.card(content)) {
        ui.stack(this, ui.heading("权限与环境诊断"))
        ui.stack(this, self, 10, -2)
        ui.stack(this, permission, 6, -2)
        ui.stack(this, grant, 8)
        ui.stack(this, ui.note("应用自检只反映 MAGA 自身是否注入；不代表其他作用域的 Hook 状态。"), 8)
        ui.stack(this, ui.note(environment.adbGrant, 12).apply { setTextIsSelectable(true) }, 10)
        ui.stack(this, ui.button("复制 ADB 授权命令") {
            environment.copy("ADB", environment.adbGrant)
            environment.toast("已复制 ADB 授权命令")
        }, 4)
        ui.stack(this, ui.note("Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）\n${Build.MANUFACTURER} ${Build.MODEL} · ${Build.DEVICE}"), 12)
        ui.stack(this, ui.heading("推荐 LSPosed 作用域", 15), 14)
        val labels = mapOf(
            "android" to "系统框架",
            "com.android.systemui" to "系统界面",
            "com.miui.miwallpaper" to "小米壁纸",
            "com.android.settings" to "系统设置",
            "io.maga.hyperos" to "MAGA（可选自检）",
            "com.miui.securitycenter" to "安全中心（工具箱）",
            "com.xiaomi.mi_connect_service" to "小米互联通信服务",
            "com.milink.service" to "互联互通服务（MiLink）",
            "com.xiaomi.mirror" to "妙享桌面（Mirror）",
            "com.miui.mishare.connectivity" to "小米互传",
            "com.xiaomi.trustservice" to "小米信任服务（MiTrustService）",
        )
        host.resources.getStringArray(R.array.xposed_scope).forEach { pkg ->
            ui.stack(this, ui.note("${labels[pkg] ?: pkg} · $pkg", 13), 5)
        }
    }

    fun refresh() {
        val hooked = environment.selfHooked
        val allowed = environment.hasWritePermission
        ui.setPill(self, if (hooked) "LSPosed 应用自检：已注入" else "LSPosed 应用自检：未注入", if (hooked) Tone.OK else Tone.WARN)
        ui.setPill(permission, if (allowed) "WRITE_SECURE_SETTINGS：已授权" else "WRITE_SECURE_SETTINGS：未授权", if (allowed) Tone.OK else Tone.WARN)
        grant.visibility = if (allowed) View.GONE else View.VISIBLE
        grant.isEnabled = !environment.granting
        restartButtons.forEach { it.isEnabled = !restarting }
    }

    private fun confirmRestart(component: Component) {
        MaterialAlertDialogBuilder(host).setTitle("重启${component.label}？")
            .setMessage("将使用 Root 重启 ${component.pkg}。当前页面或界面可能短暂中断。")
            .setNegativeButton("取消", null).setPositiveButton("重启") { _, _ -> restart(component) }.show()
    }

    private fun restart(component: Component) {
        if (restarting) return
        if (hyperBar.isScanBusy() || BackupActions.isImportWriting()) {
            environment.toast("请先结束扫描或配置恢复，再重启组件")
            return
        }
        restarting = true
        refresh()
        environment.root({ ConfigStore.rootCommand(component.command, 12) }) { ok ->
            restarting = false
            refresh()
            environment.toast(if (ok) "已执行${component.label}重启" else "重启失败：请检查 Root 或组件是否正在运行")
        }
    }

    private enum class Component(val label: String, val pkg: String) {
        SYSTEM_UI("系统界面", "com.android.systemui"),
        SETTINGS("系统设置", "com.android.settings"),
        WALLPAPER("小米壁纸", "com.miui.miwallpaper"),
        HOME("系统桌面", "com.miui.home");

        val command get() = when (this) {
            SETTINGS -> "am force-stop $pkg && am start -a android.settings.SETTINGS -p $pkg"
            HOME -> "am force-stop $pkg && am start -a android.intent.action.MAIN -c android.intent.category.HOME -p $pkg"
            // Let Android reconnect the persistent UI and wallpaper engine without marking them stopped.
            SYSTEM_UI, WALLPAPER -> "pids=\$(pidof $pkg) && [ -n \"\$pids\" ] && kill -TERM \$pids"
        }
    }
}
