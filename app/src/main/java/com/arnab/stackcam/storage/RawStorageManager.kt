package com.arnab.stackcam.storage

import android.content.Context
import android.os.Build
import android.util.Log
import com.arnab.stackcam.NativeStacker
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

data class StorageBreakdown(
    val totalBytes: Long,
    val rawBytes: Long,
    val jpgRefocusBytes: Long,
    val unstarredCompactableBytes: Long
)

data class SessionStorageDetail(
    val sourceRawBytes: Long,
    val mergedRawBytes: Long,
    val refocusJpgBytes: Long,
    val hasMergedRaw: Boolean
) {
    val totalBytes: Long get() = sourceRawBytes + mergedRawBytes + refocusJpgBytes
}

/**
 * Smart RAW storage manager supporting:
 * 1) Single merged 16-bit LinearRaw DNG (`merged_stack.dng`)
 * 2) One-tap session compaction (keep merged RAW only, or JPG/Refocus only)
 * 3) Auto-prune policy protecting `isStarred == true` and currently open sessions
 */
object RawStorageManager {
    private const val TAG = "RawStorageManager"
    const val MERGED_DNG_FILE = "merged_stack.dng"

    fun mergedDngFile(record: SessionRecord): File = File(record.sessionDir, MERGED_DNG_FILE)

    fun sessionDetail(record: SessionRecord): SessionStorageDetail {
        val mergedDng = mergedDngFile(record)
        val mergedRawBytes = if (mergedDng.exists()) mergedDng.length() else 0L
        val sourceRawBytes = record.rawDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("dng", ignoreCase = true) }
            ?.sumOf { it.length() } ?: 0L
        val total = SessionStore.computeFolderSizeBytes(record.sessionDir)
        val jpgBytes = (total - mergedRawBytes - sourceRawBytes).coerceAtLeast(0L)
        return SessionStorageDetail(
            sourceRawBytes = sourceRawBytes,
            mergedRawBytes = mergedRawBytes,
            refocusJpgBytes = jpgBytes,
            hasMergedRaw = mergedDng.exists() && mergedDng.length() > 0L
        )
    }

    fun computeBreakdown(context: Context): StorageBreakdown {
        val sessions = SessionStore.listSessions(context)
        var total = 0L
        var raw = 0L
        var jpg = 0L
        var compactable = 0L
        for (rec in sessions) {
            val d = sessionDetail(rec)
            total += d.totalBytes
            raw += d.sourceRawBytes + d.mergedRawBytes
            jpg += d.refocusJpgBytes
            if (!rec.metadata.isStarred) {
                compactable += d.sourceRawBytes + d.mergedRawBytes
            }
        }
        return StorageBreakdown(total, raw, jpg, compactable)
    }

    /** Generates `merged_stack.dng` (16-bit LinearRaw) from `merged.jpg` if missing. */
    fun ensureMergedLinearDng(record: SessionRecord): Boolean {
        val outDng = mergedDngFile(record)
        if (outDng.exists() && outDng.length() > 0L) return true
        if (!record.mergedFile.exists()) return false
        return runCatching {
            val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
            NativeStacker.writeLinearDngFromJpeg(
                record.mergedFile.absolutePath,
                outDng.absolutePath,
                model,
                record.metadata.rotationDegrees
            ) && outDng.exists() && outDng.length() > 0L
        }.getOrDefault(false)
    }

    /** Deletes individual DNG source files after verifying `merged_stack.dng` exists. */
    fun compactKeepMergedRaw(context: Context, record: SessionRecord): Long {
        if (!ensureMergedLinearDng(record)) {
            Log.w(TAG, "Skipped dropping source RAWs: merged_stack.dng could not be created")
            return 0L
        }
        var freed = 0L
        record.rawDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("dng", ignoreCase = true) }
            ?.forEach { f ->
                val len = f.length()
                if (f.delete()) freed += len
            }
        updateMetaAfterCompaction(record, hasRaw = true)
        return freed
    }

    /** Deletes all `.dng` files while keeping All-in-Focus JPG + aligned Refocus JPGs intact. */
    fun compactToJpgOnly(context: Context, record: SessionRecord): Long {
        var freed = 0L
        record.rawDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("dng", ignoreCase = true) }
            ?.forEach { f ->
                val len = f.length()
                if (f.delete()) freed += len
            }
        val mergedDng = mergedDngFile(record)
        if (mergedDng.exists()) {
            val len = mergedDng.length()
            if (mergedDng.delete()) freed += len
        }
        updateMetaAfterCompaction(record, hasRaw = false)
        return freed
    }

    fun compactAllUnstarred(context: Context, openSessionName: String? = null): Long {
        var freed = 0L
        val sessions = SessionStore.listSessions(context)
        for (rec in sessions) {
            if (rec.metadata.isStarred || rec.sessionDir.name == openSessionName) continue
            freed += compactToJpgOnly(context, rec)
        }
        return freed
    }

    /** Enforces age and cache-size policies strictly on unstarred, non-open sessions. */
    fun enforcePolicy(context: Context, openSessionName: String? = null): Long {
        val prefs = StackPrefs.load(context)
        val sessions = SessionStore.listSessions(context).sortedBy { it.metadata.timestamp }
        val nowMs = System.currentTimeMillis()
        var freed = 0L

        // 1. Age policy -> drop source RAWs on oldest unstarred sessions
        if (prefs.autoCompactDays > 0) {
            val cutoffMs = nowMs - prefs.autoCompactDays.toLong() * 86_400_000L
            for (rec in sessions) {
                if (rec.metadata.isStarred || rec.sessionDir.name == openSessionName) continue
                val tsMs = parseTimestampMs(rec.metadata.timestamp)
                if (tsMs > 0L && tsMs < cutoffMs) {
                    val d = sessionDetail(rec)
                    if (d.sourceRawBytes > 0L) {
                        freed += compactKeepMergedRaw(context, rec)
                    }
                }
            }
        }

        // 2. Max RAW cache limit -> drop source RAWs first, then merged_stack.dng if still over cap
        if (prefs.maxRawCacheGb > 0) {
            val limitBytes = prefs.maxRawCacheGb.toLong() * 1024L * 1024L * 1024L
            var currentRawBytes = computeBreakdown(context).rawBytes
            if (currentRawBytes > limitBytes) {
                for (rec in sessions) {
                    if (currentRawBytes <= limitBytes) break
                    if (rec.metadata.isStarred || rec.sessionDir.name == openSessionName) continue
                    val d = sessionDetail(rec)
                    if (d.sourceRawBytes > 0L) {
                        val f = compactKeepMergedRaw(context, rec)
                        freed += f
                        currentRawBytes -= f
                    }
                }
            }
            if (currentRawBytes > limitBytes) {
                for (rec in sessions) {
                    if (currentRawBytes <= limitBytes) break
                    if (rec.metadata.isStarred || rec.sessionDir.name == openSessionName) continue
                    val d = sessionDetail(rec)
                    if (d.mergedRawBytes > 0L || d.sourceRawBytes > 0L) {
                        val f = compactToJpgOnly(context, rec)
                        freed += f
                        currentRawBytes -= f
                    }
                }
            }
        }
        if (freed > 0L) {
            Log.i(TAG, "Auto-prune policy freed ${SessionStore.formatSizeMb(freed)}")
        }
        return freed
    }

    private fun updateMetaAfterCompaction(record: SessionRecord, hasRaw: Boolean) {
        val newTotal = SessionStore.computeFolderSizeBytes(record.sessionDir)
        val remainingRaws = record.rawDir.listFiles()
            ?.filter { it.isFile && it.extension.equals("dng", ignoreCase = true) }
            .orEmpty()
        val updated = record.metadata.copy(
            hasRaw = hasRaw,
            totalSizeBytes = newTotal,
            rawFileNames = remainingRaws.map { it.name },
            rawPaths = remainingRaws.map { it.absolutePath },
            rawSizes = remainingRaws.map { it.length() }
        )
        SessionStore.saveMetadata(record.sessionDir, updated)
    }

    private fun parseTimestampMs(ts: String): Long = runCatching {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).parse(ts)?.time ?: 0L
    }.getOrDefault(0L)
}
