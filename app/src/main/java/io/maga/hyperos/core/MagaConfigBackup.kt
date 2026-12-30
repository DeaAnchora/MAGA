package io.maga.hyperos.core

import io.maga.hyperos.notif.NotifPriorityStore
import io.maga.hyperos.pageblur.Config
import io.maga.hyperos.statusbar.StatusBarClusterConfig
import io.maga.hyperos.toolbox.ToolboxThemeStore.Config as Theme
import io.maga.hyperos.a11yhide.AccessibilityHideConfig
import io.maga.hyperos.assistant.AssistantShortcutConfig
import io.maga.hyperos.dualwallpaper.DualWallpaperConfig
import io.maga.hyperos.interconnect.InterconnectConfig
import io.maga.hyperos.lockclock.LockscreenClockConfig
import io.maga.hyperos.vpnhide.VpnHideConfig
import org.json.JSONArray
import org.json.JSONObject

/** Pure codec. Missing sections in a legacy file never reset unrelated features. */
object MagaConfigBackup {
    data class Notifications(val pinEnabled: Boolean,val importanceEnabled: Boolean,val pins:Set<String>) {
        fun merge(local: Notifications) = local.copy(pins=local.pins+pins)
    }
    data class Snapshot(val bar:ConfigBackup.ParsedBackup,val page:Config?,val notifications:Notifications?,val toolboxTheme:Theme?=null,val statusBarCluster:StatusBarClusterConfig?=null,
        val dualWallpaper:DualWallpaperConfig?=null, val lockscreenClock: LockscreenClockConfig? = null, val assistantShortcut: AssistantShortcutConfig? = null, val accessibilityHide: AccessibilityHideConfig? = null, val vpnHide: VpnHideConfig? = null, val interconnect: InterconnectConfig? = null) {
        fun lockscreenClockToApply(mode: ConfigBackup.ImportMode) =
            lockscreenClock.takeIf { mode == ConfigBackup.ImportMode.REPLACE }
        fun assistantShortcutToApply(mode: ConfigBackup.ImportMode) =
            assistantShortcut.takeIf { mode == ConfigBackup.ImportMode.REPLACE }
        fun interconnectToApply(mode: ConfigBackup.ImportMode) =
            interconnect?.takeIf { mode == ConfigBackup.ImportMode.REPLACE }?.normalized()
        fun accessibilityHideToApply(mode: ConfigBackup.ImportMode, local: AccessibilityHideConfig) =
            accessibilityHide?.let { incoming ->
                when (mode) {
                    ConfigBackup.ImportMode.REPLACE -> incoming.normalized()
                    ConfigBackup.ImportMode.MERGE_KEEP_LOCAL ->
                        local.copy(packages = local.packages + incoming.packages).normalized()
                }
            }
        fun vpnHideToApply(mode: ConfigBackup.ImportMode, local: VpnHideConfig) =
            vpnHide?.let { incoming ->
                when (mode) {
                    ConfigBackup.ImportMode.REPLACE -> incoming.normalized()
                    ConfigBackup.ImportMode.MERGE_KEEP_LOCAL ->
                        local.copy(packages = local.packages + incoming.packages).normalized()
                }
            }
        fun dualToApply(mode: ConfigBackup.ImportMode, local: DualWallpaperConfig) =
            dualWallpaper?.takeIf { mode == ConfigBackup.ImportMode.REPLACE }?.copy(
                portraitVersion = local.portraitVersion, landscapeVersion = local.landscapeVersion)
        fun config()=bar.config()
        fun wrappedFormat()=bar.wrappedFormat()
        fun backupVersion()=bar.backupVersion()
        fun appVersion()=bar.appVersion()
        fun exportedAt()=bar.exportedAt()
        // This module has only scalar preferences; merge keeps local, even explicit OFF.
        fun clusterToApply(mode:ConfigBackup.ImportMode) = statusBarCluster.takeIf { mode == ConfigBackup.ImportMode.REPLACE }
        fun description()=if(page==null) "旧版小白条（其他功能不变）" else "MAGA 全部配置 · 壁纸 ${page.configuredPages} 页 / 半径 ${page.maxRadius} · 置顶 ${notifications!!.pins.size} 个应用" +
            (toolboxTheme?.let { " · 工具箱 ${it.label()}（普通侧边栏${if(it.normalSidebar()) "同步" else "不同步"}）" } ?: " · 工具箱不变") +
            (statusBarCluster?.let { " · 状态栏合体${if(it.enabled) "开启" else "关闭"} / ${it.style.label} / " +
                "${it.proportion.label} / ${it.colorMode.label} / ${it.networkSlotMode.label} / ${it.scalePercent}%" }
                ?: " · 状态栏合体不变") + (dualWallpaper?.let { " · 横竖屏壁纸 ${it.style.label}（不含图片）" } ?: "") +
            (lockscreenClock?.let { " · 锁屏时钟 ${it.summaryText()}" } ?: "") +
            (assistantShortcut?.let { " · 默认助理 ${it.summaryText()}" } ?: "") +
            (accessibilityHide?.let { " · 无障碍隐匿 ${it.summaryText()}" } ?: "") +
            (vpnHide?.let { " · VPN 隐匿 ${it.summaryText()}" } ?: "") +
            (interconnect?.let { " · 跨区互联 ${it.summaryText()}" } ?: "")
    }
    @JvmStatic fun encode(bar:ConfigModel,page:Config,n:Notifications,version:String,time:Long,theme:Theme?=null,cluster:StatusBarClusterConfig?=null,dualWallpaper:DualWallpaperConfig?=null, lockscreenClock: LockscreenClockConfig? = null, assistantShortcut: AssistantShortcutConfig? = null, accessibilityHide: AccessibilityHideConfig? = null, vpnHide: VpnHideConfig? = null, interconnect: InterconnectConfig? = null):String {
        val json=JSONObject().put("format","MAGA").put("version",1)
            .put("pageBlur",JSONObject(page.values())).put("hyperBar",JSONObject(ConfigBackup.export(bar,version,time)))
            .apply { theme?.let { put("toolboxTheme",JSONObject().put("mode",it.mode()).put("normalSidebar",it.normalSidebar())) } }
            .apply { cluster?.let { put("statusBarCluster",it.toJson()) } }
            .apply { lockscreenClock?.let { put("lockscreenClock", it.toJson()) } }
            .apply { assistantShortcut?.let { put("assistantShortcut", it.toJson()) } }
            .apply { accessibilityHide?.let { put("accessibilityHide", it.toJson()) } }
            .apply { vpnHide?.let { put("vpnHide", it.toJson()) } }
            .apply { interconnect?.let { put("interconnect", it.toJson()) } }
            .apply { dualWallpaper?.let { put("dualWallpaper",it.toBackupJson()) } }
            .put("notifPriority",JSONObject().put("pinEnabled",n.pinEnabled).put("importanceEnabled",n.importanceEnabled).put("pins",JSONArray(NotifPriorityStore.encode(n.pins)))).toString(2)
        require(json.toByteArray().size<=ConfigBackup.MAX_BACKUP_BYTES){"备份超过 2 MB"};return json
    }
    @JvmStatic fun parse(input:String):Snapshot {
        require(input.length<=ConfigBackup.MAX_BACKUP_BYTES && input.toByteArray().size<=ConfigBackup.MAX_BACKUP_BYTES){"备份超过 2 MB"}
        val text=input.removePrefix("\uFEFF"); ConfigBackup.checkSyntax(text)
        try {
            val root=JSONObject(text);if(root.opt("format")!="MAGA")return Snapshot(ConfigBackup.parse(text),null,null)
            require(root.opt("version")==1){"不支持的 MAGA 备份版本"}
            val p=root.getJSONObject("pageBlur");val values=p.keys().asSequence().associateWith { p.get(it) };val page=Config.from(values)
            require(page.values().all{(k,v)->values[k]==v}){"壁纸配置字段缺失或超出范围"}
            val n=root.getJSONObject("notifPriority");return Snapshot(ConfigBackup.parse(root.getJSONObject("hyperBar").toString()),page,
                Notifications(n.get("pinEnabled") as Boolean,n.get("importanceEnabled") as Boolean,NotifPriorityStore.parse(n.getJSONArray("pins").toString())),ConfigBackup.toolboxTheme(root),
                 if (root.has("statusBarCluster")) StatusBarClusterConfig.fromJson(root.getJSONObject("statusBarCluster")) else null,
                 if (root.has("dualWallpaper")) DualWallpaperConfig.fromBackupJson(root.getJSONObject("dualWallpaper")) else null,
                 if (root.has("lockscreenClock")) LockscreenClockConfig.fromJsonStrict(root.getJSONObject("lockscreenClock")) else null,
                 if (root.has("assistantShortcut")) AssistantShortcutConfig.fromJsonStrict(root.getJSONObject("assistantShortcut")) else null,
                 if (root.has("accessibilityHide")) AccessibilityHideConfig.fromJsonStrict(root.getJSONObject("accessibilityHide")) else null,
                 if (root.has("vpnHide")) VpnHideConfig.fromJsonStrict(root.getJSONObject("vpnHide")) else null,
                 if (root.has("interconnect")) InterconnectConfig.fromJsonStrict(root.getJSONObject("interconnect")) else null)
        }catch(e:org.json.JSONException){throw IllegalArgumentException("备份缺少有效的配置段",e)}catch(e:ClassCastException){throw IllegalArgumentException("备份字段类型错误",e)}
    }
}
