package com.arnab.stackcam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.arnab.stackcam.storage.GallerySaver
import com.arnab.stackcam.util.CrashLogger
import com.arnab.stackcam.util.DeviceTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class FlashMode {
    OFF,
    TORCH,
    AUTO
}

data class CameraModule(
    val id: String,
    val physicalId: String?,
    val label: String,
    val focalLengthMm: Float,
    val eqFocalLength35mm: Float,
    val minFocusDistance: Float,
    val supportsManualControl: Boolean,
    val supportsRaw: Boolean,
    val isFixedFocus: Boolean,
    val hardwareLevel: Int = CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY,
    val defaultYuvMax: Size? = null,
    val defaultRawMax: Size? = null,
    val maxResYuvMax: Size? = null,
    val maxResRawMax: Size? = null
) {
    val selectionKey: String
        get() = if (physicalId != null) "$id:$physicalId" else id
}

data class DarkCaptureBatch(
    val framePaths: List<String>,
    val iso: Int,
    val exposureTimeNs: Long
)

data class BracketCaptureResult(
    val framePaths: List<String>,
    val imuHomographies: FloatArray?,
    val shakeScores: FloatArray?,
    val sensorBundle: SensorFusionBundle = SensorFusionBundle(emptyList()),
    val underExposedPath: String? = null,
    val overExposedPath: String? = null,
    val hybridImuHomographies: FloatArray? = null,
    val hybridShakeScores: FloatArray? = null,
    val hybridSensorBundle: SensorFusionBundle? = null,
    val sessionRawFiles: List<String> = emptyList(),
    val yuvFrames: List<YuvFrameBuffer> = emptyList()
)

/**
 * Low-level Camera2 capture engine supporting deterministic focus bracketing,
 * exposure bracketing (HDR EV steps or fixed-exposure noise reduction),
 * optional dual-output RAW (DNG) capture with hardware lens shading maps,
 * and dark-frame sensor calibration captures.
 */
class Camera2BracketingManager(private val context: Context) {

    companion object {
        private const val TAG = "Camera2Bracketing"
        private const val CAM_DISCOVERY_TAG = "StackCamCam"
        const val EXPOSURE_MODE_HDR = 0
        const val EXPOSURE_MODE_NOISE_REDUCTION = 1

        private const val MAX_CAPTURE_PIXELS = 16_500_000L
        private const val JPEG_QUALITY = 92
        private const val IO_BUFFER_BYTES = 1024 * 1024
        private const val LENS_STATIONARY_TIMEOUT_MS = 140L
        private const val SINGLE_CAPTURE_TIMEOUT_MS = 5_000L
        private const val BURST_TIMEOUT_MS = 18_000L
        private const val RAW_IO_DRAIN_TIMEOUT_MS = 15_000L
        private const val DEFAULT_EXPOSURE_NS = 16_666_667L
        private const val DEFAULT_ISO = 100
    }

    val deviceTier: DeviceTier = DeviceTier.detect(context)

    @Volatile
    private var ioExecutor: ExecutorService? = null

    private fun getIoExecutor(): ExecutorService {
        val current = ioExecutor
        if (current != null && !current.isShutdown) return current
        synchronized(this) {
            val again = ioExecutor
            if (again != null && !again.isShutdown) return again
            val threads = if (deviceTier.isHighMemDevice) 2 else 1
            return Executors.newFixedThreadPool(threads).also { ioExecutor = it }
        }
    }

    private val pendingRawIoWrites = AtomicInteger(0)

    private val cameraManager: CameraManager =
        context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val imuTracker = ImuMotionTracker(context)

    val hasMotionSensors: Boolean
        get() = imuTracker.hasMotionSensors
    val imuSensorDescription: String
        get() = imuTracker.sensorDescription

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraId: String? = null
    private var activePhysicalId: String? = null
    private var cameraDevice: CameraDevice? = null

    var availableModules: List<CameraModule> = emptyList()
        private set
    var activeModule: CameraModule? = null
        private set
    var defaultMainModule: CameraModule? = null
        private set
    var activeSensorProfile: SensorProfile = SensorProfile.DEFAULT_MAIN
        private set
    var supportsOis: Boolean = false
        private set
    var supportsDistortionHq: Boolean = false
        private set
    var supportsAberrationHq: Boolean = false
        private set
    var supportsHiResMode: Boolean = false
        private set
    var hiResSize: Size? = null
        private set
    var isHiResEnabled: Boolean = false
        private set
    var supportsEdgeOff: Boolean = false
        private set
    var supportsEdgeMinimal: Boolean = false
        private set
    var supportsNrMinimal: Boolean = false
        private set
    var supportsNrHighQuality: Boolean = false
        private set
    var supportsAntibanding50Hz: Boolean = false
        private set
    var supportsAntibandingAuto: Boolean = false
        private set
    var lensAperture: Float = 1.8f
        private set
    var sensorDiagMm: Float = 12.0f
        private set
    private var defaultCaptureSize: Size = Size(4000, 3000)
    private var captureSession: CameraCaptureSession? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var imageReader: ImageReader? = null
    private var rawImageReader: ImageReader? = null
    private var peakingImageReader: ImageReader? = null
    private var sessionIncludesRaw: Boolean = false
    private var sessionIncludesPeaking: Boolean = false

    private val isPeakingEnabled = AtomicBoolean(false)
    private val isHistogramEnabled = AtomicBoolean(true)
    private val peakingBusy = AtomicBoolean(false)
    private val peakingProcessor = FocusPeakingProcessor()
    private val histogramBins = FloatArray(32)
    private val histogramCounts = IntArray(32)
    private var lastHistogramEmitMs = 0L
    private var lastTelemetryEmitMs = 0L

    @Volatile
    private var manualIsoOverride: Int? = null
    @Volatile
    private var manualShutterOverrideNs: Long? = null
    @Volatile
    private var telemetryCallback: ((shutterNs: Long, iso: Int) -> Unit)? = null
    @Volatile
    private var histogramCallback: ((FloatArray) -> Unit)? = null
    @Volatile
    private var peakingExecutor: ExecutorService? = null
    @Volatile
    private var peakingCallback: ((Bitmap?) -> Unit)? = null

    fun setTelemetryCallback(cb: ((shutterNs: Long, iso: Int) -> Unit)?) {
        telemetryCallback = cb
    }

    fun setHistogramCallback(cb: ((FloatArray) -> Unit)?) {
        histogramCallback = cb
    }

    fun setRollAngleCallback(cb: ((Float) -> Unit)?) {
        imuTracker.onRollDegreesChanged = cb
        if (cb != null || imuTracker.onHorizonChanged != null) {
            imuTracker.startHorizonListener()
        } else {
            imuTracker.stopHorizonListener()
        }
    }

    fun setHorizonCallback(cb: ((HorizonState) -> Unit)?) {
        imuTracker.onHorizonChanged = cb
        if (cb != null || imuTracker.onRollDegreesChanged != null) {
            imuTracker.startHorizonListener()
        } else {
            imuTracker.stopHorizonListener()
        }
    }

    fun setHistogramEnabled(enabled: Boolean) {
        isHistogramEnabled.set(enabled)
        reconfigureOutputs(sessionIncludesRaw, isPeakingEnabled.get())
    }

    fun setManualExposure(iso: Int?, shutterNs: Long?) {
        manualIsoOverride = iso?.coerceIn(isoRange.lower, isoRange.upper)
        manualShutterOverrideNs = shutterNs?.coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
        if (!isCapturing.get()) {
            submitAutoPreviewRequest()
        }
    }

    private fun getPeakingExecutor(): ExecutorService {
        val current = peakingExecutor
        if (current != null && !current.isShutdown) return current
        synchronized(this) {
            val again = peakingExecutor
            if (again != null && !again.isShutdown) return again
            return Executors.newSingleThreadExecutor().also { peakingExecutor = it }
        }
    }

    fun setFocusPeakingCallback(callback: ((Bitmap?) -> Unit)?) {
        peakingCallback = callback
    }

    @Volatile
    private var pendingAfLockCallback: ((Float) -> Unit)? = null
    @Volatile
    private var pendingAfLockStartMs: Long = 0L
    @Volatile
    private var pendingAfLockTimeoutMs: Long = 0L

    // Camera capabilities
    var cameraCharacteristics: CameraCharacteristics? = null
        private set
    var supportsManualControl: Boolean = false
        private set
    var supportsRaw: Boolean = false
        private set
    var supportsFlash: Boolean = false
        private set
    @Volatile
    var flashMode: FlashMode = FlashMode.OFF
        private set
    @Volatile
    var totalZoom: Float = 1f
        private set
    @Volatile
    var localZoom: Float = 1f
        private set
    private var zoomRatioRange: Range<Float>? = null
    var supportsLensShadingMap: Boolean = false
        private set
    var hardwareLevel: Int = CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
        private set
    var minFocusDistance: Float = 0f
        private set
    var exposureTimeRange: Range<Long> = Range(100_000L, 100_000_000L)
        private set
    var isoRange: Range<Int> = Range(100, 1600)
        private set
    var previewSize: Size = Size(1440, 1080)
        private set
    var peakingSize: Size = Size(640, 480)
        private set
    var captureSize: Size = Size(4000, 3000)
        private set
    var rawSize: Size? = null
        private set
    var calibrationInfo: CameraCalibrationInfo = CameraCalibrationInfo()
        private set
    var sensorOrientation: Int = 90
        private set
    var cameraIntrinsics: CameraIntrinsics = CameraIntrinsics(3400.0, 3400.0, 2000.0, 1500.0)
        private set

    // Latest repeating preview metadata used to lock AE / AWB / AF before bracketing
    @Volatile
    private var latestPreviewResult: TotalCaptureResult? = null

    // Optional listener waiting for lens to settle at a requested focus distance
    @Volatile
    private var lensSettledDeferred: CompletableDeferred<Boolean>? = null

    // Active bracket capture state
    private val isCapturing = AtomicBoolean(false)
    private var activeFramePaths: MutableList<String>? = null
    private var activeFrameIndex = AtomicInteger(0)
    private var activeFrameTarget = 0
    private var activeProgressCallback: ((current: Int, total: Int) -> Unit)? = null
    private var activeSingleFrameDeferred: CompletableDeferred<String?>? = null
    private var activeBurstDeferred: CompletableDeferred<List<String>>? = null
    private var activeCacheDir: File? = null
    private val captureYuvDirect = AtomicBoolean(false)
    private val activeYuvFrames = java.util.Collections.synchronizedList(mutableListOf<YuvFrameBuffer>())

    // Thread-safe RAW_SENSOR <-> TotalCaptureResult pairing by SENSOR_TIMESTAMP
    private val pendingRawResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    private val pendingRawImages = ConcurrentHashMap<Long, Image>()
    private val pendingRawFileNames = ConcurrentHashMap<Long, String>()
    private val queuedRawFileNames = ConcurrentLinkedQueue<String>()
    @Volatile
    private var activeSessionRawDir: File? = null
    private val activeSavedRawFiles = java.util.Collections.synchronizedList(mutableListOf<String>())

    // Per-frame IMU samples captured during an active burst
    private val activeImuSamples = java.util.Collections.synchronizedList(mutableListOf<ImuSample?>())
    private val activeShakeScores = java.util.Collections.synchronizedList(mutableListOf<Float>())
    @Volatile
    private var burstStartNanos: Long = 0L

    init {
        selectRearCameraAndReadCapabilities()
    }

    private fun startBackgroundThread() {
        if (backgroundThread?.isAlive == true) return
        val thread = HandlerThread("CameraBackground").also { it.start() }
        backgroundThread = thread
        backgroundHandler = Handler(thread.looper)
    }

    private fun stopBackgroundThread() {
        val thread = backgroundThread ?: return
        thread.quitSafely()
        try {
            thread.join(1_000)
        } catch (e: InterruptedException) {
            Log.w(TAG, "Interrupted while stopping CameraBackground", e)
        } finally {
            backgroundThread = null
            backgroundHandler = null
        }
    }

    private fun hwLevelRank(level: Int): Int = when (level) {
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> 4
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> 3
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> 2
        CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> 1
        else -> 0
    }

    private fun computeEqFocalLength35mm(chars: CameraCharacteristics): Pair<Float, Float> {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull() ?: 0f
        val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val diag = if (physSize != null && physSize.width > 0f && physSize.height > 0f) {
            hypot(physSize.width.toDouble(), physSize.height.toDouble()).toFloat()
        } else {
            0f
        }
        val eq35 = if (focal > 0f && diag > 0f) focal * 43.27f / diag else 0f
        return Pair(focal, eq35)
    }

    private fun selectRearCameraAndReadCapabilities() {
        try {
            data class RawCandidate(
                val id: String,
                val physicalId: String?,
                val chars: CameraCharacteristics,
                val focalMm: Float,
                val eq35mm: Float,
                val level: Int,
                val hasManual: Boolean,
                val hasRaw: Boolean,
                val minFocusD: Float
            )

            val rawCandidates = mutableListOf<RawCandidate>()
            val seenKeys = mutableSetOf<String>()

            fun inspectCamera(logicalId: String, physicalId: String?, chars: CameraCharacteristics) {
                val key = if (physicalId != null) "$logicalId:$physicalId" else logicalId
                if (!seenKeys.add(key)) return
                val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: return
                if (facing != CameraCharacteristics.LENS_FACING_BACK) return

                val level = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                    ?: CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY
                val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val hasManual = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) &&
                    (level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL ||
                        level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3)
                val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val defYuvMax = streamMap?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val rawSizes = streamMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
                val defRawMax = rawSizes?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val maxResMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                } else {
                    null
                }
                val mrYuvMax = maxResMap?.getOutputSizes(ImageFormat.YUV_420_888)
                    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val mrRawMax = maxResMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
                    ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                val hasRaw = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) &&
                    rawSizes != null && rawSizes.isNotEmpty()
                val minFocusD = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val (focalMm, eq35) = computeEqFocalLength35mm(chars)

                Log.i(
                    CAM_DISCOVERY_TAG,
                    "Discovered rear candidate id=$logicalId phys=${physicalId ?: "-"} " +
                        "focal=${String.format(Locale.US, "%.2f", focalMm)}mm " +
                        "eq35=${String.format(Locale.US, "%.1f", eq35)}mm " +
                        "hwLevel=$level minFocusD=$minFocusD raw=$hasRaw manual=$hasManual " +
                        "defYuv=$defYuvMax defRaw=$defRawMax maxYuv=$mrYuvMax maxRaw=$mrRawMax"
                )
                rawCandidates.add(
                    RawCandidate(logicalId, physicalId, chars, focalMm, eq35, level, hasManual, hasRaw, minFocusD)
                )
            }

            // 1. Standard cameraIdList + API 28+ physical sub-cameras
            val scannedIds = linkedSetOf<String>()
            cameraManager.cameraIdList.forEach { scannedIds.add(it) }
            // 2. OriginOS / vendor-hidden rear cameras: safely probe numeric IDs "0".."7"
            for (numId in 0..7) {
                scannedIds.add(numId.toString())
            }

            for (id in scannedIds) {
                val chars = try {
                    cameraManager.getCameraCharacteristics(id)
                } catch (_: IllegalArgumentException) {
                    continue
                } catch (_: CameraAccessException) {
                    continue
                } catch (_: SecurityException) {
                    continue
                }
                inspectCamera(id, null, chars)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val physicalIds = runCatching { chars.physicalCameraIds }.getOrDefault(emptySet())
                    for (physId in physicalIds) {
                        val physChars = try {
                            cameraManager.getCameraCharacteristics(physId)
                        } catch (_: Exception) {
                            continue
                        }
                        inspectCamera(id, physId, physChars)
                    }
                }
            }

            if (rawCandidates.isEmpty()) {
                Log.e(CAM_DISCOVERY_TAG, "No rear cameras found!")
                return
            }

            // Deduplicate near-identical 35mm-eq focal lengths (within 12% or 3mm), preferring:
            // higher hardware level -> autofocus (minFocusD > 0) -> logical native ID -> RAW_SENSOR support
            val bestComparator = compareBy<RawCandidate>(
                { hwLevelRank(it.level) },
                { it.minFocusD > 0f },
                { it.physicalId == null },
                { it.hasRaw },
                { it.hasManual }
            )

            val deduped = mutableListOf<RawCandidate>()
            for (cand in rawCandidates.sortedBy { if (it.eq35mm > 0f) it.eq35mm else 999f }) {
                val existingIdx = deduped.indexOfFirst { existing ->
                    if (cand.eq35mm <= 0f || existing.eq35mm <= 0f) {
                        cand.id == existing.id && cand.physicalId == existing.physicalId
                    } else {
                        val diff = abs(cand.eq35mm - existing.eq35mm)
                        diff <= 3.0f || diff / max(existing.eq35mm, cand.eq35mm) <= 0.12f
                    }
                }
                if (existingIdx < 0) {
                    deduped.add(cand)
                } else if (bestComparator.compare(cand, deduped[existingIdx]) > 0) {
                    deduped[existingIdx] = cand
                }
            }

            val sorted = deduped.sortedBy { if (it.eq35mm > 0f) it.eq35mm else 999f }

            // Normalize labels to the main ~23-28mm lens
            val mainRef = sorted
                .filter { it.eq35mm in 20f..32f }
                .minByOrNull { abs(it.eq35mm - 25f) }
                ?: sorted.firstOrNull { it.id == "0" && it.physicalId == null }
                ?: sorted.firstOrNull { it.minFocusD > 0f }
                ?: sorted.first()

            val mainEq = if (mainRef.eq35mm > 0f) mainRef.eq35mm else 24f

            val modules = sorted.map { cand ->
                val zoom = if (cand.eq35mm > 0f) cand.eq35mm / mainEq else 1f
                val label = when {
                    cand.eq35mm <= 0f -> "Cam ${cand.physicalId ?: cand.id}"
                    zoom in 0.85f..1.18f -> "1x"
                    zoom < 0.85f -> String.format(Locale.US, "%.1fx", zoom)
                    abs(zoom - zoom.roundToInt()) <= 0.18f -> "${zoom.roundToInt()}x"
                    else -> String.format(Locale.US, "%.1fx", zoom)
                }
                val candMap = cand.chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val candMaxMap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    cand.chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                } else {
                    null
                }
                CameraModule(
                    id = cand.id,
                    physicalId = cand.physicalId,
                    label = label,
                    focalLengthMm = cand.focalMm,
                    eqFocalLength35mm = cand.eq35mm,
                    minFocusDistance = cand.minFocusD,
                    supportsManualControl = cand.hasManual,
                    supportsRaw = cand.hasRaw,
                    isFixedFocus = cand.minFocusD <= 0f,
                    hardwareLevel = cand.level,
                    defaultYuvMax = candMap?.getOutputSizes(ImageFormat.YUV_420_888)
                        ?.maxByOrNull { it.width.toLong() * it.height.toLong() },
                    defaultRawMax = candMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
                        ?.maxByOrNull { it.width.toLong() * it.height.toLong() },
                    maxResYuvMax = candMaxMap?.getOutputSizes(ImageFormat.YUV_420_888)
                        ?.maxByOrNull { it.width.toLong() * it.height.toLong() },
                    maxResRawMax = candMaxMap?.getOutputSizes(ImageFormat.RAW_SENSOR)
                        ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
                )
            }

            availableModules = modules
            modules.forEach { m ->
                Log.i(
                    CAM_DISCOVERY_TAG,
                    "Module [${m.label}] id=${m.id} phys=${m.physicalId ?: "-"} " +
                        "focal=${String.format(Locale.US, "%.2f", m.focalLengthMm)}mm " +
                        "eq35=${String.format(Locale.US, "%.1f", m.eqFocalLength35mm)}mm " +
                        "hwLevel=${m.hardwareLevel} minFocusD=${m.minFocusDistance} " +
                        "fixedFocus=${m.isFixedFocus} raw=${m.supportsRaw} manual=${m.supportsManualControl}"
                )
            }

            val preferredMain = modules.firstOrNull { it.label == "1x" }
                ?: modules.firstOrNull { it.id == mainRef.id && it.physicalId == mainRef.physicalId }
                ?: modules.first()
            defaultMainModule = preferredMain
            loadModuleCapabilities(preferredMain)
        } catch (e: Exception) {
            Log.e(CAM_DISCOVERY_TAG, "Failed to inspect camera characteristics", e)
        }
    }

    private fun loadModuleCapabilities(module: CameraModule) {
        val targetCharsId = module.physicalId ?: module.id
        val chars = cameraManager.getCameraCharacteristics(targetCharsId)
        cameraId = module.id
        activePhysicalId = module.physicalId
        activeModule = module
        cameraCharacteristics = chars
        hardwareLevel = module.hardwareLevel
        supportsManualControl = module.supportsManualControl
        supportsRaw = module.supportsRaw
        supportsFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (!supportsFlash) flashMode = FlashMode.OFF
        zoomRatioRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
        } else {
            null
        }
        minFocusDistance = module.minFocusDistance
        rawSize = null

        val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)
        supportsOis = oisModes.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON)

        supportsDistortionHq = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dModes = chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES) ?: IntArray(0)
            dModes.contains(CameraCharacteristics.DISTORTION_CORRECTION_MODE_HIGH_QUALITY)
        } else {
            false
        }

        val abModes = chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: IntArray(0)
        supportsAberrationHq = abModes.contains(CameraCharacteristics.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)

        val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
        supportsEdgeOff = edgeModes.contains(CameraCharacteristics.EDGE_MODE_OFF)
        supportsEdgeMinimal = edgeModes.contains(CameraCharacteristics.EDGE_MODE_FAST)

        val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
        supportsNrMinimal = nrModes.contains(CameraCharacteristics.NOISE_REDUCTION_MODE_MINIMAL)
        supportsNrHighQuality = nrModes.contains(CameraCharacteristics.NOISE_REDUCTION_MODE_HIGH_QUALITY)

        val abandModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES) ?: IntArray(0)
        supportsAntibanding50Hz = abandModes.contains(CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_50HZ)
        supportsAntibandingAuto = abandModes.contains(CameraCharacteristics.CONTROL_AE_ANTIBANDING_MODE_AUTO)

        lensAperture = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 1.8f
        val physSz = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        sensorDiagMm = if (physSz != null && physSz.width > 0f && physSz.height > 0f) {
            hypot(physSz.width.toDouble(), physSz.height.toDouble()).toFloat()
        } else {
            12.0f
        }

        activeSensorProfile = SensorProfile.classify(
            eq35mm = module.eqFocalLength35mm,
            label = module.label,
            hasOis = supportsOis,
            hasDistortionCorrection = supportsDistortionHq,
            isFixedFocus = module.isFixedFocus
        )

        val shadingModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)
            ?: IntArray(0)
        supportsLensShadingMap =
            shadingModes.contains(CameraCharacteristics.STATISTICS_LENS_SHADING_MAP_MODE_ON)

        chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let {
            exposureTimeRange = it
        }
        chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let {
            isoRange = it
        }

        supportsHiResMode = false
        hiResSize = null
        isHiResEnabled = false

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        if (streamMap != null) {
            val yuvSizes = streamMap.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
            defaultCaptureSize = chooseBestCaptureSize(yuvSizes)
            captureSize = defaultCaptureSize

            val previewSizes = streamMap.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            previewSize = chooseBestPreviewSize(previewSizes, captureSize)
            peakingSize = chooseBestPeakingSize(yuvSizes, captureSize)

            val rawSizes = streamMap.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
            if (module.supportsRaw && rawSizes.isNotEmpty()) {
                supportsRaw = true
                rawSize = rawSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
            } else {
                supportsRaw = false
            }
        }

        // Always auto-select highest native 4:3 YUV_420_888 size (~12.5MP on 0.6x/1x, ~16MP on 3x)
        // and largest lossless RAW_SENSOR size automatically.
        captureSize = defaultCaptureSize
        isHiResEnabled = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val maxResMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
            val maxYuv = maxResMap?.getOutputSizes(ImageFormat.YUV_420_888)
                ?.maxByOrNull { it.width.toLong() * it.height.toLong() }
            if (maxYuv != null &&
                maxYuv.width.toLong() * maxYuv.height.toLong() >
                defaultCaptureSize.width.toLong() * defaultCaptureSize.height.toLong() * 3 / 2
            ) {
                supportsHiResMode = true
                hiResSize = maxYuv
            }
        }

        calibrationInfo = CalibrationManager.inspectCharacteristics(chars, supportsLensShadingMap)
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        cameraIntrinsics = imuTracker.deriveIntrinsics(chars, captureSize)

        Log.i(
            CAM_DISCOVERY_TAG,
            "Active module [${module.label}] profile=${activeSensorProfile.summaryCompact} " +
                "ois=$supportsOis distHQ=$supportsDistortionHq abHQ=$supportsAberrationHq " +
                "capture=$captureSize raw=$supportsRaw:$rawSize"
        )
    }

    /**
     * Switches cleanly to [module], closing the active camera session and reopening
     * with per-module characteristics (using `OutputConfiguration.setPhysicalCameraId`
     * when targeting a physical sub-camera on API 28+).
     * Falls back safely to the main 1x module if OriginOS blocks an auxiliary lens.
     */
    fun switchCamera(
        module: CameraModule,
        enableRawOutput: Boolean,
        enablePeakingOutput: Boolean,
        onNotice: ((String) -> Unit)? = null,
        onSwitched: ((CameraModule) -> Unit)? = null
    ) {
        if (isCapturing.get()) return
        val surface = activeSurfaceTexture ?: return
        val previous = activeModule
        CrashLogger.breadcrumb("switchCamera -> ${module.label} (${module.selectionKey})")
        closeCamera()

        try {
            loadModuleCapabilities(module)
        } catch (e: Exception) {
            CrashLogger.logError(CAM_DISCOVERY_TAG, "Failed loading capabilities for ${module.label}", e)
            val fallback = defaultMainModule ?: previous
            if (fallback != null) {
                runCatching { loadModuleCapabilities(fallback) }
                onNotice?.invoke("${module.label} unavailable — switched back to ${fallback.label}")
                onSwitched?.invoke(fallback)
                openCamera(
                    onError = { err -> onNotice?.invoke("Camera error: $err") },
                    onOpened = { startPreview(surface, enableRawOutput && fallback.supportsRaw, enablePeakingOutput) }
                )
            }
            return
        }

        openCamera(
            onError = { err ->
                Log.w(CAM_DISCOVERY_TAG, "OriginOS rejected ${module.label} ($err) — falling back to 1x")
                val fallback = defaultMainModule
                if (fallback != null && fallback.selectionKey != module.selectionKey) {
                    closeCamera()
                    runCatching { loadModuleCapabilities(fallback) }
                    onNotice?.invoke("${module.label} blocked by system — fell back to ${fallback.label}")
                    onSwitched?.invoke(fallback)
                    openCamera(
                        onError = { e2 -> onNotice?.invoke("Camera error: $e2") },
                        onOpened = {
                            startPreview(surface, enableRawOutput && fallback.supportsRaw, enablePeakingOutput)
                        }
                    )
                } else {
                    onNotice?.invoke("Camera error: $err")
                }
            },
            onOpened = {
                onSwitched?.invoke(module)
                startPreview(
                    surfaceTexture = surface,
                    enableRawOutput = enableRawOutput && module.supportsRaw,
                    enablePeakingOutput = enablePeakingOutput,
                    onRawRejected = {
                        onNotice?.invoke("RAW not supported on ${module.label} — disabled for this lens")
                    }
                )
            }
        )
    }

    private fun chooseBestPeakingSize(sizes: List<Size>, refSize: Size): Size {
        if (sizes.isEmpty()) return Size(640, 480)
        val targetRatio = refSize.width.toDouble() / max(1, refSize.height).toDouble()
        val matchingRatio = sizes.filter { s ->
            val r = s.width.toDouble() / max(1, s.height).toDouble()
            abs(r - targetRatio) < 0.08 && s.width in 320..960
        }
        val pool = matchingRatio.ifEmpty { sizes.filter { it.width in 320..960 }.ifEmpty { sizes } }
        return pool.minByOrNull { abs(it.width - 640) } ?: Size(640, 480)
    }

    private fun chooseBestCaptureSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(4000, 3000)

        val withinCap = sizes.filter { it.width.toLong() * it.height.toLong() <= MAX_CAPTURE_PIXELS }
        val pool = withinCap.ifEmpty { sizes }

        val fourByThree = pool.filter { size ->
            val ratio = size.width.toDouble() / max(1, size.height).toDouble()
            abs(ratio - (4.0 / 3.0)) < 0.05
        }
        return (fourByThree.ifEmpty { pool })
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: Size(4000, 3000)
    }

    private fun chooseBestPreviewSize(sizes: List<Size>, targetCapture: Size): Size {
        if (sizes.isEmpty()) return Size(1440, 1080)
        val targetRatio = targetCapture.width.toDouble() / max(1, targetCapture.height).toDouble()

        val matchingRatio = sizes.filter { size ->
            val ratio = size.width.toDouble() / max(1, size.height).toDouble()
            abs(ratio - targetRatio) < 0.08 && size.width <= 1920 && size.height <= 1440
        }
        return (matchingRatio.ifEmpty { sizes })
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.first()
    }

    @SuppressLint("MissingPermission")
    fun openCamera(onError: ((String) -> Unit)? = null, onOpened: (() -> Unit)? = null) {
        val id = cameraId ?: run {
            onError?.invoke("No rear camera found")
            return
        }
        startBackgroundThread()

        if (cameraDevice != null) {
            onOpened?.invoke()
            return
        }

        try {
            cameraManager.openCamera(
                id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        Log.i(TAG, "Camera opened: ${camera.id}")
                        onOpened?.invoke()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        Log.w(TAG, "Camera disconnected: ${camera.id}")
                        camera.close()
                        cameraDevice = null
                        captureSession = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        Log.e(TAG, "Camera error ($error) on ${camera.id}")
                        camera.close()
                        cameraDevice = null
                        captureSession = null
                        onError?.invoke("CameraDevice error code $error")
                    }
                },
                backgroundHandler
            )
        } catch (e: CameraAccessException) {
            Log.e(TAG, "openCamera failed", e)
            onError?.invoke(e.message ?: "Camera access failed")
        } catch (e: SecurityException) {
            Log.e(TAG, "openCamera missing permission", e)
            onError?.invoke("Camera permission denied")
        }
    }

    fun startPreview(
        surfaceTexture: SurfaceTexture,
        enableRawOutput: Boolean = false,
        enablePeakingOutput: Boolean = false,
        onRawRejected: (() -> Unit)? = null
    ) {
        activeSurfaceTexture = surfaceTexture
        isPeakingEnabled.set(enablePeakingOutput)
        val camera = cameraDevice ?: run {
            Log.w(TAG, "startPreview called before camera opened")
            return
        }
        startBackgroundThread()

        val attachRaw = enableRawOutput && supportsRaw && rawSize != null
        try {
            captureSession?.close()
            captureSession = null
            previewSurface?.release()
            imageReader?.close()
            clearPendingRawBuffers()
            rawImageReader?.close()
            rawImageReader = null
            peakingImageReader?.close()
            peakingImageReader = null

            surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val previewSurf = Surface(surfaceTexture)
            previewSurface = previewSurf

            val yuvReader = ImageReader.newInstance(
                captureSize.width,
                captureSize.height,
                ImageFormat.YUV_420_888,
                deviceTier.yuvMaxImages
            ).apply {
                setOnImageAvailableListener(::handleImageAvailable, backgroundHandler)
            }
            imageReader = yuvReader

            val outputSurfaces = mutableListOf(previewSurf, yuvReader.surface)

            if (attachRaw) {
                val rSize = rawSize
                if (rSize != null) {
                    val rReader = ImageReader.newInstance(
                        rSize.width,
                        rSize.height,
                        ImageFormat.RAW_SENSOR,
                        deviceTier.rawMaxImages
                    ).apply {
                        setOnImageAvailableListener(::handleRawImageAvailable, backgroundHandler)
                    }
                    rawImageReader = rReader
                    outputSurfaces.add(rReader.surface)
                    sessionIncludesRaw = true
                } else {
                    sessionIncludesRaw = false
                }
            } else {
                sessionIncludesRaw = false
            }

            val wantAnalysis = enablePeakingOutput || isHistogramEnabled.get()
            val sessionPreviewSurf = previewSurf
            val sessionPeakingSurf: Surface?
            if (wantAnalysis) {
                val pReader = ImageReader.newInstance(
                    peakingSize.width,
                    peakingSize.height,
                    ImageFormat.YUV_420_888,
                    2
                ).apply {
                    setOnImageAvailableListener(::handlePeakingImageAvailable, backgroundHandler)
                }
                peakingImageReader = pReader
                sessionPeakingSurf = pReader.surface
                outputSurfaces.add(pReader.surface)
            } else {
                sessionPeakingSurf = null
                peakingCallback?.invoke(null)
            }
            sessionIncludesPeaking = wantAnalysis

            val stateCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    // Guard against stale async onConfigured firing after a newer startPreview()
                    // already released the old Surface (fixes crash from 01.00.06 latest_crash.txt).
                    if (cameraDevice == null || previewSurface !== sessionPreviewSurf) {
                        runCatching { session.close() }
                        return
                    }
                    captureSession = session
                    submitAutoPreviewRequest(session, sessionPreviewSurf, sessionPeakingSurf)
                    Log.i(
                        CAM_DISCOVERY_TAG,
                        "Session configured (id=$cameraId phys=${activePhysicalId ?: "-"} " +
                            "preview=$previewSize yuv=$captureSize raw=$attachRaw analysis=$wantAnalysis:$peakingSize)"
                    )
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (previewSurface !== sessionPreviewSurf) return
                    Log.e(CAM_DISCOVERY_TAG, "Session configure failed (raw=$attachRaw, peak=$enablePeakingOutput)")
                    if (attachRaw) {
                        // Safe per-lens RAW fallback
                        supportsRaw = false
                        activeModule = activeModule?.copy(supportsRaw = false)
                        onRawRejected?.invoke()
                        startPreview(surfaceTexture, enableRawOutput = false, enablePeakingOutput = enablePeakingOutput)
                    }
                }
            }

            val physId = activePhysicalId
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && physId != null) {
                val configs = outputSurfaces.map { surf ->
                    OutputConfiguration(surf).apply { setPhysicalCameraId(physId) }
                }
                val handler = backgroundHandler
                val executor = java.util.concurrent.Executor { cmd ->
                    if (handler != null) handler.post(cmd) else cmd.run()
                }
                val sessionConfig =
                    SessionConfiguration(SessionConfiguration.SESSION_REGULAR, configs, executor, stateCallback)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val profiles = cameraCharacteristics?.get(CameraCharacteristics.REQUEST_AVAILABLE_COLOR_SPACE_PROFILES)
                    val supportsP3 = profiles?.getSupportedColorSpaces(ImageFormat.YUV_420_888)
                        ?.contains(ColorSpace.Named.DISPLAY_P3) == true
                    if (supportsP3) {
                        runCatching {
                            sessionConfig.setColorSpace(ColorSpace.Named.DISPLAY_P3)
                            Log.i(TAG, "Camera2 session configured for Display P3 wide color gamut")
                        }
                    }
                }
                camera.createCaptureSession(sessionConfig)
            } else {
                @Suppress("DEPRECATION")
                camera.createCaptureSession(outputSurfaces, stateCallback, backgroundHandler)
            }
        } catch (e: CameraAccessException) {
            Log.e(CAM_DISCOVERY_TAG, "startPreview failed", e)
            if (attachRaw) {
                supportsRaw = false
                onRawRejected?.invoke()
                startPreview(surfaceTexture, enableRawOutput = false, enablePeakingOutput = enablePeakingOutput)
            }
        }
    }

    fun reconfigureRawOutput(enableRawOutput: Boolean) {
        reconfigureOutputs(enableRawOutput, isPeakingEnabled.get())
    }

    fun setFocusPeakingEnabled(enabled: Boolean) {
        isPeakingEnabled.set(enabled)
        if (!enabled) {
            peakingCallback?.invoke(null)
        }
        reconfigureOutputs(sessionIncludesRaw, enabled)
    }

    fun reconfigureOutputs(enableRawOutput: Boolean, enablePeakingOutput: Boolean) {
        val wantRaw = enableRawOutput && supportsRaw && rawSize != null
        val wantAnalysis = enablePeakingOutput || isHistogramEnabled.get()
        if (wantRaw == sessionIncludesRaw && wantAnalysis == sessionIncludesPeaking && captureSession != null) {
            return
        }
        val surface = activeSurfaceTexture ?: return
        if (cameraDevice != null && !isCapturing.get()) {
            startPreview(surface, wantRaw, enablePeakingOutput)
        }
    }

    fun closeCamera() {
        clearPendingRawBuffers()
        try {
            captureSession?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing capture session", e)
        } finally {
            captureSession = null
        }

        try {
            cameraDevice?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing camera device", e)
        } finally {
            cameraDevice = null
        }

        try {
            imageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing imageReader", e)
        } finally {
            imageReader = null
        }

        try {
            rawImageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing rawImageReader", e)
        } finally {
            rawImageReader = null
            sessionIncludesRaw = false
        }

        try {
            peakingImageReader?.close()
        } catch (e: Exception) {
            Log.w(TAG, "Error closing peakingImageReader", e)
        } finally {
            peakingImageReader = null
            sessionIncludesPeaking = false
        }

        try {
            previewSurface?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing preview surface", e)
        } finally {
            previewSurface = null
        }

        latestPreviewResult = null
        pendingAfLockCallback = null
        flashMode = FlashMode.OFF
        activeSingleFrameDeferred?.let { if (!it.isCompleted) it.complete(null) }
        activeSingleFrameDeferred = null
        activeBurstDeferred?.let { if (!it.isCompleted) it.complete(emptyList()) }
        activeBurstDeferred = null
        isCapturing.set(false)
        lensSettledDeferred?.cancel()
        lensSettledDeferred = null
        imuTracker.stop()
        peakingCallback?.invoke(null)
        peakingExecutor?.shutdown()
        peakingExecutor = null
        ioExecutor?.shutdown()
        ioExecutor = null
        stopBackgroundThread()
    }

    fun setFlashMode(mode: FlashMode) {
        flashMode = if (supportsFlash) mode else FlashMode.OFF
        if (!isCapturing.get()) {
            submitAutoPreviewRequest()
        }
    }

    private fun isManualExposureActive(): Boolean =
        manualIsoOverride != null || manualShutterOverrideNs != null

    fun setLocalZoom(zoom: Float, refreshPreview: Boolean = true) {
        val range = zoomRatioRange
        localZoom = if (range != null) {
            zoom.coerceIn(range.lower, range.upper)
        } else {
            zoom.coerceIn(1f, 10f)
        }
        if (refreshPreview && !isCapturing.get()) {
            submitAutoPreviewRequest()
        }
    }

    fun updateZoomState(total: Float, local: Float, refreshPreview: Boolean = true) {
        totalZoom = total.coerceIn(0.5f, 10f)
        setLocalZoom(local, refreshPreview)
    }

    private fun applyZoomState(builder: CaptureRequest.Builder) {
        val z = localZoom.coerceAtLeast(1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zoomRatioRange != null) {
            val range = zoomRatioRange!!
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, z.coerceIn(range.lower, range.upper))
        } else if (z > 1.01f) {
            val activeArray = cameraCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (activeArray != null && activeArray.width() > 0 && activeArray.height() > 0) {
                val cropW = (activeArray.width() / z).roundToInt().coerceAtLeast(1)
                val cropH = (activeArray.height() / z).roundToInt().coerceAtLeast(1)
                val left = activeArray.left + (activeArray.width() - cropW) / 2
                val top = activeArray.top + (activeArray.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
            }
        }
    }

    private fun isLowLightScene(): Boolean {
        val res = latestPreviewResult ?: return false
        val iso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
        val expNs = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 10_000_000L
        return iso >= 640 || expNs >= 33_000_000L
    }

    private fun applyFlashState(
        builder: CaptureRequest.Builder,
        isStillCapture: Boolean = false
    ) {
        if (!supportsFlash || flashMode == FlashMode.OFF) {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            return
        }
        when (flashMode) {
            FlashMode.TORCH -> {
                // Keep torch continuously lit for BOTH preview and still frames (macro lighting)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            }
            FlashMode.AUTO -> {
                if (isStillCapture && !isManualExposureActive()) {
                    builder.set(
                        CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                    )
                } else {
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
                }
            }
            FlashMode.OFF -> {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
        }
    }

    private fun applyPreviewExposureMode(builder: CaptureRequest.Builder) {
        val mIso = manualIsoOverride
        val mShut = manualShutterOverrideNs
        if (supportsManualControl && (mIso != null || mShut != null)) {
            val baseExp = latestPreviewResult?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: DEFAULT_EXPOSURE_NS
            val baseIso = latestPreviewResult?.get(CaptureResult.SENSOR_SENSITIVITY) ?: DEFAULT_ISO
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            builder.set(
                CaptureRequest.SENSOR_EXPOSURE_TIME,
                (mShut ?: baseExp).coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
            )
            builder.set(
                CaptureRequest.SENSOR_SENSITIVITY,
                (mIso ?: baseIso).coerceIn(isoRange.lower, isoRange.upper)
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        }
    }

    private fun applySensorProfileToRequest(
        builder: CaptureRequest.Builder,
        isNoiseReductionMode: Boolean = false
    ) {
        val profile = activeSensorProfile
        if (supportsOis && profile.enableOis) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        } else if (supportsOis) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            )
        }
        if (profile.disableVideoEis) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }
        // Disable artificial ISP oversharpening & temporal smudging for clean stacking
        if (supportsEdgeOff) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        } else if (supportsEdgeMinimal) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }
        if (isNoiseReductionMode && supportsNrHighQuality) {
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
            )
        } else if (supportsNrMinimal) {
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL
            )
        }
        // Eliminate 50Hz indoor LED / fluorescent brightness flicker across frames
        if (supportsAntibanding50Hz) {
            builder.set(
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ
            )
        } else if (supportsAntibandingAuto) {
            builder.set(
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE,
                CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            profile.enableDistortionCorrection && supportsDistortionHq
        ) {
            builder.set(
                CaptureRequest.DISTORTION_CORRECTION_MODE,
                CaptureRequest.DISTORTION_CORRECTION_MODE_HIGH_QUALITY
            )
        }
        if (supportsAberrationHq) {
            builder.set(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsHiResMode) {
            builder.set(
                CaptureRequest.SENSOR_PIXEL_MODE,
                if (isHiResEnabled) {
                    CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION
                } else {
                    CaptureRequest.SENSOR_PIXEL_MODE_DEFAULT
                }
            )
        }
    }

    /**
     * Immediately racks the live preview lens to [diopter] (manual focus mode)
     * so the user can visually confirm Near/Far focus endpoints before capturing.
     */
    fun previewFocusDistance(diopter: Float) {
        if (isCapturing.get() || minFocusDistance <= 0f) return
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return

        val clamped = diopter.coerceIn(0f, minFocusDistance)
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                if (sessionIncludesPeaking && (isPeakingEnabled.get() || isHistogramEnabled.get())) {
                    peakingImageReader?.surface?.let(::addTarget)
                }
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, clamped)
                applyPreviewExposureMode(this)
                applyZoomState(this)
                applyFlashState(this, isStillCapture = false)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }.build()
            session.setRepeatingRequest(request, previewCaptureCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "previewFocusDistance failed", e)
        }
    }

    /**
     * Triggers one-shot Camera2 tap-to-focus and AE metering at normalized portrait viewfinder
     * coordinates ([normX], [normY] in 0f..1f).
     * When [onAfLockedDiopter] is non-null, invokes it with `CaptureResult.LENS_FOCUS_DISTANCE`
     * once AF locks (or on a 1.2s safety timeout).
     */
    fun focusAtPoint(
        normX: Float,
        normY: Float,
        onAfLockedDiopter: ((Float) -> Unit)? = null
    ) {
        if (isCapturing.get()) return
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = previewSurface ?: return
        val chars = cameraCharacteristics ?: return

        if (onAfLockedDiopter != null) {
            val now = SystemClock.elapsedRealtime()
            pendingAfLockStartMs = now
            pendingAfLockTimeoutMs = now + 1_200L
            pendingAfLockCallback = onAfLockedDiopter
        } else {
            pendingAfLockCallback = null
        }

        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val nx = normX.coerceIn(0f, 1f)
        val ny = normY.coerceIn(0f, 1f)

        val (sensorNormX, sensorNormY) = when (sensorOrientation) {
            90 -> Pair(ny, 1f - nx)
            270 -> Pair(1f - ny, nx)
            180 -> Pair(1f - nx, 1f - ny)
            else -> Pair(nx, ny)
        }

        // Zoom-aware metering rect inside SENSOR_INFO_ACTIVE_ARRAY_SIZE
        val z = localZoom.coerceAtLeast(1f)
        val effW = (activeArray.width() / z).roundToInt().coerceAtLeast(100)
        val effH = (activeArray.height() / z).roundToInt().coerceAtLeast(100)
        val effLeft = activeArray.left + (activeArray.width() - effW) / 2
        val effTop = activeArray.top + (activeArray.height() - effH) / 2

        val halfSize = (min(effW, effH) / 8).coerceAtLeast(50)
        val centerX = (effLeft + sensorNormX * effW).roundToInt()
        val centerY = (effTop + sensorNormY * effH).roundToInt()
        val left = (centerX - halfSize).coerceIn(effLeft, effLeft + effW - 1)
        val top = (centerY - halfSize).coerceIn(effTop, effTop + effH - 1)
        val right = (centerX + halfSize).coerceIn(left + 1, effLeft + effW)
        val bottom = (centerY + halfSize).coerceIn(top + 1, effTop + effH)

        val region = MeteringRectangle(
            Rect(left, top, right, bottom),
            MeteringRectangle.METERING_WEIGHT_MAX - 1
        )
        val maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0

        try {
            val peakSurf = if (sessionIncludesPeaking && isPeakingEnabled.get()) {
                peakingImageReader?.surface
            } else {
                null
            }
            val triggerBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                peakSurf?.let(::addTarget)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                if (maxAfRegions > 0) {
                    set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                }
                if (maxAeRegions > 0) {
                    set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                }
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                applyPreviewExposureMode(this)
                applyZoomState(this)
                applyFlashState(this, isStillCapture = false)
            }
            session.capture(triggerBuilder.build(), previewCaptureCallback, backgroundHandler)

            val repeatBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                peakSurf?.let(::addTarget)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                if (maxAfRegions > 0) {
                    set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                }
                if (maxAeRegions > 0) {
                    set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                }
                set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
                applyPreviewExposureMode(this)
                applyZoomState(this)
                applyFlashState(this, isStillCapture = false)
            }
            session.setRepeatingRequest(repeatBuilder.build(), previewCaptureCallback, backgroundHandler)
            Log.d(TAG, "Tap-to-focus triggered at ($nx, $ny) -> sensor rect [$left,$top,$right,$bottom]")
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Tap-to-focus failed", e)
            pendingAfLockCallback = null
        }
    }

    /**
     * Runs a fast one-shot AF probe at normalized portrait coordinates ([normX], [normY])
     * and returns the locked `LENS_FOCUS_DISTANCE` in diopters (or current preview reading on timeout).
     * Reuses [focusAtPoint] so Flash/Torch and manual exposure overrides remain untouched.
     */
    suspend fun probeDiopterAt(
        normX: Float,
        normY: Float,
        timeoutMs: Long = 300L
    ): Float {
        if (isCapturing.get() || minFocusDistance <= 0f) {
            return latestPreviewResult?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
        }
        val deferred = CompletableDeferred<Float>()
        withContext(Dispatchers.Main) {
            focusAtPoint(normX, normY) { d ->
                if (!deferred.isCompleted) deferred.complete(d)
            }
        }
        val measured = withTimeoutOrNull(timeoutMs) { deferred.await() }
        return (measured ?: latestPreviewResult?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)
            .coerceIn(0f, minFocusDistance)
    }

    private fun submitAutoPreviewRequest(
        targetSession: CameraCaptureSession? = captureSession,
        targetPreviewSurface: Surface? = previewSurface,
        targetAnalysisSurface: Surface? = peakingImageReader?.surface
    ) {
        val camera = cameraDevice ?: return
        val session = targetSession ?: return
        val surface = targetPreviewSurface ?: return
        try {
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                if (sessionIncludesPeaking && targetAnalysisSurface != null && targetAnalysisSurface.isValid) {
                    addTarget(targetAnalysisSurface)
                }
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                applyPreviewExposureMode(this)
                applyZoomState(this)
                applyFlashState(this, isStillCapture = false)
                set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            }.build()
            session.setRepeatingRequest(request, previewCaptureCallback, backgroundHandler)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Skipped preview request on stale/unconfigured surface: ${e.message}")
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Skipped preview request on closed session: ${e.message}")
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Failed to start repeating preview request", e)
        }
    }

    private val previewCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            latestPreviewResult = result
            val nowMs = SystemClock.elapsedRealtime()
            if (telemetryCallback != null && nowMs - lastTelemetryEmitMs >= 100L) {
                lastTelemetryEmitMs = nowMs
                val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: DEFAULT_EXPOSURE_NS
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: DEFAULT_ISO
                telemetryCallback?.invoke(exp, iso)
            }
            val deferred = lensSettledDeferred
            if (deferred != null && !deferred.isCompleted) {
                val lensState = result.get(CaptureResult.LENS_STATE)
                if (lensState == CaptureResult.LENS_STATE_STATIONARY) {
                    deferred.complete(true)
                }
            }

            val afCb = pendingAfLockCallback
            if (afCb != null) {
                val now = SystemClock.elapsedRealtime()
                val afState = result.get(CaptureResult.CONTROL_AF_STATE)
                val locked = afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                    afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
                val elapsed = now - pendingAfLockStartMs
                val triggered = request.get(CaptureRequest.CONTROL_AF_TRIGGER) ==
                    CaptureRequest.CONTROL_AF_TRIGGER_START
                if ((locked && (triggered || elapsed >= 180L)) || now >= pendingAfLockTimeoutMs) {
                    pendingAfLockCallback = null
                    val diopter = (result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)
                        .coerceIn(0f, minFocusDistance)
                    Log.d(TAG, "AF lock readback: state=$afState elapsed=${elapsed}ms diopter=${diopter}D")
                    afCb(diopter)
                }
            }
        }
    }

    private fun handlePeakingImageAvailable(reader: ImageReader) {
        val image = reader.acquireLatestImage() ?: return
        val doPeak = isPeakingEnabled.get()
        val doHist = isHistogramEnabled.get() && histogramCallback != null
        if ((!doPeak && !doHist) || isCapturing.get() || !peakingBusy.compareAndSet(false, true)) {
            image.close()
            return
        }
        val orient = sensorOrientation
        getPeakingExecutor().execute {
            try {
                if (doHist) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastHistogramEmitMs >= 100L) {
                        lastHistogramEmitMs = now
                        computeHistogram32(image)
                        histogramCallback?.invoke(histogramBins.copyOf())
                    }
                }
                if (doPeak) {
                    val bmp = peakingProcessor.process(image, orient)
                    if (isPeakingEnabled.get() && !isCapturing.get()) {
                        peakingCallback?.invoke(bmp)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Focus peaking/histogram analysis skipped", e)
            } finally {
                runCatching { image.close() }
                peakingBusy.set(false)
            }
        }
    }

    private fun computeHistogram32(image: Image) {
        histogramCounts.fill(0)
        val plane = image.planes[0]
        val buf = plane.buffer
        val w = image.width
        val h = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        var maxCount = 1
        var y = 0
        while (y < h) {
            val rowOff = y * rowStride
            var x = 0
            while (x < w) {
                val idx = rowOff + x * pixelStride
                if (idx < buf.limit()) {
                    val luma = buf.get(idx).toInt() and 0xFF
                    val bin = luma ushr 3 // 0..31
                    val c = ++histogramCounts[bin]
                    if (c > maxCount) maxCount = c
                }
                x += 8
            }
            y += 8
        }
        val inv = 1f / maxCount.toFloat()
        for (i in 0 until 32) {
            histogramBins[i] = histogramCounts[i] * inv
        }
    }

    private val rawMatchCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val actualExpNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: DEFAULT_EXPOSURE_NS
            val actualIso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: DEFAULT_ISO
            val actualBoost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
            val actualFocusD = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
            // Record exact IMU sample & log actual exposure/ISO for 0%-drift verification.
            if (isCapturing.get()) {
                Log.i(
                    TAG,
                    "FrameResult ts=$timestamp focus=${String.format(Locale.US, "%.2f", actualFocusD)}D " +
                        "exp=${actualExpNs}ns iso=$actualIso boost=$actualBoost"
                )
                val nowNanos = SystemClock.elapsedRealtimeNanos()
                val sampleTs = if (isSensorTimestampRealtime()) timestamp else nowNanos
                val sample = imuTracker.snapshotAt(sampleTs)
                val peak = imuTracker.peakAngularSpeed(sampleTs - actualExpNs, sampleTs)
                synchronized(activeImuSamples) {
                    if (activeImuSamples.size < activeFrameTarget) {
                        activeImuSamples.add(sample)
                        activeShakeScores.add(peak)
                    }
                }
            }
            if (!sessionIncludesRaw) return
            val queuedName = queuedRawFileNames.poll()
            if (queuedName != null) {
                pendingRawFileNames[timestamp] = queuedName
            }
            pendingRawResults[timestamp] = result
            tryFlushMatchedRaw(timestamp)
        }
    }

    private fun isSensorTimestampRealtime(): Boolean {
        val src = cameraCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        return src == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    }

    /**
     * Captures a focus-bracketed stack stepping LENS_FOCUS_DISTANCE linearly from
     * [nearDiopter] down to [farDiopter] across [frameCount] frames while AE and AWB are locked.
     *
     * When [hdrEvStep] is non-null (> 0f), captures 2 additional exposure-bracketed frames
     * (-hdrEvStep and +hdrEvStep relative to the locked AE exposure) at the middle focus diopter
     * right after the focus sweep finishes using the same [CameraCaptureSession], returning them
     * separately in [BracketCaptureResult.underExposedPath] / [BracketCaptureResult.overExposedPath].
     */
    suspend fun captureFocusBracket(
        nearDiopter: Float,
        farDiopter: Float,
        frameCount: Int,
        isRawEnabled: Boolean = false,
        hdrEvStep: Float? = null,
        sessionTimestampOverride: String? = null,
        sessionRawDir: File? = null,
        onProgress: (current: Int, total: Int) -> Unit
    ): BracketCaptureResult = withContext(Dispatchers.Default) {
        if (!isCapturing.compareAndSet(false, true)) {
            Log.w(TAG, "Bracket already in progress")
            return@withContext BracketCaptureResult(emptyList(), null, null)
        }

        val camera = cameraDevice
        val session = captureSession
        val previewSurf = previewSurface
        val readerSurf = imageReader?.surface
        if (camera == null || session == null || previewSurf == null || readerSurf == null) {
            isCapturing.set(false)
            Log.e(TAG, "Camera session not ready for focus bracketing")
            return@withContext BracketCaptureResult(emptyList(), null, null)
        }

        val useRaw = isRawEnabled && supportsRaw && sessionIncludesRaw && rawImageReader?.surface != null
        val rawSurf = if (useRaw) rawImageReader?.surface else null
        val sessionTimestamp = sessionTimestampOverride ?: GallerySaver.createSessionTimestamp()

        val safeCount = max(2, frameCount)
        val captureExtraHdr = hdrEvStep != null && hdrEvStep > 0f
        val totalExpected = if (captureExtraHdr) safeCount + 2 else safeCount
        val clampedNear = nearDiopter.coerceIn(0f, minFocusDistance)
        val clampedFar = farDiopter.coerceIn(0f, minFocusDistance)
        val midDiopter = (clampedNear + clampedFar) / 2f

        // Zero-blink continuous LED flash for focus-stack bursts
        val useContinuousLed = supportsFlash && (flashMode == FlashMode.TORCH || (flashMode == FlashMode.AUTO && isLowLightScene()))
        if (useContinuousLed && flashMode != FlashMode.TORCH) {
            runCatching {
                val warmReq = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurf)
                    applyPreviewExposureMode(this)
                    applyZoomState(this)
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                }.build()
                session.setRepeatingRequest(warmReq, previewCaptureCallback, backgroundHandler)
            }
            delay(120L)
        }

        val locked = readLockedParams()
        val cacheDir = prepareStackCacheDir()
        val savedPaths = mutableListOf<String>()
        val imuSamples = mutableListOf<ImuSample?>()
        val shakeScores = mutableListOf<Float>()
        val frameMetas = mutableListOf<FrameSensorMetadata>()

        activeCacheDir = cacheDir
        activeFramePaths = savedPaths
        activeFrameIndex.set(0)
        activeFrameTarget = totalExpected
        activeProgressCallback = onProgress
        clearPendingRawBuffers()
        activeSessionRawDir = if (useRaw) sessionRawDir else null
        activeSavedRawFiles.clear()
        activeYuvFrames.clear()
        // Keep direct YUV in RAM only up to 8 frames (~140 MB on 12 MP) to avoid ART 256 MB heap OOM
        val useDirectYuv = deviceTier.isHighMemDevice && safeCount <= 8
        captureYuvDirect.set(useDirectYuv)
        activeImuSamples.clear()
        activeShakeScores.clear()
        imuTracker.start()

        if (useRaw) {
            CalibrationManager.saveCalibrationMetaJson(
                context = context,
                info = calibrationInfo,
                iso = locked.iso,
                exposureTimeNs = locked.exposureTimeNs
            )
        }

        Log.i(
            TAG,
            "Starting focus bracket: count=$safeCount extraHdr=$captureExtraHdr near=${clampedNear}D " +
                "far=${clampedFar}D mid=${midDiopter}D raw=$useRaw imu=${imuTracker.hasMotionSensors}"
        )

        var homographies: FloatArray? = null
        var shakeArr: FloatArray? = null
        var underPath: String? = null
        var overPath: String? = null
        var hybridHomographies: FloatArray? = null
        var hybridShakeArr: FloatArray? = null
        var hybridBundle: SensorFusionBundle? = null
        try {
            // 1. Focus sweep: N frames with locked AE and AWB
            // Telephoto/telemacro profiles use non-linear t^2 spacing (denser steps near close/high diopter)
            // and +80ms actuator settle headroom.
            val settleTimeoutMs = LENS_STATIONARY_TIMEOUT_MS + activeSensorProfile.settleTimeoutBonusMs
            val nonLinearSpacing = activeSensorProfile.nonLinearDiopterSpacing
            for (step in 0 until safeCount) {
                val t = step.toFloat() / (safeCount - 1).toFloat()
                val curvedT = if (nonLinearSpacing) t * t else t
                val focusDistance = clampedNear + (clampedFar - clampedNear) * curvedT

                val settledDeferred = CompletableDeferred<Boolean>()
                lensSettledDeferred = settledDeferred

                val focusRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurf)
                    applyLockedExposureAndWb(this, locked)
                    applySensorProfileToRequest(this)
                    applyZoomState(this)
                    set(CaptureRequest.FLASH_MODE, if (useContinuousLed) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
                }.build()

                session.setRepeatingRequest(focusRequest, previewCaptureCallback, backgroundHandler)

                withTimeoutOrNull(settleTimeoutMs) {
                    settledDeferred.await()
                }
                lensSettledDeferred = null

                val frameDeferred = CompletableDeferred<String?>()
                activeSingleFrameDeferred = frameDeferred

                if (useRaw) {
                    val dngName = if (sessionRawDir != null) {
                        String.format(Locale.US, "raw_%02d.dng", step)
                    } else {
                        GallerySaver.buildFocusDngFileName(
                            sessionTimestamp = sessionTimestamp,
                            frameIndexOneBased = step + 1,
                            diopter = focusDistance
                        )
                    }
                    queuedRawFileNames.add(dngName)
                }

                val captureStartNs = SystemClock.elapsedRealtimeNanos()
                val captureRequest = runCatching {
                    camera.createCaptureRequest(
                        if (supportsManualControl) CameraDevice.TEMPLATE_MANUAL else CameraDevice.TEMPLATE_STILL_CAPTURE
                    )
                }.getOrElse {
                    camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                }.apply {
                    addTarget(readerSurf)
                    if (rawSurf != null) {
                        addTarget(rawSurf)
                        if (supportsLensShadingMap) {
                            set(
                                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                                CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
                            )
                        }
                    }
                    set(CaptureRequest.CONTROL_CAPTURE_INTENT, CaptureRequest.CONTROL_CAPTURE_INTENT_MANUAL)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                    set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                    applyLockedExposureAndWb(this, locked)
                    applySensorProfileToRequest(this)
                    applyZoomState(this)
                    set(CaptureRequest.FLASH_MODE, if (useContinuousLed) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)
                }.build()

                session.capture(
                    captureRequest,
                    rawMatchCaptureCallback,
                    backgroundHandler
                )

                val path = withTimeoutOrNull(SINGLE_CAPTURE_TIMEOUT_MS) {
                    frameDeferred.await()
                }
                val captureEndNs = SystemClock.elapsedRealtimeNanos()
                activeSingleFrameDeferred = null
                if (path != null) {
                    val idx = savedPaths.size
                    val shake = imuTracker.peakAngularSpeed(captureStartNs, captureEndNs)
                    savedPaths.add(path)
                    imuSamples.add(imuTracker.snapshotAt(captureStartNs + locked.exposureTimeNs / 2L))
                    shakeScores.add(shake)
                    frameMetas.add(
                        FrameSensorMetadata(
                            index = idx,
                            focusDistanceDiopter = focusDistance,
                            exposureTimeNs = locked.exposureTimeNs,
                            iso = locked.iso,
                            gyroShiftMagnitude = shake,
                            blackLevel = calibrationInfo.blackLevelPattern,
                            whiteLevel = calibrationInfo.whiteLevel,
                            lensShadingAvailable = supportsLensShadingMap
                        )
                    )
                } else {
                    Log.w(TAG, "Timed out waiting for focus frame ${step + 1}")
                }
                onProgress(step + 1, totalExpected)
            }

            if (savedPaths.size >= 2 && imuTracker.hasMotionSensors) {
                homographies = imuTracker.buildRelativeHomographies(
                    samples = imuSamples,
                    intrinsics = cameraIntrinsics,
                    sensorOrientation = sensorOrientation
                )
                shakeArr = shakeScores.toFloatArray()
            }

            // 2. Optional N + 2 hybrid frames: -evStep and +evStep at midDiopter in same session
            // Hybrid extra EV frames are saved as JPEG temp files (never enter YUV focus stack).
            captureYuvDirect.set(false)
            if (captureExtraHdr) {
                val evOffsetAbs = hdrEvStep
                val settledMid = CompletableDeferred<Boolean>()
                lensSettledDeferred = settledMid

                val midFocusRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(previewSurf)
                    applyLockedExposureAndWb(this, locked)
                    applyZoomState(this)
                    set(CaptureRequest.FLASH_MODE, if (useContinuousLed) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    set(CaptureRequest.LENS_FOCUS_DISTANCE, midDiopter)
                }.build()
                session.setRepeatingRequest(midFocusRequest, previewCaptureCallback, backgroundHandler)

                withTimeoutOrNull(LENS_STATIONARY_TIMEOUT_MS) {
                    settledMid.await()
                }
                lensSettledDeferred = null

                val extraOffsets = listOf(-evOffsetAbs, +evOffsetAbs)
                val extraPaths = mutableListOf<String?>()
                val extraImuSamples = mutableListOf<ImuSample?>()
                val extraShakes = mutableListOf<Float>()
                val extraMetas = mutableListOf<FrameSensorMetadata>()

                for ((eIdx, evOffset) in extraOffsets.withIndex()) {
                    // Hybrid N+2: keep locked ISO, boost, and WB identical; vary ONLY shutter exposure time.
                    val expNs = (locked.exposureTimeNs.toDouble() * 2.0.pow(evOffset.toDouble()))
                        .roundToLong()
                        .coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
                    val isoVal = locked.iso
                    if (useRaw) {
                        val dngName = if (sessionRawDir != null) {
                            String.format(Locale.US, "raw_%02d.dng", safeCount + eIdx)
                        } else {
                            GallerySaver.buildExposureDngFileName(
                                prefix = "STACK_HYBRID",
                                sessionTimestamp = sessionTimestamp,
                                frameIndexOneBased = safeCount + eIdx + 1,
                                evOffset = evOffset
                            )
                        }
                        queuedRawFileNames.add(dngName)
                    }

                    val frameDeferred = CompletableDeferred<String?>()
                    activeSingleFrameDeferred = frameDeferred

                    val startNs = SystemClock.elapsedRealtimeNanos()
                    val hdrRequest = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(readerSurf)
                        if (rawSurf != null) {
                            addTarget(rawSurf)
                            if (supportsLensShadingMap) {
                                set(
                                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                                    CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
                                )
                            }
                        }
                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, midDiopter)
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
                        set(CaptureRequest.SENSOR_SENSITIVITY, isoVal)
                        if (cameraCharacteristics?.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE) != null) {
                            set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, locked.postRawSensitivityBoost)
                        }
                        applyLockedWhiteBalance(this, locked)
                        applyZoomState(this)
                        set(CaptureRequest.FLASH_MODE, if (useContinuousLed) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
                    }.build()

                    session.capture(
                        hdrRequest,
                        rawMatchCaptureCallback,
                        backgroundHandler
                    )

                    val saved = withTimeoutOrNull(SINGLE_CAPTURE_TIMEOUT_MS) {
                        frameDeferred.await()
                    }
                    val endNs = SystemClock.elapsedRealtimeNanos()
                    activeSingleFrameDeferred = null
                    val shake = imuTracker.peakAngularSpeed(startNs, endNs)
                    extraPaths.add(saved)
                    extraImuSamples.add(imuTracker.snapshotAt(startNs + expNs / 2L))
                    extraShakes.add(shake)
                    extraMetas.add(
                        FrameSensorMetadata(
                            index = eIdx,
                            focusDistanceDiopter = midDiopter,
                            exposureTimeNs = expNs,
                            iso = isoVal,
                            gyroShiftMagnitude = shake,
                            blackLevel = calibrationInfo.blackLevelPattern,
                            whiteLevel = calibrationInfo.whiteLevel,
                            lensShadingAvailable = supportsLensShadingMap
                        )
                    )
                    Log.i(TAG, "Hybrid extra EV frame (${evOffset}EV, ${midDiopter}D): exp=${expNs}ns iso=$isoVal saved=${saved != null}")
                    onProgress(safeCount + eIdx + 1, totalExpected)
                }

                underPath = extraPaths.getOrNull(0)
                overPath = extraPaths.getOrNull(1)
                if (underPath != null && overPath != null && savedPaths.isNotEmpty()) {
                    val midFocusIdx = savedPaths.size / 2
                    val midFocusMeta = frameMetas[midFocusIdx]
                    val midFocusImu = imuSamples.getOrNull(midFocusIdx)
                    val tripletSamples = listOf(extraImuSamples[0], midFocusImu, extraImuSamples[1])
                    val tripletShakes = floatArrayOf(extraShakes[0], shakeScores.getOrElse(midFocusIdx) { 0f }, extraShakes[1])
                    if (imuTracker.hasMotionSensors) {
                        hybridHomographies = imuTracker.buildRelativeHomographies(
                            samples = tripletSamples,
                            intrinsics = cameraIntrinsics,
                            sensorOrientation = sensorOrientation
                        )
                    }
                    hybridShakeArr = tripletShakes
                    hybridBundle = SensorFusionBundle(
                        frames = listOf(
                            extraMetas[0].copy(index = 0),
                            midFocusMeta.copy(index = 1),
                            extraMetas[1].copy(index = 2)
                        ),
                        imuHomographies = hybridHomographies,
                        shakeScores = hybridShakeArr
                    )
                }
            }
        } catch (e: CameraAccessException) {
            CrashLogger.logError(TAG, "Focus bracket failed", e)
        } finally {
            // Wait for any async RAW DNG writes to finish flushing before returning paths for meta.json
            if (useRaw && pendingRawIoWrites.get() > 0) {
                val deadline = SystemClock.elapsedRealtime() + RAW_IO_DRAIN_TIMEOUT_MS
                while (pendingRawIoWrites.get() > 0 && SystemClock.elapsedRealtime() < deadline) {
                    delay(20L)
                }
            }
            imuTracker.stop()
            captureYuvDirect.set(false)
            lensSettledDeferred = null
            activeSingleFrameDeferred = null
            activeProgressCallback = null
            activeFramePaths = null
            clearPendingRawBuffers()
            submitAutoPreviewRequest()
            isCapturing.set(false)
        }

        val savedRawList = synchronized(activeSavedRawFiles) { activeSavedRawFiles.toList() }
        val yuvList = synchronized(activeYuvFrames) { activeYuvFrames.toList() }
        activeYuvFrames.clear()
        val bundle = SensorFusionBundle(frameMetas, homographies, shakeArr)
        if (frameMetas.isNotEmpty()) {
            bundle.writeSensorMetaJson(cacheDir)
        }
        BracketCaptureResult(
            framePaths = savedPaths,
            imuHomographies = homographies,
            shakeScores = shakeArr,
            sensorBundle = bundle,
            underExposedPath = underPath,
            overExposedPath = overPath,
            hybridImuHomographies = hybridHomographies,
            hybridShakeScores = hybridShakeArr,
            hybridSensorBundle = hybridBundle,
            sessionRawFiles = savedRawList,
            yuvFrames = yuvList
        )
    }

    /**
     * Captures an exposure-bracketed burst (Mode 0 = HDR EV steps, Mode 1 = Noise Reduction).
     */
    suspend fun captureExposureBracket(
        evStep: Float,
        frameCount: Int,
        mode: Int,
        isRawEnabled: Boolean = false,
        onProgress: (current: Int, total: Int) -> Unit
    ): BracketCaptureResult = withContext(Dispatchers.Default) {
        if (!isCapturing.compareAndSet(false, true)) {
            Log.w(TAG, "Bracket already in progress")
            return@withContext BracketCaptureResult(emptyList(), null, null)
        }

        val camera = cameraDevice
        val session = captureSession
        val readerSurf = imageReader?.surface
        if (camera == null || session == null || readerSurf == null) {
            isCapturing.set(false)
            Log.e(TAG, "Camera session not ready for exposure bracketing")
            return@withContext BracketCaptureResult(emptyList(), null, null)
        }

        val useRaw = isRawEnabled && supportsRaw && sessionIncludesRaw && rawImageReader?.surface != null
        val rawSurf = if (useRaw) rawImageReader?.surface else null
        val sessionTimestamp = GallerySaver.createSessionTimestamp()
        val rawPrefix = if (mode == EXPOSURE_MODE_HDR) "STACK_HDR" else "STACK_NR"

        val safeCount = max(2, frameCount)
        val locked = readLockedParams()
        val cacheDir = prepareStackCacheDir()
        val savedPaths = mutableListOf<String>()
        val burstDeferred = CompletableDeferred<List<String>>()

        activeCacheDir = cacheDir
        activeFramePaths = savedPaths
        activeFrameIndex.set(0)
        activeFrameTarget = safeCount
        activeProgressCallback = onProgress
        activeBurstDeferred = burstDeferred
        clearPendingRawBuffers()
        activeImuSamples.clear()
        activeShakeScores.clear()
        burstStartNanos = SystemClock.elapsedRealtimeNanos()
        imuTracker.start()

        if (useRaw) {
            CalibrationManager.saveCalibrationMetaJson(
                context = context,
                info = calibrationInfo,
                iso = locked.iso,
                exposureTimeNs = locked.exposureTimeNs
            )
        }

        val requests = ArrayList<CaptureRequest>(safeCount)
        val frameMetas = ArrayList<FrameSensorMetadata>(safeCount)
        val halfSpan = (safeCount - 1) / 2.0

        for (i in 0 until safeCount) {
            val evOffset = if (mode == EXPOSURE_MODE_HDR) {
                ((i - halfSpan) * evStep.toDouble()).toFloat()
            } else {
                0f
            }

            val (expNs, isoVal) = if (mode == EXPOSURE_MODE_HDR) {
                val multiplier = 2.0.pow(evOffset.toDouble())
                computeExposureAndIso(locked.exposureTimeNs, locked.iso, multiplier)
            } else {
                Pair(locked.exposureTimeNs, locked.iso)
            }

            frameMetas.add(
                FrameSensorMetadata(
                    index = i,
                    focusDistanceDiopter = locked.focusDistance,
                    exposureTimeNs = expNs,
                    iso = isoVal,
                    gyroShiftMagnitude = 0f,
                    blackLevel = calibrationInfo.blackLevelPattern,
                    whiteLevel = calibrationInfo.whiteLevel,
                    lensShadingAvailable = supportsLensShadingMap
                )
            )

            if (useRaw) {
                val dngName = GallerySaver.buildExposureDngFileName(
                    prefix = rawPrefix,
                    sessionTimestamp = sessionTimestamp,
                    frameIndexOneBased = i + 1,
                    evOffset = evOffset
                )
                queuedRawFileNames.add(dngName)
            }

            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(readerSurf)
                if (rawSurf != null) {
                    addTarget(rawSurf)
                    if (supportsLensShadingMap) {
                        set(
                            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                            CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON
                        )
                    }
                }
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                set(CaptureRequest.LENS_FOCUS_DISTANCE, locked.focusDistance)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
                set(CaptureRequest.SENSOR_SENSITIVITY, isoVal)
                applyLockedWhiteBalance(this, locked)
                applyZoomState(this)
                applyFlashState(this, isStillCapture = true)
            }.build()
            requests.add(request)
        }

        var homographies: FloatArray? = null
        var shakeArr: FloatArray? = null
        try {
            // Always attach rawMatchCaptureCallback so IMU orientation & shake are recorded per frame.
            session.captureBurst(
                requests,
                rawMatchCaptureCallback,
                backgroundHandler
            )
            withTimeoutOrNull(BURST_TIMEOUT_MS) {
                burstDeferred.await()
            }

            val imuCopy = synchronized(activeImuSamples) { activeImuSamples.toList() }
            val shakeCopy = synchronized(activeShakeScores) { activeShakeScores.toList() }
            if (savedPaths.size >= 2 && imuCopy.size == savedPaths.size && imuTracker.hasMotionSensors) {
                homographies = imuTracker.buildRelativeHomographies(
                    samples = imuCopy,
                    intrinsics = cameraIntrinsics,
                    sensorOrientation = sensorOrientation
                )
                shakeArr = shakeCopy.toFloatArray()
            }
        } catch (e: CameraAccessException) {
            Log.e(TAG, "Exposure bracket failed", e)
        } finally {
            imuTracker.stop()
            activeBurstDeferred = null
            activeProgressCallback = null
            activeFramePaths = null
            clearPendingRawBuffers()
            submitAutoPreviewRequest()
            isCapturing.set(false)
        }

        val enrichedMetas = frameMetas.mapIndexed { idx, meta ->
            val shake = shakeArr?.getOrNull(idx) ?: 0f
            meta.copy(gyroShiftMagnitude = shake)
        }
        val bundle = SensorFusionBundle(enrichedMetas, homographies, shakeArr)
        if (enrichedMetas.isNotEmpty()) {
            bundle.writeSensorMetaJson(cacheDir)
        }
        BracketCaptureResult(savedPaths, homographies, shakeArr, bundle)
    }

    /**
     * Captures [frameCount] dark frames at the current base ISO and exposure time for calibration.
     */
    suspend fun captureDarkFrames(
        frameCount: Int = 3,
        onProgress: (current: Int, total: Int) -> Unit
    ): DarkCaptureBatch? = withContext(Dispatchers.Default) {
        val locked = readLockedParams()
        val result = captureExposureBracket(
            evStep = 0f,
            frameCount = frameCount,
            mode = EXPOSURE_MODE_NOISE_REDUCTION,
            isRawEnabled = false,
            onProgress = onProgress
        )
        if (result.framePaths.isEmpty()) null else DarkCaptureBatch(result.framePaths, locked.iso, locked.exposureTimeNs)
    }

    private data class LockedCameraParams(
        val exposureTimeNs: Long,
        val iso: Int,
        val postRawSensitivityBoost: Int,
        val focusDistance: Float,
        val colorCorrectionGains: RggbChannelVector?,
        val colorCorrectionTransform: ColorSpaceTransform?
    )

    private fun readLockedParams(): LockedCameraParams {
        val result = latestPreviewResult
        var exp = (manualShutterOverrideNs ?: result?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: DEFAULT_EXPOSURE_NS)
            .coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
        var iso = (manualIsoOverride ?: result?.get(CaptureResult.SENSOR_SENSITIVITY) ?: DEFAULT_ISO)
            .coerceIn(isoRange.lower, isoRange.upper)
        val boost = (result?.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100)

        // Snap shutter >= 10ms to nearest 1/100s (10,000,000 ns) multiple for 50Hz AC flicker immunity
        // ONLY when shutter is Auto (manual shutter overrides explicitly).
        val flickerPeriodNs = 10_000_000L
        if (manualShutterOverrideNs == null && exp >= flickerPeriodNs && supportsAntibanding50Hz) {
            val snappedExp = ((exp + flickerPeriodNs / 2L) / flickerPeriodNs) * flickerPeriodNs
            val clampedSnapped = snappedExp.coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)
            val ratio = exp.toDouble() / max(1L, clampedSnapped).toDouble()
            val adjustedIso = (iso * ratio).roundToInt().coerceIn(isoRange.lower, isoRange.upper)
            Log.i(TAG, "50Hz anti-flicker snap: exp ${exp}ns -> ${clampedSnapped}ns, iso $iso -> $adjustedIso, boost=$boost")
            exp = clampedSnapped
            iso = adjustedIso
        }

        val focus = (result?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f)
            .coerceIn(0f, minFocusDistance)
        val gains = result?.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val transform = result?.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        return LockedCameraParams(exp, iso, boost, focus, gains, transform)
    }

    private fun applyLockedExposureAndWb(
        builder: CaptureRequest.Builder,
        locked: LockedCameraParams
    ) {
        builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
        if (supportsAntibanding50Hz) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_50HZ)
        } else if (supportsAntibandingAuto) {
            builder.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, locked.exposureTimeNs)
        builder.set(CaptureRequest.SENSOR_SENSITIVITY, locked.iso)
        if (cameraCharacteristics?.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE) != null) {
            builder.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, locked.postRawSensitivityBoost)
        }
        applyLockedWhiteBalance(builder, locked)
    }

    private fun applyLockedWhiteBalance(
        builder: CaptureRequest.Builder,
        locked: LockedCameraParams
    ) {
        if (locked.colorCorrectionGains != null && locked.colorCorrectionTransform != null) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
            )
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, locked.colorCorrectionGains)
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, locked.colorCorrectionTransform)
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
    }

    private fun computeExposureAndIso(
        baseExposureNs: Long,
        baseIso: Int,
        multiplier: Double
    ): Pair<Long, Int> {
        val desiredExposure = baseExposureNs.toDouble() * multiplier
        val clampedExposure = desiredExposure
            .roundToLong()
            .coerceIn(exposureTimeRange.lower, exposureTimeRange.upper)

        val leftoverFactor = desiredExposure / max(1.0, clampedExposure.toDouble())
        val adjustedIso = (baseIso.toDouble() * leftoverFactor)
            .roundToInt()
            .coerceIn(isoRange.lower, isoRange.upper)

        return Pair(clampedExposure, adjustedIso)
    }

    private fun prepareStackCacheDir(): File {
        val dir = File(context.cacheDir, "stack_tmp")
        if (dir.exists()) {
            dir.listFiles()?.forEach { it.delete() }
        } else {
            dir.mkdirs()
        }
        return dir
    }

    private fun handleImageAvailable(reader: ImageReader) {
        val image = reader.acquireNextImage() ?: return
        val dir = activeCacheDir
        val capturing = isCapturing.get()
        val singleDeferred = activeSingleFrameDeferred
        val burstDeferred = activeBurstDeferred
        val paths = activeFramePaths
        val progressCb = activeProgressCallback
        val targetCount = activeFrameTarget

        if (dir == null || !capturing) {
            image.close()
            if (singleDeferred != null && !singleDeferred.isCompleted) {
                singleDeferred.complete(null)
            }
            return
        }

        val index = activeFrameIndex.getAndIncrement()
        val directYuv = captureYuvDirect.get()
        val outFile = File(dir, String.format(Locale.US, "frame_%02d.jpg", index))
        getIoExecutor().execute {
            var savedPath: String? = null
            try {
                if (directYuv) {
                    savedPath = try {
                        val yuvBuf = YuvFrameBuffer.fromImage(image)
                        activeYuvFrames.add(yuvBuf)
                        "yuv://$index"
                    } catch (oom: OutOfMemoryError) {
                        Log.w(TAG, "Direct YUV OOM on frame $index, falling back to JPEG disk streaming", oom)
                        captureYuvDirect.set(false)
                        saveYuv420ToJpeg(image, outFile, JPEG_QUALITY)
                        outFile.absolutePath
                    }
                } else {
                    saveYuv420ToJpeg(image, outFile, JPEG_QUALITY)
                    savedPath = outFile.absolutePath
                }
                if (burstDeferred != null && paths != null) {
                    val countNow: Int
                    val snapshot: List<String>?
                    synchronized(paths) {
                        paths.add(savedPath)
                        countNow = paths.size
                        snapshot = if (countNow >= targetCount) paths.toList() else null
                    }
                    progressCb?.invoke(countNow, targetCount)
                    if (snapshot != null && !burstDeferred.isCompleted) {
                        burstDeferred.complete(snapshot)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error saving captured YUV_420_888 frame", e)
            } finally {
                runCatching { image.close() }
            }
            if (singleDeferred != null && !singleDeferred.isCompleted) {
                singleDeferred.complete(savedPath)
            }
        }
    }

    private fun handleRawImageAvailable(reader: ImageReader) {
        val rawImage = reader.acquireNextImage() ?: return
        if (!isCapturing.get()) {
            runCatching { rawImage.close() }
            return
        }
        val maxKeep = (deviceTier.rawMaxImages - 1).coerceAtLeast(1)
        while (pendingRawImages.size >= maxKeep) {
            val oldestKey = pendingRawImages.keys.minOrNull() ?: break
            pendingRawImages.remove(oldestKey)?.let { stale ->
                runCatching { stale.close() }
            }
            pendingRawResults.remove(oldestKey)
            pendingRawFileNames.remove(oldestKey)
        }
        val timestamp = rawImage.timestamp
        pendingRawImages[timestamp] = rawImage
        tryFlushMatchedRaw(timestamp)
    }

    private fun tryFlushMatchedRaw(timestamp: Long) {
        val result = pendingRawResults[timestamp] ?: return
        val rawImage = pendingRawImages.remove(timestamp) ?: return
        pendingRawResults.remove(timestamp)
        val fileName = pendingRawFileNames.remove(timestamp)
            ?: "STACK_RAW_${GallerySaver.createSessionTimestamp()}_$timestamp.dng"
        val chars = cameraCharacteristics
        val rawDir = activeSessionRawDir
        val savedList = activeSavedRawFiles

        if (chars == null) {
            runCatching { rawImage.close() }
            return
        }

        pendingRawIoWrites.incrementAndGet()
        getIoExecutor().execute {
            try {
                if (rawDir != null) {
                    val destFile = File(rawDir, fileName)
                    val ok = GallerySaver.saveRawDngToFile(
                        characteristics = chars,
                        captureResult = result,
                        rawImage = rawImage,
                        destFile = destFile
                    )
                    if (ok) {
                        savedList.add(fileName)
                    }
                } else {
                    GallerySaver.saveRawDng(
                        context = context,
                        characteristics = chars,
                        captureResult = result,
                        rawImage = rawImage,
                        fileName = fileName
                    )
                }
            } finally {
                // Always close RAW image immediately after writing so queue never stalls.
                runCatching { rawImage.close() }
                pendingRawIoWrites.decrementAndGet()
            }
        }
    }

    private fun clearPendingRawBuffers() {
        activeSessionRawDir = null
        pendingRawImages.values.forEach { img -> runCatching { img.close() } }
        pendingRawImages.clear()
        pendingRawResults.clear()
        pendingRawFileNames.clear()
        queuedRawFileNames.clear()
    }

    private fun saveYuv420ToJpeg(image: Image, outputFile: File, quality: Int) {
        val nv21 = yuv420888ToNv21(image)
        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        BufferedOutputStream(FileOutputStream(outputFile), IO_BUFFER_BYTES).use { stream ->
            yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), quality, stream)
            stream.flush()
        }
    }

    private fun yuv420888ToNv21(image: Image): ByteArray {
        val width = image.width
        val height = image.height
        val ySize = width * height
        val uvSize = width * height / 2
        val nv21 = ByteArray(ySize + uvSize)

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride

        var pos = 0
        if (yPixelStride == 1 && yRowStride == width) {
            yBuffer.get(nv21, 0, ySize)
            pos = ySize
        } else {
            val rowData = ByteArray(yRowStride)
            for (row in 0 until height) {
                yBuffer.position(row * yRowStride)
                val toRead = min(yRowStride, yBuffer.remaining())
                yBuffer.get(rowData, 0, toRead)
                for (col in 0 until width) {
                    nv21[pos++] = rowData[col * yPixelStride]
                }
            }
        }

        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride

        for (row in 0 until chromaHeight) {
            val uRowOffset = row * uRowStride
            val vRowOffset = row * vRowStride
            for (col in 0 until chromaWidth) {
                nv21[pos++] = vBuffer.get(vRowOffset + col * vPixelStride)
                nv21[pos++] = uBuffer.get(uRowOffset + col * uPixelStride)
            }
        }

        return nv21
    }
}
