package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.YuvImage
import android.media.Image
import android.os.SystemClock
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed interface DetectorStatus {
    data object Idle : DetectorStatus
    data class Ready(val delegate: String) : DetectorStatus
    data object ModelMissing : DetectorStatus
    data class Error(val message: String) : DetectorStatus
}

data class LiveDetection(
    val label: String,
    val confidence: Float,
    val boundingBox: RectF,
    val sourceWidth: Int,
    val sourceHeight: Int,
)

class OfflineObjectDetector(
    private val context: Context,
    private val onDetections: (List<LiveDetection>) -> Unit,
) {
    private var objectDetector: ObjectDetector? = null
    private val isProcessing = AtomicBoolean(false)
    private val lastTimestampMs = AtomicLong(0L)

    private val _status = MutableStateFlow<DetectorStatus>(DetectorStatus.Idle)
    val status: StateFlow<DetectorStatus> = _status.asStateFlow()

    @Volatile
    private var lastFrameWidth: Int = 1

    @Volatile
    private var lastFrameHeight: Int = 1

    fun initialize() {
        if (objectDetector != null) return

        val modelExists = runCatching {
            val assets = context.assets.list("") ?: emptyArray()
            assets.contains(MODEL_ASSET_NAME)
        }.getOrDefault(false)

        if (!modelExists) {
            _status.value = DetectorStatus.ModelMissing
            return
        }

        // Try GPU delegate first, then fallback gracefully to CPU
        val gpuResult = runCatching { createDetector(Delegate.GPU) }
        if (gpuResult.isSuccess) {
            objectDetector = gpuResult.getOrThrow()
            _status.value = DetectorStatus.Ready("GPU")
            return
        }

        val cpuResult = runCatching { createDetector(Delegate.CPU) }
        if (cpuResult.isSuccess) {
            objectDetector = cpuResult.getOrThrow()
            _status.value = DetectorStatus.Ready("CPU")
        } else {
            val msg = cpuResult.exceptionOrNull()?.localizedMessage ?: "Erro ao inicializar MediaPipe"
            _status.value = DetectorStatus.Error(msg)
        }
    }

    private fun createDetector(delegate: Delegate): ObjectDetector {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET_NAME)
            .setDelegate(delegate)
            .build()

        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setScoreThreshold(SCORE_THRESHOLD)
            .setMaxResults(MAX_RESULTS)
            .setCategoryAllowlist(ALLOWED_LABELS.toList())
            .setResultListener { result, _ ->
                isProcessing.set(false)
                handleResult(result)
            }
            .setErrorListener { error ->
                isProcessing.set(false)
                _status.value = DetectorStatus.Error(error.localizedMessage ?: "Erro de inferência")
            }
            .build()

        return ObjectDetector.createFromOptions(context, options)
    }

    private fun handleResult(result: ObjectDetectorResult) {
        val filtered = result.detections().mapNotNull { detection ->
            val topCategory = detection.categories().firstOrNull() ?: return@mapNotNull null
            val label = topCategory.categoryName().lowercase().trim()
            if (label !in ALLOWED_LABELS || topCategory.score() < SCORE_THRESHOLD) {
                return@mapNotNull null
            }
            LiveDetection(
                label = label,
                confidence = topCategory.score(),
                boundingBox = RectF(detection.boundingBox()),
                sourceWidth = lastFrameWidth,
                sourceHeight = lastFrameHeight,
            )
        }
        onDetections(filtered)
    }

    fun detectFrame(frame: Frame, minIntervalMs: Long = INFERENCE_INTERVAL_MS) {
        val detector = objectDetector ?: return
        val now = SystemClock.uptimeMillis()
        if (now - lastTimestampMs.get() < minIntervalMs) return
        if (!isProcessing.compareAndSet(false, true)) return

        val cameraImage = runCatching { frame.acquireCameraImage() }.getOrNull()
        if (cameraImage == null) {
            isProcessing.set(false)
            return
        }

        try {
            val bitmap = yuvImageToBitmap(cameraImage)
            if (bitmap == null) {
                isProcessing.set(false)
                return
            }
            lastFrameWidth = bitmap.width
            lastFrameHeight = bitmap.height
            val mpImage = BitmapImageBuilder(bitmap).build()
            val monotonicTs = maxOf(now, lastTimestampMs.get() + 1L)
            lastTimestampMs.set(monotonicTs)
            detector.detectAsync(mpImage, monotonicTs)
        } catch (t: Throwable) {
            isProcessing.set(false)
        } finally {
            runCatching { cameraImage.close() }
        }
    }

    fun projectDetectionTo3D(boundingBox: RectF, frame: Frame): FloatArray? {
        return runCatching {
            val viewWidth = frame.camera.imageIntrinsics.imageDimensions.getOrElse(0) { lastFrameWidth }
            val viewHeight = frame.camera.imageIntrinsics.imageDimensions.getOrElse(1) { lastFrameHeight }
            if (viewWidth <= 0 || viewHeight <= 0) return null

            val centerX = boundingBox.centerX().coerceIn(0f, viewWidth.toFloat())
            val centerY = boundingBox.centerY().coerceIn(0f, viewHeight.toFloat())

            val hits = frame.hitTest(centerX, centerY)
            val bestHit = hits.firstOrNull { hit ->
                val trackable = hit.trackable
                (trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)) ||
                    (trackable is Point && trackable.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL)
            } ?: hits.firstOrNull() ?: return null

            val translation = bestHit.hitPose.translation
            floatArrayOf(translation[0], translation[1], translation[2])
        }.getOrNull()
    }

    fun release() {
        runCatching { objectDetector?.close() }
        objectDetector = null
        isProcessing.set(false)
    }

    private fun yuvImageToBitmap(image: Image): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val yBuffer = image.planes[0].buffer
        val uBuffer = image.planes[1].buffer
        val vBuffer = image.planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(Rect(0, 0, image.width, image.height), 75, out)
        val jpegBytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
    }

    companion object {
        const val MODEL_ASSET_NAME = "efficientdet_lite0.tflite"
        const val SCORE_THRESHOLD = 0.55f
        const val MAX_RESULTS = 6
        const val INFERENCE_INTERVAL_MS = 350L

        val ALLOWED_LABELS = setOf(
            "chair",
            "couch",
            "bed",
            "dining table",
            "tv",
            "refrigerator",
            "oven",
            "sink",
            "toilet",
            "potted plant",
        )
    }
}
