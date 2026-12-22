package io.maga.hyperos.core

import android.app.BroadcastOptions
import android.content.Context
import io.maga.hyperos.toolbox.ToolboxThemeStore
import io.maga.hyperos.statusbar.StatusBarClusterStore
import android.content.Intent
import io.maga.hyperos.dualwallpaper.DualWallpaperStore
import io.maga.hyperos.lockclock.LockscreenClockStore
import io.maga.hyperos.pageblur.*
import io.maga.hyperos.notif.*
import io.maga.hyperos.notif.NotifPriorityStore.*

internal object BackupStorage {
    private fun prefs(c:Context)=c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun notifications(c:Context)=MagaConfigBackup.Notifications(SecurePrefs.on(c,PIN),SecurePrefs.on(c,IMPORTANCE),SecurePrefs.pins(c))
    @JvmStatic fun export(c:Context,bar:ConfigModel,version:String,time:Long)=MagaConfigBackup.encode(bar,Config.from(prefs(c)),notifications(c),version,time,ToolboxThemeStore.read(c),StatusBarClusterStore.read(c),DualWallpaperStore.read(c),LockscreenClockStore.read(c))
    private fun write(c:Context,n:MagaConfigBackup.Notifications):Boolean = SecurePrefs.put(c,LIST,encode(n.pins)) &&
        SecurePrefs.put(c,PIN,if(n.pinEnabled)"1" else "0") && SecurePrefs.put(c,IMPORTANCE,if(n.importanceEnabled)"1" else "0")
    @JvmStatic fun apply(c:Context,backup:MagaConfigBackup.Snapshot,mode:ConfigBackup.ImportMode):Boolean {
        val local=ConfigStore.read(c).model;val next=ConfigBackup.apply(local,backup.config(),mode)
        val incoming=backup.notifications ?: return ConfigStore.write(c,next)
        if(!SecurePrefs.primary() || !ConfigStore.hasWritePermission(c))return false
        val old=notifications(c);val replace=mode==ConfigBackup.ImportMode.REPLACE
        val result=if(replace)incoming else incoming.merge(old)
        // MERGE_KEEP_LOCAL preserves scalar preferences, including explicit OFF.
        val theme=backup.toolboxTheme?.takeIf { replace }
        val previous=theme?.let { ToolboxThemeStore.read(c) }
        val cluster=backup.clusterToApply(mode)
        val previousCluster=cluster?.let { StatusBarClusterStore.read(c) }
        val clock = backup.lockscreenClockToApply(mode)
        val previousClock = clock?.let { LockscreenClockStore.read(c) }
        fun rollback() {
            previousClock?.let { runCatching { LockscreenClockStore.write(c, it) } }
            previous?.let { runCatching { ToolboxThemeStore.write(c,it) } }
            previousCluster?.let { runCatching { StatusBarClusterStore.write(c,it) } }
            runCatching { write(c,old) }
        }
        try {
            if(theme!=null && !ToolboxThemeStore.write(c,theme)) return false
            if(cluster!=null && !StatusBarClusterStore.write(c,cluster)){rollback();return false}
            if (clock != null && !LockscreenClockStore.write(c, clock)) { rollback(); return false }
            if(!write(c,result) || !ConfigStore.write(c,next)){rollback();return false}
        }catch(e:RuntimeException){rollback();throw e}
        if (replace && backup.dualWallpaper != null) {
            backup.dualToApply(mode,DualWallpaperStore.read(c))?.let { DualWallpaperStore.write(c,it) }
        }
        if(replace){val page=backup.page!!;page.write(prefs(c)); val intent=Intent(ACTION_SETTINGS_CHANGED).setPackage(WALLPAPER).putExtra("config",page.bundle())
            .putExtra("nonce",java.security.SecureRandom().nextLong());c.sendOrderedBroadcast(intent,null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),null,null,0,null,null)}
        return true
    }
}
