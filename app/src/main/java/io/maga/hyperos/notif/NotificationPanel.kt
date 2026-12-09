package io.maga.hyperos.notif

import android.app.Activity
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.maga.hyperos.R
import io.maga.hyperos.core.ConfigStore
import io.maga.hyperos.notif.NotifPriorityStore.IMPORTANCE
import io.maga.hyperos.notif.NotifPriorityStore.LIST
import io.maga.hyperos.notif.NotifPriorityStore.PIN
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.MagaStyle.Tone

class NotificationPanel(private val host: Activity, private val ui: MagaStyle = MagaStyle(host)) {
    private val content = ui.column(16).apply { setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(16)) }
    val view = ui.scroll(content)
    private var observing = false
    private var active = false
    private var granting = false
    private var rendered: State? = null
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { if (active) refresh() }
    }

    fun resume() {
        active = true
        if (!observing) runCatching {
            for (key in listOf(LIST, PIN, IMPORTANCE)) {
                host.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer)
                observing = true
            }
        }
        refresh(force = true)
    }

    fun pause() {
        active = false
        if (observing) {
            host.contentResolver.unregisterContentObserver(observer)
            observing = false
        }
    }

    private data class State(val granted: Boolean, val pin: Boolean?, val tiers: Boolean?, val pins: List<String>?, val granting: Boolean)

    fun refresh(force: Boolean = false) {
        val state = State(ConfigStore.hasWritePermission(host), readSwitch(PIN), readSwitch(IMPORTANCE),
            runCatching { SecurePrefs.pins(host).toList() }.getOrNull(), granting)
        if (!force && state == rendered) return
        rendered = state
        content.removeAllViews()
        val allowed = state.granted && SecurePrefs.primary()

        with(ui.card(content, 0)) {
            ui.stack(this, ui.heading("权限与状态"))
            ui.stack(this, ui.pill(if (state.granted) "写入系统设置：已授权" else "写入系统设置：未授权",
                if (state.granted) Tone.OK else Tone.WARN), 9, -2)
            if (!state.granted) ui.stack(this, ui.button("一键 Root 授权", ui.accentSoft, ui.accentText, click = ::grant).apply {
                isEnabled = SecurePrefs.primary() && !granting
            }, 8)
            ui.stack(this, ui.note("请在 LSPosed 勾选「系统设置」和「系统界面」。MAGA 应用自检不代表这两处已注入。仅支持主用户。"), 8)
            ui.stack(this, settingsButton(), 10)
        }

        with(ui.card(content)) {
            ui.stack(this, ui.heading("应用置顶（优先）"))
            ui.stack(this, switchRow("启用应用置顶", PIN, state.pin, allowed), 4)
            ui.stack(this, ui.note("在单个应用的通知设置中选择「优先」。该应用会在同一通知分区内置顶，并立即刷新。"), 2)
            when {
                state.pins == null -> ui.stack(this, ui.note("无法读取置顶列表，可清空后重试。", 13), 10)
                state.pins.isEmpty() -> ui.stack(this, ui.note("尚无置顶应用", 13), 12)
                else -> state.pins.forEach { ui.stack(this, pinnedRow(it, allowed), 8) }
            }
            if (state.pins?.isNotEmpty() != false) {
                ui.stack(this, ui.button("清空已置顶", ui.errorSoft, ui.errorText, click = ::confirmClear).apply {
                    isEnabled = allowed
                }, 10)
            }
        }

        with(ui.card(content)) {
            ui.stack(this, ui.heading("渠道重要程度（四档）"))
            ui.stack(this, switchRow("启用四档重要程度", IMPORTANCE, state.tiers, allowed), 4)
            ui.stack(this, ui.note("为普通通知渠道恢复「紧急 / 高 / 中 / 低」四档。「低」保留通知栏下拉面板中的卡片，但不显示状态栏图标，设置立即生效。关闭此功能不会撤销已保存的渠道设置。"), 2)
            ui.stack(this, settingsButton(), 10)
        }
    }

    private fun readSwitch(key: String) = runCatching { SecurePrefs.on(host, key) }.getOrNull()

    private fun switchRow(label: String, key: String, value: Boolean?, allowed: Boolean) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(ui.text(label, 15).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(0, -2, 1f))
        addView(HyperSwitch(ui, value == true, label) { checked -> save { SecurePrefs.put(host, key, if (checked) "1" else "0") } }
            .apply { isEnabled = allowed && value != null }, LinearLayout.LayoutParams(-2, -2))
    }

    private fun pinnedRow(pkg: String, allowed: Boolean): View {
        val pm = host.packageManager
        val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
        val label = info?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() } ?: "未安装或不可见"
        val drawable = info?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }
        return LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = ui.shape(ui.inner, 16)
            setPaddingRelative(ui.dp(10), ui.dp(6), ui.dp(8), ui.dp(6))
            addView(ImageView(host).apply {
                if (drawable == null) setImageResource(R.mipmap.ic_launcher) else setImageDrawable(drawable)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ui.dp(36), ui.dp(36)))
            addView(ui.column().apply {
                ui.stack(this, ui.text(label, 14, bold = true))
                ui.stack(this, ui.note(pkg, 12), 3)
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.dp(8); marginEnd = ui.dp(6) })
            addView(ui.button("取消置顶", ui.accentSoft, ui.accentText, size = 12, side = 8) {
                save { SecurePrefs.pin(host, pkg, false) }
            }.apply { isEnabled = allowed; contentDescription = "取消置顶：$label，$pkg" })
        }
    }

    private fun settingsButton() = ui.button("打开系统通知设置", ui.accentSoft, ui.accentText) {
        val opened = listOf(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS, Settings.ACTION_SETTINGS).any { action ->
            runCatching { host.startActivity(Intent(action)) }.isSuccess
        }
        if (!opened) toast("找不到系统通知设置入口")
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(host).setTitle("清空已置顶？")
            .setMessage("移除所有应用的置顶标记，不会更改通知渠道。")
            .setNegativeButton("取消", null).setPositiveButton("清空") { _, _ -> save { SecurePrefs.put(host, LIST, "[]") } }.show()
    }

    private fun save(action: () -> Boolean) {
        val ok = runCatching(action).getOrDefault(false)
        if (!ok) toast("写入或回读失败，未确认保存")
        refresh(force = !ok)
    }

    private fun grant() {
        if (granting) return
        granting = true
        refresh()
        ConfigStore.APP_WRITER.execute {
            val ok = runCatching { ConfigStore.grantWithRoot(host.applicationContext) && ConfigStore.hasWritePermission(host) }.getOrDefault(false)
            host.runOnUiThread {
                granting = false
                if (!host.isDestroyed && !host.isFinishing) {
                    toast(if (ok) "写入权限已授予" else "授权未完成，请检查 Root 授权")
                    refresh()
                }
            }
        }
    }

    private fun toast(message: String) = Toast.makeText(host, message, Toast.LENGTH_LONG).show()
}
