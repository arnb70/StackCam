package com.arnab.stackcam.util

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.arnab.stackcam.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent crash & error logger writing timestamped reports + `latest_crash.txt` to:
 * 1) `getExternalFilesDir(null)/crash_logs/` (`/sdcard/Android/data/com.arnab.stackcam/files/crash_logs/`)
 * 2) Public mirror `Download/StackCam_Logs/` (via `MediaStore.Downloads` on API 29+,
 *    fallback `Environment.DIRECTORY_DOWNLOADS`) so reports are readable without `Android/data` restrictions.
 *
 * Keeps the 20 most recent crash logs automatically and attaches the last 60 in-memory breadcrumbs.
 */
object CrashLogger {
    private const val TAG = "CrashLogger"
    private const val CRASH_DIR_NAME = "crash_logs"
    private const val LATEST_FILE_NAME = "latest_crash.txt"
    private const val PUBLIC_SUBDIR = "StackCam_Logs"
    private const val MAX_KEEP_LOGS = 20
    private const val MAX_BREADCRUMBS = 60

    private val lock = Any()
    private val breadcrumbs = ArrayDeque<String>(MAX_BREADCRUMBS)
    private val tsFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val displayTsFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    var activeLensId: String = "unknown"

    @Volatile
    var activeResolutionLabel: String = "unknown"

    @Volatile
    var rawEnabled: Boolean = false

    @Volatile
    var hdrEnabled: Boolean = false

    private var installed = false

    fun install(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (installed) return
        installed = true

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeReport(
                    context = ctx,
                    tag = "UNCAUGHT:${thread.name}",
                    message = throwable.message ?: throwable.javaClass.simpleName,
                    throwable = throwable
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed writing uncaught crash report", e)
            } finally {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
        breadcrumb("CrashLogger installed v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    fun breadcrumb(event: String) {
        val line = "${displayTsFormat.format(Date())} | $event"
        synchronized(lock) {
            if (breadcrumbs.size >= MAX_BREADCRUMBS) {
                breadcrumbs.removeFirst()
            }
            breadcrumbs.addLast(line)
        }
    }

    fun logError(tag: String, message: String, throwable: Throwable? = null) {
        Log.e(tag, message, throwable)
        breadcrumb("ERROR [$tag] $message")
        val ctx = appContext ?: return
        runCatching {
            writeReport(ctx, tag, message, throwable)
        }
    }

    fun updateRuntimeState(
        lensId: String? = null,
        resolutionLabel: String? = null,
        isRaw: Boolean? = null,
        isHdr: Boolean? = null
    ) {
        lensId?.let { activeLensId = it }
        resolutionLabel?.let { activeResolutionLabel = it }
        isRaw?.let { rawEnabled = it }
        isHdr?.let { hdrEnabled = it }
    }

    private fun appCrashDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, CRASH_DIR_NAME).apply { mkdirs() }
    }

    private fun buildReportText(
        context: Context,
        tag: String,
        message: String,
        throwable: Throwable?
    ): String {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val freeMb = mi.availMem / (1024L * 1024L)
        val totalMb = mi.totalMem / (1024L * 1024L)

        val trace = if (throwable != null) {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            sw.toString()
        } else {
            "(no throwable stack trace)"
        }

        val crumbsCopy = synchronized(lock) { breadcrumbs.toList() }

        return buildString {
            appendLine("=== StackCam Crash / Error Report ===")
            appendLine("Timestamp: ${displayTsFormat.format(Date())}")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Active Lens: $activeLensId | Resolution: $activeResolutionLabel")
            appendLine("Flags: RAW=$rawEnabled HDR=$hdrEnabled")
            appendLine("Memory: free=${freeMb}MB / total=${totalMb}MB (lowMem=${mi.lowMemory})")
            appendLine("Tag: $tag")
            appendLine("Summary: $message")
            appendLine()
            appendLine("--- Stack Trace ---")
            appendLine(trace.trimEnd())
            appendLine()
            appendLine("--- Last ${crumbsCopy.size} Breadcrumbs ---")
            crumbsCopy.forEach { appendLine(it) }
        }
    }

    private fun writeReport(
        context: Context,
        tag: String,
        message: String,
        throwable: Throwable?
    ) {
        val stamp = tsFormat.format(Date())
        val datedName = "crash_$stamp.txt"
        val body = buildReportText(context, tag, message, throwable)
        val bytes = body.toByteArray(Charsets.UTF_8)

        // 1. Primary: app external files dir/crash_logs/
        val dir = appCrashDir(context)
        FileOutputStream(File(dir, datedName)).use { it.write(bytes) }
        FileOutputStream(File(dir, LATEST_FILE_NAME)).use { it.write(bytes) }
        pruneOldLogs(dir)

        // 2. Public mirror: Download/StackCam_Logs/ (always readable without Android/data restriction)
        mirrorToDownloads(context, datedName, bytes)
        mirrorToDownloads(context, LATEST_FILE_NAME, bytes)
    }

    private fun mirrorToDownloads(context: Context, fileName: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val resolver = context.contentResolver
                val relPath = "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBDIR/"
                // Delete existing entry for latest_crash.txt so it cleanly overwrites without (1) suffix
                if (fileName == LATEST_FILE_NAME) {
                    val sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
                    resolver.delete(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        sel,
                        arrayOf(fileName, relPath)
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }.onFailure {
                // Fallback direct write if MediaStore fails
                writePublicDownloadsFallback(fileName, bytes)
            }
        } else {
            writePublicDownloadsFallback(fileName, bytes)
        }
    }

    @Suppress("DEPRECATION")
    private fun writePublicDownloadsFallback(fileName: String, bytes: ByteArray) {
        runCatching {
            val pubDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                PUBLIC_SUBDIR
            ).apply { mkdirs() }
            FileOutputStream(File(pubDir, fileName)).use { it.write(bytes) }
            pruneOldLogs(pubDir)
        }
    }

    private fun pruneOldLogs(dir: File) {
        val logs = dir.listFiles { f ->
            f.isFile && f.name.startsWith("crash_") && f.name.endsWith(".txt")
        }?.sortedByDescending { it.lastModified() }.orEmpty()
        if (logs.size > MAX_KEEP_LOGS) {
            logs.drop(MAX_KEEP_LOGS).forEach { runCatching { it.delete() } }
        }
    }

    fun getLatestCrashText(context: Context): String? {
        val file = File(appCrashDir(context), LATEST_FILE_NAME)
        return if (file.exists() && file.length() > 0L) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            null
        }
    }

    fun getLatestCrashSummary(context: Context): String? {
        val text = getLatestCrashText(context) ?: return null
        val ts = text.lineSequence().firstOrNull { it.startsWith("Timestamp:") }?.substringAfter(":")?.trim().orEmpty()
        val summary = text.lineSequence().firstOrNull { it.startsWith("Summary:") }?.substringAfter(":")?.trim().orEmpty()
        return if (ts.isNotBlank() || summary.isNotBlank()) {
            "$ts — $summary"
        } else {
            text.lineSequence().firstOrNull().orEmpty()
        }
    }

    fun copyLatestToClipboard(context: Context): Boolean {
        val text = getLatestCrashText(context) ?: return false
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText("StackCam Crash Log", text))
        return true
    }

    fun shareLatest(context: Context): Boolean {
        val text = getLatestCrashText(context) ?: return false
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "StackCam Crash Log (${BuildConfig.VERSION_NAME})")
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Share StackCam Crash Log").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        }.getOrDefault(false)
    }

    fun clearLogs(context: Context) {
        val dir = appCrashDir(context)
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val relPath = "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBDIR/"
                context.contentResolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                    arrayOf(relPath)
                )
            }
        }
    }
}
