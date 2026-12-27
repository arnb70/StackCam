package com.arnab.stackcam.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.StatFs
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
    val totalSizeBytes: Long = 0L,
    val rawFileNames: List<String> = emptyList(),
    val rawPaths: List<String> = emptyList(),
    val rawSizes: List<Long> = emptyList(),
    val captureMs: Long = 0L,
    val alignMs: Long = 0L,
    val mergeMs: Long = 0L,
    val saveMs: Long = 0L,
    val peakMode: Boolean = false,
    val cameraLabel: String = "",
    val eqFocalLength35mm: Float = 0f,
    val sensorProfile: String = "",
    val oisEnabled: Boolean = false,
    val hiResEnabled: Boolean = false,
    val resolutionWidth: Int = 0,
    val resolutionHeight: Int = 0,
    val resolutionMegapixels: Int = 0,
    val isMaxResPixelMode: Boolean = false,
    val isStarred: Boolean = false,
    val totalZoom: Float = 1f,
    val localZoom: Float = 1f
) {
    val resolutionSummary: String?
        get() = when {
            resolutionMegapixels > 0 && resolutionWidth > 0 && resolutionHeight > 0 ->
                if (isMaxResPixelMode) {
                    "${resolutionMegapixels}MP Max • ${resolutionWidth}×${resolutionHeight}"
                } else {
                    "${resolutionMegapixels}MP • ${resolutionWidth}×${resolutionHeight}"
                }
            resolutionMegapixels > 0 -> "${resolutionMegapixels}MP"
            else -> null
        }

    val lensSummary: String?
        get() = when {
            cameraLabel.isNotBlank() && eqFocalLength35mm > 0f ->
                String.format(Locale.US, "%s • %.0fmm", cameraLabel, eqFocalLength35mm)
            cameraLabel.isNotBlank() -> cameraLabel
            else -> null
        }

    val timingSummary: String?
        get() {
            if (captureMs <= 0L && alignMs <= 0L && mergeMs <= 0L && saveMs <= 0L) return null
            return String.format(
                Locale.US,
                "Cap %.1fs • Align %.1fs • Merge %.1fs • Save %.1fs",
                captureMs / 1000.0,
                alignMs / 1000.0,
                mergeMs / 1000.0,
                saveMs / 1000.0
            )
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("timestamp", timestamp)
        put("frame_count", frameCount)
        put("near_diopter", nearDiopter.toDouble())
        put("far_diopter", farDiopter.toDouble())
        put("diopters", JSONArray().apply { diopters.forEach { put(it.toDouble()) } })
        put("has_raw", hasRaw)
        put("has_hdr", hasHdr)
        put("total_size_bytes", totalSizeBytes)
        mergedUri?.let { put("merged_uri", it) }
        put("rotation_degrees", rotationDegrees)
        put("capture_ms", captureMs)
        put("align_ms", alignMs)
        put("merge_ms", mergeMs)
        put("save_ms", saveMs)
        put("peak_mode", peakMode)
        if (cameraLabel.isNotBlank()) put("camera_label", cameraLabel)
        if (eqFocalLength35mm > 0f) put("eq_focal_length_35mm", eqFocalLength35mm.toDouble())
        if (sensorProfile.isNotBlank()) put("sensor_profile", sensorProfile)
        put("ois_enabled", oisEnabled)
        put("hi_res_enabled", hiResEnabled)
        if (resolutionWidth > 0) put("resolution_width", resolutionWidth)
        if (resolutionHeight > 0) put("resolution_height", resolutionHeight)
        if (resolutionMegapixels > 0) put("resolution_megapixels", resolutionMegapixels)
        put("is_max_res_pixel_mode", isMaxResPixelMode)
        put("is_starred", isStarred)
        put("total_zoom", totalZoom.toDouble())
        put("local_zoom", localZoom.toDouble())
        if (rawFileNames.isNotEmpty()) {
            put("raw_files", JSONArray().apply { rawFileNames.forEach(::put) })
        }
        if (rawPaths.isNotEmpty()) {
            put("raw_paths", JSONArray().apply { rawPaths.forEach(::put) })
        }
        if (rawSizes.isNotEmpty()) {
            put("raw_sizes", JSONArray().apply { rawSizes.forEach(::put) })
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
            val rawPathsArr = json.optJSONArray("raw_paths")
            val rawPaths = buildList {
                if (rawPathsArr != null) {
                    for (i in 0 until rawPathsArr.length()) {
                        add(rawPathsArr.optString(i))
                    }
                }
            }
            val rawSizesArr = json.optJSONArray("raw_sizes")
            val rawSizes = buildList {
                if (rawSizesArr != null) {
                    for (i in 0 until rawSizesArr.length()) {
                        add(rawSizesArr.optLong(i, 0L))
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
                totalSizeBytes = json.optLong("total_size_bytes", 0L),
                rawFileNames = rawFiles,
                rawPaths = rawPaths,
                rawSizes = rawSizes,
                captureMs = json.optLong("capture_ms", 0L),
                alignMs = json.optLong("align_ms", 0L),
                mergeMs = json.optLong("merge_ms", 0L),
                saveMs = json.optLong("save_ms", 0L),
                peakMode = json.optBoolean("peak_mode", false),
                cameraLabel = json.optString("camera_label", ""),
                eqFocalLength35mm = json.optDouble("eq_focal_length_35mm", 0.0).toFloat(),
                sensorProfile = json.optString("sensor_profile", ""),
                oisEnabled = json.optBoolean("ois_enabled", false),
                hiResEnabled = json.optBoolean("hi_res_enabled", false),
                resolutionWidth = json.optInt("resolution_width", 0),
                resolutionHeight = json.optInt("resolution_height", 0),
                resolutionMegapixels = json.optInt("resolution_megapixels", 0),
                isMaxResPixelMode = json.optBoolean("is_max_res_pixel_mode", false),
                isStarred = json.optBoolean("is_starred", false),
                totalZoom = json.optDouble("total_zoom", 1.0).toFloat(),
                localZoom = json.optDouble("local_zoom", 1.0).toFloat()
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

    val sizeBytes: Long
        get() = if (metadata.totalSizeBytes > 0L) {
            metadata.totalSizeBytes
        } else {
            SessionStore.computeFolderSizeBytes(sessionDir)
        }

    val rawCount: Int
        get() = max(metadata.rawPaths.size, metadata.rawFileNames.size)

    val perRawFrameBytes: Long
        get() {
            val files = rawDir.listFiles()?.filter { it.extension.equals("dng", ignoreCase = true) }.orEmpty()
            return if (files.isEmpty()) 0L else files.sumOf { it.length() } / files.size
        }

    val badgeLabel: String
        get() {
            val mb = SessionStore.formatSizeMb(sizeBytes)
            val mergedDng = File(sessionDir, RawStorageManager.MERGED_DNG_FILE)
            val hasMergedDng = mergedDng.exists() && mergedDng.length() > 0L
            return when {
                rawCount > 0 -> "$mb • $rawCount RAW"
                hasMergedDng -> "$mb • 1 RAW"
                metadata.hasRaw -> "$mb • RAW"
                else -> "$mb • Compact"
            }
        }

    fun planeFile(index: Int): File {
        val heic = File(planesDir, String.format(Locale.US, "plane_%02d.heic", index))
        if (heic.exists()) return heic
        val altHeic = File(planesDir, String.format(Locale.US, "frame_%02d.heic", index))
        if (altHeic.exists()) return altHeic
        return File(planesDir, String.format(Locale.US, "plane_%02d.jpg", index))
    }
}

/**
 * Manages full-RAW refocusable StackCam session bundles stored under
 * `getExternalFilesDir(null)/sessions/<timestamp>/` (with automatic fallback to
 * `filesDir/sessions/<timestamp>/`):
 * - `merged.jpg`
 * - `planes/plane_00.jpg .. plane_{N-1}.jpg` (aligned preview planes, JPEG q92)
 * - `raw/raw_00.dng .. raw_{N-1}.dng` (streamed straight to disk when RAW is enabled)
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

    // 1.5 GB preflight safety threshold for standard RAW bursts; 3.0 GB for MID/MAX max-res RAW bursts
    const val MIN_RAW_FREE_BYTES: Long = 1_536L * 1024L * 1024L
    const val MIN_MAX_RES_RAW_FREE_BYTES: Long = 3_072L * 1024L * 1024L

    fun setStarred(record: SessionRecord, starred: Boolean): SessionRecord {
        val updated = record.metadata.copy(isStarred = starred)
        saveMetadata(record.sessionDir, updated)
        return record.copy(metadata = updated)
    }

    fun sessionsRoot(context: Context): File {
        val extBase = context.getExternalFilesDir(null)
        return if (extBase != null) {
            File(extBase, SESSIONS_ROOT)
        } else {
            File(context.filesDir, SESSIONS_ROOT)
        }
    }

    private fun allPossibleRoots(context: Context): List<File> {
        val roots = mutableListOf<File>()
        context.getExternalFilesDir(null)?.let { roots.add(File(it, SESSIONS_ROOT)) }
        val internal = File(context.filesDir, SESSIONS_ROOT)
        if (roots.none { it.absolutePath == internal.absolutePath }) {
            roots.add(internal)
        }
        return roots
    }

    fun createSessionDir(context: Context, timestamp: String): File {
        val dir = File(sessionsRoot(context), timestamp)
        File(dir, PLANES_DIR).mkdirs()
        File(dir, RAW_DIR).mkdirs()
        return dir
    }

    /**
     * Checks available storage bytes at the session root using [StatFs].
     */
    fun getAvailableStorageBytes(context: Context): Long {
        return try {
            var probe: File? = sessionsRoot(context)
            while (probe != null && !probe.exists()) {
                probe = probe.parentFile
            }
            val target = probe ?: context.filesDir
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        } catch (e: Exception) {
            Log.w(TAG, "StatFs storage check failed", e)
            Long.MAX_VALUE
        }
    }

    fun formatSizeMb(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 100.0) {
            String.format(Locale.US, "%.0f MB", mb)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    fun computeFolderSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun getTotalSessionsSizeBytes(context: Context): Long {
        return allPossibleRoots(context).sumOf { computeFolderSizeBytes(it) }
    }

    /**
     * Moves a file atomically via rename (avoiding temporary 2x disk spike on 300–400 MB RAW bursts),
     * falling back to stream copy + delete only if source and destination span different filesystems.
     */
    fun moveFileAtomicOrRename(src: File, dst: File): Boolean {
        if (!src.exists()) return false
        dst.parentFile?.mkdirs()
        if (src.renameTo(dst)) return true
        return try {
            src.copyTo(dst, overwrite = true)
            src.delete()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed moving ${src.absolutePath} -> ${dst.absolutePath}", e)
            false
        }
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
        return allPossibleRoots(context)
            .flatMap { root ->
                if (!root.exists()) emptyList()
                else root.listFiles()
                    ?.filter { it.isDirectory && File(it, MERGED_FILE).exists() }
                    ?.mapNotNull { dir ->
                        val meta = loadMetadata(dir) ?: return@mapNotNull null
                        SessionRecord(dir, meta)
                    }
                    .orEmpty()
            }
            .sortedByDescending { it.metadata.timestamp }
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
     * Deletes a session by its timestamp/folder ID (including raw DNG files) and returns reclaimed bytes.
     */
    fun deleteSession(context: Context, sessionId: String): Long {
        for (root in allPossibleRoots(context)) {
            val target = File(root, sessionId)
            if (target.exists() && target.isDirectory) {
                val bytes = computeFolderSizeBytes(target)
                return if (deleteSession(target)) bytes else 0L
            }
        }
        return 0L
    }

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
