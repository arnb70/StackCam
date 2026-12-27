package com.arnab.stackcam.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.os.SystemClock
import android.util.Log
import android.util.Size
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class HorizonState(
    val tiltDeg: Float = 0f,
    val alpha: Float = 1f,
    val isLevel: Boolean = false
)

data class ImuSample(
    val timestampNanos: Long,
    val rotationMatrix: FloatArray, // 3x3 row-major device-to-world
    val angularSpeedRadPerSec: Float
)

data class CameraIntrinsics(
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double
)

/**
 * Tracks device 3D orientation (fused Rotation Vector / Game Rotation Vector) and
 * gyroscope angular velocity during bracketed capture sessions, computing exact
 * pure-rotation homographies H = K * R_rel * K^-1 for native OpenCV alignment.
 */
class ImuMotionTracker(context: Context) : SensorEventListener {

    companion object {
        private const val TAG = "ImuMotionTracker"
        private const val MAX_BUFFER_SAMPLES = 400
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gravitySensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val hasMotionSensors: Boolean
        get() = rotationSensor != null

    val sensorDescription: String
        get() = when {
            rotationSensor != null && gyroSensor != null -> "Rotation Vector + Gyroscope"
            rotationSensor != null -> rotationSensor.name
            gyroSensor != null -> "Gyroscope only"
            else -> "Unavailable"
        }

    private val lock = Any()
    private val sampleBuffer = ArrayDeque<ImuSample>(MAX_BUFFER_SAMPLES)
    private val orientationAngles = FloatArray(3)
    @Volatile
    private var latestAngularSpeed = 0f
    @Volatile
    private var isTracking = false
    @Volatile
    var onRollDegreesChanged: ((Float) -> Unit)? = null
    @Volatile
    var onHorizonChanged: ((HorizonState) -> Unit)? = null
    @Volatile
    private var smoothedTiltDeg = 0f
    @Volatile
    private var horizonIsLevel = false
    private var lastHorizonNanos = 0L

    private var isHorizonListening = false

    fun startHorizonListener() {
        val sensor = rotationSensor ?: gravitySensor ?: return
        if (isHorizonListening) return
        isHorizonListening = true
        lastHorizonNanos = 0L
        if (!isTracking) {
            runCatching {
                sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    fun stopHorizonListener() {
        if (!isHorizonListening) return
        isHorizonListening = false
        lastHorizonNanos = 0L
        if (!isTracking) {
            sensorManager.unregisterListener(this)
        }
    }

    fun start() {
        if (isTracking) return
        synchronized(lock) {
            sampleBuffer.clear()
            latestAngularSpeed = 0f
        }
        val rate = SensorManager.SENSOR_DELAY_FASTEST
        try {
            rotationSensor?.let { sensorManager.registerListener(this, it, rate) }
            gyroSensor?.let { sensorManager.registerListener(this, it, rate) }
        } catch (e: SecurityException) {
            Log.w(TAG, "SENSOR_DELAY_FASTEST denied, falling back to SENSOR_DELAY_GAME", e)
            rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }
        isTracking = rotationSensor != null || gyroSensor != null
        Log.d(TAG, "IMU tracking started: $sensorDescription")
    }

    fun stop() {
        if (!isTracking) return
        sensorManager.unregisterListener(this)
        isTracking = false
        Log.d(TAG, "IMU tracking stopped")
    }

    private fun emitHorizonFromGravity(gx: Float, gy: Float, gz: Float, eventNanos: Long) {
        val mag = hypot(hypot(gx.toDouble(), gy.toDouble()), gz.toDouble()).toFloat()
        if (mag < 1e-4f) return
        val nx = gx / mag
        val ny = gy / mag
        val nz = gz / mag

        // Flat-lay fade-out when pointed straight down/up (within ~28°)
        val flatness = abs(nz)
        val alpha = when {
            flatness >= 0.94f -> 0f
            flatness <= 0.80f -> 1f
            else -> ((0.94f - flatness) / 0.14f).coerceIn(0f, 1f)
        }

        // Gimbal-lock-free tilt folded to nearest 90° cardinal axis in [-45f, +45f]
        val rawDeg = Math.toDegrees(atan2(nx.toDouble(), ny.toDouble())).toFloat()
        var targetTilt = rawDeg % 90f
        if (targetTilt > 45f) targetTilt -= 90f else if (targetTilt < -45f) targetTilt += 90f

        val dtSec = if (lastHorizonNanos > 0L) {
            ((eventNanos - lastHorizonNanos) / 1_000_000_000f).coerceIn(0.002f, 0.2f)
        } else {
            0.016f
        }
        lastHorizonNanos = eventNanos

        // Shortest-path frame-time-independent exponential smoothing
        val delta = ((targetTilt - smoothedTiltDeg + 540f) % 360f) - 180f
        val k = (1f - exp(-dtSec / 0.055f)).coerceIn(0.05f, 0.35f)
        smoothedTiltDeg += delta * k

        // Level-lock hysteresis (enter <= 0.7°, exit >= 1.3°)
        val absTilt = abs(smoothedTiltDeg)
        horizonIsLevel = if (horizonIsLevel) absTilt < 1.3f else absTilt <= 0.7f

        onHorizonChanged?.invoke(HorizonState(smoothedTiltDeg, alpha, horizonIsLevel && alpha > 0.3f))
        onRollDegreesChanged?.invoke(smoothedTiltDeg)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val wx = event.values.getOrElse(0) { 0f }
                val wy = event.values.getOrElse(1) { 0f }
                val wz = event.values.getOrElse(2) { 0f }
                latestAngularSpeed = hypot(hypot(wx.toDouble(), wy.toDouble()), wz.toDouble()).toFloat()
            }

            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_ACCELEROMETER -> {
                if (onHorizonChanged != null || onRollDegreesChanged != null) {
                    val gx = event.values.getOrElse(0) { 0f }
                    val gy = event.values.getOrElse(1) { 0f }
                    val gz = event.values.getOrElse(2) { 0f }
                    emitHorizonFromGravity(gx, gy, gz, event.timestamp)
                }
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> {
                val rot9 = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(rot9, event.values)
                if (onHorizonChanged != null || onRollDegreesChanged != null) {
                    // Unit gravity vector directly from 3x3 rotation matrix R (no getOrientation gimbal lock)
                    emitHorizonFromGravity(rot9[6], rot9[7], rot9[8], event.timestamp)
                }
                if (isTracking) {
                    val sample = ImuSample(
                        timestampNanos = event.timestamp,
                        rotationMatrix = rot9,
                        angularSpeedRadPerSec = latestAngularSpeed
                    )
                    synchronized(lock) {
                        if (sampleBuffer.size >= MAX_BUFFER_SAMPLES) {
                            sampleBuffer.removeFirst()
                        }
                        sampleBuffer.addLast(sample)
                    }
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    /**
     * Captures the closest IMU orientation sample to [targetTimestampNanos]
     * (defaults to `SystemClock.elapsedRealtimeNanos()`).
     */
    fun snapshotAt(targetTimestampNanos: Long = SystemClock.elapsedRealtimeNanos()): ImuSample? {
        synchronized(lock) {
            if (sampleBuffer.isEmpty()) return null
            var best: ImuSample? = null
            var bestDiff = Long.MAX_VALUE
            for (s in sampleBuffer) {
                val diff = abs(s.timestampNanos - targetTimestampNanos)
                if (diff < bestDiff) {
                    bestDiff = diff
                    best = s
                }
            }
            return best?.let {
                it.copy(rotationMatrix = it.rotationMatrix.copyOf())
            }
        }
    }

    /**
     * Computes peak angular velocity (rad/s) inside a time window [startNanos, endNanos].
     */
    fun peakAngularSpeed(startNanos: Long, endNanos: Long): Float {
        synchronized(lock) {
            var peak = latestAngularSpeed
            val lo = min(startNanos, endNanos)
            val hi = max(startNanos, endNanos)
            for (s in sampleBuffer) {
                if (s.timestampNanos in lo..hi && s.angularSpeedRadPerSec > peak) {
                    peak = s.angularSpeedRadPerSec
                }
            }
            return peak
        }
    }

    /**
     * Extracts camera intrinsics (fx, fy, cx, cy) scaled to [captureSize].
     * Prefers `LENS_INTRINSIC_CALIBRATION` and falls back to focal length + physical sensor size.
     */
    fun deriveIntrinsics(
        characteristics: CameraCharacteristics?,
        captureSize: Size
    ): CameraIntrinsics {
        val w = captureSize.width.toDouble()
        val h = captureSize.height.toDouble()

        if (characteristics != null) {
            val cal = characteristics.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
            val activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            if (cal != null && cal.size >= 4 && activeArray != null &&
                cal[0] > 0f && cal[1] > 0f && activeArray.width() > 0 && activeArray.height() > 0
            ) {
                val sx = w / activeArray.width().toDouble()
                val sy = h / activeArray.height().toDouble()
                return CameraIntrinsics(
                    fx = cal[0].toDouble() * sx,
                    fy = cal[1].toDouble() * sy,
                    cx = (cal[2].toDouble() - activeArray.left) * sx,
                    cy = (cal[3].toDouble() - activeArray.top) * sy
                )
            }

            val focalLengths = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val physicalSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            if (focalLengths != null && focalLengths.isNotEmpty() && physicalSize != null &&
                physicalSize.width > 0f && physicalSize.height > 0f
            ) {
                val fMm = focalLengths[0].toDouble()
                return CameraIntrinsics(
                    fx = fMm * w / physicalSize.width.toDouble(),
                    fy = fMm * h / physicalSize.height.toDouble(),
                    cx = w / 2.0,
                    cy = h / 2.0
                )
            }
        }

        // Standard ~26mm-eq smartphone focal length fallback (~0.85 * max dimension).
        val fFallback = max(w, h) * 0.85
        return CameraIntrinsics(fFallback, fFallback, w / 2.0, h / 2.0)
    }

    /**
     * Builds a flat FloatArray of length `samples.size * 9` containing row-major 3x3 homographies
     * mapping pixels from frame `i` into the middle reference frame (`refIdx = samples.size / 2`)
     * via `H = K * R_cam_rel * K^-1`.
     *
     * Returns null if IMU samples are unavailable.
     */
    fun buildRelativeHomographies(
        samples: List<ImuSample?>,
        intrinsics: CameraIntrinsics,
        sensorOrientation: Int
    ): FloatArray? {
        if (samples.size < 2) return null
        val refIdx = samples.size / 2
        val refSample = samples[refIdx] ?: return null
        val out = FloatArray(samples.size * 9)

        val cMat = deviceToCameraBasis(sensorOrientation)
        val cT = transpose3x3(cMat)
        val refT = transpose3x3(refSample.rotationMatrix.toDoubleArray())

        val k = doubleArrayOf(
            intrinsics.fx, 0.0, intrinsics.cx,
            0.0, intrinsics.fy, intrinsics.cy,
            0.0, 0.0, 1.0
        )
        val kInv = doubleArrayOf(
            1.0 / intrinsics.fx, 0.0, -intrinsics.cx / intrinsics.fx,
            0.0, 1.0 / intrinsics.fy, -intrinsics.cy / intrinsics.fy,
            0.0, 0.0, 1.0
        )

        for (i in samples.indices) {
            val s = samples[i]
            val h = if (i == refIdx || s == null) {
                doubleArrayOf(
                    1.0, 0.0, 0.0,
                    0.0, 1.0, 0.0,
                    0.0, 0.0, 1.0
                )
            } else {
                // R_dev_rel = R_ref^T * R_i
                val rDevRel = mul3x3(refT, s.rotationMatrix.toDoubleArray())
                // R_cam_rel = C * R_dev_rel * C^T
                val rCamRel = mul3x3(mul3x3(cMat, rDevRel), cT)
                // H = K * R_cam_rel * K^-1
                val rawH = mul3x3(mul3x3(k, rCamRel), kInv)
                val h22 = if (abs(rawH[8]) > 1e-6) rawH[8] else 1.0
                DoubleArray(9) { idx -> rawH[idx] / h22 }
            }

            val base = i * 9
            for (kIdx in 0 until 9) {
                out[base + kIdx] = h[kIdx].toFloat()
            }
        }
        return out
    }

    /**
     * Right-handed basis matrix mapping Android device body coordinates (X right, Y up, Z out of screen)
     * into rear-camera sensor image coordinates (+Z forward = -Z_dev, +X image right, +Y image down).
     */
    private fun deviceToCameraBasis(sensorOrientation: Int): DoubleArray {
        return when ((sensorOrientation % 360 + 360) % 360) {
            90 -> doubleArrayOf(
                0.0, -1.0, 0.0,
                -1.0, 0.0, 0.0,
                0.0, 0.0, -1.0
            )
            270 -> doubleArrayOf(
                0.0, 1.0, 0.0,
                1.0, 0.0, 0.0,
                0.0, 0.0, -1.0
            )
            180 -> doubleArrayOf(
                -1.0, 0.0, 0.0,
                0.0, 1.0, 0.0,
                0.0, 0.0, -1.0
            )
            else -> doubleArrayOf(
                1.0, 0.0, 0.0,
                0.0, -1.0, 0.0,
                0.0, 0.0, -1.0
            )
        }
    }

    private fun FloatArray.toDoubleArray(): DoubleArray = DoubleArray(size) { this[it].toDouble() }

    private fun transpose3x3(m: DoubleArray): DoubleArray = doubleArrayOf(
        m[0], m[3], m[6],
        m[1], m[4], m[7],
        m[2], m[5], m[8]
    )

    private fun mul3x3(a: DoubleArray, b: DoubleArray): DoubleArray = doubleArrayOf(
        a[0] * b[0] + a[1] * b[3] + a[2] * b[6],
        a[0] * b[1] + a[1] * b[4] + a[2] * b[7],
        a[0] * b[2] + a[1] * b[5] + a[2] * b[8],
        a[3] * b[0] + a[4] * b[3] + a[5] * b[6],
        a[3] * b[1] + a[4] * b[4] + a[5] * b[7],
        a[3] * b[2] + a[4] * b[5] + a[5] * b[8],
        a[6] * b[0] + a[7] * b[3] + a[8] * b[6],
        a[6] * b[1] + a[7] * b[4] + a[8] * b[7],
        a[6] * b[2] + a[7] * b[5] + a[8] * b[8]
    )
}
