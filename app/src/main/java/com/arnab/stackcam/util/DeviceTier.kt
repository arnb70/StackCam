package com.arnab.stackcam.util

import android.app.ActivityManager
import android.content.Context
import kotlin.math.max
import kotlin.math.min

/**
 * Detects device RAM and CPU topology to maximize throughput on flagship devices
 * (e.g. Snapdragon 8 Gen 3 / 16 GB RAM: 1x X4 + 5x A720 = 6 worker threads, 2 free for UI/camera)
 * while degrading safely on lower-RAM devices.
 */
data class DeviceTier(
    val totalRamGb: Double,
    val cpuCores: Int,
    val isHighMemDevice: Boolean,
    val workerThreads: Int
) {
    val yuvMaxImages: Int
        get() = if (isHighMemDevice) 8 else 4

    val rawMaxImages: Int
        get() = if (isHighMemDevice) 4 else 2

    val viewerPreviewMaxEdge: Int
        get() = if (isHighMemDevice) 2048 else 1600

    val viewerLruMaxEntries: Int
        get() = if (isHighMemDevice) 16 else 4

    val summaryLabel: String
        get() = String.format(
            java.util.Locale.US,
            "%.1f GB RAM • %d cores • %d threads (%s)",
            totalRamGb,
            cpuCores,
            workerThreads,
            if (isHighMemDevice) "High-Mem" else "Standard"
        )

    companion object {
        private const val HIGH_MEM_THRESHOLD_GB = 12.0

        fun detect(context: Context): DeviceTier {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager?.getMemoryInfo(memInfo)
            val totalRamGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
            val cores = Runtime.getRuntime().availableProcessors()
            val highMem = totalRamGb >= HIGH_MEM_THRESHOLD_GB
            // Keep 2 cores free for UI & camera HAL threads; cap at 6 (X4 + 5x A720 on 8 Gen 3).
            val threads = min(6, max(2, cores - 2))
            return DeviceTier(
                totalRamGb = totalRamGb,
                cpuCores = cores,
                isHighMemDevice = highMem,
                workerThreads = threads
            )
        }
    }
}
