package com.arnab.stackcam.storage

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Saves stacked JPEG outputs to `Pictures/StackCam` and RAW DNGs to `Pictures/StackCam/RAW` via MediaStore.
 */
object GallerySaver {
    private const val TAG = "GallerySaver"
    private const val JPEG_RELATIVE_FOLDER = "Pictures/StackCam"
    private const val RAW_RELATIVE_FOLDER = "Pictures/StackCam/RAW"

    fun createSessionTimestamp(): String {
        return SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    }

    /**
     * Builds a deterministic DNG filename encoding frame index and capture parameter:
     * - Focus: `STACK_FOCUS_yyyyMMdd_HHmmss_01_d4.25.dng`
     * - HDR:   `STACK_HDR_yyyyMMdd_HHmmss_01_ev-2.0.dng`
     * - NR:    `STACK_NR_yyyyMMdd_HHmmss_01_ev0.0.dng`
     */
    fun buildFocusDngFileName(sessionTimestamp: String, frameIndexOneBased: Int, diopter: Float): String {
        return String.format(
            Locale.US,
            "STACK_FOCUS_%s_%02d_d%.2f.dng",
            sessionTimestamp,
            frameIndexOneBased,
            diopter
        )
    }

    fun buildExposureDngFileName(
        prefix: String,
        sessionTimestamp: String,
        frameIndexOneBased: Int,
        evOffset: Float
    ): String {
        return String.format(
            Locale.US,
            "%s_%s_%02d_ev%.1f.dng",
            prefix,
            sessionTimestamp,
            frameIndexOneBased,
            evOffset
        )
    }

    /**
     * Copies [sourceFile] into the device gallery under `Pictures/StackCam`,
     * applying EXIF orientation metadata so portrait rear-camera stacks display upright.
     */
    fun saveStackedJpeg(
        context: Context,
        sourceFile: File,
        prefix: String,
        rotationDegrees: Int = 90
    ): Uri? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            Log.e(TAG, "Source file missing or empty: ${sourceFile.absolutePath}")
            return null
        }

        // Stamp EXIF orientation tag directly onto the merged JPEG before copying to MediaStore.
        runCatching {
            val exif = android.media.ExifInterface(sourceFile.absolutePath)
            val orientation = when ((rotationDegrees % 360 + 360) % 360) {
                90 -> android.media.ExifInterface.ORIENTATION_ROTATE_90
                180 -> android.media.ExifInterface.ORIENTATION_ROTATE_180
                270 -> android.media.ExifInterface.ORIENTATION_ROTATE_270
                else -> android.media.ExifInterface.ORIENTATION_NORMAL
            }
            exif.setAttribute(android.media.ExifInterface.TAG_ORIENTATION, orientation.toString())
            exif.saveAttributes()
        }.onFailure {
            Log.w(TAG, "Could not write EXIF orientation tag", it)
        }

        val timestamp = createSessionTimestamp()
        val displayName = "${prefix}_$timestamp.jpg"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveStreamWithScopedStorage(
                context = context,
                displayName = displayName,
                mimeType = "image/jpeg",
                relativeFolder = JPEG_RELATIVE_FOLDER
            ) { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            }
        } else {
            saveLegacyApi26To28(
                context = context,
                subFolder = "StackCam",
                displayName = displayName,
                mimeType = "image/jpeg"
            ) { destFile ->
                FileInputStream(sourceFile).use { input ->
                    FileOutputStream(destFile).use { out -> input.copyTo(out) }
                }
            }
        }
    }

    /**
     * Writes a RAW_SENSOR [Image] as a DNG with hardware lens shading metadata into `Pictures/StackCam/RAW/`.
     * Closes [DngCreator] immediately after writing. Caller must close [rawImage] in its own finally block.
     */
    fun saveRawDng(
        context: Context,
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        rawImage: Image,
        fileName: String,
        orientation: Int = android.media.ExifInterface.ORIENTATION_ROTATE_90
    ): Uri? {
        var dngCreator: DngCreator? = null
        return try {
            dngCreator = DngCreator(characteristics, captureResult).apply {
                setOrientation(orientation)
            }
            val creator = dngCreator
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveStreamWithScopedStorage(
                    context = context,
                    displayName = fileName,
                    mimeType = "image/x-adobe-dng",
                    relativeFolder = RAW_RELATIVE_FOLDER
                ) { out ->
                    creator.writeImage(out, rawImage)
                }
            } else {
                saveLegacyApi26To28(
                    context = context,
                    subFolder = "StackCam/RAW",
                    displayName = fileName,
                    mimeType = "image/x-adobe-dng"
                ) { destFile ->
                    FileOutputStream(destFile).use { out ->
                        creator.writeImage(out, rawImage)
                    }
                }
            }
            Log.i(TAG, "Saved DNG: $fileName -> $uri")
            uri
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write DNG $fileName", e)
            null
        } finally {
            runCatching { dngCreator?.close() }
        }
    }

    /**
     * Writes a RAW_SENSOR [Image] directly to a local session file (e.g. `filesDir/sessions/<ts>/raw/raw_00.dng`).
     * Closes [DngCreator] immediately after writing. Caller must close [rawImage].
     */
    fun saveRawDngToFile(
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        rawImage: Image,
        destFile: File,
        orientation: Int = android.media.ExifInterface.ORIENTATION_ROTATE_90
    ): Boolean {
        var dngCreator: DngCreator? = null
        return try {
            destFile.parentFile?.mkdirs()
            dngCreator = DngCreator(characteristics, captureResult).apply {
                setOrientation(orientation)
            }
            java.io.BufferedOutputStream(FileOutputStream(destFile), 1024 * 1024).use { out ->
                dngCreator.writeImage(out, rawImage)
                out.flush()
            }
            Log.i(TAG, "Saved session DNG: ${destFile.absolutePath} (${destFile.length() / 1024} KB)")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing session DNG ${destFile.absolutePath}", e)
            false
        } finally {
            runCatching { dngCreator?.close() }
        }
    }

    private fun saveStreamWithScopedStorage(
        context: Context,
        displayName: String,
        mimeType: String,
        relativeFolder: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativeFolder)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: run {
            Log.e(TAG, "MediaStore insert returned null for $displayName")
            return null
        }

        return try {
            resolver.openOutputStream(uri)?.use { out ->
                writer(out)
            } ?: throw IllegalStateException("openOutputStream returned null for $uri")

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            Log.e(TAG, "Failed writing $displayName to MediaStore, deleting pending entry", e)
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacyApi26To28(
        context: Context,
        subFolder: String,
        displayName: String,
        mimeType: String,
        writer: (File) -> Unit
    ): Uri? {
        return try {
            val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            val targetDir = File(picturesDir, subFolder)
            if (!targetDir.exists()) {
                targetDir.mkdirs()
            }
            val destFile = File(targetDir, displayName)
            writer(destFile)

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.DATA, destFile.absolutePath)
                put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000L)
            }
            context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            Log.e(TAG, "Legacy save failed for $displayName", e)
            null
        }
    }
}
