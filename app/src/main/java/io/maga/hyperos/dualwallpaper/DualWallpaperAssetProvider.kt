package io.maga.hyperos.dualwallpaper

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.provider.Settings
import io.maga.hyperos.pageblur.Config
import io.maga.hyperos.pageblur.GLOBAL_PAGE_BLUR_CONFIG
import io.maga.hyperos.pageblur.PREFS
import io.maga.hyperos.pageblur.WALLPAPER
import java.io.FileNotFoundException

class DualWallpaperAssetProvider : ContentProvider() {
    override fun onCreate() = true
    private fun checkConfigCaller(c: Context) {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return
        if (c.packageManager.getPackagesForUid(uid)?.contains(WALLPAPER) == true) return
        throw SecurityException("Private config")
    }
    private fun checked(uri: Uri): java.io.File {
        val uid = Binder.getCallingUid()
        val c = requireNotNull(context)
        if (uid != Process.myUid() && c.packageManager.getPackagesForUid(uid)?.contains(WALLPAPER) != true)
            throw SecurityException("Private wallpaper")
        val o = WallpaperOrientation.entries.firstOrNull { DualWallpaperAssets.assetUri(it) == uri }
            ?: throw FileNotFoundException()
        return DualWallpaperAssets.file(c,o)
    }
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val c = requireNotNull(context)
        checkConfigCaller(c)
        return when (method) {
            METHOD_GET_PAGE_BLUR_CONFIG -> {
                val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val cfg = if (prefs.all.isNotEmpty()) {
                    Config.from(prefs)
                } else {
                    val global = runCatching {
                        Settings.Global.getString(c.contentResolver, GLOBAL_PAGE_BLUR_CONFIG)
                    }.getOrNull()
                    Config.fromJsonString(global)
                }
                Bundle().apply {
                    putBoolean(EXTRA_HAS_CONFIG, cfg != null)
                    if (cfg != null) putBundle(EXTRA_CONFIG, cfg.bundle())
                }
            }
            METHOD_GET_DUAL_CONFIG -> {
                val prefs = c.getSharedPreferences(DUAL_WALLPAPER_PREFS, Context.MODE_PRIVATE)
                val cfg = if (prefs.all.isNotEmpty()) {
                    DualWallpaperConfig.from(prefs)
                } else {
                    val global = runCatching {
                        Settings.Global.getString(c.contentResolver, GLOBAL_DUAL_WALLPAPER_CONFIG)
                    }.getOrNull()
                    DualWallpaperConfig.fromJsonString(global)
                }
                Bundle().apply {
                    putBoolean(EXTRA_HAS_CONFIG, cfg != null)
                    if (cfg != null) putBundle(EXTRA_CONFIG, cfg.bundle())
                }
            }
            else -> throw UnsupportedOperationException("Unknown method: $method")
        }
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = checked(uri)
        if (mode != "r") throw SecurityException("Read only")
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor {
        val f = checked(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            if (f.isFile) addRow(columns.map { when(it) {
                OpenableColumns.DISPLAY_NAME -> f.name
                OpenableColumns.SIZE -> f.length()
                else -> null
            } })
        }
    }
    override fun getType(uri: Uri) = "image/jpeg"
    override fun insert(uri: Uri, values: ContentValues?): Nothing = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Nothing = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Nothing = throw UnsupportedOperationException()
}
