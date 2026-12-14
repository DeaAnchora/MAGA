package io.maga.hyperos.home

import android.app.Activity
import android.os.*
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import io.maga.hyperos.R
import io.maga.hyperos.core.ConfigStore
import io.maga.hyperos.home.HomeConfigProtocol.*
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import java.util.concurrent.Executors

class TabletHomePanel(private val host: Activity, private val ui: MagaStyle) {
    private val root = ui.column(16).apply { setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(16)) }
    val view = ui.scroll(root)
    private val status = ui.note("正在检查系统通道…")
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var generation = 0
    private var active = false
    private var writing = false
    private val icon: HyperSwitch
    private val folder: HyperSwitch
    private val titleMode = RadioGroup(host).apply { visibility = View.GONE }
    private val keepTitle = titleChoice(R.string.tablet_home_title_keep)
    private val hideTitle = titleChoice(R.string.tablet_home_title_hide)
    private val reset = ui.button(host.getString(R.string.tablet_home_reset), ui.errorSoft, ui.errorText) { save(false, false, false) }

    init {
        with(ui.card(root, 0)) {
            ui.stack(this, ui.heading("平板桌面增强"))
            ui.stack(this, status, 10)
        }
        val iconCard = ui.card(root)
        icon = option(iconCard, R.string.tablet_home_icon, R.string.tablet_home_icon_hint) { save(it, null) }
        titleMode.addView(keepTitle)
        titleMode.addView(hideTitle)
        keepTitle.setOnClickListener { save(null, null, false) }
        hideTitle.setOnClickListener { save(null, null, true) }
        ui.stack(iconCard, titleMode, 8)
        ui.stack(iconCard, ui.note(host.getString(R.string.tablet_home_icon_reload)), 4)
        folder = option(ui.card(root), R.string.tablet_home_folder, R.string.tablet_home_folder_hint) { save(null, it) }
        ui.stack(root, reset, 12)
        reset.isEnabled = false
    }

    private fun titleChoice(label: Int) = RadioButton(host).apply {
        id = View.generateViewId()
        setText(label)
        isEnabled = false
    }

    private fun option(card: LinearLayout, id: Int, note: Int, change: (Boolean) -> Unit): HyperSwitch {
        val title = host.getString(id)
        val switch = HyperSwitch(ui, false, title, change).apply { isEnabled = false }
        ui.stack(card, LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.heading(title), LinearLayout.LayoutParams(0, -2, 1f))
            addView(switch)
        })
        ui.stack(card, ui.note(host.getString(note)), 4)
        return switch
    }

    private fun save(big: Boolean?, resize: Boolean?, hide: Boolean? = null) {
        if (writing) return
        writing = true
        icon.isEnabled = false; folder.isEnabled = false; reset.isEnabled = false
        keepTitle.isEnabled = false; hideTitle.isEnabled = false
        ConfigStore.APP_WRITER.execute {
            val ok = runCatching { ConfigStore.updateTabletHome(host, big, resize, hide) }.getOrDefault(false)
            main.post {
                writing = false
                if (active) {
                    if (!ok) Toast.makeText(host, "保存失败，请检查系统设置写入权限", Toast.LENGTH_LONG).show()
                    resume()
                }
            }
        }
    }

    fun resume() { pause(); active = true; main.post(poll) }
    fun pause() { active = false; generation++; main.removeCallbacks(poll) }
    fun destroy() { pause(); worker.shutdownNow() }

    private val poll = object : Runnable {
        override fun run() {
            val ticket = generation
            worker.execute {
                val m = runCatching { ConfigStore.read(host).model }.getOrNull()
                val result = runCatching { query() }.getOrNull()
                main.post {
                    if (!active || ticket != generation) return@post
                    status.text = result?.second ?: "设备类型：未知\nWMS：不可用，请检查系统框架作用域\nHYOS：无法查询"
                    if (!writing) {
                        icon.setChecked(m?.tabletHomeBigSingleIcon == true)
                        folder.setChecked(m?.tabletHomeFolderFreeResize == true)
                        icon.isEnabled = result?.first == true && m != null
                        folder.isEnabled = icon.isEnabled
                        titleMode.visibility = if (m?.tabletHomeBigSingleIcon == true) View.VISIBLE else View.GONE
                        titleMode.check(if (m?.tabletHomeHideBigIconTitle == true) hideTitle.id else keepTitle.id)
                        keepTitle.isEnabled = icon.isEnabled; hideTitle.isEnabled = icon.isEnabled
                        reset.isEnabled = m?.let { it.tabletHomeBigSingleIcon || it.tabletHomeFolderFreeResize || it.tabletHomeHideBigIconTitle } == true
                    }
                    main.postDelayed(this, 1500)
                }
            }
        }
    }

    private fun query(): Pair<Boolean, String> {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "window") as IBinder
        val request = Parcel.obtain(binder)
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(TOKEN); request.writeInt(MAGIC); request.writeInt(VERSION)
            check(binder.transact(QUERY, request, reply, 0))
            check(reply.dataAvail() == 56 && reply.readInt() == MAGIC && reply.readInt() == VERSION)
            val revision = reply.readLong()
            check(reply.readInt() == LEASE)
            val tablet = reply.readBoolean()
            val a = reply.readInt(); val b = reply.readBoolean()
            check(validIconMode(a))
            val beat = Beat(reply.readLong(), reply.readInt(), reply.readInt(), reply.readInt(), reply.readInt())
            val v = beat.module()
            fun flag(mask: Int) = beat.flags() and mask != 0
            fun hook(on: Boolean, bit: Int, code: Int) = when {
                code == 1 -> "等待桌面映像（1）"
                code == 2 -> "指纹不匹配（2）"
                code == 3 -> "安装失败（3）"
                code == 4 -> "启动保护已熔断（4）"
                code == 5 -> "等待 1×1 大文件夹尺寸采样（5）"
                code == 6 -> "启动保护记录不可用（6）"
                code == 8 -> "占格与类型不一致，已跳过该次修改（8）"
                code != 0 -> "未激活（诊断码 $code）"
                flag(bit) -> "已激活"
                on -> "等待激活"
                else -> "已关闭"
            }
            return tablet to buildString {
                append("设备：${if (tablet) "平板" else "非平板"}\nWMS：在线 · 修订 $revision\nHYOS：")
                if (!tablet) append("不适用")
                else if (!beat.online(SystemClock.elapsedRealtime())) {
                    append("未收到有效心跳\n如未安装，请在 KernelSU 中刷入配套的 MAGA-Home-HYOS-v1.1.0.zip，启用 Zygisk Next 后重启。")
                } else {
                    append("在线 v${v/10000}.${v/100%100}.${v%100}")
                    append(if (flag(1)) " · 支持" else " · 未确认支持")
                    append(if (flag(2)) " · 已命中" else " · 未命中")
                    append("\n单应用图标：${hook(a != ICON_OFF,4,beat.iconCode())}\n文件夹占格：${hook(b,8,beat.folderCode())}")
                }
            }
        } finally { request.recycle(); reply.recycle() }
    }
}
