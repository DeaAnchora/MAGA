package io.maga.hyperos.dualwallpaper

import android.content.Context
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.UUID

internal fun File.replaceAtomically(write: (File) -> Unit) {
    parentFile?.mkdirs()
    val tmp = File(parentFile, "$name.tmp")
    try {
        write(tmp)
        check(tmp.renameTo(this)) { "Cannot replace $name" }
    } finally { tmp.delete() }
}

object DualWallpaperAssets {
    data class ImportResult(val versionHex16: String, val width: Int, val height: Int, val fileBytes: Long)
    internal fun file(c: Context, o: WallpaperOrientation) = File(c.filesDir, "dual_wallpaper/${o.name.lowercase()}.jpg")
    val configUri: Uri get() = Uri.parse("content://$DUAL_ASSET_AUTHORITY")
    fun assetUri(orientation: WallpaperOrientation): Uri = Uri.parse("content://$DUAL_ASSET_AUTHORITY/${orientation.name.lowercase()}")

    internal fun decode(maxEdge: Int, exif: Boolean = false, open: () -> InputStream): Bitmap {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it,null,opts) }
        require(opts.outWidth > 0 && opts.outHeight > 0 && maxEdge > 0) { "图片无效" }
        val tag = if (exif) runCatching { open().use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)
        } }.getOrDefault(1) else 1
        val edge = maxOf(opts.outWidth,opts.outHeight)
        // BitmapFactory rounds down to a power of two. Bound the decoded allocation,
        // not just the final canvas (important for square high-resolution photos).
        var sample = 1
        while ((edge-1)/sample >= maxEdge && sample < (1 shl 30)) sample *= 2
        opts.inSampleSize = sample
        opts.inJustDecodeBounds = false
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888
        val src = requireNotNull(open().use { BitmapFactory.decodeStream(it,null,opts) })
        val scale = minOf(1f,maxEdge.toFloat()/maxOf(src.width,src.height))
        if (scale == 1f && tag !in 2..8 && src.config == Bitmap.Config.ARGB_8888 && !src.hasAlpha()) return src
        val transform = Matrix().apply {
            setRotate(when(tag) { 3,4 -> 180f; 5,6 -> 90f; 7,8 -> -90f; else -> 0f })
            postScale(if (tag in listOf(2,4,5,7)) -scale else scale, scale)
        }
        val bounds = RectF(0f,0f,src.width.toFloat(),src.height.toFloat())
        transform.mapRect(bounds)
        transform.postTranslate(-bounds.left,-bounds.top)
        fun size(v: Float) = Math.round(v).coerceIn(1,maxEdge)
        val result = Bitmap.createBitmap(size(bounds.width()),size(bounds.height()),Bitmap.Config.ARGB_8888)
        Canvas(result).apply { drawColor(Color.BLACK); drawBitmap(src,transform,Paint(Paint.FILTER_BITMAP_FLAG)) }
        src.recycle()
        return result
    }

    @Synchronized fun importImage(context: Context, uri: Uri, orientation: WallpaperOrientation): ImportResult {
        val bitmap = decode(3008,true) { requireNotNull(context.contentResolver.openInputStream(uri)) }
        val out = file(context,orientation)
        try {
            out.replaceAtomically { tmp -> tmp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,93,it)) } }
            return ImportResult(UUID.randomUUID().toString().replace("-","").take(16),bitmap.width,bitmap.height,out.length())
        } finally { bitmap.recycle() }
    }
    @Synchronized fun clearImage(context: Context, orientation: WallpaperOrientation) {
        val f = file(context,orientation)
        check(!f.exists() || f.delete())
    }
    fun loadThumbnail(context: Context, orientation: WallpaperOrientation, maxEdgePx: Int) = runCatching {
        decode(maxEdgePx) { file(context,orientation).inputStream() }
    }.getOrNull()
}
