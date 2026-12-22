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
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

sealed interface TrackerStatus {
    data object Idle : TrackerStatus
    data class Ready(val delegate: String) : TrackerStatus
    data object ModelMissing : TrackerStatus
    data class Error(val message: String) : TrackerStatus
}

data class FrameDetection2D(
    val category: ObjectCategory,
    val rawLabel: String,
    val confidence: Float,
    val boundingBox: RectF,
    val imageWidth: Int,
    val imageHeight: Int,
    val estimatedWidthMeters: Float = category.defaultWidth,
    val estimatedDepthMeters: Float = category.defaultDepth,
    val estimatedHeightMeters: Float = category.defaultHeight,
)

class Object3DTracker(
    private val context: Context,
    private val onLiveDetections: (List<FrameDetection2D>) -> Unit,
) {
    private var objectDetector: ObjectDetector? = null
    private val isProcessing = AtomicBoolean(false)
    private val lastTimestampMs = AtomicLong(0L)

    private val _status = MutableStateFlow<TrackerStatus>(TrackerStatus.Idle)
    val status: StateFlow<TrackerStatus> = _status.asStateFlow()

    @Volatile
    private var lastFrameWidth: Int = 640

    @Volatile
    private var lastFrameHeight: Int = 480

    fun initialize() {
        if (objectDetector != null) return

        val exists = runCatching {
            val assets = context.assets.list("") ?: emptyArray()
            assets.contains(MODEL_ASSET_NAME)
        }.getOrDefault(false)

        if (!exists) {
            _status.value = TrackerStatus.ModelMissing
            return
        }

        val gpuAttempt = runCatching { createDetector(Delegate.GPU) }
        if (gpuAttempt.isSuccess) {
            objectDetector = gpuAttempt.getOrThrow()
            _status.value = TrackerStatus.Ready("GPU")
            return
        }

        val cpuAttempt = runCatching { createDetector(Delegate.CPU) }
        if (cpuAttempt.isSuccess) {
            objectDetector = cpuAttempt.getOrThrow()
            _status.value = TrackerStatus.Ready("CPU")
        } else {
            _status.value = TrackerStatus.Error(
                cpuAttempt.exceptionOrNull()?.localizedMessage ?: "Falha ao carregar MediaPipe",
            )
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
            .setCategoryAllowlist(ObjectCategory.mediaPipeAllowlist)
            .setResultListener { result, _ ->
                isProcessing.set(false)
                handleDetectorResult(result)
            }
            .setErrorListener { error ->
                isProcessing.set(false)
                _status.value = TrackerStatus.Error(error.localizedMessage ?: "Erro no detector")
            }
            .build()

        return ObjectDetector.createFromOptions(context, options)
    }

    private fun handleDetectorResult(result: ObjectDetectorResult) {
        val detections = result.detections().mapNotNull { det ->
            val top = det.categories().firstOrNull() ?: return@mapNotNull null
            if (top.score() < SCORE_THRESHOLD) return@mapNotNull null
            val category = ObjectCategory.fromMediaPipeLabel(top.categoryName())
            FrameDetection2D(
                category = category,
                rawLabel = top.categoryName(),
                confidence = top.score(),
                boundingBox = RectF(det.boundingBox()),
                imageWidth = lastFrameWidth,
                imageHeight = lastFrameHeight,
            )
        }
        onLiveDetections(detections)
    }

    fun analyzeFrame(frame: Frame, minIntervalMs: Long = INFERENCE_INTERVAL_MS) {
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
            val bitmap = yuvToBitmap(cameraImage)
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
        } catch (_: Throwable) {
            isProcessing.set(false)
        } finally {
            runCatching { cameraImage.close() }
        }
    }

    /**
     * Projects a 2D MediaPipe bounding box into real 3D coordinates (meters) using ARCore hitTest
     * on the center AND left/right/top/bottom edges (with pinhole depth fallback from camera intrinsics).
     */
    fun estimateObject3DFromFrame(
        detection: FrameDetection2D,
        frame: Frame,
        activeRoom: String,
    ): ScannedObject3D? {
        return runCatching {
            val imgDims = frame.camera.imageIntrinsics.imageDimensions
            val viewW = imgDims.getOrElse(0) { detection.imageWidth }.coerceAtLeast(1)
            val viewH = imgDims.getOrElse(1) { detection.imageHeight }.coerceAtLeast(1)

            val scaleX = viewW.toFloat() / detection.imageWidth.coerceAtLeast(1)
            val scaleY = viewH.toFloat() / detection.imageHeight.coerceAtLeast(1)

            val box = detection.boundingBox
            val cx = (box.centerX() * scaleX).coerceIn(0f, viewW.toFloat())
            val cy = (box.centerY() * scaleY).coerceIn(0f, viewH.toFloat())
            val left = (box.left * scaleX).coerceIn(0f, viewW.toFloat())
            val right = (box.right * scaleX).coerceIn(0f, viewW.toFloat())
            val top = (box.top * scaleY).coerceIn(0f, viewH.toFloat())
            val bottom = (box.bottom * scaleY).coerceIn(0f, viewH.toFloat())

            val centerPos = hitTestBestPoint(frame, cx, cy) ?: return null
            val camPos = frame.camera.pose.translation
            val depthMeters = sqrt(
                (centerPos[0] - camPos[0]).let { it * it } +
                    (centerPos[1] - camPos[1]).let { it * it } +
                    (centerPos[2] - camPos[2]).let { it * it },
            ).coerceIn(0.6f, 8.0f)

            val focalLength = frame.camera.imageIntrinsics.focalLength
            val fx = focalLength.getOrElse(0) { viewW.toFloat() * 0.8f }.coerceAtLeast(100f)
            val fy = focalLength.getOrElse(1) { viewH.toFloat() * 0.8f }.coerceAtLeast(100f)

            val leftPos = hitTestBestPoint(frame, left, cy)
            val rightPos = hitTestBestPoint(frame, right, cy)
            val topPos = hitTestBestPoint(frame, cx, top)
            val bottomPos = hitTestBestPoint(frame, cx, bottom)

            val rawWidth = if (leftPos != null && rightPos != null) {
                distance3D(leftPos, rightPos)
            } else {
                (abs(right - left) * depthMeters) / fx
            }

            val rawHeight = if (topPos != null && bottomPos != null) {
                distance3D(topPos, bottomPos)
            } else {
                (abs(bottom - top) * depthMeters) / fy
            }

            val cat = detection.category
            val width = roundTo2(rawWidth.coerceIn(cat.minWidth, cat.maxWidth))
            val height = roundTo2(rawHeight.coerceIn(cat.minHeight, cat.maxHeight))
            val depth = roundTo2(
                (cat.defaultDepth * (width / cat.defaultWidth)).coerceIn(cat.defaultDepth * 0.7f, cat.defaultDepth * 1.4f),
            )

            ScannedObject3D(
                id = UUID.randomUUID().toString(),
                category = cat,
                displayName = cat.displayNamePt,
                confidence = detection.confidence,
                x = roundTo2(centerPos[0]),
                y = roundTo2(centerPos[1]),
                z = roundTo2(centerPos[2]),
                rotationYDegrees = 0f,
                widthMeters = width,
                depthMeters = depth,
                heightMeters = height,
                roomName = activeRoom,
                detectionCount = 1,
            )
        }.getOrNull()
    }

    fun release() {
        runCatching { objectDetector?.close() }
        objectDetector = null
        isProcessing.set(false)
    }

    private fun hitTestBestPoint(frame: Frame, screenX: Float, screenY: Float): FloatArray? {
        val hits = runCatching { frame.hitTest(screenX, screenY) }.getOrNull().orEmpty()
        val chosen = hits.firstOrNull { hit ->
            val trackable = hit.trackable
            (trackable is Plane && trackable.isPoseInPolygon(hit.hitPose)) ||
                (trackable is Point && trackable.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL)
        } ?: hits.firstOrNull() ?: return null
        return chosen.hitPose.translation
    }

    private fun distance3D(a: FloatArray, b: FloatArray): Float {
        val dx = a[0] - b[0]
        val dy = a[1] - b[1]
        val dz = a[2] - b[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun yuvToBitmap(image: Image): Bitmap? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val yBuf = image.planes[0].buffer
        val uBuf = image.planes[1].buffer
        val vBuf = image.planes[2].buffer

        val ySize = yBuf.remaining()
        val uSize = uBuf.remaining()
        val vSize = vBuf.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuf.get(nv21, 0, ySize)
        vBuf.get(nv21, ySize, vSize)
        uBuf.get(nv21, ySize + vSize, uSize)

        val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
        val out = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 75, out)
        val bytes = out.toByteArray()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    companion object {
        const val MODEL_ASSET_NAME = "efficientdet_lite0.tflite"
        const val SCORE_THRESHOLD = 0.55f
        const val MAX_RESULTS = 6
        const val INFERENCE_INTERVAL_MS = 320L
        const val SPATIAL_NMS_RADIUS_METERS = 0.85f

        /**
         * 3D Spatial Non-Maximum Suppression (NMS):
         * If an object of the same category already exists within 0.85m in (x, z),
         * fuse via weighted average of coordinates & dimensions and increment detectionCount.
         */
        fun mergeWithSpatialNms(
            existing: List<ScannedObject3D>,
            candidate: ScannedObject3D,
            radiusMeters: Float = SPATIAL_NMS_RADIUS_METERS,
        ): List<ScannedObject3D> {
            val matchIndex = existing.indexOfFirst { item ->
                item.category == candidate.category &&
                    hypot((item.x - candidate.x).toDouble(), (item.z - candidate.z).toDouble()) < radiusMeters
            }
            if (matchIndex < 0) return existing + candidate

            val current = existing[matchIndex]
            val prevW = current.detectionCount.toFloat()
            val newW = 1f
            val totalW = prevW + newW

            val fused = current.copy(
                confidence = ((current.confidence * prevW) + (candidate.confidence * newW)) / totalW,
                x = roundTo2(((current.x * prevW) + (candidate.x * newW)) / totalW),
                y = roundTo2(((current.y * prevW) + (candidate.y * newW)) / totalW),
                z = roundTo2(((current.z * prevW) + (candidate.z * newW)) / totalW),
                widthMeters = roundTo2(((current.widthMeters * prevW) + (candidate.widthMeters * newW)) / totalW),
                depthMeters = roundTo2(((current.depthMeters * prevW) + (candidate.depthMeters * newW)) / totalW),
                heightMeters = roundTo2(((current.heightMeters * prevW) + (candidate.heightMeters * newW)) / totalW),
                detectionCount = current.detectionCount + 1,
            )

            return existing.toMutableList().apply { set(matchIndex, fused) }
        }

        private fun roundTo2(value: Float): Float = (value * 100f).roundToInt() / 100f
    }
}
