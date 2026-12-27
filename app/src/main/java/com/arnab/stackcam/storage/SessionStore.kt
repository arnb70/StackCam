package com.arnab.stackcam.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max

data class SessionMetadata(
    val timestamp: String,
    val frameCount: Int,
    val nearDiopter: Float,
    val farDiopter: Float,
    val diopters: List<Float>,
    val hasRaw: Boolean,
    val hasHdr: Boolean,
    val mergedUri: String?,
    val rotationDegrees: Int = 90,
    val rawFileNames: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestamp", timestamp)
        put("frame_count", frameCount)
        put("near_diopter", nearDiopter.toDouble())
        put("far_diopter", farDiopter.toDouble())
        put("diopters", JSONArray().apply { diopters.forEach { put(it.toDouble()) } })
        put("has_raw", hasRaw)
        put("has_hdr", hasHdr)
        mergedUri?.let { put("merged_uri", it) }
        put("rotation_degrees", rotationDegrees)
        if (rawFileNames.isNotEmpty()) {
            put("raw_files", JSONArray().apply { rawFileNames.forEach(::put) })
        }
    }

    companion object {
        fun fromJson(json: JSONObject): SessionMetadata {
            val dioptersArr = json.optJSONArray("diopters")
            val diopters = buildList {
                if (dioptersArr != null) {
                    for (i in 0 until dioptersArr.length()) {
                        add(dioptersArr.optDouble(i, 0.0).toFloat())
                    }
                }
            }
            val rawArr = json.optJSONArray("raw_files")
            val rawFiles = buildList {
                if (rawArr != null) {
                    for (i in 0 until rawArr.length()) {
                        add(rawArr.optString(i))
                    }
                }
            }
            return SessionMetadata(
                timestamp = json.optString("timestamp", ""),
                frameCount = json.optInt("frame_count", diopters.size),
                nearDiopter = json.optDouble("near_diopter", 0.0).toFloat(),
                farDiopter = json.optDouble("far_diopter", 0.0).toFloat(),
                diopters = diopters,
                hasRaw = json.optBoolean("has_raw", false),
                hasHdr = json.optBoolean("has_hdr", false),
                mergedUri = if (json.has("merged_uri") && !json.isNull("merged_uri")) {
                    json.optString("merged_uri")
                } else {
                    null
                },
                rotationDegrees = json.optInt("rotation_degrees", 90),
                rawFileNames = rawFiles
            )
        }
    }
}

data class SessionRecord(
    val sessionDir: File,
    val metadata: SessionMetadata
) {
    val mergedFile: File get() = File(sessionDir, SessionStore.MERGED_FILE)
    val planesDir: File get() = File(sessionDir, SessionStore.PLANES_DIR)
    val rawDir: File get() = File(sessionDir, SessionStore.RAW_DIR)
    val focusMapFile: File get() = File(sessionDir, SessionStore.FOCUS_MAP_FILE)

    fun planeFile(index: Int): File =
        File(planesDir, String.format(Locale.US, "plane_%02d.jpg", index))
}

/**
 * Manages refocusable StackCam session bundles stored under `filesDir/sessions/<timestamp>/`:
 * - `merged.jpg`
 * - `planes/plane_00.jpg .. plane_{N-1}.jpg` (aligned focus planes)
 * - `raw/raw_00.dng .. raw_{N-1}.dng` (when RAW is enabled)
 * - `focus_map.png` (8-bit best-plane index map)
 * - `meta.json`
 */
object SessionStore {
    private const val TAG = "SessionStore"
    const val SESSIONS_ROOT = "sessions"
    const val MERGED_FILE = "merged.jpg"
    const val PLANES_DIR = "planes"
    const val RAW_DIR = "raw"
    const val FOCUS_MAP_FILE = "focus_map.png"
    const val META_FILE = "meta.json"

    fun sessionsRoot(context: Context): File = File(context.filesDir, SESSIONS_ROOT)

    fun createSessionDir(context: Context, timestamp: String): File {
        val dir = File(sessionsRoot(context), timestamp)
        File(dir, PLANES_DIR).mkdirs()
        File(dir, RAW_DIR).mkdirs()
        return dir
    }

    fun saveMetadata(sessionDir: File, metadata: SessionMetadata): File? {
        return try {
            if (!sessionDir.exists()) sessionDir.mkdirs()
            val metaFile = File(sessionDir, META_FILE)
            metaFile.writeText(metadata.toJson().toString(2))
            metaFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving meta.json in ${sessionDir.name}", e)
            null
        }
    }

    fun loadMetadata(sessionDir: File): SessionMetadata? {
        val metaFile = File(sessionDir, META_FILE)
        if (!metaFile.exists()) return null
        return try {
            SessionMetadata.fromJson(JSONObject(metaFile.readText()))
        } catch (e: Exception) {
            Log.w(TAG, "Failed reading meta.json in ${sessionDir.name}", e)
            null
        }
    }

    fun listSessions(context: Context): List<SessionRecord> {
        val root = sessionsRoot(context)
        if (!root.exists()) return emptyList()
        return root.listFiles()
            ?.filter { it.isDirectory && File(it, MERGED_FILE).exists() }
            ?.mapNotNull { dir ->
                val meta = loadMetadata(dir) ?: return@mapNotNull null
                SessionRecord(dir, meta)
            }
            ?.sortedByDescending { it.metadata.timestamp }
            .orEmpty()
    }

    fun deleteSession(sessionDir: File): Boolean {
        return try {
            sessionDir.deleteRecursively()
        } catch (e: Exception) {
            Log.e(TAG, "Failed deleting session ${sessionDir.name}", e)
            false
        }
    }

    /**
     * Decodes a JPEG plane (optionally downsampled so max edge <= [maxEdge]) and rotates
     * it upright using [rotationDegrees]. Pass `maxEdge <= 0` for full native resolution.
     */
    fun decodeOrientedBitmap(
        file: File,
        rotationDegrees: Int,
        maxEdge: Int
    ): Bitmap? {
        if (!file.exists()) return null
        return try {
            val opts = BitmapFactory.Options()
            if (maxEdge > 0) {
                opts.inJustDecodeBounds = true
                BitmapFactory.decodeFile(file.absolutePath, opts)
                val largest = max(opts.outWidth, opts.outHeight)
                var sample = 1
                while (largest / sample > maxEdge) {
                    sample *= 2
                }
                opts.inJustDecodeBounds = false
                opts.inSampleSize = sample
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val normRot = (rotationDegrees % 360 + 360) % 360
            if (normRot == 0) {
                decoded
            } else {
                val matrix = Matrix().apply { postRotate(normRot.toFloat()) }
                val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                if (rotated !== decoded) decoded.recycle()
                rotated
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed decoding bitmap ${file.name}", e)
            null
        }
    }

    /**
     * Decodes `merged.jpg` directly (already EXIF-tagged) without double-rotating if EXIF is applied,
     * falling back to [rotationDegrees] when reading raw OpenCV output files.
     */
    fun decodeMergedBitmap(file: File, fallbackRotation: Int, maxEdge: Int): Bitmap? {
        if (!file.exists()) return null
        val exifRot = runCatching {
            val exif = android.media.ExifInterface(file.absolutePath)
            when (exif.getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_UNDEFINED
            )) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                android.media.ExifInterface.ORIENTATION_NORMAL -> 0
                else -> fallbackRotation
            }
        }.getOrDefault(fallbackRotation)
        return decodeOrientedBitmap(file, exifRot, maxEdge)
    }

    /**
     * Blends adjacent full-resolution aligned planes at fractional index [planePosition]
     * (0f..frameCount-1) and exports a new JPEG copy (`STACK_REFOCUS_*.jpg`) to `Pictures/StackCam`
     * without modifying the session bundle or its RAW DNG files.
     */
    fun exportRefocusedCopy(
        context: Context,
        record: SessionRecord,
        planePosition: Float
    ): Uri? {
        val count = record.metadata.frameCount
        if (count <= 0) return null

        val clampedPos = planePosition.coerceIn(0f, (count - 1).toFloat())
        val idxA = floor(clampedPos).toInt().coerceIn(0, count - 1)
        val idxB = (idxA + 1).coerceAtMost(count - 1)
        val frac = (clampedPos - idxA).coerceIn(0f, 1f)

        val tempOut = File(context.cacheDir, "refocus_export_tmp.jpg")
        return try {
            val bmpA = decodeOrientedBitmap(record.planeFile(idxA), 0, maxEdge = 0)
                ?: return null
            val resultBmp = if (idxB == idxA || frac < 0.01f) {
                bmpA
            } else {
                val bmpB = decodeOrientedBitmap(record.planeFile(idxB), 0, maxEdge = 0)
                if (bmpB == null) {
                    bmpA
                } else {
                    val out = Bitmap.createBitmap(bmpA.width, bmpA.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(out)
                    canvas.drawBitmap(bmpA, 0f, 0f, null)
                    val paint = Paint().apply { alpha = (frac * 255f).toInt().coerceIn(0, 255) }
                    canvas.drawBitmap(bmpB, 0f, 0f, paint)
                    bmpA.recycle()
                    bmpB.recycle()
                    out
                }
            }

            FileOutputStream(tempOut).use { out ->
                resultBmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
            }
            resultBmp.recycle()

            GallerySaver.saveStackedJpeg(
                context = context,
                sourceFile = tempOut,
                prefix = "STACK_REFOCUS",
                rotationDegrees = record.metadata.rotationDegrees
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed exporting refocused copy", e)
            null
        } finally {
            if (tempOut.exists()) tempOut.delete()
        }
    }

    /**
     * Exports a copy of `merged.jpg` into `Pictures/StackCam`.
     */
    fun exportMergedCopy(context: Context, record: SessionRecord): Uri? {
        if (!record.mergedFile.exists()) return null
        val tempCopy = File(context.cacheDir, "merged_export_tmp.jpg")
        return try {
            record.mergedFile.copyTo(tempCopy, overwrite = true)
            GallerySaver.saveStackedJpeg(
                context = context,
                sourceFile = tempCopy,
                prefix = if (record.metadata.hasHdr) "STACK_HYBRID" else "STACK_FOCUS",
                rotationDegrees = record.metadata.rotationDegrees
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed exporting merged copy", e)
            null
        } finally {
            if (tempCopy.exists()) tempCopy.delete()
        }
    }
}
