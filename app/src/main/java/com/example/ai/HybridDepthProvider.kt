package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.RectF
import android.media.Image
import android.os.SystemClock
import com.example.model.ObjectCategory
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.LiteRtException
import com.google.ai.edge.litert.TensorBuffer
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class DepthSourceMode(val labelPt: String) {
    HYBRID_ARCORE_LITERT("ARCore + IA Híbrido"),
    ARCORE_RAW_DEPTH("ARCore RawDepth"),
    LITERT_MONOCULAR_GPU("LiteRT GPU Depth"),
    LITERT_MONOCULAR_CPU("LiteRT CPU Depth"),
    SEMANTIC_IMU_GROUND("Objetos IA + IMU"),
    MODEL_MISSING("Modelo Depth Ausente"),
    UNAVAILABLE("Profundidade Indisponível"),
}

data class DepthVertex3D(
    val x: Float,
    val y: Float,
    val z: Float,
    val nx: Float,
    val ny: Float,
    val nz: Float,
    val r: Int,
    val g: Int,
    val b: Int,
    val confidence: Float,
    val normU: Float,
    val normV: Float,
    val isForegroundObject: Boolean = false,
    val semanticCategory: ObjectCategory? = null,
)

data class DepthFrame3D(
    val timestampMs: Long,
    val sourceMode: DepthSourceMode,
    val vertices: List<DepthVertex3D>,
    val isMotionBlurred: Boolean,
    val isNearOccluded: Boolean,
    val occlusionMeanDepthMeters: Float,
    val depthStdDevMeters: Float,
    val validPixelRatio: Float,
    val scaleFactor: Float = 1f,
    val shiftOffset: Float = 0f,
    val arAnchorCount: Int = 0,
    val ambientIntensity: Float,
    val ambientColorHex: String?,
    val sceneHintPt: String,
    val camPosX: Float,
    val camPosY: Float,
    val camPosZ: Float,
    val fxNorm: Float,
    val fyNorm: Float,
    val cxNorm: Float,
    val cyNorm: Float,
    val invPoseMatrix: FloatArray? = null,
)

/**
 * Dual-Engine Hybrid Depth Orchestrator:
 *
 * 1. Layer 1 — Spatial Tracking (ARCore):
 *    Reads exact 6DoF camera `Pose`, metric `PointCloud`, and `RawDepthImage` (+ >=50% confidence).
 * 2. Layer 2 — Dense Monocular AI (LiteRT / Depth-Anything-V2 .tflite on GPU/CPU):
 *    Produces a hole-free dense relative inverse-depth map covering blank walls, furniture & corners.
 * 3. Metric Calibration (Least-Squares Scale & Shift Alignment):
 *    Projects real ARCore 3D metric points onto screen `(u, v)` and fits `1 / Z_real ≈ scale * disp_ai + shift`
 *    via ordinary least squares, converting the dense AI map to true metric scale.
 * 4. Universal Fallback:
 *    When ARCore is unavailable on a device, automatically uses EMA-stabilized AI depth + 6DoF IMU pose.
 */
class HybridDepthProvider(context: Context? = null) : AutoCloseable {

    private data class MetricAnchorSample(
        val normU: Float,
        val normV: Float,
        val depthMeters: Float,
        val weight: Float,
    )

    private val appContext = context?.applicationContext
    private val liteRtEstimator: LiteRtMonocularDepthEstimator? =
        appContext?.let { LiteRtMonocularDepthEstimator(it) }

    // Temporal EMA on normalized disparity [0..1] to eliminate frame-to-frame flickering
    private var prevEmaDisparity: FloatArray? = null
    private var prevEmaWidth: Int = 0
    private var prevEmaHeight: Int = 0

    // Temporally smoothed Least-Squares metric alignment (1 / Z = scale * normDisp + shift)
    private var calibratedScale: Float = 0f
    private var calibratedShift: Float = 0f
    private var lastCalibrationMs: Long = 0L

    // Latest calibrated depth grid snapshot for object bounding-box metric depth queries
    private val depthSnapshotLock = Any()
    private var lastDepthGrid: FloatArray? = null
    private var lastGridCols: Int = 0
    private var lastGridRows: Int = 0
    private var lastGridTimestampMs: Long = 0L

    private data class SemanticMaskBox(
        val rectNorm: RectF,
        val category: ObjectCategory,
    )

    fun initializeMonocularModelAsync(onStatus: ((DepthSourceMode) -> Unit)? = null) {
        val est = liteRtEstimator ?: run {
            onStatus?.invoke(DepthSourceMode.UNAVAILABLE)
            return
        }
        est.initializeAsync { mode ->
            onStatus?.invoke(mode)
        }
    }

    fun currentMonocularMode(): DepthSourceMode =
        liteRtEstimator?.currentMode() ?: DepthSourceMode.UNAVAILABLE

    /**
     * Returns the median calibrated depth (meters) inside a normalized [0..1] screen bounding box,
     * allowing MediaPipe 2D object detections to obtain real metric distances from ARCore/LiteRT depth.
     */
    fun sampleBoxMedianDepthMeters(normBox: RectF, maxAgeMs: Long = 1200L): Float? {
        val now = SystemClock.uptimeMillis()
        val grid: FloatArray
        val cols: Int
        val rows: Int
        synchronized(depthSnapshotLock) {
            val g = lastDepthGrid ?: return null
            if (now - lastGridTimestampMs > maxAgeMs || lastGridCols <= 0 || lastGridRows <= 0) return null
            grid = g
            cols = lastGridCols
            rows = lastGridRows
        }
        val x0 = ((normBox.left + normBox.width() * 0.15f) * cols).toInt().coerceIn(0, cols - 1)
        val x1 = ((normBox.right - normBox.width() * 0.15f) * cols).toInt().coerceIn(x0, cols - 1)
        val y0 = ((normBox.top + normBox.height() * 0.15f) * rows).toInt().coerceIn(0, rows - 1)
        val y1 = ((normBox.bottom - normBox.height() * 0.15f) * rows).toInt().coerceIn(y0, rows - 1)
        val samples = ArrayList<Float>((x1 - x0 + 1) * (y1 - y0 + 1))
        for (gy in y0..y1) {
            for (gx in x0..x1) {
                val d = grid[gy * cols + gx]
                if (d in MIN_DEPTH_METERS..MAX_DEPTH_METERS) samples.add(d)
            }
        }
        if (samples.size < 3) return null
        samples.sort()
        return samples[samples.size / 2]
    }

    private fun storeDepthSnapshot(grid: FloatArray, cols: Int, rows: Int, nowMs: Long) {
        synchronized(depthSnapshotLock) {
            lastDepthGrid = grid.copyOf()
            lastGridCols = cols
            lastGridRows = rows
            lastGridTimestampMs = nowMs
        }
    }

    fun reset() {
        prevEmaDisparity = null
        prevEmaWidth = 0
        prevEmaHeight = 0
        calibratedScale = 0f
        calibratedShift = 0f
        lastCalibrationMs = 0L
        synchronized(depthSnapshotLock) {
            lastDepthGrid = null
            lastGridCols = 0
            lastGridRows = 0
            lastGridTimestampMs = 0L
        }
    }

    override fun close() {
        reset()
        liteRtEstimator?.close()
    }

    /**
     * Hybrid Dual-Engine Pass (ARCore 6DoF + Metric Anchors + LiteRT Dense AI + Scale/Shift Fit).
     */
    fun processArCoreHybridFrame(
        frame: Frame,
        cameraBitmap: Bitmap?,
        angularVelocityRadPerSec: Float,
        activeDetections: List<FrameDetection2D> = emptyList(),
        nowMs: Long = SystemClock.uptimeMillis(),
    ): DepthFrame3D {
        val pose = frame.camera.pose
        val camX = pose.tx()
        val camY = pose.ty()
        val camZ = pose.tz()

        val ambient = SurfaceTextureExtractor.readAmbientLight(frame)
        val ambientIntensity = ambient?.intensity ?: 1.0f
        val ambientHex = ambient?.colorHex

        val intrinsics = frame.camera.imageIntrinsics
        val dims = intrinsics.imageDimensions
        val imgW = dims.getOrElse(0) { 640 }.coerceAtLeast(1)
        val imgH = dims.getOrElse(1) { 480 }.coerceAtLeast(1)
        val fxNorm = intrinsics.focalLength[0] / imgW
        val fyNorm = intrinsics.focalLength[1] / imgH
        val cxNorm = intrinsics.principalPoint[0] / imgW
        val cyNorm = intrinsics.principalPoint[1] / imgH

        val invPose = FloatArray(16)
        pose.inverse().toMatrix(invPose, 0)
        val poseMatrix = FloatArray(16)
        pose.toMatrix(poseMatrix, 0)

        if (frame.camera.trackingState != TrackingState.TRACKING) {
            return emptyDepthFrame(
                nowMs, DepthSourceMode.ARCORE_RAW_DEPTH,
                ambientIntensity, ambientHex, "Rastreando ambiente 6DoF...",
                camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
            )
        }

        if (angularVelocityRadPerSec > MAX_ANGULAR_VELOCITY_RAD_S) {
            return DepthFrame3D(
                timestampMs = nowMs,
                sourceMode = DepthSourceMode.HYBRID_ARCORE_LITERT,
                vertices = emptyList(),
                isMotionBlurred = true,
                isNearOccluded = false,
                occlusionMeanDepthMeters = 0f,
                depthStdDevMeters = 0f,
                validPixelRatio = 0f,
                ambientIntensity = ambientIntensity,
                ambientColorHex = ambientHex,
                sceneHintPt = "Movimento brusco — mova mais devagar",
                camPosX = camX, camPosY = camY, camPosZ = camZ,
                fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
                invPoseMatrix = invPose,
            )
        }

        // 1. Collect real metric anchors from ARCore RawDepth (>= 50% conf) + ARCore PointCloud (>= 0.55f conf)
        val metricAnchors = ArrayList<MetricAnchorSample>(256)
        val rawDepthGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
        val rawConfGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
        var rawNearCount = 0
        var rawTotalValid = 0

        var depthImg: Image? = null
        var confImg: Image? = null
        try {
            depthImg = runCatching { frame.acquireRawDepthImage16Bits() }.getOrNull()
            confImg = runCatching { frame.acquireRawDepthConfidenceImage() }.getOrNull()
            if (depthImg != null && confImg != null && depthImg.width > 2 && depthImg.height > 2) {
                val dw = depthImg.width
                val dh = depthImg.height
                val cw = confImg.width.coerceAtLeast(1)
                val ch = confImg.height.coerceAtLeast(1)
                val dPlane = depthImg.planes[0]
                val dBuf = dPlane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val cPlane = confImg.planes[0]
                val cBuf = cPlane.buffer.duplicate()

                for (gy in 0 until TARGET_GRID_DIM) {
                    val normV = (gy + 0.5f) / TARGET_GRID_DIM
                    val dy = (normV * dh).toInt().coerceIn(0, dh - 1)
                    val cyIdx = (normV * ch).toInt().coerceIn(0, ch - 1)
                    for (gx in 0 until TARGET_GRID_DIM) {
                        val normU = (gx + 0.5f) / TARGET_GRID_DIM
                        val dx = (normU * dw).toInt().coerceIn(0, dw - 1)
                        val cxIdx = (normU * cw).toInt().coerceIn(0, cw - 1)

                        val cPos = cyIdx * cPlane.rowStride + cxIdx * cPlane.pixelStride
                        val confByte = if (cPos < cBuf.limit()) (cBuf.get(cPos).toInt() and 0xFF) else 0
                        if (confByte < MIN_CONFIDENCE_BYTE) continue

                        val dPos = dy * dPlane.rowStride + dx * dPlane.pixelStride
                        if (dPos + 1 >= dBuf.limit()) continue
                        val rawMm = dBuf.getShort(dPos).toInt() and 0xFFFF
                        if (rawMm <= 50) continue
                        val meters = rawMm / 1000f
                        rawTotalValid++
                        if (meters < OCCLUSION_THRESHOLD_METERS) {
                            rawNearCount++
                            continue
                        }
                        if (meters > MAX_DEPTH_METERS) continue

                        val gIdx = gy * TARGET_GRID_DIM + gx
                        val confF = confByte / 255f
                        rawDepthGrid[gIdx] = meters
                        rawConfGrid[gIdx] = confF
                        metricAnchors.add(MetricAnchorSample(normU, normV, meters, confF))
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { depthImg?.close() }
            runCatching { confImg?.close() }
        }

        // Check RawDepth immediate lens obstruction (>50% of frame closer than 0.25m)
        if (rawTotalValid >= 20 && rawNearCount.toFloat() / rawTotalValid > 0.52f) {
            return occludedDepthFrame(
                nowMs, DepthSourceMode.ARCORE_RAW_DEPTH, 0.18f, 0.02f,
                ambientIntensity, ambientHex, camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
            )
        }

        // Augment anchors with ARCore sparse PointCloud projected onto image plane
        runCatching {
            frame.acquirePointCloud().use { cloud ->
                val buf = cloud.points
                val totalPts = buf.remaining() / 4
                val stride = max(1, totalPts / 180)
                var i = 0
                while (i < totalPts) {
                    val wx = buf.get(i * 4)
                    val wy = buf.get(i * 4 + 1)
                    val wz = buf.get(i * 4 + 2)
                    val conf = buf.get(i * 4 + 3)
                    i += stride
                    if (conf < 0.55f) continue

                    val xc = invPose[0] * wx + invPose[4] * wy + invPose[8] * wz + invPose[12]
                    val yc = invPose[1] * wx + invPose[5] * wy + invPose[9] * wz + invPose[13]
                    val zc = invPose[2] * wx + invPose[6] * wy + invPose[10] * wz + invPose[14]
                    val depth = -zc
                    if (depth !in MIN_DEPTH_METERS..MAX_DEPTH_METERS) continue
                    val u = cxNorm + (xc / depth) * fxNorm
                    val v = cyNorm - (yc / depth) * fyNorm
                    if (u in 0.02f..0.98f && v in 0.02f..0.98f) {
                        metricAnchors.add(MetricAnchorSample(u, v, depth, conf.coerceIn(0.5f, 0.9f)))
                    }
                }
            }
        }

        // 2. Run Layer 2: LiteRT Depth Anything V2 in parallel when bitmap & model are ready
        val estResult = if (cameraBitmap != null) liteRtEstimator?.estimateDepth(cameraBitmap) else null
        if (estResult != null && estResult.success && cameraBitmap != null) {
            val dispResult = normalizeAndSmoothDisparity(estResult.rawValues, estResult.width, estResult.height)
            val outW = estResult.width
            val outH = estResult.height

            // 3. Solve Least-Squares Scale & Shift calibration: 1 / Z_arcore ≈ scale * disp + shift
            val fitted = solveLeastSquaresScaleShift(metricAnchors, dispResult, outW, outH)
            if (fitted != null) {
                val (s, t) = fitted
                if (calibratedScale > 0f && nowMs - lastCalibrationMs < 4000L) {
                    calibratedScale = 0.55f * s + 0.45f * calibratedScale
                    calibratedShift = 0.55f * t + 0.45f * calibratedShift
                } else {
                    calibratedScale = s
                    calibratedShift = t
                }
                lastCalibrationMs = nowMs
            }

            val hasMetricCalibration = calibratedScale > 0.02f && (nowMs - lastCalibrationMs) <= 4500L
            val activeScale = if (hasMetricCalibration) calibratedScale else 1.75f
            val activeShift = if (hasMetricCalibration) calibratedShift else 0.19f

            val depthGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
            val confGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
            var nearCount = 0

            for (gy in 0 until TARGET_GRID_DIM) {
                val normV = (gy + 0.5f) / TARGET_GRID_DIM
                val py = (normV * outH).toInt().coerceIn(0, outH - 1)
                for (gx in 0 until TARGET_GRID_DIM) {
                    val normU = (gx + 0.5f) / TARGET_GRID_DIM
                    val px = (normU * outW).toInt().coerceIn(0, outW - 1)
                    val disp = dispResult[py * outW + px]
                    val denom = (activeScale * disp + activeShift).coerceAtLeast(0.14f)
                    val aiMeters = (1f / denom).coerceIn(MIN_DEPTH_METERS, MAX_DEPTH_METERS)

                    val idx = gy * TARGET_GRID_DIM + gx
                    val rawD = rawDepthGrid[idx]
                    val rawC = rawConfGrid[idx]
                    val finalD = if (rawD > 0f && rawC >= 0.50f) {
                        // Anchor directly to ARCore RawDepth while preserving AI smooth continuity
                        (0.65f * rawD + 0.35f * aiMeters).coerceIn(MIN_DEPTH_METERS, MAX_DEPTH_METERS)
                    } else {
                        aiMeters
                    }
                    depthGrid[idx] = finalD
                    confGrid[idx] = if (rawD > 0f) {
                        max(0.86f, rawC)
                    } else if (hasMetricCalibration) {
                        (0.84f - (finalD / MAX_DEPTH_METERS) * 0.25f).coerceIn(0.55f, 0.84f)
                    } else {
                        0.60f
                    }
                    if (finalD < OCCLUSION_THRESHOLD_METERS) nearCount++
                }
            }

            if (nearCount.toFloat() / (TARGET_GRID_DIM * TARGET_GRID_DIM) > 0.52f) {
                return occludedDepthFrame(
                    nowMs, DepthSourceMode.HYBRID_ARCORE_LITERT, 0.20f, 0.02f,
                    ambientIntensity, ambientHex, camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
                )
            }

            storeDepthSnapshot(depthGrid, TARGET_GRID_DIM, TARGET_GRID_DIM, nowMs)
            val semanticMasks = toSemanticMasks(activeDetections)
            val vertices = backProjectGridToWorld(
                depthGrid = depthGrid,
                confGrid = confGrid,
                gridCols = TARGET_GRID_DIM,
                gridRows = TARGET_GRID_DIM,
                fxNorm = fxNorm,
                fyNorm = fyNorm,
                cxNorm = cxNorm,
                cyNorm = cyNorm,
                poseMatrix = poseMatrix,
                rgbBitmap = cameraBitmap,
                semanticMasks = semanticMasks,
            )

            val modeLabel = if (hasMetricCalibration) DepthSourceMode.HYBRID_ARCORE_LITERT else DepthSourceMode.ARCORE_RAW_DEPTH
            val meanD = depthGrid.average().toFloat()
            return DepthFrame3D(
                timestampMs = nowMs,
                sourceMode = modeLabel,
                vertices = vertices,
                isMotionBlurred = false,
                isNearOccluded = false,
                occlusionMeanDepthMeters = meanD,
                depthStdDevMeters = computeCenterStd(depthGrid, TARGET_GRID_DIM, TARGET_GRID_DIM, meanD),
                validPixelRatio = 1f,
                scaleFactor = activeScale,
                shiftOffset = activeShift,
                arAnchorCount = metricAnchors.size,
                ambientIntensity = ambientIntensity,
                ambientColorHex = ambientHex,
                sceneHintPt = String.format(
                    Locale.US,
                    "%s · %d pts · %d âncoras AR",
                    modeLabel.labelPt,
                    vertices.size,
                    metricAnchors.size,
                ),
                camPosX = camX, camPosY = camY, camPosZ = camZ,
                fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
                invPoseMatrix = invPose,
            )
        }

        // 4. ARCore-only metric fallback when LiteRT .tflite is absent on device
        if (metricAnchors.isEmpty()) {
            return emptyDepthFrame(
                nowMs, DepthSourceMode.ARCORE_RAW_DEPTH,
                ambientIntensity, ambientHex, "Aguardando pontos ARCore / RawDepth...",
                camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
            )
        }

        val fallbackCamImg = runCatching { frame.acquireCameraImage() }.getOrNull()
        return try {
            val yuvSampler = fallbackCamImg?.takeIf { it.format == ImageFormat.YUV_420_888 }?.let { YuvPixelSampler(it) }
            val hasRawGrid = rawTotalValid >= 16
            if (hasRawGrid) {
                storeDepthSnapshot(rawDepthGrid, TARGET_GRID_DIM, TARGET_GRID_DIM, nowMs)
                val semanticMasks = toSemanticMasks(activeDetections)
                val vertices = backProjectGridToWorld(
                    depthGrid = rawDepthGrid,
                    confGrid = rawConfGrid,
                    gridCols = TARGET_GRID_DIM,
                    gridRows = TARGET_GRID_DIM,
                    fxNorm = fxNorm,
                    fyNorm = fyNorm,
                    cxNorm = cxNorm,
                    cyNorm = cyNorm,
                    poseMatrix = poseMatrix,
                    rgbBitmap = cameraBitmap,
                    yuvSampler = yuvSampler,
                    semanticMasks = semanticMasks,
                )
                DepthFrame3D(
                    timestampMs = nowMs,
                    sourceMode = DepthSourceMode.ARCORE_RAW_DEPTH,
                    vertices = vertices,
                    isMotionBlurred = false,
                    isNearOccluded = false,
                    occlusionMeanDepthMeters = 1.5f,
                    depthStdDevMeters = 0.25f,
                    validPixelRatio = rawTotalValid.toFloat() / (TARGET_GRID_DIM * TARGET_GRID_DIM),
                    arAnchorCount = metricAnchors.size,
                    ambientIntensity = ambientIntensity,
                    ambientColorHex = ambientHex,
                    sceneHintPt = String.format(Locale.US, "ARCore RawDepth · %d pts", vertices.size),
                    camPosX = camX, camPosY = camY, camPosZ = camZ,
                    fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
                    invPoseMatrix = invPose,
                )
            } else {
                // Sparse ARCore PointCloud back-projected directly with camera-facing normals
                val verts = metricAnchors.map { a ->
                    val xc = ((a.normU - cxNorm) * a.depthMeters) / fxNorm
                    val yc = -((a.normV - cyNorm) * a.depthMeters) / fyNorm
                    val zc = -a.depthMeters
                    val wx = poseMatrix[0] * xc + poseMatrix[4] * yc + poseMatrix[8] * zc + poseMatrix[12]
                    val wy = poseMatrix[1] * xc + poseMatrix[5] * yc + poseMatrix[9] * zc + poseMatrix[13]
                    val wz = poseMatrix[2] * xc + poseMatrix[6] * yc + poseMatrix[10] * zc + poseMatrix[14]
                    val rgb = sampleColorAt(cameraBitmap, yuvSampler, a.normU, a.normV)
                    DepthVertex3D(
                        x = wx, y = wy, z = wz,
                        nx = poseMatrix[8], ny = poseMatrix[9], nz = poseMatrix[10],
                        r = rgb[0], g = rgb[1], b = rgb[2],
                        confidence = a.weight,
                        normU = a.normU, normV = a.normV,
                    )
                }
                DepthFrame3D(
                    timestampMs = nowMs,
                    sourceMode = DepthSourceMode.ARCORE_RAW_DEPTH,
                    vertices = verts,
                    isMotionBlurred = false,
                    isNearOccluded = false,
                    occlusionMeanDepthMeters = 1.5f,
                    depthStdDevMeters = 0.25f,
                    validPixelRatio = 0.25f,
                    arAnchorCount = verts.size,
                    ambientIntensity = ambientIntensity,
                    ambientColorHex = ambientHex,
                    sceneHintPt = String.format(Locale.US, "ARCore PointCloud · %d pts", verts.size),
                    camPosX = camX, camPosY = camY, camPosZ = camZ,
                    fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
                    invPoseMatrix = invPose,
                )
            }
        } finally {
            runCatching { fallbackCamImg?.close() }
        }
    }

    /**
     * Universal Fallback Mode (Devices without ARCore):
     * Uses Depth-Anything-V2 (LiteRT GPU/CPU) + Min-Max + EMA (0.7/0.3) + 6DoF IMU pose.
     */
    fun processUniversalMonocularFrame(
        bitmap: Bitmap,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        rollDegrees: Float,
        angularVelocityRadPerSec: Float,
        zoomRatio: Float,
        ambientIntensity: Float,
        activeDetections: List<FrameDetection2D> = emptyList(),
        nowMs: Long = SystemClock.uptimeMillis(),
    ): DepthFrame3D {
        val fovH = Object3DTracker.horizontalFovDegrees(zoomRatio)
        val fovV = Object3DTracker.verticalFovDegrees(zoomRatio)
        val fxNorm = (0.5f / tan(Math.toRadians((fovH * 0.5).coerceIn(10.0, 75.0)))).toFloat()
        val fyNorm = (0.5f / tan(Math.toRadians((fovV * 0.5).coerceIn(10.0, 75.0)))).toFloat()
        val cxNorm = 0.5f
        val cyNorm = 0.5f

        val poseMatrix = buildCameraToWorldMatrix(
            camX = camX, camY = camY, camZ = camZ,
            yawDegrees = yawDegrees, pitchDegrees = pitchDegrees, rollDegrees = rollDegrees,
        )
        val invPose = invertRigidMatrix(poseMatrix)

        if (angularVelocityRadPerSec > MAX_ANGULAR_VELOCITY_RAD_S) {
            return DepthFrame3D(
                timestampMs = nowMs,
                sourceMode = currentMonocularMode(),
                vertices = emptyList(),
                isMotionBlurred = true,
                isNearOccluded = false,
                occlusionMeanDepthMeters = 0f,
                depthStdDevMeters = 0f,
                validPixelRatio = 0f,
                ambientIntensity = ambientIntensity,
                ambientColorHex = null,
                sceneHintPt = "Movimento brusco — estabilize o aparelho",
                camPosX = camX, camPosY = camY, camPosZ = camZ,
                fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
                invPoseMatrix = invPose,
            )
        }

        val semanticMasks = toSemanticMasks(activeDetections)
        val estResult = liteRtEstimator?.estimateDepth(bitmap)
        if (estResult == null || !estResult.success) {
            // Metric fallback when Depth Anything V2 .tflite is not bundled:
            // Back-projects real ground-plane rays (IMU pitch + camera height) + confirmed MediaPipe 3D objects.
            return buildSemanticImuGroundFallbackFrame(
                bitmap = bitmap,
                activeDetections = activeDetections,
                semanticMasks = semanticMasks,
                camX = camX,
                camY = camY,
                camZ = camZ,
                pitchDegrees = pitchDegrees,
                fxNorm = fxNorm,
                fyNorm = fyNorm,
                cxNorm = cxNorm,
                cyNorm = cyNorm,
                fovV = fovV,
                poseMatrix = poseMatrix,
                invPose = invPose,
                ambientIntensity = ambientIntensity,
                nowMs = nowMs,
            )
        }

        val normDisp = normalizeAndSmoothDisparity(estResult.rawValues, estResult.width, estResult.height)
        val outW = estResult.width
        val outH = estResult.height

        val depthGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
        val confGrid = FloatArray(TARGET_GRID_DIM * TARGET_GRID_DIM)
        var nearCount = 0
        var sum = 0f

        for (gy in 0 until TARGET_GRID_DIM) {
            val py = (((gy + 0.5f) / TARGET_GRID_DIM) * outH).toInt().coerceIn(0, outH - 1)
            for (gx in 0 until TARGET_GRID_DIM) {
                val px = (((gx + 0.5f) / TARGET_GRID_DIM) * outW).toInt().coerceIn(0, outW - 1)
                val disp = normDisp[py * outW + px]
                // Universal normalized depth mapping (higher disparity = closer)
                val d = (0.35f + (1f - disp) * 4.75f).coerceIn(MIN_DEPTH_METERS, MAX_DEPTH_METERS)
                val idx = gy * TARGET_GRID_DIM + gx
                depthGrid[idx] = d
                confGrid[idx] = (0.86f - (d / MAX_DEPTH_METERS) * 0.34f).coerceIn(0.50f, 0.86f)
                sum += d
                if (d < OCCLUSION_THRESHOLD_METERS) nearCount++
            }
        }

        val meanD = sum / (TARGET_GRID_DIM * TARGET_GRID_DIM)
        val stdD = computeCenterStd(depthGrid, TARGET_GRID_DIM, TARGET_GRID_DIM, meanD)
        if (nearCount.toFloat() / (TARGET_GRID_DIM * TARGET_GRID_DIM) > 0.52f ||
            (meanD < OCCLUSION_THRESHOLD_METERS && stdD < NEAR_OCCLUSION_STD_METERS)
        ) {
            return occludedDepthFrame(
                nowMs, estResult.mode, meanD, stdD,
                ambientIntensity, null, camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
            )
        }

        storeDepthSnapshot(depthGrid, TARGET_GRID_DIM, TARGET_GRID_DIM, nowMs)
        val vertices = backProjectGridToWorld(
            depthGrid = depthGrid,
            confGrid = confGrid,
            gridCols = TARGET_GRID_DIM,
            gridRows = TARGET_GRID_DIM,
            fxNorm = fxNorm,
            fyNorm = fyNorm,
            cxNorm = cxNorm,
            cyNorm = cyNorm,
            poseMatrix = poseMatrix,
            rgbBitmap = bitmap,
            semanticMasks = semanticMasks,
        )

        return DepthFrame3D(
            timestampMs = nowMs,
            sourceMode = estResult.mode,
            vertices = vertices,
            isMotionBlurred = false,
            isNearOccluded = false,
            occlusionMeanDepthMeters = meanD,
            depthStdDevMeters = stdD,
            validPixelRatio = 1f,
            ambientIntensity = ambientIntensity,
            ambientColorHex = null,
            sceneHintPt = String.format(Locale.US, "%s · %d pts · %.1fm", estResult.mode.labelPt, vertices.size, meanD),
            camPosX = camX, camPosY = camY, camPosZ = camZ,
            fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
            invPoseMatrix = invPose,
        )
    }

    /**
     * Sensor-grounded fallback when Depth Anything V2 `.tflite` is not bundled on a non-ARCore phone:
     * 1. Casts camera rays onto the ground plane (`y = 0`) using real IMU pitch + camera height.
     * 2. Back-projects confirmed MediaPipe 2D object detections using calibrated pinhole height -> meters.
     * Zero Sobel edge hallucinations or fake walls.
     */
    private fun buildSemanticImuGroundFallbackFrame(
        bitmap: Bitmap,
        activeDetections: List<FrameDetection2D>,
        semanticMasks: List<SemanticMaskBox>,
        camX: Float,
        camY: Float,
        camZ: Float,
        pitchDegrees: Float,
        fxNorm: Float,
        fyNorm: Float,
        cxNorm: Float,
        cyNorm: Float,
        fovV: Float,
        poseMatrix: FloatArray,
        invPose: FloatArray,
        ambientIntensity: Float,
        nowMs: Long,
    ): DepthFrame3D {
        val cols = 28
        val rows = 28
        val depthGrid = FloatArray(cols * rows)
        val confGrid = FloatArray(cols * rows)
        val tanHalfV = tan(Math.toRadians((fovV * 0.5).coerceIn(10.0, 75.0))).toFloat()
        val camHeight = camY.coerceIn(0.85f, 1.85f)

        val detEstimates = activeDetections.mapNotNull { det ->
            if (det.category == ObjectCategory.UNKNOWN || det.confidence < 0.45f) return@mapNotNull null
            val iw = det.imageWidth.coerceAtLeast(1).toFloat()
            val ih = det.imageHeight.coerceAtLeast(1).toFloat()
            val boxNorm = RectF(
                (det.boundingBox.left / iw).coerceIn(0f, 1f),
                (det.boundingBox.top / ih).coerceIn(0f, 1f),
                (det.boundingBox.right / iw).coerceIn(0f, 1f),
                (det.boundingBox.bottom / ih).coerceIn(0f, 1f),
            )
            val boxH = boxNorm.height().coerceIn(0.08f, 0.92f)
            val estDist = (det.category.defaultHeight / (2f * boxH * tanHalfV)).coerceIn(0.65f, 5.20f)
            Triple(boxNorm, det.category, estDist to det.confidence)
        }

        var validCount = 0
        var sumD = 0f
        for (gy in 0 until rows) {
            val normV = (gy + 0.5f) / rows
            val rayPitchDeg = pitchDegrees + (0.5f - normV) * fovV
            for (gx in 0 until cols) {
                val normU = (gx + 0.5f) / cols
                val idx = gy * cols + gx

                val objMatch = detEstimates.firstOrNull { (rect, _, _) -> rect.contains(normU, normV) }
                if (objMatch != null) {
                    val d = objMatch.third.first
                    depthGrid[idx] = d
                    confGrid[idx] = (0.56f + objMatch.third.second * 0.28f).coerceIn(0.55f, 0.86f)
                    validCount++
                    sumD += d
                } else if (rayPitchDeg <= -6.0f && normV >= 0.42f) {
                    val downRad = Math.toRadians((-rayPitchDeg).toDouble()).coerceIn(0.10, 1.38)
                    val d = (camHeight / sin(downRad)).toFloat()
                    if (d in 0.45f..4.60f) {
                        depthGrid[idx] = d
                        confGrid[idx] = (0.76f - (d / 4.6f) * 0.24f).coerceIn(0.48f, 0.76f)
                        validCount++
                        sumD += d
                    }
                }
            }
        }

        if (validCount < 6) {
            return emptyDepthFrame(
                nowMs,
                DepthSourceMode.SEMANTIC_IMU_GROUND,
                ambientIntensity,
                null,
                "Incline levemente p/ piso ou aponte p/ objetos (depth .tflite opcional)",
                camX, camY, camZ, fxNorm, fyNorm, cxNorm, cyNorm, invPose,
            )
        }

        storeDepthSnapshot(depthGrid, cols, rows, nowMs)
        val vertices = backProjectGridToWorld(
            depthGrid = depthGrid,
            confGrid = confGrid,
            gridCols = cols,
            gridRows = rows,
            fxNorm = fxNorm,
            fyNorm = fyNorm,
            cxNorm = cxNorm,
            cyNorm = cyNorm,
            poseMatrix = poseMatrix,
            rgbBitmap = bitmap,
            semanticMasks = semanticMasks,
        )

        val meanD = (sumD / validCount).coerceIn(MIN_DEPTH_METERS, MAX_DEPTH_METERS)
        return DepthFrame3D(
            timestampMs = nowMs,
            sourceMode = DepthSourceMode.SEMANTIC_IMU_GROUND,
            vertices = vertices,
            isMotionBlurred = false,
            isNearOccluded = false,
            occlusionMeanDepthMeters = meanD,
            depthStdDevMeters = 0.30f,
            validPixelRatio = validCount.toFloat() / (cols * rows),
            ambientIntensity = ambientIntensity,
            ambientColorHex = null,
            sceneHintPt = String.format(Locale.US, "Objetos IA + Piso IMU · %d pts", vertices.size),
            camPosX = camX, camPosY = camY, camPosZ = camZ,
            fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
            invPoseMatrix = invPose,
        )
    }

    private fun toSemanticMasks(detections: List<FrameDetection2D>): List<SemanticMaskBox> {
        if (detections.isEmpty()) return emptyList()
        return detections.mapNotNull { det ->
            if (det.category == ObjectCategory.UNKNOWN ||
                det.category == ObjectCategory.DOOR ||
                det.category == ObjectCategory.WINDOW ||
                det.confidence < 0.45f
            ) {
                return@mapNotNull null
            }
            val iw = det.imageWidth.coerceAtLeast(1).toFloat()
            val ih = det.imageHeight.coerceAtLeast(1).toFloat()
            val rawLeft = (det.boundingBox.left / iw).coerceIn(0f, 1f)
            val rawTop = (det.boundingBox.top / ih).coerceIn(0f, 1f)
            val rawRight = (det.boundingBox.right / iw).coerceIn(0f, 1f)
            val rawBottom = (det.boundingBox.bottom / ih).coerceIn(0f, 1f)
            val padX = (rawRight - rawLeft) * 0.08f
            val padY = (rawBottom - rawTop) * 0.08f
            val rect = RectF(rawLeft + padX, rawTop + padY, rawRight - padX, rawBottom - padY)
            if (rect.width() <= 0.02f || rect.height() <= 0.02f) null else SemanticMaskBox(rect, det.category)
        }
    }

    /**
     * Min-Max per-frame normalization + Temporal EMA (0.7 * current + 0.3 * previous)
     * on relative inverse depth [0..1] to eliminate flickering.
     */
    private fun normalizeAndSmoothDisparity(raw: FloatArray, width: Int, height: Int): FloatArray {
        var minV = Float.MAX_VALUE
        var maxV = -Float.MAX_VALUE
        for (v in raw) {
            if (v.isFinite()) {
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
        }
        val span = (maxV - minV).coerceAtLeast(1e-5f)
        val curr = FloatArray(raw.size) { i ->
            val v = raw[i]
            if (v.isFinite()) ((v - minV) / span).coerceIn(0f, 1f) else 0.1f
        }
        val prev = prevEmaDisparity
        val smoothed = if (prev != null && prevEmaWidth == width && prevEmaHeight == height && prev.size == curr.size) {
            FloatArray(curr.size) { i -> EMA_CURRENT_WEIGHT * curr[i] + EMA_PREV_WEIGHT * prev[i] }
        } else {
            curr
        }
        prevEmaDisparity = smoothed.copyOf()
        prevEmaWidth = width
        prevEmaHeight = height
        return smoothed
    }

    /**
     * Weighted Ordinary Least Squares (Mínimos Quadrados) solving:
     *   1 / Z_arcore ≈ scale * disp_ai + shift
     * converting Depth Anything V2 relative inverse depth into real metric distances.
     */
    private fun solveLeastSquaresScaleShift(
        anchors: List<MetricAnchorSample>,
        dispMap: FloatArray,
        w: Int,
        h: Int,
    ): Pair<Float, Float>? {
        if (anchors.size < MIN_CALIBRATION_ANCHORS || dispMap.isEmpty()) return null

        var wSum = 0.0
        var sumX = 0.0
        var sumY = 0.0
        val samples = ArrayList<Triple<Double, Double, Double>>(anchors.size)

        for (a in anchors) {
            if (a.depthMeters <= OCCLUSION_THRESHOLD_METERS || a.depthMeters > MAX_DEPTH_METERS) continue
            val px = (a.normU * w).toInt().coerceIn(0, w - 1)
            val py = (a.normV * h).toInt().coerceIn(0, h - 1)
            val x = dispMap[py * w + px].toDouble()
            val y = 1.0 / a.depthMeters.toDouble()
            val wt = a.weight.toDouble()
            samples.add(Triple(x, y, wt))
            sumX += x * wt
            sumY += y * wt
            wSum += wt
        }
        if (samples.size < MIN_CALIBRATION_ANCHORS || wSum <= 1e-4) return null

        val meanX = sumX / wSum
        val meanY = sumY / wSum

        var sxx = 0.0
        var sxy = 0.0
        for ((x, y, wt) in samples) {
            val dx = x - meanX
            val dy = y - meanY
            sxx += wt * dx * dx
            sxy += wt * dx * dy
        }
        if (sxx < 1e-4) return null

        val scale = (sxy / sxx).toFloat()
        val shift = (meanY - scale * meanX).toFloat()
        if (!scale.isFinite() || !shift.isFinite() || scale <= 0.04f) return null

        // Verify fit residual across anchors
        var inlierCount = 0
        for ((x, y, _) in samples) {
            val predInvZ = scale * x + shift
            if (predInvZ <= 0.08) continue
            val predZ = 1.0 / predInvZ
            val trueZ = 1.0 / y
            if (abs(predZ - trueZ) / trueZ.coerceAtLeast(0.3) <= 0.45) {
                inlierCount++
            }
        }
        if (inlierCount < samples.size / 2) return null

        return scale.coerceIn(0.15f, 8.0f) to shift.coerceIn(-0.40f, 2.5f)
    }

    private fun backProjectGridToWorld(
        depthGrid: FloatArray,
        confGrid: FloatArray,
        gridCols: Int,
        gridRows: Int,
        fxNorm: Float,
        fyNorm: Float,
        cxNorm: Float,
        cyNorm: Float,
        poseMatrix: FloatArray,
        rgbBitmap: Bitmap?,
        yuvSampler: YuvPixelSampler? = null,
        semanticMasks: List<SemanticMaskBox> = emptyList(),
    ): List<DepthVertex3D> {
        val camSpace = FloatArray(gridCols * gridRows * 3)
        val validMask = BooleanArray(gridCols * gridRows)

        for (gy in 0 until gridRows) {
            val normV = (gy + 0.5f) / gridRows
            for (gx in 0 until gridCols) {
                val idx = gy * gridCols + gx
                val d = depthGrid[idx]
                if (d !in MIN_DEPTH_METERS..MAX_DEPTH_METERS) continue
                val normU = (gx + 0.5f) / gridCols
                val xc = ((normU - cxNorm) * d) / fxNorm
                val yc = -((normV - cyNorm) * d) / fyNorm
                val zc = -d
                val base = idx * 3
                camSpace[base] = xc
                camSpace[base + 1] = yc
                camSpace[base + 2] = zc
                validMask[idx] = true
            }
        }

        val rgbPixels: IntArray?
        if (rgbBitmap != null && !rgbBitmap.isRecycled) {
            val scaled = Bitmap.createScaledBitmap(rgbBitmap, gridCols, gridRows, true)
            rgbPixels = IntArray(gridCols * gridRows)
            scaled.getPixels(rgbPixels, 0, gridCols, 0, 0, gridCols, gridRows)
            if (scaled !== rgbBitmap) scaled.recycle()
        } else {
            rgbPixels = null
        }

        val vertices = ArrayList<DepthVertex3D>(gridCols * gridRows)
        for (gy in 0 until gridRows) {
            val normV = (gy + 0.5f) / gridRows
            for (gx in 0 until gridCols) {
                val idx = gy * gridCols + gx
                if (!validMask[idx]) continue
                val normU = (gx + 0.5f) / gridCols
                val base = idx * 3
                val xc = camSpace[base]
                val yc = camSpace[base + 1]
                val zc = camSpace[base + 2]

                val (cnx, cny, cnz) = estimateCameraSpaceNormal(camSpace, validMask, gx, gy, gridCols, gridRows)

                val wx = poseMatrix[0] * xc + poseMatrix[4] * yc + poseMatrix[8] * zc + poseMatrix[12]
                val wy = poseMatrix[1] * xc + poseMatrix[5] * yc + poseMatrix[9] * zc + poseMatrix[13]
                val wz = poseMatrix[2] * xc + poseMatrix[6] * yc + poseMatrix[10] * zc + poseMatrix[14]

                var wnx = poseMatrix[0] * cnx + poseMatrix[4] * cny + poseMatrix[8] * cnz
                var wny = poseMatrix[1] * cnx + poseMatrix[5] * cny + poseMatrix[9] * cnz
                var wnz = poseMatrix[2] * cnx + poseMatrix[6] * cny + poseMatrix[10] * cnz
                val nLen = sqrt(wnx * wnx + wny * wny + wnz * wnz).coerceAtLeast(1e-5f)
                wnx /= nLen; wny /= nLen; wnz /= nLen

                val r: Int
                val g: Int
                val b: Int
                if (rgbPixels != null) {
                    val c = rgbPixels[idx]
                    r = Color.red(c); g = Color.green(c); b = Color.blue(c)
                } else {
                    val yuv = yuvSampler?.sampleNormalized(normU, normV)
                    r = yuv?.get(0) ?: 203
                    g = yuv?.get(1) ?: 213
                    b = yuv?.get(2) ?: 225
                }

                val matchedMask = if (semanticMasks.isNotEmpty()) {
                    semanticMasks.firstOrNull { it.rectNorm.contains(normU, normV) }
                } else null

                vertices.add(
                    DepthVertex3D(
                        x = wx, y = wy, z = wz,
                        nx = wnx, ny = wny, nz = wnz,
                        r = r, g = g, b = b,
                        confidence = confGrid[idx],
                        normU = normU,
                        normV = normV,
                        isForegroundObject = matchedMask != null,
                        semanticCategory = matchedMask?.category,
                    ),
                )
            }
        }
        return vertices
    }

    private fun sampleColorAt(bitmap: Bitmap?, yuv: YuvPixelSampler?, normU: Float, normV: Float): IntArray {
        if (bitmap != null && !bitmap.isRecycled) {
            val px = (normU * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
            val py = (normV * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
            val col = bitmap.getPixel(px, py)
            return intArrayOf(Color.red(col), Color.green(col), Color.blue(col))
        }
        return yuv?.sampleNormalized(normU, normV) ?: intArrayOf(203, 213, 225)
    }

    private fun computeCenterStd(grid: FloatArray, cols: Int, rows: Int, fallbackMean: Float): Float {
        var sum = 0f
        var cnt = 0
        val vals = ArrayList<Float>((cols * rows) / 3)
        for (gy in rows / 4..(3 * rows) / 4) {
            for (gx in cols / 4..(3 * cols) / 4) {
                val d = grid[gy * cols + gx]
                if (d > 0f) {
                    sum += d
                    cnt++
                    vals.add(d)
                }
            }
        }
        if (cnt == 0) return 0.2f
        val mean = if (cnt > 0) sum / cnt else fallbackMean
        var vs = 0f
        for (v in vals) {
            val diff = v - mean
            vs += diff * diff
        }
        return sqrt(vs / vals.size)
    }

    private fun emptyDepthFrame(
        nowMs: Long,
        mode: DepthSourceMode,
        ambientIntensity: Float,
        ambientColorHex: String?,
        hint: String,
        camX: Float, camY: Float, camZ: Float,
        fxNorm: Float, fyNorm: Float, cxNorm: Float, cyNorm: Float,
        invPose: FloatArray?,
    ): DepthFrame3D = DepthFrame3D(
        timestampMs = nowMs,
        sourceMode = mode,
        vertices = emptyList(),
        isMotionBlurred = false,
        isNearOccluded = false,
        occlusionMeanDepthMeters = 0f,
        depthStdDevMeters = 0f,
        validPixelRatio = 0f,
        ambientIntensity = ambientIntensity,
        ambientColorHex = ambientColorHex,
        sceneHintPt = hint,
        camPosX = camX, camPosY = camY, camPosZ = camZ,
        fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
        invPoseMatrix = invPose,
    )

    private fun occludedDepthFrame(
        nowMs: Long,
        mode: DepthSourceMode,
        meanD: Float,
        stdD: Float,
        ambientIntensity: Float,
        ambientColorHex: String?,
        camX: Float, camY: Float, camZ: Float,
        fxNorm: Float, fyNorm: Float, cxNorm: Float, cyNorm: Float,
        invPose: FloatArray?,
    ): DepthFrame3D = DepthFrame3D(
        timestampMs = nowMs,
        sourceMode = mode,
        vertices = emptyList(),
        isMotionBlurred = false,
        isNearOccluded = true,
        occlusionMeanDepthMeters = meanD,
        depthStdDevMeters = stdD,
        validPixelRatio = 0f,
        ambientIntensity = ambientIntensity,
        ambientColorHex = ambientColorHex,
        sceneHintPt = "Obstrução próxima à lente (< 0.25m) — frame bloqueado",
        camPosX = camX, camPosY = camY, camPosZ = camZ,
        fxNorm = fxNorm, fyNorm = fyNorm, cxNorm = cxNorm, cyNorm = cyNorm,
        invPoseMatrix = invPose,
    )

    private fun estimateCameraSpaceNormal(
        camPos: FloatArray,
        validMask: BooleanArray,
        gx: Int,
        gy: Int,
        cols: Int,
        rows: Int,
    ): Triple<Float, Float, Float> {
        val idx = gy * cols + gx
        val rightIdx = if (gx + 1 < cols && validMask[idx + 1]) idx + 1 else if (gx - 1 >= 0 && validMask[idx - 1]) idx - 1 else -1
        val downIdx = if (gy + 1 < rows && validMask[idx + cols]) idx + cols else if (gy - 1 >= 0 && validMask[idx - cols]) idx - cols else -1
        if (rightIdx < 0 || downIdx < 0) return Triple(0f, 0f, 1f)

        val b0 = idx * 3
        val bR = rightIdx * 3
        val bD = downIdx * 3

        val ux = if (rightIdx > idx) camPos[bR] - camPos[b0] else camPos[b0] - camPos[bR]
        val uy = if (rightIdx > idx) camPos[bR + 1] - camPos[b0 + 1] else camPos[b0 + 1] - camPos[bR + 1]
        val uz = if (rightIdx > idx) camPos[bR + 2] - camPos[b0 + 2] else camPos[b0 + 2] - camPos[bR + 2]

        val vx = if (downIdx > idx) camPos[bD] - camPos[b0] else camPos[b0] - camPos[bD]
        val vy = if (downIdx > idx) camPos[bD + 1] - camPos[b0 + 1] else camPos[b0 + 1] - camPos[bD + 1]
        val vz = if (downIdx > idx) camPos[bD + 2] - camPos[b0 + 2] else camPos[b0 + 2] - camPos[bD + 2]

        var nx = uy * (-vz) - uz * (-vy)
        var ny = uz * (-vx) - ux * (-vz)
        var nz = ux * (-vy) - uy * (-vx)
        if (nz < 0f) {
            nx = -nx; ny = -ny; nz = -nz
        }
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        return if (len > 1e-5f) Triple(nx / len, ny / len, nz / len) else Triple(0f, 0f, 1f)
    }

    private class YuvPixelSampler(image: Image) {
        private val width = image.width
        private val height = image.height
        private val yPlane = image.planes[0]
        private val uPlane = image.planes[1]
        private val vPlane = image.planes[2]
        private val yBuf = yPlane.buffer.duplicate()
        private val uBuf = uPlane.buffer.duplicate()
        private val vBuf = vPlane.buffer.duplicate()

        fun sampleNormalized(normU: Float, normV: Float): IntArray {
            val px = (normU * width).roundToInt().coerceIn(0, width - 1)
            val py = (normV * height).roundToInt().coerceIn(0, height - 1)
            val yPos = py * yPlane.rowStride + px * yPlane.pixelStride
            val uvx = px / 2
            val uvy = py / 2
            val uPos = uvy * uPlane.rowStride + uvx * uPlane.pixelStride
            val vPos = uvy * vPlane.rowStride + uvx * vPlane.pixelStride

            val y = if (yPos in 0 until yBuf.limit()) (yBuf.get(yPos).toInt() and 0xFF) else 180
            val u = if (uPos in 0 until uBuf.limit()) ((uBuf.get(uPos).toInt() and 0xFF) - 128) else 0
            val v = if (vPos in 0 until vBuf.limit()) ((vBuf.get(vPos).toInt() and 0xFF) - 128) else 0

            val r = (y + 1.402f * v).roundToInt().coerceIn(0, 255)
            val g = (y - 0.344136f * u - 0.714136f * v).roundToInt().coerceIn(0, 255)
            val b = (y + 1.772f * u).roundToInt().coerceIn(0, 255)
            return intArrayOf(r, g, b)
        }
    }

    /**
     * LiteRT 2.3.0 CompiledModel runner for `depth_anything_v2_vits.tflite` on GPU (CPU fallback).
     */
    private class LiteRtMonocularDepthEstimator(
        private val context: Context,
    ) : AutoCloseable {

        data class DepthInferenceResult(
            val success: Boolean,
            val mode: DepthSourceMode,
            val width: Int = 0,
            val height: Int = 0,
            val rawValues: FloatArray = FloatArray(0),
        )

        private val executor = Executors.newSingleThreadExecutor()
        private var model: CompiledModel? = null
        private val inputBuffers = mutableListOf<TensorBuffer>()
        private val outputBuffers = mutableListOf<TensorBuffer>()
        private var inputSide: Int = DEFAULT_INPUT_SIDE
        private var inputFloatArray: FloatArray = FloatArray(DEFAULT_INPUT_SIDE * DEFAULT_INPUT_SIDE * 3)

        @Volatile
        private var mode: DepthSourceMode = DepthSourceMode.UNAVAILABLE

        @Volatile
        private var initAttempted = false

        @Volatile
        private var isClosed = false

        fun currentMode(): DepthSourceMode = mode

        fun initializeAsync(onReady: ((DepthSourceMode) -> Unit)? = null) {
            if (isClosed) return
            executor.execute {
                val resMode = ensureInitializedOnWorker()
                onReady?.invoke(resMode)
            }
        }

        fun estimateDepth(bitmap: Bitmap): DepthInferenceResult {
            if (isClosed) return DepthInferenceResult(false, DepthSourceMode.UNAVAILABLE)
            val copy = runCatching {
                val src = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
                Bitmap.createScaledBitmap(src, inputSide, inputSide, true)
            }.getOrNull() ?: return DepthInferenceResult(false, mode)

            return try {
                val future = executor.submit(Callable {
                    val mMode = ensureInitializedOnWorker()
                    val activeModel = model ?: return@Callable DepthInferenceResult(false, mMode)
                    if (inputBuffers.isEmpty() || outputBuffers.isEmpty()) {
                        return@Callable DepthInferenceResult(false, mMode)
                    }

                    val targetBmp = if (copy.width != inputSide || copy.height != inputSide) {
                        Bitmap.createScaledBitmap(copy, inputSide, inputSide, true)
                    } else copy

                    val pixels = IntArray(inputSide * inputSide)
                    targetBmp.getPixels(pixels, 0, inputSide, 0, 0, inputSide, inputSide)
                    if (targetBmp !== copy) targetBmp.recycle()

                    val outArr = inputFloatArray
                    for (i in pixels.indices) {
                        val p = pixels[i]
                        val r = ((p shr 16) and 0xFF) / 255f
                        val g = ((p shr 8) and 0xFF) / 255f
                        val b = (p and 0xFF) / 255f
                        outArr[i * 3] = (r - IMAGENET_MEAN_R) / IMAGENET_STD_R
                        outArr[i * 3 + 1] = (g - IMAGENET_MEAN_G) / IMAGENET_STD_G
                        outArr[i * 3 + 2] = (b - IMAGENET_MEAN_B) / IMAGENET_STD_B
                    }

                    inputBuffers[0].writeFloat(outArr)
                    activeModel.run(inputBuffers, outputBuffers)
                    val outFloats = outputBuffers[0].readFloat()
                    val side = sqrt(outFloats.size.toDouble()).roundToInt().coerceAtLeast(1)
                    DepthInferenceResult(
                        success = true,
                        mode = mMode,
                        width = side,
                        height = side,
                        rawValues = outFloats,
                    )
                })
                future.get()
            } catch (_: Throwable) {
                DepthInferenceResult(false, mode)
            } finally {
                copy.recycle()
            }
        }

        private fun ensureInitializedOnWorker(): DepthSourceMode {
            if (isClosed) return DepthSourceMode.UNAVAILABLE
            if (model != null) return mode
            if (initAttempted) return mode
            initAttempted = true

            val hasAsset = runCatching {
                context.assets.list("")?.contains(DEPTH_MODEL_ASSET) == true
            }.getOrDefault(false)

            if (!hasAsset) {
                mode = DepthSourceMode.MODEL_MISSING
                return mode
            }

            if (tryLoadWithAccelerator(Accelerator.GPU, Accelerator.CPU)) {
                mode = DepthSourceMode.LITERT_MONOCULAR_GPU
                return mode
            }
            mode = if (tryLoadWithAccelerator(Accelerator.CPU)) {
                DepthSourceMode.LITERT_MONOCULAR_CPU
            } else {
                DepthSourceMode.UNAVAILABLE
            }
            return mode
        }

        private fun tryLoadWithAccelerator(vararg accelerators: Accelerator): Boolean {
            return try {
                val options = CompiledModel.Options(*accelerators)
                val compiled = CompiledModel.create(
                    context.assets,
                    DEPTH_MODEL_ASSET,
                    options,
                    sharedEnvironment,
                )
                val ins = compiled.createInputBuffers()
                val outs = compiled.createOutputBuffers()
                if (ins.isEmpty() || outs.isEmpty()) {
                    (ins + outs).forEach { runCatching { it.close() } }
                    runCatching { compiled.close() }
                    return false
                }
                val warmCandidates = intArrayOf(518, 256, 224, 384)
                var inferredSide = DEFAULT_INPUT_SIDE
                var warmed = false
                for (side in warmCandidates) {
                    val buf = FloatArray(side * side * 3)
                    val attempt = runCatching {
                        ins[0].writeFloat(buf)
                        compiled.run(ins, outs)
                        outs[0].readFloat()
                    }
                    if (attempt.isSuccess) {
                        inferredSide = side
                        inputFloatArray = buf
                        warmed = true
                        break
                    }
                }
                if (!warmed) {
                    (ins + outs).forEach { runCatching { it.close() } }
                    runCatching { compiled.close() }
                    return false
                }
                inputSide = inferredSide
                inputBuffers.addAll(ins)
                outputBuffers.addAll(outs)
                model = compiled
                true
            } catch (_: LiteRtException) {
                releaseModelOnWorker()
                false
            } catch (_: Throwable) {
                releaseModelOnWorker()
                false
            }
        }

        private fun releaseModelOnWorker() {
            (inputBuffers + outputBuffers).forEach { runCatching { it.close() } }
            inputBuffers.clear()
            outputBuffers.clear()
            runCatching { model?.close() }
            model = null
        }

        override fun close() {
            if (isClosed) return
            isClosed = true
            runCatching {
                executor.execute { releaseModelOnWorker() }
                executor.shutdown()
            }
        }
    }

    companion object {
        const val DEPTH_MODEL_ASSET = "depth_anything_v2_vits.tflite"
        private const val DEFAULT_INPUT_SIDE = 518
        private const val TARGET_GRID_DIM = 44
        private const val MIN_CONFIDENCE_BYTE = 128 // >= 50% of 0..255
        private const val MIN_CALIBRATION_ANCHORS = 6
        private const val OCCLUSION_THRESHOLD_METERS = 0.25f
        private const val MIN_DEPTH_METERS = 0.25f
        private const val MAX_DEPTH_METERS = 6.50f
        private const val MAX_ANGULAR_VELOCITY_RAD_S = 1.45f
        private const val NEAR_OCCLUSION_STD_METERS = 0.045f
        private const val EMA_CURRENT_WEIGHT = 0.70f
        private const val EMA_PREV_WEIGHT = 0.30f

        private const val IMAGENET_MEAN_R = 0.485f
        private const val IMAGENET_MEAN_G = 0.456f
        private const val IMAGENET_MEAN_B = 0.406f
        private const val IMAGENET_STD_R = 0.229f
        private const val IMAGENET_STD_G = 0.224f
        private const val IMAGENET_STD_B = 0.225f

        private val sharedEnvironment: Environment by lazy { Environment.create() }

        fun buildCameraToWorldMatrix(
            camX: Float,
            camY: Float,
            camZ: Float,
            yawDegrees: Float,
            pitchDegrees: Float,
            rollDegrees: Float,
        ): FloatArray {
            val yRad = Math.toRadians(yawDegrees.toDouble())
            val pRad = Math.toRadians(pitchDegrees.toDouble())
            val rRad = Math.toRadians(rollDegrees.toDouble())

            val cy = cos(yRad).toFloat(); val sy = sin(yRad).toFloat()
            val cp = cos(pRad).toFloat(); val sp = sin(pRad).toFloat()
            val cr = cos(rRad).toFloat(); val sr = sin(rRad).toFloat()

            val r00 = cy * cr - sy * sp * sr
            val r10 = cp * sr
            val r20 = sy * cr + cy * sp * sr

            val r01 = -cy * sr - sy * sp * cr
            val r11 = cp * cr
            val r21 = -sy * sr + cy * sp * cr

            val r02 = -sy * cp
            val r12 = -sp
            val r22 = cy * cp

            return floatArrayOf(
                r00, r10, r20, 0f,
                r01, r11, r21, 0f,
                r02, r12, r22, 0f,
                camX, camY, camZ, 1f,
            )
        }

        fun invertRigidMatrix(m: FloatArray): FloatArray {
            val tx = m[12]; val ty = m[13]; val tz = m[14]
            val itx = -(m[0] * tx + m[1] * ty + m[2] * tz)
            val ity = -(m[4] * tx + m[5] * ty + m[6] * tz)
            val itz = -(m[8] * tx + m[9] * ty + m[10] * tz)
            return floatArrayOf(
                m[0], m[4], m[8], 0f,
                m[1], m[5], m[9], 0f,
                m[2], m[6], m[10], 0f,
                itx, ity, itz, 1f,
            )
        }
    }
}
