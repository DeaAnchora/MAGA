package io.maga.hyperos.home

import android.app.Activity
import com.google.android.material.slider.Slider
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
    private val glass: HyperSwitch
    private val unified: HyperSwitch
    private val label = ui.note(host.getString(R.string.tablet_home_dp, 24))
    private var dragging = false
    private val radius = Slider(host).apply {
        valueFrom = 10f; valueTo = 36f; stepSize = 1f; value = 24f
        isEnabled = false
        contentDescription = host.getString(R.string.tablet_home_corner)
        addOnChangeListener { _, v, user ->
            label.text = host.getString(R.string.tablet_home_dp, v.toInt())
            if (user && !dragging) save(null, null, dp = v.toInt())
        }
        addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) { dragging = true }
            override fun onStopTrackingTouch(slider: Slider) {
                dragging = false
                save(null, null, dp = slider.value.toInt())
            }
        })
    }
    private val folder: HyperSwitch
    private val titleMode = RadioGroup(host).apply { visibility = View.GONE }
    private val keepTitle = titleChoice(R.string.tablet_home_title_keep)
    private val hideTitle = titleChoice(R.string.tablet_home_title_hide)
    private val styles = com.google.android.material.chip.ChipGroup(host).apply {
        isSingleSelection = true
        isSelectionRequired = true
        visibility = View.GONE
    }
    private val choices = listOf(R.string.frosted, R.string.folder_frame, R.string.crisp_rim).mapIndexed { i, label ->
        com.google.android.material.chip.Chip(host).apply {
            id = View.generateViewId()
            setText(label)
            isCheckable = true
            setOnClickListener { save(null, null, style = i + 1) }
            styles.addView(this)
        }
    }
    private val description = ui.note("").apply { visibility = View.GONE }
    private val hints = intArrayOf(R.string.frosted_hint, R.string.folder_frame_hint, R.string.crisp_rim_hint)
    private val reset = ui.button(host.getString(R.string.tablet_home_reset), ui.errorSoft, ui.errorText) { save(false, false, false, false, 24, false, 1) }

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
        glass = option(iconCard, R.string.tablet_home_glass, R.string.tablet_home_glass_hint) { save(null, null, rim = it) }
        ui.stack(iconCard, styles, 8)
        ui.stack(iconCard, description, 4)
        val cornerCard = ui.card(root)
        unified = option(cornerCard, R.string.tablet_home_corner, R.string.tablet_home_corner_hint) { save(null, null, corner = it) }
        ui.stack(cornerCard, label, 8)
        ui.stack(cornerCard, radius, 4)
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

    private fun save(big: Boolean?, resize: Boolean?, hide: Boolean? = null,
                     corner: Boolean? = null, dp: Int? = null, rim: Boolean? = null, style: Int? = null) {
        if (writing) return
        writing = true
        choices.forEach { it.isEnabled = false }
        glass.isEnabled = false; unified.isEnabled = false; radius.isEnabled = false
        icon.isEnabled = false; folder.isEnabled = false; reset.isEnabled = false
        keepTitle.isEnabled = false; hideTitle.isEnabled = false
        ConfigStore.APP_WRITER.execute {
            val ok = runCatching { ConfigStore.updateTabletHome(host, big, resize, hide, corner, dp, rim, style) }.getOrDefault(false)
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
                    if (!writing && !dragging) {
                        icon.setChecked(m?.tabletHomeBigSingleIcon == true)
                        folder.setChecked(m?.tabletHomeFolderFreeResize == true)
                        icon.isEnabled = result?.first == true && m != null
                        folder.isEnabled = icon.isEnabled
                        glass.isEnabled = icon.isEnabled && m?.tabletHomeBigSingleIcon == true
                        glass.setChecked(m?.tabletHomeIconGlassBorder == true && m.tabletHomeBigSingleIcon)
                        styles.visibility = if (m?.tabletHomeIconGlassBorder == true && m.tabletHomeBigSingleIcon) View.VISIBLE else View.GONE
                        description.visibility = styles.visibility
                        val selected = (m?.tabletHomeIconGlassStyle ?: 1) - 1
                        choices.forEach { it.isEnabled = glass.isEnabled }
                        styles.check(choices[selected].id)
                        description.setText(hints[selected])
                        unified.isEnabled = icon.isEnabled
                        unified.setChecked(m?.tabletHomeUnifiedCornerEnabled == true)
                        radius.isEnabled = icon.isEnabled && m?.tabletHomeUnifiedCornerEnabled == true
                        radius.value = (m?.tabletHomeCornerRadiusDp ?: 24).toFloat()
                        titleMode.visibility = if (m?.tabletHomeBigSingleIcon == true) View.VISIBLE else View.GONE
                        titleMode.check(if (m?.tabletHomeHideBigIconTitle == true) hideTitle.id else keepTitle.id)
                        keepTitle.isEnabled = icon.isEnabled; hideTitle.isEnabled = icon.isEnabled
                        reset.isEnabled = m?.let { it.tabletHomeBigSingleIcon || it.tabletHomeFolderFreeResize || it.tabletHomeHideBigIconTitle ||
                                it.tabletHomeUnifiedCornerEnabled || it.tabletHomeCornerRadiusDp != 24 || it.tabletHomeIconGlassBorder || it.tabletHomeIconGlassStyle != 1 } == true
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
            if (!binder.transact(QUERY, request, reply, 0) || reply.dataAvail() != REPLY_BYTES ||
                reply.readInt() != MAGIC || reply.readInt() != VERSION)
                return false to ("WMS：不可用或协议不匹配\n" + host.getString(R.string.tablet_home_version_hint))
            val revision = reply.readLong()
            check(reply.readInt() == LEASE)
            val tablet = reply.readBoolean()
            val a = reply.readInt(); val b = reply.readBoolean()
            val dp = reply.readInt(); val rim = reply.readInt()
            check(validIconMode(a) && (dp == 0 || dp in 10..36) && rim in 0..3 && (rim == 0 || tablet && a != ICON_OFF))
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
                    append(host.getString(R.string.tablet_home_version_hint) + "\n未收到有效心跳\n如未安装，请在 KernelSU 中刷入配套的 MAGA-Home-HYOS-v1.2.0.zip，启用 Zygisk Next 后重启。")
                } else {
                    if (v < 10200) append(host.getString(R.string.tablet_home_version_hint) + "\n")
                    append("在线 v${v/10000}.${v/100%100}.${v%100}")
                    append(if (flag(1)) " · 支持" else " · 未确认支持")
                    append(if (flag(2)) " · 已命中" else " · 未命中")
                    append("\n单应用图标：${hook(a != ICON_OFF,4,beat.iconCode())}\n文件夹占格：${hook(b,8,beat.folderCode())}")
                }
            }
        } finally { request.recycle(); reply.recycle() }
    }
}
