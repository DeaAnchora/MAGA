package io.maga.hyperos.dualwallpaper

import android.app.Activity
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import io.maga.hyperos.dualwallpaper.WallpaperOrientation.*
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.ui.MagaStyle.Tone
import java.util.concurrent.Executors

internal class DualWallpaperPanel(private val host: Activity, private val ui: MagaStyle,
    private val pick: (WallpaperOrientation) -> Unit) {
    companion object { private val io = Executors.newSingleThreadExecutor() }
    private val app = host.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var hasLocalConfig = DualWallpaperStore.hasLocalConfig(app)
    private var cfg = DualWallpaperStore.read(host)
    private val preview = DualWallpaperPreviewView(host)
    private val pill = ui.pill("检测中",Tone.NEUTRAL)
    private val summary = ui.note("等待小米壁纸回执")
    private val tiles = mutableMapOf<WallpaperOrientation,Pair<ImageView,TextView>>()
    private val styles = mutableMapOf<TransitionStyle,LinearLayout>()
    private val content = ui.column(16)
    val view = ui.scroll(content)
    private val enabledSwitch: HyperSwitch
    private val debugSwitch: HyperSwitch
    private val bindDuration: (Int) -> Unit
    private val bindFlow: (Int) -> Unit
    private val bindBlur: (Int) -> Unit
    private var resumed = false
    private var revision = 0
    private fun toast(text: String) = Toast.makeText(app,text,Toast.LENGTH_SHORT).show()
    private val save = Runnable { DualWallpaperStore.write(app,cfg) }
    private fun change(next: DualWallpaperConfig, sliding: Boolean = false) {
        cfg = next
        hasLocalConfig = true
        main.removeCallbacks(save)
        if (sliding) main.postDelayed(save,120) else save.run()
    }
    private fun row(parent: LinearLayout, gap: Int = 10) = LinearLayout(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        ui.stack(parent,this,gap)
    }
    private fun LinearLayout.cell(child: View) = addView(child,LinearLayout.LayoutParams(0,-2,1f).apply {
        if (childCount > 0) marginStart = ui.dp(6)
    })
    private fun toggle(parent: LinearLayout, label: String, initial: Boolean, action: (Boolean)->Unit): HyperSwitch {
        val switch = HyperSwitch(ui, initial, label, action)
        row(parent).apply {
            cell(ui.heading(label,16))
            addView(switch)
        }
        return switch
    }
    private fun slider(parent: LinearLayout, name: String, start: Int, end: Int, step: Int,
        value: Int, unit: String, update: (Int)->Unit): (Int) -> Unit {
        val caption = ui.text("$name   $value$unit",15,bold=true)
        ui.stack(parent,caption,16)
        val bar = SeekBar(host).apply {
            contentDescription = name
            max = (end-start)/step
            progress = (value-start)/step
            minimumHeight = ui.dp(44)
            setOnSeekBarChangeListener(object: SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, pos: Int, user: Boolean) {
                    val current = start+step*pos
                    caption.text = "$name   $current$unit"
                    if (user) update(current)
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        ui.stack(parent, bar)
        return { nextValue ->
            val pos = ((nextValue - start) / step).coerceIn(0, bar.max)
            bar.progress = pos
            caption.text = "$name   ${start + step * pos}$unit"
        }
    }

    init {
        with(ui) {
            val status = card(content,0)
            row(status,0).apply { cell(heading("小米壁纸回执")); addView(this@DualWallpaperPanel.pill) }
            stack(status,summary,8)
            val master = card(content)
            enabledSwitch = toggle(master,"启用横竖屏独立壁纸",cfg.enabled) { change(cfg.copy(enabled=it)) }
            stack(master,note("按屏幕方向独立取景，未选择的方向跟随系统。分页模糊与解锁渐入继续生效。"),8)
            val live = card(content)
            stack(live,heading("过渡预览"))
            stack(live,note("未选图片时用示例图预览；桌面试播切回当前方向。",13),4)
            live.addView(preview,LinearLayout.LayoutParams(-1,dp(190)).apply { topMargin=dp(12) })
            row(live).apply {
                cell(button("预览竖 → 横",accentSoft,accentText) { preview.play(LANDSCAPE,cfg) })
                cell(button("预览横 → 竖",accentSoft,accentText) { preview.play(PORTRAIT,cfg) })
                cell(button("桌面试播",accent,android.graphics.Color.WHITE) {
                    if (!cfg.enabled || cfg.portraitVersion.isEmpty() && cfg.landscapeVersion.isEmpty()) toast("请先启用并选择壁纸")
                    else DualWallpaperStore.send(host,ACTION_DUAL_WALLPAPER_TEST_TRANSITION) { toast(if (it == null) "未连接" else "已发送桌面试播") }
                })
            }
            val picker = row(card(content),0)
            for (o in WallpaperOrientation.entries) {
                val label = if (o == PORTRAIT) "竖屏壁纸" else "横屏壁纸"
                val tile = column().apply { gravity=Gravity.CENTER_HORIZONTAL }
                picker.cell(tile)
                stack(tile,heading(label,15).apply { gravity=Gravity.CENTER })
                val image = ImageView(host).apply {
                    background = shape(inner,12)
                    clipToOutline = true
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = label
                }
                val holder = FrameLayout(host)
                holder.addView(image,FrameLayout.LayoutParams(dp(if (o==PORTRAIT) 80 else 128),dp(if (o==PORTRAIT) 128 else 80),Gravity.CENTER))
                tile.addView(holder,LinearLayout.LayoutParams(-1,dp(148)))
                val badge = ui.pill("跟随系统",Tone.NEUTRAL)
                stack(tile,badge,width=-2)
                tiles[o] = image to badge
                stack(tile,button("选择$label",accentSoft,accentText) { pick(o) },10)
                stack(tile,button("清除",card,errorText) { import(o,null) },4)
            }
            val tune = card(content)
            stack(tune,heading("过渡调校"))
            for (style in TransitionStyle.entries) {
                val option = column(12)
                stack(tune,option,8)
                stack(option,text(style.label,15,bold=true))
                stack(option,note(style.summary,13),4)
                styles[style] = option
                option.setOnClickListener { change(cfg.copy(style=style)); highlight() }
            }
            highlight()
            bindDuration = slider(tune,"动画时长",350,1600,50,cfg.durationMs," ms") { change(cfg.copy(durationMs=it),true) }
            bindFlow = slider(tune,"像素流动强度",20,160,1,cfg.flowIntensity,"%") { change(cfg.copy(flowIntensity=it),true) }
            bindBlur = slider(tune,"峰值柔焦",20,150,1,cfg.blurPeak,"%") { change(cfg.copy(blurPeak=it),true) }
            debugSwitch = toggle(tune,"调试日志 · HyperDualWallpaper",cfg.debug) { change(cfg.copy(debug=it)) }
            stack(content,note("复用 LSPosed「小米壁纸」作用域，无需新增勾选、无需常驻后台",13),16)
        }
    }
    private fun highlight() = styles.forEach { (style,view) ->
        view.isSelected = style == cfg.style
        view.background = if (view.isSelected) ui.ripple(ui.accentSoft,14,ui.accent) else ui.ripple(ui.inner,14)
    }

    private fun applyConfigToControls() {
        enabledSwitch.setChecked(cfg.enabled)
        highlight()
        bindDuration(cfg.durationMs)
        bindFlow(cfg.flowIntensity)
        bindBlur(cfg.blurPeak)
        debugSwitch.setChecked(cfg.debug)
    }

    fun import(o: WallpaperOrientation, uri: Uri?) {
        toast(if (uri != null) "正在导入壁纸…" else "正在清除…")
        io.execute {
            val result = runCatching {
                if (uri == null) { DualWallpaperAssets.clearImage(app,o); "" }
                else DualWallpaperAssets.importImage(app,uri,o).versionHex16
            }
            main.post {
                result.onSuccess { version ->
                    val local = if (main.hasCallbacks(save) || !DualWallpaperStore.hasLocalConfig(app)) cfg else DualWallpaperStore.read(app)
                    change(if (o == PORTRAIT) local.copy(portraitVersion=version) else local.copy(landscapeVersion=version))
                    toast(if (version.isEmpty()) "已恢复跟随系统" else "壁纸已导入")
                    if (!host.isDestroyed) thumbnails()
                }.onFailure { toast("操作失败：${it.message}") }
            }
        }
    }

    private fun thumbnails() {
        val id = ++revision
        val snapshot = cfg
        io.execute {
            val loaded = WallpaperOrientation.entries.associateWith { o ->
                val token = snapshot.version(o)
                if (token.isEmpty()) null else DualWallpaperAssets.loadThumbnail(app,o,1200)?.let { WallpaperSlot(it,token) }
            }
            main.post {
                if (host.isDestroyed || revision != id) return@post
                for ((o,tile) in tiles) {
                    val image = loaded[o]?.bitmap
                    tile.first.setImageBitmap(image)
                    if (image != null) ui.setPill(tile.second,"已自定义",Tone.OK)
                    else ui.setPill(tile.second,"跟随系统",Tone.NEUTRAL)
                }
                preview.images(loaded[PORTRAIT],loaded[LANDSCAPE])
            }
        }
    }

    private val poll = object: Runnable {
        override fun run() {
            if (!resumed) return
            DualWallpaperStore.send(host,ACTION_DUAL_WALLPAPER_PING) { b ->
                if (!resumed) return@send
                if (b == null) {
                    ui.setPill(pill,"未连接",Tone.WARN)
                    summary.text = "请检查小米壁纸作用域并重启壁纸进程"
                } else {
                    if (!hasLocalConfig && !main.hasCallbacks(save) && b.getBoolean("hasConfig")) {
                        val adoptedBundle = b.getBundle("config")
                        if (adoptedBundle != null) {
                            val raw = DualWallpaperConfig.from(adoptedBundle)
                            val adopted = raw.copy(
                                portraitVersion = if (raw.portraitVersion.isNotEmpty() && DualWallpaperAssets.file(app, PORTRAIT).isFile) raw.portraitVersion else "",
                                landscapeVersion = if (raw.landscapeVersion.isNotEmpty() && DualWallpaperAssets.file(app, LANDSCAPE).isFile) raw.landscapeVersion else "",
                            )
                            cfg = adopted
                            hasLocalConfig = true
                            DualWallpaperStore.write(app, adopted)
                            applyConfigToControls()
                            thumbnails()
                        }
                    }
                    ui.setPill(pill,"运行中",Tone.OK)
                    fun ready(o: WallpaperOrientation) = when {
                        b.getBoolean(o.name.lowercase()+"Loaded") -> "就绪"
                        cfg.version(o).isEmpty() -> "系统"
                        else -> "加载中"
                    }
                    val title = if (b.getString("orientation") == LANDSCAPE.name) "横屏" else "竖屏"
                    summary.text = "当前$title · 竖屏 ${ready(PORTRAIT)} · 横屏 ${ready(LANDSCAPE)}" +
                        (b.getString("lastError")?.let { "\n$it" } ?: "")
                }
            }
            main.postDelayed(this,2500)
        }
    }
    fun resume() {
        resumed = true
        hasLocalConfig = DualWallpaperStore.hasLocalConfig(app)
        val latest = DualWallpaperStore.read(host)
        if (latest != cfg) {
            cfg = latest
            applyConfigToControls()
        }
        preview.resume()
        thumbnails()
        main.removeCallbacks(poll)
        poll.run()
    }
    fun pause() {
        resumed = false
        if (main.hasCallbacks(save)) { main.removeCallbacks(save); save.run() }
        main.removeCallbacks(poll)
        preview.pause()
    }
}
