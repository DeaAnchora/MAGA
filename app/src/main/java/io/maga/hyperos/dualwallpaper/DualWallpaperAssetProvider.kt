package io.maga.hyperos.dualwallpaper

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import io.maga.hyperos.pageblur.WALLPAPER
import java.io.FileNotFoundException

class DualWallpaperAssetProvider : ContentProvider() {
    override fun onCreate() = true
    private fun checked(uri: Uri): java.io.File {
        val uid = Binder.getCallingUid()
        val c = requireNotNull(context)
        if (uid != Process.myUid() && c.packageManager.getPackagesForUid(uid)?.contains(WALLPAPER) != true)
            throw SecurityException("Private wallpaper")
        val o = WallpaperOrientation.entries.firstOrNull { DualWallpaperAssets.assetUri(it) == uri }
            ?: throw FileNotFoundException()
        return DualWallpaperAssets.file(c,o)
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
