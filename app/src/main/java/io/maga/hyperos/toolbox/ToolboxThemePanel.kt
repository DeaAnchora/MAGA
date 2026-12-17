package io.maga.hyperos.toolbox

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import io.maga.hyperos.core.MagaModuleProbe
import io.maga.hyperos.ui.HyperSwitch
import io.maga.hyperos.ui.MagaStyle
import io.maga.hyperos.toolbox.ToolboxThemeStore.*

class ToolboxThemePanel(private val host: Activity, private val ui: MagaStyle) {
    private val root = ui.column(16).apply { val p=ui.dp(16); setPadding(p,ui.dp(4),p,p) }
    val view = ui.scroll(root)
    private val status = ui.note("")
    private var current = DEFAULT
    private var busy = false
    private val master: HyperSwitch
    private val side: HyperSwitch
    private val details = ui.column(10)
    private val modes = ChipGroup(host).apply { isSingleSelection=true; isSelectionRequired=true }
    private val hint = ui.note("")
    private val reset = ui.button("恢复默认设置",ui.errorSoft,ui.errorText) { save(DEFAULT) }

    init {
        val info = ui.card(root,0)
        ui.stack(info,status)
        ui.stack(info,ui.note("请在 LSPosed 中勾选「安全中心」com.miui.securitycenter 并重启一次安全中心或重启手机；生效后切换模式实时生效，收起再打开即可查看。"),8)
        val card = ui.card(root)
        master = option(card,"启用工具箱配色统一") { save(Config(if(it) MODE_DARK else MODE_OFF,current.normalSidebar())) }
        ui.stack(card,details,10)
        for (mode in 1..2) modes.addView(Chip(host).apply {
            id=View.generateViewId(); text=Config(mode,false).label(); isCheckable=true
            setOnClickListener { save(Config(mode,current.normalSidebar())) }
        })
        ui.stack(details,modes); ui.stack(details,hint,8)
        side = option(details,"同时应用于普通侧边栏") { save(Config(current.mode(),it)) }
        ui.stack(details,ui.note("开启后，非视频/游戏界面的普通侧边栏也会同步深色磨砂风格；液态毛玻璃模式下保留普通侧边栏原有材质。"),6)
        ui.stack(root,reset,12)
        resume()
    }
    private fun option(parent: LinearLayout,title:String,change:(Boolean)->Unit):HyperSwitch {
        val toggle=HyperSwitch(ui,false,title,change)
        ui.stack(parent,LinearLayout(host).apply {
            gravity=android.view.Gravity.CENTER_VERTICAL
            addView(ui.heading(title),LinearLayout.LayoutParams(0,-2,1f));addView(toggle)
        },10)
        return toggle
    }
    fun resume() {
        current=runCatching { read(host) }.getOrDefault(DEFAULT)
        val mode=current.mode()
        master.setChecked(mode!=0); side.setChecked(current.normalSidebar())
        details.visibility=if(mode==0) View.GONE else View.VISIBLE
        if(mode!=0) modes.check(modes.getChildAt(mode-1).id)
        hint.text=if(mode==1) "将侧边栏应用条统一为工具箱同款深色磨砂质感，与视频/游戏工具箱融为一体。" else "将视频工具箱与游戏工具箱主卡片统一为侧边栏同款液态毛玻璃材质，并优化通透层次与文字投影，明暗画面下均清晰可读。"
        status.text=if(MagaModuleProbe.isSelfHooked()) "模块自身已激活 · 请确认安全中心作用域" else "未检测到模块自身激活"
        master.isEnabled=!busy; side.isEnabled=!busy; reset.isEnabled=!busy
        for(i in 0 until modes.childCount) modes.getChildAt(i).isEnabled=!busy
    }
    private fun save(v:Config) {
        if(busy) return
        busy=true; resume(); status.text="正在保存…"
        Thread {
            val ok=runCatching { write(host.applicationContext,v) }.getOrDefault(false)
            host.runOnUiThread {
                busy=false; resume()
                if(!ok) status.text="保存失败，请授予 WRITE_SECURE_SETTINGS 或 Root 权限"
            }
        }.start()
    }
}