package com.arnab.stackcam.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.heifwriter.HeifWriter
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hardware-accelerated HEIF (`.heic`) encoder using `androidx.heifwriter.HeifWriter`
 * with safe even-dimension cropping and `MediaStore` publishing to `DCIM/StackCam`.
 */
object HeifEncoder {
    private const val TAG = "HeifEncoder"
    private const val STOP_TIMEOUT_MS = 5_000L

    fun encodeBitmapToHeic(
        bitmap: Bitmap,
        outFile: File,
        quality: Int = 92,
        rotationDegrees: Int = 0
    ): Boolean {
        if (bitmap.isRecycled || bitmap.width < 2 || bitmap.height < 2) return false
        val evenW = (bitmap.width / 2) * 2
        val evenH = (bitmap.height / 2) * 2
        var toRecycle: Bitmap? = null
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val safeBmp = if (evenW != bitmap.width || evenH != bitmap.height || bitmap.colorSpace != p3) {
            // Properly color-convert into Display P3 via Canvas (never re-tag sRGB bytes as P3!)
            val dst = Bitmap.createBitmap(evenW, evenH, Bitmap.Config.ARGB_8888, false, p3)
            val canvas = Canvas(dst)
            canvas.drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            toRecycle = dst
            dst
        } else {
            bitmap
        }

        val rot = ((rotationDegrees % 360) + 360) % 360
        var writer: HeifWriter? = null
        return try {
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) outFile.delete()
            writer = HeifWriter.Builder(
                outFile.absolutePath,
                evenW,
                evenH,
                HeifWriter.INPUT_MODE_BITMAP
            )
                .setQuality(quality.coerceIn(1, 100))
                .setRotation(rot)
                .setMaxImages(1)
                .setGridEnabled(true)
                .build()
            writer.start()
            writer.addBitmap(safeBmp)
            writer.stop(STOP_TIMEOUT_MS)
            outFile.exists() && outFile.length() > 0L
        } catch (e: Exception) {
            Log.e(TAG, "HEIC encode failed for ${outFile.name}", e)
            runCatching { outFile.delete() }
            false
        } finally {
            runCatching { writer?.close() }
            toRecycle?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    fun publishHeicToDcim(
        context: Context,
        tmpHeic: File,
        tag: String
    ): Uri? {
        if (!tmpHeic.exists() || tmpHeic.length() == 0L) return null
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "StackCam_${tag}_$ts.heic"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/heic")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/StackCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tmpHeic).use { inp -> inp.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
            }
            Log.i(TAG, "Published HEIC to DCIM/StackCam: $displayName")
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.e(TAG, "Failed publishing HEIC to MediaStore", e)
            null
        }
    }

    fun publishDngToDcim(
        context: Context,
        srcDng: File,
        displayName: String
    ): Uri? {
        if (!srcDng.exists() || srcDng.length() == 0L) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/StackCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(srcDng).use { inp -> inp.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null)
            }
            Log.i(TAG, "Published DNG to DCIM/StackCam: $displayName")
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            Log.e(TAG, "Failed publishing DNG to MediaStore", e)
            null
        }
    }
}
