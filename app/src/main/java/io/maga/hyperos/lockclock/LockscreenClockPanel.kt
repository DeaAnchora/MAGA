package io.maga.hyperos.lockclock

import android.app.Activity
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import io.maga.hyperos.dualwallpaper.DualWallpaperAssets
import io.maga.hyperos.dualwallpaper.WallpaperOrientation
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.MagaStyle.Tone
import java.util.concurrent.Executors
import kotlin.math.abs

internal class LockscreenClockPanel(private val host: Activity, private val ui: MagaStyle) {
    companion object { private val io = Executors.newSingleThreadExecutor() }
    private val app = host.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var cfg = LockscreenClockStore.read(app)
    private var orientation = LockOrientation.PORTRAIT
    private var resumed = false
    private var revision = 0
    private var imageRevision = 0
    private var pending = false
    private val content = ui.column(16)
    val view = ui.scroll(content)
    private val statusPill = ui.pill("检测中", Tone.NEUTRAL)
    private val summary = ui.note("等待系统界面回执")
    private val badge = ui.pill("", Tone.ACCENT)
    private val preview = LockscreenClockPreviewView(host)
    private val tabs = mutableMapOf<LockOrientation, Button>()
    private val presets = mutableMapOf<ClockPreset, Button>()
    private val xLabel = ui.heading("", 15)
    private val yLabel = ui.heading("", 15)
    private val xBar = slider("水平偏移 X", MIN_OFFSET_X, MAX_OFFSET_X) { move(it, cfg.offsetY(orientation), true) }
    private val yBar = slider("垂直偏移 Y", MIN_OFFSET_Y, MAX_OFFSET_Y) { move(cfg.offsetX(orientation), it, true) }
    private val enabled = toggle("启用平板锁屏时钟自定义位置", cfg.enabled) { change(cfg.copy(enabled = it)) }
    private val tablet = toggle("仅在平板上生效（sw ≥ 600dp）", cfg.tabletOnly) { change(cfg.copy(tabletOnly = it)) }
    private val debug = toggle("调试日志 · HyperLockClock", cfg.debug) { change(cfg.copy(debug = it)) }
    private val poll = Runnable { ping() }
    private val save = Runnable { flush() }

    private fun row(parent: LinearLayout, gap: Int = 10) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        ui.stack(parent, this, gap)
    }
    private fun LinearLayout.cell(child: View) = addView(child, LinearLayout.LayoutParams(0, -2, 1f).apply {
        if (childCount > 0) marginStart = ui.dp(6)
    })
    private fun toggle(label: String, initial: Boolean, action: (Boolean) -> Unit) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        cell(ui.heading(label, 15))
        addView(HyperSwitch(ui, initial, label, action))
    }
    private fun slider(label: String, low: Int, high: Int, update: (Int) -> Unit) = SeekBar(host).apply {
        contentDescription = label
        max = high-low
        minimumHeight = ui.dp(44)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, pos: Int, user: Boolean) { if (user) update(pos+low) }
            override fun onStartTrackingTouch(bar: SeekBar) = Unit
            override fun onStopTrackingTouch(bar: SeekBar) = flush()
        })
    }

    init {
        with(ui) {
            val status = card(content, 0)
            row(status, 0).apply { cell(heading("系统界面锁屏回执")); addView(statusPill) }
            stack(status, summary, 8)
            val master = card(content)
            stack(master, enabled)
            stack(master, tablet, 12)
            stack(master, note("按锁屏宽高的百分比移动时钟和日期，不移动景深主体。不同模板的初始位置可能不同。"), 8)
            val live = card(content)
            stack(live, heading("位置预览 · 支持直接拖动"))
            val switcher = row(live)
            for (o in LockOrientation.entries) {
                val tab = button(if (o == LockOrientation.PORTRAIT) "竖屏位置" else "横屏位置") { select(o) }
                tabs[o] = tab
                switcher.cell(tab)
            }
            live.addView(preview, LinearLayout.LayoutParams(-1, dp(310)).apply { topMargin = dp(12) })
            preview.onPositionChanged = ::move
            stack(live, badge, 10, -2)
            for (group in ClockPreset.entries.chunked(3)) {
                val line = row(live, 6)
                for (p in group) {
                    val button = button(p.label) {
                        val (x, y) = p.position(orientation)
                        move(x, y, false)
                    }
                    presets[p] = button
                    line.cell(button)
                }
            }
            val fine = card(content)
            stack(fine, heading("精细微调"))
            stack(fine, xLabel, 14)
            stack(fine, xBar)
            stack(fine, yLabel, 8)
            stack(fine, yBar)
            row(fine).apply {
                cell(button("重置当前方向", accentSoft, accentText) { change(cfg.resetOrientation(this@LockscreenClockPanel.orientation)) })
                cell(button("恢复全部默认") { change(LockscreenClockConfig.DEFAULT) })
            }
            stack(fine, debug, 12)
            stack(content, note("复用 com.android.systemui 作用域，无需额外勾选 LSPosed。钩子加载后修改即时生效，无需重启。"), 12)
        }
        render()
    }

    private fun select(o: LockOrientation) {
        orientation = o
        preview.wallpaper = null
        render()
        val id = ++imageRevision
        io.execute {
            val image = DualWallpaperAssets.loadThumbnail(app, WallpaperOrientation.valueOf(o.name), 900)
            main.post { if (resumed && id == imageRevision) preview.wallpaper = image }
        }
    }

    private fun render() {
        val x = cfg.offsetX(orientation)
        val y = cfg.offsetY(orientation)
        preview.display(orientation, x, y)
        val horizontal = if (x == 0) "水平" else if (x < 0) "左" else "右"
        val vertical = if (y == 0) "垂直" else if (y < 0) "上" else "下"
        badge.text = "$horizontal ${abs(x)}% · $vertical ${abs(y)}%"
        xLabel.text = "水平偏移 X   $x%"
        yLabel.text = "垂直偏移 Y   $y%"
        xBar.progress = x - MIN_OFFSET_X
        yBar.progress = y - MIN_OFFSET_Y
        fun highlight(button: Button, active: Boolean) {
            if (button.tag == active) return
            button.tag = active
            button.isSelected = active
            button.background = ui.ripple(if (active) ui.accent else ui.inner, 14)
            button.setTextColor(if (active) ui.primaryButtonText else ui.primary)
        }
        tabs.forEach { (o, b) -> highlight(b, o == orientation) }
        presets.forEach { (p, b) -> highlight(b, p.position(orientation) == (x to y)) }
        (enabled.getChildAt(1) as HyperSwitch).setChecked(cfg.enabled)
        (tablet.getChildAt(1) as HyperSwitch).setChecked(cfg.tabletOnly)
        (debug.getChildAt(1) as HyperSwitch).setChecked(cfg.debug)
    }

    private fun move(x: Int, y: Int, dragging: Boolean) = change(cfg.withOffset(orientation, x, y), dragging)

    private fun change(next: LockscreenClockConfig, dragging: Boolean = false) {
        if (next != cfg) {
            revision++
            cfg = next
            pending = true
            render()
        }
        if (!dragging) flush() else if (!main.hasCallbacks(save)) main.postDelayed(save, 90)
    }

    private fun flush() {
        main.removeCallbacks(save)
        if (!pending) return
        pending = false
        val id = revision
        val next = cfg
        io.execute {
            val ok = runCatching { LockscreenClockStore.write(app, next) }.getOrDefault(false)
            main.post {
                if (id != revision) return@post
                if (!ok) {
                    cfg = LockscreenClockStore.read(app)
                    render()
                    Toast.makeText(app, "写入失败，请检查系统设置写入权限或 Root 授权", Toast.LENGTH_SHORT).show()
                }
                if (resumed) ping()
            }
        }
    }

    private fun ping() {
        main.removeCallbacks(poll)
        LockscreenClockStore.ping(app) reply@{ b ->
            if (!resumed) return@reply
            ui.setPill(statusPill, if (b == null) "未连接" else "运行中", if (b == null) Tone.WARN else Tone.OK)
            summary.text = if (b == null) "请确认系统界面作用域已启用" else {
                val direction = if (b.getString("orientation") == "LANDSCAPE") "横屏" else "竖屏"
                val device = if (b.getBoolean("isTablet")) "平板" else "手机"
                val layers = if (b.getBoolean("hasSecondary")) "双层" else "单层"
                val template = if (!b.getBoolean("attached")) "等待锁屏挂载" else b.getString("templateId") ?: "未知模板"
                "$direction · $device sw ${b.getInt("swDp")}dp · ${b.getInt("width")} × ${b.getInt("height")}\n" +
                    "$template · $layers · 偏移 (${b.getInt("appliedDx")}, ${b.getInt("appliedDy")}) px"
            }
            main.removeCallbacks(poll)
            main.postDelayed(poll, 3000)
        }
    }

    fun resume() {
        resumed = true
        val id = revision
        io.execute {
            val current = LockscreenClockStore.read(app)
            main.post { if (resumed && revision == id) { cfg = current; render() } }
        }
        select(resolveOrientation(0, 0, host.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE))
        ping()
    }

    fun pause() {
        resumed = false
        main.removeCallbacks(poll)
        flush()
        preview.wallpaper = null
    }
}
