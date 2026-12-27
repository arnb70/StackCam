package com.arnab.stackcam.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.arnab.stackcam.camera.SensorFusionBundle
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.android.gms.litert.LiteRt
import com.google.android.gms.litert.client.LiteRtInitializationOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Optional AI-Assisted Merge pipeline powered by LiteRT in Google Play services (17.0.0)
 * using the modern [CompiledModel] API (GPU with automatic CPU fallback; no legacy GPU delegate / NNAPI).
 *
 * Drop quantized `.tflite` models into `app/src/main/assets/models/`:
 * - `deghost.tflite` (or `segmenter.tflite`): produces static-vs-moving confidence mask (256x256).
 * - `denoiser.tflite`: optional high-ISO post-stack denoiser (triggered when avg ISO >= 800).
 *
 * If no `.tflite` model is bundled, every stage degrades gracefully to pure sensor-guided OpenCV C++.
 */
class AiMergeEngine(private val context: Context) : Closeable {

    companion object {
        private const val TAG = "AiMergeEngine"
        private const val MODELS_DIR = "models"
        private val DEGHOST_CANDIDATES = listOf("deghost.tflite", "segmenter.tflite")
        private const val DENOISER_MODEL_NAME = "denoiser.tflite"
        private const val MASK_INPUT_SIZE = 256
        private const val HIGH_ISO_DENOISE_THRESHOLD = 800
    }

    private var environment: Environment? = null
    private var deghostModel: CompiledModel? = null
    private var denoiserModel: CompiledModel? = null
    private var initializedAttempted = false
    private var activeAcceleratorLabel = "OpenCV fallback"

    val statusLabel: String
        get() = activeAcceleratorLabel

    private fun findAssetModel(candidates: List<String>): String? {
        return try {
            val files = context.assets.list(MODELS_DIR)?.toSet().orEmpty()
            candidates.firstOrNull { it in files }?.let { "$MODELS_DIR/$it" }
        } catch (e: Exception) {
            Log.w(TAG, "Could not inspect assets/$MODELS_DIR", e)
            null
        }
    }

    private suspend fun ensureEnvironment(): Environment? {
        environment?.let { return it }
        if (initializedAttempted) return null
        initializedAttempted = true

        return try {
            val initOptions = LiteRtInitializationOptions.builder()
                .setEnableGpu(true)
                .build()
            val env = suspendCancellableCoroutine<Environment> { cont ->
                LiteRt.initialize(context, initOptions)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result)
                    }
                    .addOnFailureListener { exc ->
                        if (cont.isActive) cont.resumeWithException(exc)
                    }
            }
            environment = env
            activeAcceleratorLabel = "LiteRT Play services (GPU ready)"
            Log.i(TAG, "LiteRT environment initialized with GPU enabled")
            env
        } catch (e: Exception) {
            Log.w(TAG, "LiteRT Play services init unavailable, using OpenCV fallback: ${e.message}")
            activeAcceleratorLabel = "Sensor + OpenCV (LiteRT unavailable)"
            null
        }
    }

    private fun createCompiledModelWithFallback(assetPath: String, env: Environment): CompiledModel? {
        return try {
            CompiledModel.create(
                context.assets,
                assetPath,
                CompiledModel.Options(Accelerator.GPU),
                env
            ).also {
                activeAcceleratorLabel = "LiteRT GPU ($assetPath)"
                Log.i(TAG, "Loaded $assetPath on Accelerator.GPU")
            }
        } catch (gpuError: Exception) {
            Log.w(TAG, "GPU compilation failed for $assetPath, falling back to CPU: ${gpuError.message}")
            try {
                CompiledModel.create(
                    context.assets,
                    assetPath,
                    CompiledModel.Options(Accelerator.CPU),
                    env
                ).also {
                    activeAcceleratorLabel = "LiteRT CPU ($assetPath)"
                    Log.i(TAG, "Loaded $assetPath on Accelerator.CPU")
                }
            } catch (cpuError: Exception) {
                Log.e(TAG, "CPU fallback also failed for $assetPath", cpuError)
                null
            }
        }
    }

    /**
     * Stage 1: Computes normalized per-frame sensor reliability weights from ISO, exposure time,
     * and gyroscope shake magnitude.
     */
    fun computeSensorWeights(bundle: SensorFusionBundle): FloatArray {
        val weights = bundle.computeReliabilityWeights()
        Log.i(
            TAG,
            "Stage 1 sensor weights: avgISO=${bundle.averageIso} weights=${
                weights.joinToString(",") { String.format(java.util.Locale.US, "%.2f", it) }
            }"
        )
        return weights
    }

    /**
     * Stage 2: Runs LiteRT inference on downscaled frames (256x256) to produce a soft de-ghost /
     * moving-subject confidence mask PNG inside [cacheTmpDir], or returns `null` cleanly if no
     * `.tflite` model is bundled yet in `app/src/main/assets/models/`.
     */
    suspend fun generateDeghostMask(
        framePaths: List<String>,
        cacheTmpDir: File
    ): File? = withContext(Dispatchers.Default) {
        if (framePaths.size < 2) return@withContext null

        val modelAsset = findAssetModel(DEGHOST_CANDIDATES)
        if (modelAsset == null) {
            Log.i(TAG, "No deghost/segmenter .tflite found in assets/$MODELS_DIR — using OpenCV fallback")
            activeAcceleratorLabel = "Sensor + OpenCV (no .tflite bundled)"
            return@withContext null
        }

        val env = ensureEnvironment() ?: return@withContext null
        val model = deghostModel ?: createCompiledModelWithFallback(modelAsset, env)
            ?.also { deghostModel = it }
            ?: return@withContext null

        val refPath = framePaths[framePaths.size / 2]
        val refBmp = decodeScaledBitmap(refPath, MASK_INPUT_SIZE, MASK_INPUT_SIZE) ?: return@withContext null
        return@withContext try {
            val inputData = bitmapToNormalizedFloatRgb(refBmp)
            val inputBuffers = model.createInputBuffers()
            val outputBuffers = model.createOutputBuffers()
            if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                return@withContext null
            }

            inputBuffers[0].writeFloat(inputData)
            model.run(inputBuffers, outputBuffers)
            val maskScores = outputBuffers[0].readFloat()

            val expectedPixels = MASK_INPUT_SIZE * MASK_INPUT_SIZE
            if (maskScores.size < expectedPixels) {
                Log.w(TAG, "Unexpected mask output size=${maskScores.size}, expected >= $expectedPixels")
                return@withContext null
            }

            val pixels = IntArray(expectedPixels)
            for (i in 0 until expectedPixels) {
                val gray = (maskScores[i].coerceIn(0f, 1f) * 255f).toInt()
                pixels[i] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
            }

            val maskBmp = Bitmap.createBitmap(MASK_INPUT_SIZE, MASK_INPUT_SIZE, Bitmap.Config.ARGB_8888)
            maskBmp.setPixels(pixels, 0, MASK_INPUT_SIZE, 0, 0, MASK_INPUT_SIZE, MASK_INPUT_SIZE)
            if (!cacheTmpDir.exists()) cacheTmpDir.mkdirs()
            val outFile = File(cacheTmpDir, "deghost_mask.png")
            FileOutputStream(outFile).use { out ->
                maskBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            maskBmp.recycle()
            Log.i(TAG, "Stage 2 LiteRT de-ghost mask saved -> ${outFile.absolutePath}")
            outFile
        } catch (e: Exception) {
            Log.w(TAG, "LiteRT de-ghost inference failed, continuing with pure OpenCV: ${e.message}")
            null
        } finally {
            refBmp.recycle()
        }
    }

    /**
     * Stage 4: Optional post-stack AI denoiser hook.
     * Triggers ONLY when [avgIso] >= [HIGH_ISO_DENOISE_THRESHOLD] (800), leaving daylight stacks untouched.
     */
    suspend fun denoiseIfNeeded(outputPath: String, avgIso: Int): Boolean = withContext(Dispatchers.Default) {
        if (avgIso < HIGH_ISO_DENOISE_THRESHOLD) {
            Log.d(TAG, "Post-stack denoiser skipped (avgISO=$avgIso < $HIGH_ISO_DENOISE_THRESHOLD)")
            return@withContext false
        }

        val denoiserAsset = findAssetModel(listOf(DENOISER_MODEL_NAME))
        if (denoiserAsset == null) {
            Log.i(TAG, "High ISO ($avgIso) detected, no $DENOISER_MODEL_NAME bundled — keeping OpenCV result")
            return@withContext false
        }

        val env = ensureEnvironment() ?: return@withContext false
        val model = denoiserModel ?: createCompiledModelWithFallback(denoiserAsset, env)
            ?.also { denoiserModel = it }
            ?: return@withContext false

        return@withContext try {
            // Hook ready for custom denoiser.tflite tensor signature.
            Log.i(TAG, "Denoiser model loaded ($denoiserAsset) for high ISO=$avgIso; model=$model ready")
            false
        } catch (e: Exception) {
            Log.w(TAG, "AI denoiser skipped: ${e.message}")
            false
        }
    }

    private fun decodeScaledBitmap(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > reqWidth * 2 && bounds.outHeight / sample > reqHeight * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        return if (decoded.width == reqWidth && decoded.height == reqHeight) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, reqWidth, reqHeight, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
    }

    private fun bitmapToNormalizedFloatRgb(bitmap: Bitmap): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h * 3)
        var dst = 0
        for (p in pixels) {
            out[dst++] = ((p shr 16) and 0xFF) / 255.0f
            out[dst++] = ((p shr 8) and 0xFF) / 255.0f
            out[dst++] = (p and 0xFF) / 255.0f
        }
        return out
    }

    override fun close() {
        runCatching { deghostModel?.close() }
        deghostModel = null
        runCatching { denoiserModel?.close() }
        denoiserModel = null
        runCatching { environment?.close() }
        environment = null
        initializedAttempted = false
    }
}
