package io.maga.hyperos.core

import io.maga.hyperos.notif.NotifPriorityStore
import io.maga.hyperos.pageblur.Config
import org.json.JSONArray
import org.json.JSONObject

/** Pure codec. Missing sections in a legacy file never reset unrelated features. */
object MagaConfigBackup {
    data class Notifications(val pinEnabled: Boolean,val importanceEnabled: Boolean,val pins:Set<String>) {
        fun merge(local: Notifications) = local.copy(pins=local.pins+pins)
    }
    data class Snapshot(val bar:ConfigBackup.ParsedBackup,val page:Config?,val notifications:Notifications?) {
        fun config()=bar.config()
        fun wrappedFormat()=bar.wrappedFormat()
        fun backupVersion()=bar.backupVersion()
        fun appVersion()=bar.appVersion()
        fun exportedAt()=bar.exportedAt()
        fun description()=if(page==null) "旧版小白条（其他两项不变）" else "MAGA 全部配置 · 壁纸 ${page.configuredPages} 页 / 半径 ${page.maxRadius} · 置顶 ${notifications!!.pins.size} 个应用"
    }
    @JvmStatic fun encode(bar:ConfigModel,page:Config,n:Notifications,version:String,time:Long):String {
        val json=JSONObject().put("format","MAGA").put("version",1)
            .put("pageBlur",JSONObject(page.values())).put("hyperBar",JSONObject(ConfigBackup.export(bar,version,time)))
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
                Notifications(n.get("pinEnabled") as Boolean,n.get("importanceEnabled") as Boolean,NotifPriorityStore.parse(n.getJSONArray("pins").toString())))
        }catch(e:org.json.JSONException){throw IllegalArgumentException("备份缺少有效的配置段",e)}catch(e:ClassCastException){throw IllegalArgumentException("备份字段类型错误",e)}
    }
}
