package com.astrlocal.ai.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import kotlin.math.max

/**
 * 应用背景图：统一存成 filesDir/background.jpg（最长边压到 2160 以内，JPEG 88）。
 * Settings.bgImage 只是开关，真正的图片在这里；清除背景时删掉文件。
 */
object Backgrounds {
    const val FILE_NAME = "background.jpg"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    fun exists(context: Context): Boolean = file(context).length() > 0

    fun save(context: Context, uri: Uri): Boolean {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            var sample = 1
            while (max(bounds.outWidth / sample, bounds.outHeight / sample) > 2160) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return false
            file(context).outputStream().use { os -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, os) }
            bmp.recycle()
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun clear(context: Context) {
        runCatching { file(context).delete() }
    }
}
