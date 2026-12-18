package io.maga.hyperos.statusbar

import android.app.Activity
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import io.maga.hyperos.R
import io.maga.hyperos.statusbar.StatusBarClusterConfig.Companion as Limits
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle

class StatusBarClusterPanel(private val host: Activity, private val ui: MagaStyle) {
    val view = ui.column()
    private var config = StatusBarClusterConfig.DEFAULT
    private var sample = StatusBarClusterState()
    private var busy = false
    private val mutableControls = ArrayList<View>()
    private val sliderBindings = ArrayList<(StatusBarClusterConfig) -> Unit>(9)
    private val previews = listOf(CombinedStatusClusterView(host), CombinedStatusClusterView(host))
    private val separateWifi = ArrayList<ImageView>(2)
    private val status = ui.note("")
    private val master: HyperSwitch
    private val styles: Choice<ClusterStyle>
    private val proportions: Choice<ClusterProportion>
    private val colors: Choice<ClusterColorMode>
    private val networks: Choice<NetworkSlotMode>

    init {
        val header = ui.column().apply {
            val p = ui.dp(16)
            setPadding(p, ui.dp(4), p, 0)
        }
        ui.stack(view, header)
        val preview = ui.card(header, gap = 0, padding = 12)
        ui.stack(preview, ui.heading("状态栏实时预览"))
        previewBar(preview, previews[0], false)
        previewBar(preview, previews[1], true)

        val content = ui.column().apply {
            val p = ui.dp(16)
            setPadding(p, ui.dp(12), p, p)
        }
        view.addView(ui.scroll(content), LinearLayout.LayoutParams(-1, 0, 1f))
        val options = ui.card(content, 0)
        master = toggle(options, host.getString(R.string.statusbar_cluster_enable)) { save(config.copy(enabled = it)) }
        mutableControls += master
        ui.stack(options, ui.note(host.getString(R.string.statusbar_cluster_scope)), 8)
        styles = choice(options, "合体样式", ClusterStyle.entries, { it.label }) { save(config.copy(style = it)) }
        proportions = choice(options, "外观比例", ClusterProportion.entries, { it.label }) { save(config.copy(proportion = it)) }
        colors = choice(options, "配色", ClusterColorMode.entries, { it.label }) { save(config.copy(colorMode = it)) }
        networks = choice(options, "右上网络位", NetworkSlotMode.entries, { it.label }) { save(config.copy(networkSlotMode = it)) }
        mutableControls.addAll(styles.chips.values)
        mutableControls.addAll(proportions.chips.values)
        mutableControls.addAll(colors.chips.values)
        mutableControls.addAll(networks.chips.values)
        configSlider(options, "缩放比例", StatusBarClusterConfig.MIN_SCALE, StatusBarClusterConfig.MAX_SCALE,
            suffix = "%", read = { it.scalePercent }) { current, value -> current.copy(scalePercent = value) }
        ui.stack(options, status, 10)
        ui.stack(options, ui.button("恢复默认设置", ui.errorSoft, ui.errorText) { save(StatusBarClusterConfig.DEFAULT) }
            .also { mutableControls += it }, 10)

        val parts = ui.card(content)
        ui.stack(parts, ui.heading("各部分粗细与大小"))
        ui.stack(parts, ui.heading("电量数字", 15), 16)
        configSlider(parts, "粗细", Limits.MIN_RELATIVE_THICKNESS_PERCENT, Limits.MAX_RELATIVE_THICKNESS_PERCENT,
            suffix = "%", part = "电量数字", read = { Limits.weightToRelativePercent(it.numberWeight) }) { current, value ->
            current.copy(numberWeight = Limits.relativePercentToWeight(value))
        }
        configSlider(parts, "大小", Limits.MIN_PART_SIZE_PERCENT, Limits.MAX_PART_SIZE_PERCENT,
            suffix = "%", part = "电量数字", read = { it.numberSizePercent }) { current, value ->
            current.copy(numberSizePercent = value)
        }
        ui.stack(parts, ui.heading("网络制式 / Wi-Fi", 15), 16)
        configSlider(parts, "粗细", Limits.MIN_RELATIVE_THICKNESS_PERCENT, Limits.MAX_RELATIVE_THICKNESS_PERCENT,
            suffix = "%", part = "网络制式 / Wi-Fi", read = { Limits.weightToRelativePercent(it.badgeWeight) }) { current, value ->
            current.copy(badgeWeight = Limits.relativePercentToWeight(value))
        }
        configSlider(parts, "大小", Limits.MIN_BADGE_SIZE_PERCENT, Limits.MAX_BADGE_SIZE_PERCENT,
            suffix = "%", part = "网络制式 / Wi-Fi", read = { it.badgeSizePercent }) { current, value ->
            current.copy(badgeSizePercent = value)
        }
        ui.stack(parts, ui.heading("电量环", 15), 16)
        configSlider(parts, "粗细", Limits.MIN_RELATIVE_THICKNESS_PERCENT, Limits.MAX_RELATIVE_THICKNESS_PERCENT,
            suffix = "%", part = "电量环", read = { Limits.thicknessToRelativePercent(it.arcThicknessPercent) }) { current, value ->
            current.copy(arcThicknessPercent = Limits.relativePercentToThickness(value))
        }
        configSlider(parts, "大小", Limits.MIN_ARC_SIZE_PERCENT, Limits.MAX_ARC_SIZE_PERCENT,
            suffix = "%", part = "电量环", read = { it.arcSizePercent }) { current, value ->
            current.copy(arcSizePercent = value)
        }
        ui.stack(parts, ui.heading("信号图标", 15), 16)
        configSlider(parts, "粗细", Limits.MIN_RELATIVE_THICKNESS_PERCENT, Limits.MAX_RELATIVE_THICKNESS_PERCENT,
            suffix = "%", part = "信号图标", read = { Limits.thicknessToRelativePercent(it.signalThicknessPercent) }) { current, value ->
            current.copy(signalThicknessPercent = Limits.relativePercentToThickness(value))
        }
        configSlider(parts, "大小", Limits.MIN_PART_SIZE_PERCENT, Limits.MAX_PART_SIZE_PERCENT,
            suffix = "%", part = "信号图标", read = { it.signalSizePercent }) { current, value ->
            current.copy(signalSizePercent = value)
        }
        val resetParts = ui.button("重置各部分粗细与大小", side = 12) {
            val defaults = StatusBarClusterConfig.DEFAULT
            save(config.copy(numberWeight = defaults.numberWeight, badgeWeight = defaults.badgeWeight,
                arcThicknessPercent = defaults.arcThicknessPercent, signalThicknessPercent = defaults.signalThicknessPercent,
                numberSizePercent = defaults.numberSizePercent, badgeSizePercent = defaults.badgeSizePercent,
                arcSizePercent = defaults.arcSizePercent, signalSizePercent = defaults.signalSizePercent))
        }
        mutableControls += resetParts
        ui.stack(parts, resetParts, gap = 8, width = -2)

        simulationControls(ui.card(content))
        resume()
    }

    private fun simulationControls(card: LinearLayout) {
        ui.stack(card, ui.heading("预览模拟状态"))
        val charge = ui.heading("模拟电量 · ${sample.battery}%", 14)
        ui.stack(card, charge, 12)
        ui.stack(card, slider(0, 100, sample.battery, "模拟电量", update = { _, level ->
            charge.text = "模拟电量 · $level%"
            simulate(sample.copy(battery = level))
        }))
        toggle(card, "模拟充电") { simulate(sample.copy(charging = it)) }
        toggle(card, "模拟省电") { simulate(sample.copy(powerSave = it)) }
        toggle(card, "模拟 Wi-Fi 连接") { simulate(sample.copy(wifi = if (it) 4 else -1)) }
        val sims = listOf("双卡 4/2", "双卡 1/3", "单卡", "无卡", "飞行模式")
        val sim = choice(card, "模拟蜂窝信号", sims, { it }) { preset ->
            val bars = when (sims.indexOf(preset)) { 0 -> 4 to 2; 1 -> 1 to 3; 2 -> 3 to -1; else -> -1 to -1 }
            simulate(sample.copy(sim1 = bars.first, sim2 = bars.second, airplane = preset == sims.last()))
        }
        sim.check(sims.first())
        val rats = listOf("5G+", "5G", "4G+", "4G")
        choice(card, "模拟网络制式", rats, { it }) { simulate(sample.copy(cell = it)) }.check("5G")
    }

    private fun previewBar(card: LinearLayout, cluster: CombinedStatusClusterView, dark: Boolean) {
        val ink = if (dark) CombinedStatusClusterView.DARK_BAR_INK else CombinedStatusClusterView.LIGHT_BAR_INK
        val fill = if (dark) 0xff12161c.toInt() else 0xfff6f7f9.toInt()
        cluster.setTintColor(ink)
        ui.stack(card, LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ui.dp(38)
            setPaddingRelative(ui.dp(12), ui.dp(4), ui.dp(12), ui.dp(4))
            background = ui.shape(fill, 14, ui.stroke)
            addView(ui.text(if (dark) "9:41 · 深色" else "9:41 · 浅色", 13, ink, true),
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(ImageView(host).apply {
                setImageResource(R.drawable.ic_statusbar_cluster_wifi)
                imageTintList = ColorStateList.valueOf(ink)
                contentDescription = "独立 Wi-Fi 图标"
                visibility = View.GONE
                separateWifi += this
            }, LinearLayout.LayoutParams(ui.dp(14), ui.dp(14)).apply { marginEnd = ui.dp(4) })
            addView(cluster, LinearLayout.LayoutParams(-2, -2))
        }, 8)
    }

    private fun toggle(parent: LinearLayout, title: String, change: (Boolean) -> Unit): HyperSwitch {
        val toggle = HyperSwitch(ui, false, title, change)
        ui.stack(parent, LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(title, 15, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
        }, 6)
        return toggle
    }

    private class Choice<T>(val group: ChipGroup, val chips: Map<T, Chip>) {
        fun check(value: T) { chips[value]?.let { group.check(it.id) } }
    }

    private fun <T> choice(parent: LinearLayout, title: String, values: List<T>, label: (T) -> String, change: (T) -> Unit): Choice<T> {
        ui.stack(parent, ui.heading(title, 15), 12)
        val group = ChipGroup(host).apply { isSingleSelection = true; isSelectionRequired = true }
        val chips = values.associateWith { value -> Chip(host).apply {
            id = View.generateViewId()
            text = label(value)
            isCheckable = true
            setOnClickListener { change(value) }
            group.addView(this)
        } }
        ui.stack(parent, group, 4)
        return Choice(group, chips)
    }

    private fun configSlider(parent: LinearLayout, title: String, low: Int, high: Int, step: Int = 1,
                             suffix: String = "", part: String? = null, read: (StatusBarClusterConfig) -> Int,
                             change: (StatusBarClusterConfig, Int) -> StatusBarClusterConfig) {
        fun display(value: Int) = "$value$suffix" + if (part != null && value == 100) "（默认）" else ""
        val label = ui.heading("", 14)
        ui.stack(parent, label, 12)
        val bar = slider(low, high, read(config), part?.let { "$it · $title" } ?: title, step, update = { slider, value ->
            if (!busy) {
                slider.setStateDescription(display(value))
                label.text = "$title · ${display(value)}"
                previewConfig(change(config, value))
            }
        }, commit = { value -> save(change(config, value)) })
        ui.stack(parent, bar)
        mutableControls += bar
        sliderBindings += { value ->
            val setting = read(value)
            bar.progress = sliderPosition(setting, low, step)
            bar.setStateDescription(display(setting))
            label.text = "$title · ${display(setting)}"
        }
    }

    private fun sliderPosition(value: Int, low: Int, step: Int) = (value - low + step / 2) / step

    private fun slider(low: Int, high: Int, initial: Int, title: String, step: Int = 1,
                       update: (SeekBar, Int) -> Unit, commit: ((Int) -> Unit)? = null) = SeekBar(host).apply {
        max = (high - low) / step
        progress = sliderPosition(initial, low, step)
        contentDescription = title
        progressTintList = ColorStateList.valueOf(ui.accentText)
        thumbTintList = progressTintList
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private var dragging = false
            override fun onStartTrackingTouch(bar: SeekBar) { dragging = true }
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val value = low + progress * step
                update(bar, value)
                if (!dragging) commit?.invoke(value)
            }
            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                commit?.invoke(low + bar.progress * step)
            }
        })
    }

    private fun simulate(state: StatusBarClusterState) {
        sample = state
        previews.forEach { it.setState(state) }
        updateSeparateWifi(config)
    }
    private fun previewConfig(value: StatusBarClusterConfig) {
        previews.forEach { it.setConfig(value) }
        updateSeparateWifi(value)
    }
    private fun updateSeparateWifi(value: StatusBarClusterConfig) {
        val visible = sample.wifi >= 0 && !sample.mergesWifi(value.networkSlotMode)
        separateWifi.forEach { it.visibility = if (visible) View.VISIBLE else View.GONE }
    }

    fun resume() {
        if (busy) return
        config = runCatching { StatusBarClusterStore.read(host) }.getOrDefault(StatusBarClusterConfig.DEFAULT)
        bind(config)
        status.text = if (config.enabled) "已启用 · 主状态栏、锁屏和控制中心" else "未启用 · 预览不会修改系统图标"
    }

    private fun bind(value: StatusBarClusterConfig) {
        master.setChecked(value.enabled)
        styles.check(value.style)
        proportions.check(value.proportion)
        colors.check(value.colorMode)
        networks.check(value.networkSlotMode)
        sliderBindings.forEach { it(value) }
        previewConfig(value)
    }

    private fun save(next: StatusBarClusterConfig) {
        if (busy || next == config) return
        busy = true
        bind(next)
        status.text = "正在保存…"
        mutableControls.forEach { it.isEnabled = false }
        Thread {
            val ok = runCatching { StatusBarClusterStore.write(host.applicationContext, next) }.getOrDefault(false)
            host.runOnUiThread {
                if (host.isDestroyed) return@runOnUiThread
                busy = false
                mutableControls.forEach { it.isEnabled = true }
                resume()
                if (!ok) status.text = "保存失败，请授予 WRITE_SECURE_SETTINGS 或 Root 权限"
            }
        }.start()
    }
}
