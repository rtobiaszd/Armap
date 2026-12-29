package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import com.example.model.CapturedPlaneSegment
import com.example.model.ObjectCategory
import com.example.model.Point2D
import com.example.model.Point3D
import com.example.model.ScannedObject3D
import com.example.model.SurfaceKind
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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

data class RealFrameSnapshot(
    val floors: List<CapturedPlaneSegment>,
    val walls: List<CapturedPlaneSegment>,
    val planeObjects: List<ScannedObject3D>,
    val pointCloudSamples: List<Point3D>,
    val ambientLight: AmbientLightData?,
    val usedDepthApi: Boolean,
    val trackingFloorY: Float,
)

/**
 * Multi-sensor real spatial capture engine cross-referencing:
 * 1. ARCore Horizontal & Vertical Plane polygons (floors, walls, furniture tops)
 * 2. ARCore Depth API (16-bit millimeter depth map when supported)
 * 3. ARCore PointCloud (3D world feature points)
 * 4. ARCore CameraImage (real RGB dominant color, roughness & cropped JPEG textures)
 * 5. ARCore LightEstimate (real environmental lighting)
 * 6. MediaPipe ObjectDetector (when efficientdet_lite0.tflite is bundled in assets/)
 */
class Object3DTracker(
    private val context: Context,
    private val onLiveDetections: (List<FrameDetection2D>) -> Unit,
) {
    private var objectDetector: ObjectDetector? = null
    private val sceneAnalyzer = LiveSceneAnalyzer()
    private val hybridDepthProvider = HybridDepthProvider(context)
    private val voxelMapEngine = VoxelMapEngine()
    private val isProcessing = AtomicBoolean(false)
    private val lastInferenceMs = AtomicLong(0L)
    private val lastSurfaceSampleMs = AtomicLong(0L)
    private val lastSceneAnalyzeMs = AtomicLong(0L)
    private val lastVideoMapMs = AtomicLong(0L)
    private val lastArDepthMs = AtomicLong(0L)

    private val _status = MutableStateFlow<TrackerStatus>(TrackerStatus.Idle)
    val status: StateFlow<TrackerStatus> = _status.asStateFlow()

    private val _liveSuggestions = MutableStateFlow<List<LiveSceneSuggestion>>(emptyList())
    val liveSuggestions: StateFlow<List<LiveSceneSuggestion>> = _liveSuggestions.asStateFlow()

    private val _voxelMapResult = MutableStateFlow<VoxelMapFrameResult?>(null)
    val voxelMapResult: StateFlow<VoxelMapFrameResult?> = _voxelMapResult.asStateFlow()

    private val _depthSourceMode = MutableStateFlow(DepthSourceMode.UNAVAILABLE)
    val depthSourceMode: StateFlow<DepthSourceMode> = _depthSourceMode.asStateFlow()

    @Volatile
    private var lastFrameWidth: Int = 640

    @Volatile
    private var lastFrameHeight: Int = 480

    private val bitmapLock = Any()

    @Volatile
    private var lastCameraBitmap: Bitmap? = null

    @Volatile
    private var lastPitchDegrees: Float = 0f

    @Volatile
    private var activeZoomRatio: Float = 1.0f

    @Volatile
    private var lastMediaPipeDets: List<FrameDetection2D> = emptyList()

    private val lastMediaPipeResultMs = AtomicLong(0L)

    fun updatePitchDegrees(pitchDegrees: Float) {
        lastPitchDegrees = pitchDegrees
    }

    fun updateZoomRatio(zoomRatio: Float) {
        activeZoomRatio = zoomRatio.coerceIn(0.45f, 8.0f)
    }

    fun latestSuggestions(): List<LiveSceneSuggestion> = _liveSuggestions.value

    fun resetVoxelMapping() {
        hybridDepthProvider.reset()
        voxelMapEngine.reset()
        _voxelMapResult.value = null
    }

    /**
     * Hybrid Dual-Engine Pipeline (ARCore 6DoF Pose/PointCloud/RawDepth + LiteRT GPU Depth + Scale/Shift Fit):
     * Fuses calibrated 3D depth vertices into the 4 cm VoxelMapEngine with selective plane snapping.
     */
    fun processArCoreDepthAndFuse(
        frame: Frame,
        angularVelocityRadPerSec: Float,
        activeRoom: String,
        texturesDir: File?,
        minIntervalMs: Long = AR_DEPTH_INTERVAL_MS,
    ): VoxelMapFrameResult? {
        val now = SystemClock.uptimeMillis()
        if (now - lastArDepthMs.get() < minIntervalMs) return null
        lastArDepthMs.set(now)
        val texBmp = snapshotLastBitmap()
        return try {
            val depthFrame = hybridDepthProvider.processArCoreHybridFrame(
                frame = frame,
                cameraBitmap = texBmp,
                angularVelocityRadPerSec = angularVelocityRadPerSec,
                activeDetections = freshMediaPipeDetections(now),
                nowMs = now,
            )
            _depthSourceMode.value = depthFrame.sourceMode
            val result = voxelMapEngine.integrateDepthFrame(
                depthFrame = depthFrame,
                cameraBitmapForTexture = texBmp,
                activeRoom = activeRoom,
                texturesDir = texturesDir,
            )
            _voxelMapResult.value = result
            result
        } finally {
            texBmp?.recycle()
        }
    }

    /**
     * Universal Fallback Layer (Non-ARCore devices: CameraX + LiteRT Monocular Depth + UniversalSensorEngine):
     * Runs Depth-Anything-V2 ViT-S via LiteRT (GPU/CPU) with Min-Max + EMA filtering,
     * back-projects to 3D with zoom-calibrated intrinsics & 6DoF IMU pose, and fuses into VoxelMapEngine.
     */
    fun processUniversalDepthAndFuse(
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        rollDegrees: Float = 0f,
        angularVelocityRadPerSec: Float = 0f,
        ambientIntensity: Float,
        activeRoom: String,
        texturesDir: File?,
        minIntervalMs: Long = VIDEO_MAP_INTERVAL_MS,
    ): VoxelMapFrameResult? {
        val now = SystemClock.uptimeMillis()
        if (now - lastVideoMapMs.get() < minIntervalMs) return null
        val snap = snapshotLastBitmap() ?: return null
        lastVideoMapMs.set(now)
        return try {
            val depthFrame = hybridDepthProvider.processUniversalMonocularFrame(
                bitmap = snap,
                camX = camX,
                camY = camY,
                camZ = camZ,
                yawDegrees = yawDegrees,
                pitchDegrees = pitchDegrees,
                rollDegrees = rollDegrees,
                angularVelocityRadPerSec = angularVelocityRadPerSec,
                zoomRatio = activeZoomRatio,
                ambientIntensity = ambientIntensity,
                activeDetections = freshMediaPipeDetections(now),
                nowMs = now,
            )
            _depthSourceMode.value = depthFrame.sourceMode
            val result = voxelMapEngine.integrateDepthFrame(
                depthFrame = depthFrame,
                cameraBitmapForTexture = snap,
                activeRoom = activeRoom,
                texturesDir = texturesDir,
            )
            _voxelMapResult.value = result
            result
        } catch (_: Throwable) {
            null
        } finally {
            snap.recycle()
        }
    }

    fun initialize() {
        hybridDepthProvider.initializeMonocularModelAsync { mode ->
            _depthSourceMode.value = mode
            _status.value = when (mode) {
                DepthSourceMode.HYBRID_ARCORE_LITERT -> TrackerStatus.Ready("ARCore + LiteRT")
                DepthSourceMode.LITERT_MONOCULAR_GPU -> TrackerStatus.Ready("LiteRT GPU")
                DepthSourceMode.LITERT_MONOCULAR_CPU -> TrackerStatus.Ready("LiteRT CPU")
                DepthSourceMode.ARCORE_RAW_DEPTH -> TrackerStatus.Ready("ARCore Depth")
                DepthSourceMode.SEMANTIC_IMU_GROUND -> TrackerStatus.Ready("Objetos IA + IMU")
                DepthSourceMode.MODEL_MISSING -> if (objectDetector != null) {
                    TrackerStatus.Ready("EfficientDet IA")
                } else {
                    TrackerStatus.ModelMissing
                }
                DepthSourceMode.UNAVAILABLE -> TrackerStatus.Ready("ARCore / IMU")
            }
        }
        if (OBJECT_DETECTION_ENABLED && objectDetector == null) {
            Thread {
                val detector = runCatching { createDetector(Delegate.GPU) }
                    .getOrElse { runCatching { createDetector(Delegate.CPU) }.getOrNull() }
                if (detector != null) {
                    objectDetector = detector
                    if (_status.value is TrackerStatus.Idle || _status.value is TrackerStatus.ModelMissing) {
                        _status.value = TrackerStatus.Ready("EfficientDet IA")
                    }
                }
            }.start()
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
            .setResultListener { result, inputImage ->
                isProcessing.set(false)
                handleDetectorResult(result, inputImage.width, inputImage.height)
            }
            .setErrorListener { error ->
                isProcessing.set(false)
                _status.value = TrackerStatus.Error(error.localizedMessage ?: "Erro no detector")
            }
            .build()

        return ObjectDetector.createFromOptions(context, options)
    }

    private fun handleDetectorResult(
        result: ObjectDetectorResult,
        imageW: Int,
        imageH: Int,
    ) {
        val w = imageW.takeIf { it > 0 } ?: lastFrameWidth
        val h = imageH.takeIf { it > 0 } ?: lastFrameHeight
        val detections = result.detections().mapNotNull { det ->
            val top = det.categories().firstOrNull() ?: return@mapNotNull null
            if (top.score() < SCORE_THRESHOLD) return@mapNotNull null
            val category = ObjectCategory.fromMediaPipeLabel(top.categoryName())
            if (category == ObjectCategory.UNKNOWN) return@mapNotNull null
            FrameDetection2D(
                category = category,
                rawLabel = top.categoryName(),
                confidence = top.score(),
                boundingBox = RectF(det.boundingBox()),
                imageWidth = w,
                imageHeight = h,
            )
        }
        lastMediaPipeDets = detections
        lastMediaPipeResultMs.set(SystemClock.uptimeMillis())
        onLiveDetections(detections)
    }

    private fun freshMediaPipeDetections(nowMs: Long): List<FrameDetection2D> =
        if (nowMs - lastMediaPipeResultMs.get() <= MEDIAPIPE_STALE_MS) lastMediaPipeDets else emptyList()

    private fun replaceLastBitmap(source: Bitmap) {
        val copy = runCatching { source.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return
        synchronized(bitmapLock) {
            val old = lastCameraBitmap
            lastCameraBitmap = copy
            old?.recycle()
        }
    }

    private fun snapshotLastBitmap(): Bitmap? = synchronized(bitmapLock) {
        lastCameraBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
            runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
        }
    }

    /**
     * Grabs a real camera frame for both MediaPipe inference AND real RGB texture sampling.
     */
    fun analyzeFrame(frame: Frame, minIntervalMs: Long = INFERENCE_INTERVAL_MS) {
        val now = SystemClock.uptimeMillis()
        val needInference = OBJECT_DETECTION_ENABLED &&
            objectDetector != null &&
            (now - lastInferenceMs.get() >= minIntervalMs) &&
            isProcessing.compareAndSet(false, true)
        val needTextureSample = (now - lastSurfaceSampleMs.get() >= SURFACE_SAMPLE_INTERVAL_MS)

        if (!needInference && !needTextureSample) return

        val cameraImage = runCatching { frame.acquireCameraImage() }.getOrNull()
        if (cameraImage == null) {
            if (needInference) isProcessing.set(false)
            return
        }

        try {
            val bitmap = SurfaceTextureExtractor.yuvImageToBitmap(cameraImage)
            if (bitmap == null) {
                if (needInference) isProcessing.set(false)
                return
            }
            lastFrameWidth = bitmap.width
            lastFrameHeight = bitmap.height

            // Keep a fresh RGB snapshot for real texture extraction across planes & objects
            replaceLastBitmap(bitmap)
            lastSurfaceSampleMs.set(now)

            if (now - lastSceneAnalyzeMs.get() >= LIVE_SCENE_INTERVAL_MS) {
                lastSceneAnalyzeMs.set(now)
                runCatching {
                    val pose = frame.camera.pose
                    val zAxis = FloatArray(3)
                    pose.getTransformedAxis(2, 1f, zAxis, 0)
                    val fwdY = (-zAxis[1]).coerceIn(-1f, 1f)
                    lastPitchDegrees = Math.toDegrees(kotlin.math.asin(fwdY.toDouble())).toFloat()
                    _liveSuggestions.value = sceneAnalyzer.analyze(
                        bitmap = bitmap,
                        pitchDegrees = lastPitchDegrees,
                        mediaPipeDetections = freshMediaPipeDetections(now),
                        zoomRatio = 1.0f,
                    )
                }
            }

            if (needInference) {
                val mpImage = BitmapImageBuilder(bitmap).build()
                val monotonicTs = maxOf(now, lastInferenceMs.get() + 1L)
                lastInferenceMs.set(monotonicTs)
                objectDetector?.detectAsync(mpImage, monotonicTs)
            }
        } catch (_: Throwable) {
            if (needInference) isProcessing.set(false)
        } finally {
            runCatching { cameraImage.close() }
        }
    }

    /**
     * Universal non-ARCore frame feed (from CameraX ImageAnalysis).
     * Stores the live RGB frame for real JPEG texture cropping, runs instant CPU scene analysis,
     * AND runs real EfficientDet-Lite0 MediaPipe object detection.
     */
    fun analyzeBitmap(bitmap: Bitmap, minIntervalMs: Long = INFERENCE_INTERVAL_MS) {
        val now = SystemClock.uptimeMillis()
        val needInference = OBJECT_DETECTION_ENABLED &&
            objectDetector != null &&
            (now - lastInferenceMs.get() >= minIntervalMs) &&
            isProcessing.compareAndSet(false, true)
        val needTextureSample = (now - lastSurfaceSampleMs.get() >= 180L)
        val needSceneAnalysis = OBJECT_DETECTION_ENABLED && (now - lastSceneAnalyzeMs.get() >= LIVE_SCENE_INTERVAL_MS)

        if (!needInference && !needTextureSample && !needSceneAnalysis) return

        try {
            lastFrameWidth = bitmap.width
            lastFrameHeight = bitmap.height

            if (needTextureSample) {
                replaceLastBitmap(bitmap)
                lastSurfaceSampleMs.set(now)
            }

            if (needSceneAnalysis) {
                lastSceneAnalyzeMs.set(now)
                runCatching {
                    _liveSuggestions.value = sceneAnalyzer.analyze(
                        bitmap = bitmap,
                        pitchDegrees = lastPitchDegrees,
                        mediaPipeDetections = freshMediaPipeDetections(now),
                        zoomRatio = activeZoomRatio,
                    )
                }
            }

            if (needInference) {
                val mpCopy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                val mpImage = BitmapImageBuilder(mpCopy).build()
                val monotonicTs = maxOf(now, lastInferenceMs.get() + 1L)
                lastInferenceMs.set(monotonicTs)
                objectDetector?.detectAsync(mpImage, monotonicTs)
            }
        } catch (_: Throwable) {
            if (needInference) isProcessing.set(false)
        }
    }

    /**
     * Cross-references ALL live ARCore signals in a single pass:
     * - Tracked horizontal planes (real floor height + real elevated table/bed/counter objects)
     * - Tracked vertical planes (real walls with real RGB colors & cropped camera textures)
     * - PointCloud 3D points (high-confidence spatial samples)
     * - Depth API presence
     * - Environmental LightEstimate
     */
    fun captureRealSpatialSnapshot(
        session: Session,
        frame: Frame,
        activeRoom: String,
        texturesDir: File?,
        existingFloorTextures: Map<String, String?>,
        existingWallTextures: Map<String, String?>,
        existingObjTextures: Map<String, String?>,
    ): RealFrameSnapshot {
        val camBitmap = lastCameraBitmap
        val ambient = SurfaceTextureExtractor.readAmbientLight(frame)
        val lightIntensity = ambient?.intensity ?: 1.0f

        val allPlanes = runCatching {
            session.getAllTrackables(Plane::class.java)
                .filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }
        }.getOrDefault(emptyList())

        // Determine the true floor Y as the lowest large upward horizontal plane (fallback: camY - 1.35m)
        val horizontalUp = allPlanes.filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
        val floorPlanesRaw = horizontalUp.filter {
            it.extentX * it.extentZ >= 0.45f
        }
        val floorY = floorPlanesRaw.minOfOrNull { it.centerPose.ty() }
            ?: horizontalUp.minOfOrNull { it.centerPose.ty() }
            ?: (frame.camera.pose.ty() - 1.35f)

        val floors = mutableListOf<CapturedPlaneSegment>()
        val walls = mutableListOf<CapturedPlaneSegment>()
        val planeObjects = mutableListOf<ScannedObject3D>()

        allPlanes.forEach { plane ->
            val id = "plane_${System.identityHashCode(plane)}"
            val pose = plane.centerPose
            val cx = pose.tx()
            val cy = pose.ty()
            val cz = pose.tz()
            val extX = plane.extentX.coerceAtLeast(0.15f)
            val extZ = plane.extentZ.coerceAtLeast(0.15f)

            val yAxis = FloatArray(3)
            pose.getTransformedAxis(1, 1f, yAxis, 0)
            val zAxis = FloatArray(3)
            pose.getTransformedAxis(2, 1f, zAxis, 0)

            val polygon = extractWorldPolygonXZ(plane)

            when (plane.type) {
                Plane.Type.HORIZONTAL_UPWARD_FACING -> {
                    val heightAboveFloor = cy - floorY
                    if (heightAboveFloor < 0.22f) {
                        // True floor segment
                        val appearance = if (camBitmap != null && existingFloorTextures[id] == null) {
                            samplePlaneAppearance(frame, camBitmap, cx, cy, cz, texturesDir, "floor_$id")
                        } else null

                        floors += CapturedPlaneSegment(
                            id = id,
                            kind = SurfaceKind.FLOOR,
                            centerX = round2(cx),
                            centerY = round2(cy),
                            centerZ = round2(cz),
                            normalX = yAxis[0],
                            normalY = yAxis[1],
                            normalZ = yAxis[2],
                            widthMeters = round2(extX),
                            heightMeters = round2(extZ),
                            rotationYDegrees = round2(Math.toDegrees(atan2(zAxis[0].toDouble(), zAxis[2].toDouble())).toFloat()),
                            polygonXZ = polygon,
                            dominantColorHex = appearance?.dominantColorHex,
                            roughness = appearance?.roughness ?: 0.72f,
                            texturePath = appearance?.texturePath ?: existingFloorTextures[id],
                            lightIntensity = lightIntensity,
                            roomName = activeRoom,
                        )
                    } else if (heightAboveFloor in 0.25f..1.65f && extX * extZ >= 0.14f) {
                        // REAL elevated physical surface (table, bed, desk, sofa seat, counter)
                        val appearance = if (camBitmap != null && existingObjTextures[id] == null) {
                            samplePlaneAppearance(frame, camBitmap, cx, cy, cz, texturesDir, "obj_$id")
                        } else null

                        val inferredCat = inferCategoryFromDimensions(extX, extZ, heightAboveFloor)
                        val rotY = round2(Math.toDegrees(atan2(zAxis[0].toDouble(), zAxis[2].toDouble())).toFloat())
                        planeObjects += ScannedObject3D(
                            id = "geo_$id",
                            category = inferredCat,
                            displayName = inferredCat.displayNamePt,
                            confidence = 0.78f,
                            x = round2(cx),
                            y = round2(floorY),
                            z = round2(cz),
                            rotationYDegrees = rotY,
                            widthMeters = round2(extX.coerceIn(0.25f, 3.60f)),
                            depthMeters = round2(extZ.coerceIn(0.25f, 2.80f)),
                            heightMeters = round2(heightAboveFloor.coerceIn(0.28f, 1.95f)),
                            roomName = activeRoom,
                            detectionCount = 1,
                            dominantColorHex = appearance?.dominantColorHex,
                            secondaryColorHex = appearance?.secondaryColorHex,
                            roughness = appearance?.roughness ?: 0.65f,
                            texturePath = appearance?.texturePath ?: existingObjTextures[id],
                            captureSource = "ARCORE_PLANE+DEPTH",
                        )
                    }
                }

                Plane.Type.VERTICAL -> {
                    val rotY = round2(Math.toDegrees(atan2(yAxis[0].toDouble(), yAxis[2].toDouble())).toFloat())
                    if (extX >= 0.35f && extZ >= 0.45f) {
                        val appearance = if (camBitmap != null && existingWallTextures[id] == null) {
                            samplePlaneAppearance(frame, camBitmap, cx, cy, cz, texturesDir, "wall_$id")
                        } else null

                        walls += CapturedPlaneSegment(
                            id = id,
                            kind = SurfaceKind.WALL,
                            centerX = round2(cx),
                            centerY = round2(cy),
                            centerZ = round2(cz),
                            normalX = yAxis[0],
                            normalY = yAxis[1],
                            normalZ = yAxis[2],
                            widthMeters = round2(extX),
                            heightMeters = round2(extZ.coerceIn(0.6f, 3.4f)),
                            rotationYDegrees = rotY,
                            polygonXZ = polygon,
                            dominantColorHex = appearance?.dominantColorHex,
                            roughness = appearance?.roughness ?: 0.78f,
                            texturePath = appearance?.texturePath ?: existingWallTextures[id],
                            lightIntensity = lightIntensity,
                            roomName = activeRoom,
                        )
                    }
                }

                else -> Unit
            }
        }

        // Sample ARCore PointCloud with real confidence filter (> 0.55f)
        val cloudSamples = mutableListOf<Point3D>()
        runCatching {
            frame.acquirePointCloud().use { cloud ->
                val buf = cloud.points
                val totalPoints = buf.remaining() / 4
                val stride = max(1, totalPoints / 60)
                var i = 0
                while (i < totalPoints) {
                    val x = buf.get(i * 4)
                    val y = buf.get(i * 4 + 1)
                    val z = buf.get(i * 4 + 2)
                    val conf = buf.get(i * 4 + 3)
                    if (conf >= 0.55f) {
                        val hex = if (camBitmap != null) {
                            val uv = SurfaceTextureExtractor.projectWorldPointToImage(
                                frame, x, y, z, camBitmap.width, camBitmap.height,
                            )
                            if (uv != null) {
                                val px = camBitmap.getPixel(uv[0].toInt(), uv[1].toInt())
                                com.example.model.SpatialCatalog.toColorHex(
                                    android.graphics.Color.red(px),
                                    android.graphics.Color.green(px),
                                    android.graphics.Color.blue(px),
                                )
                            } else null
                        } else null
                        cloudSamples += Point3D(round2(x), round2(y), round2(z), hex)
                    }
                    i += stride
                }
            }
        }

        // Probe ARCore Depth API availability cleanly (no crash if unsupported)
        val hasDepth = runCatching {
            frame.acquireDepthImage16Bits().use { depthImg ->
                depthImg.width > 0 && depthImg.height > 0
            }
        }.getOrDefault(false)

        return RealFrameSnapshot(
            floors = floors,
            walls = walls,
            planeObjects = planeObjects,
            pointCloudSamples = cloudSamples,
            ambientLight = ambient,
            usedDepthApi = hasDepth,
            trackingFloorY = floorY,
        )
    }

    /**
     * Projects a 2D MediaPipe bounding box into real 3D coordinates (meters) cross-referencing
     * ARCore Depth API + hitTest + imageIntrinsics + real camera texture extraction.
     */
    fun estimateObject3DFromFrame(
        detection: FrameDetection2D,
        frame: Frame,
        activeRoom: String,
        floorY: Float,
        texturesDir: File?,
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

            val apiDepth = sampleDepthMetersAt(frame, cx / viewW, cy / viewH)
            val hitDist = distance3D(centerPos, camPos)
            val depthMeters = (apiDepth ?: hitDist).coerceIn(0.45f, 8.0f)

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
            val width = round2(rawWidth.coerceIn(cat.minWidth, cat.maxWidth))
            val height = round2(rawHeight.coerceIn(cat.minHeight, cat.maxHeight))
            val depth = round2(
                (cat.defaultDepth * (width / cat.defaultWidth)).coerceIn(cat.defaultDepth * 0.65f, cat.defaultDepth * 1.45f),
            )

            val id = UUID.randomUUID().toString()
            val camBitmap = lastCameraBitmap
            val appearance = if (camBitmap != null) {
                val bmpBox = RectF(
                    box.left * (camBitmap.width.toFloat() / detection.imageWidth.coerceAtLeast(1)),
                    box.top * (camBitmap.height.toFloat() / detection.imageHeight.coerceAtLeast(1)),
                    box.right * (camBitmap.width.toFloat() / detection.imageWidth.coerceAtLeast(1)),
                    box.bottom * (camBitmap.height.toFloat() / detection.imageHeight.coerceAtLeast(1)),
                )
                SurfaceTextureExtractor.extractAppearanceFromBox(camBitmap, bmpBox, texturesDir, "mp_$id")
            } else null

            val src = if (apiDepth != null) "MEDIAPIPE+DEPTH" else "MEDIAPIPE+ARCORE"

            ScannedObject3D(
                id = id,
                category = cat,
                displayName = cat.displayNamePt,
                confidence = detection.confidence,
                x = round2(centerPos[0]),
                y = round2(min(centerPos[1], floorY + 0.05f)),
                z = round2(centerPos[2]),
                rotationYDegrees = 0f,
                widthMeters = width,
                depthMeters = depth,
                heightMeters = height,
                roomName = activeRoom,
                detectionCount = 1,
                dominantColorHex = appearance?.dominantColorHex,
                secondaryColorHex = appearance?.secondaryColorHex,
                roughness = appearance?.roughness ?: 0.65f,
                texturePath = appearance?.texturePath,
                captureSource = src,
            )
        }.getOrNull()
    }

    /**
     * Allows user to tap directly on a real object in the live AR camera feed to capture its
     * true 3D pose, ARCore plane/depth bounds, and cropped camera texture patch.
     */
    fun captureObjectAtTap(
        frame: Frame,
        screenX: Float,
        screenY: Float,
        viewWidth: Float,
        viewHeight: Float,
        activeRoom: String,
        floorY: Float,
        texturesDir: File?,
    ): ScannedObject3D? = runCatching {
        val hits = frame.hitTest(screenX, screenY)
        val best = hits.firstOrNull { hit ->
            val t = hit.trackable
            (t is Plane && t.isPoseInPolygon(hit.hitPose)) ||
                (t is Point && t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL)
        } ?: hits.firstOrNull() ?: return null

        val pos = best.hitPose.translation
        val plane = best.trackable as? Plane
        val heightAboveFloor = (pos[1] - floorY).coerceIn(0.25f, 2.2f)

        val width: Float
        val depth: Float
        val rotY: Float
        if (plane != null) {
            width = plane.extentX.coerceIn(0.30f, 3.20f)
            depth = plane.extentZ.coerceIn(0.25f, 2.60f)
            val zAxis = FloatArray(3)
            plane.centerPose.getTransformedAxis(2, 1f, zAxis, 0)
            rotY = round2(Math.toDegrees(atan2(zAxis[0].toDouble(), zAxis[2].toDouble())).toFloat())
        } else {
            val apiDepth = sampleDepthMetersAt(frame, screenX / viewWidth.coerceAtLeast(1f), screenY / viewHeight.coerceAtLeast(1f))
                ?: distance3D(pos, frame.camera.pose.translation)
            val approx = (apiDepth * 0.38f).coerceIn(0.35f, 1.40f)
            width = approx
            depth = approx * 0.85f
            rotY = 0f
        }

        val id = UUID.randomUUID().toString()
        val camBitmap = lastCameraBitmap
        val appearance = if (camBitmap != null) {
            val uv = SurfaceTextureExtractor.projectWorldPointToImage(
                frame, pos[0], pos[1], pos[2], camBitmap.width, camBitmap.height,
            )
            if (uv != null) {
                SurfaceTextureExtractor.extractAppearanceAtCenter(
                    camBitmap, uv[0], uv[1], patchHalfPx = camBitmap.width * 0.10f, texturesDir, "tap_$id",
                )
            } else {
                val u = (screenX / viewWidth.coerceAtLeast(1f)) * camBitmap.width
                val v = (screenY / viewHeight.coerceAtLeast(1f)) * camBitmap.height
                SurfaceTextureExtractor.extractAppearanceAtCenter(
                    camBitmap, u, v, patchHalfPx = camBitmap.width * 0.10f, texturesDir, "tap_$id",
                )
            }
        } else null

        val cat = inferCategoryFromDimensions(width, depth, heightAboveFloor)
        ScannedObject3D(
            id = id,
            category = cat,
            displayName = cat.displayNamePt,
            confidence = 0.90f,
            x = round2(pos[0]),
            y = round2(floorY),
            z = round2(pos[2]),
            rotationYDegrees = rotY,
            widthMeters = round2(width),
            depthMeters = round2(depth),
            heightMeters = round2(heightAboveFloor),
            roomName = activeRoom,
            detectionCount = 1,
            dominantColorHex = appearance?.dominantColorHex,
            secondaryColorHex = appearance?.secondaryColorHex,
            roughness = appearance?.roughness ?: 0.65f,
            texturePath = appearance?.texturePath,
            captureSource = "TOQUE_AR",
        )
    }.getOrNull()

    /**
     * Orthogonal cardinal room wall/floor capture for non-ARCore devices.
     * Snaps walls cleanly to N (0°), E (90°), S (180°), W (270°) so rotating the phone
     * builds a crisp rectangular room instead of messy overlapping angled segments.
     */
    fun captureOrthogonalWallOrFloor(
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        ambientIntensity: Float,
        activeRoom: String,
        texturesDir: File?,
        forceWall: Boolean = false,
        roomHalfWidth: Float = 1.85f,
        roomHalfLength: Float = 1.85f,
    ): CapturedPlaneSegment? {
        val camBitmap = snapshotLastBitmap() ?: return null
        val cardinal = snapToCardinal(yawDegrees)
        try {
            return if (!forceWall && pitchDegrees < -24f) {
            val yawRad = Math.toRadians(yawDegrees.toDouble())
            val downAngle = Math.toRadians((-pitchDegrees).toDouble()).coerceIn(0.32, 1.35)
            val dist = (camY / kotlin.math.tan(downAngle)).toFloat().coerceIn(0.55f, 2.80f)
            val fx = camX + kotlin.math.sin(yawRad).toFloat() * dist
            val fz = camZ - kotlin.math.cos(yawRad).toFloat() * dist
            val sectorId = "fl_${(fx / 1.4f).roundToInt()}_${(fz / 1.4f).roundToInt()}"
            val appearance = SurfaceTextureExtractor.extractAppearanceAtCenter(
                bitmap = camBitmap,
                centerU = camBitmap.width / 2f,
                centerV = camBitmap.height / 2f,
                patchHalfPx = min(camBitmap.width, camBitmap.height) * 0.24f,
                texturesDir = texturesDir,
                fileKey = "ufloor_$sectorId",
            ) ?: return null

            val half = 0.90f
            CapturedPlaneSegment(
                id = sectorId,
                kind = SurfaceKind.FLOOR,
                centerX = round2(fx),
                centerY = 0f,
                centerZ = round2(fz),
                normalX = 0f,
                normalY = 1f,
                normalZ = 0f,
                widthMeters = 1.80f,
                heightMeters = 1.80f,
                rotationYDegrees = 0f,
                polygonXZ = listOf(
                    Point2D(round2(fx - half), round2(fz - half)),
                    Point2D(round2(fx + half), round2(fz - half)),
                    Point2D(round2(fx + half), round2(fz + half)),
                    Point2D(round2(fx - half), round2(fz + half)),
                ),
                dominantColorHex = appearance.dominantColorHex,
                roughness = appearance.roughness,
                texturePath = appearance.texturePath,
                lightIntensity = ambientIntensity,
                roomName = activeRoom,
                wallSide = null,
            )
        } else if (forceWall || pitchDegrees in -22f..28f) {
            val appearance = SurfaceTextureExtractor.extractAppearanceAtCenter(
                bitmap = camBitmap,
                centerU = camBitmap.width / 2f,
                centerV = camBitmap.height * 0.38f,
                patchHalfPx = min(camBitmap.width, camBitmap.height) * 0.25f,
                texturesDir = texturesDir,
                fileKey = "uwall_${activeRoom}_${cardinal.side}",
            ) ?: return null

            val wx: Float
            val wz: Float
            val segW: Float
            val nX: Float
            val nZ: Float
            when (cardinal.side) {
                "N" -> {
                    wx = camX * 0.25f; wz = camZ * 0.25f - roomHalfLength
                    segW = roomHalfWidth * 2f; nX = 0f; nZ = 1f
                }
                "S" -> {
                    wx = camX * 0.25f; wz = camZ * 0.25f + roomHalfLength
                    segW = roomHalfWidth * 2f; nX = 0f; nZ = -1f
                }
                "E" -> {
                    wx = camX * 0.25f + roomHalfWidth; wz = camZ * 0.25f
                    segW = roomHalfLength * 2f; nX = -1f; nZ = 0f
                }
                else -> { // "W"
                    wx = camX * 0.25f - roomHalfWidth; wz = camZ * 0.25f
                    segW = roomHalfLength * 2f; nX = 1f; nZ = 0f
                }
            }
            val halfW = segW / 2f
            val rad = Math.toRadians(cardinal.wallRotY.toDouble())
            val dx = kotlin.math.cos(rad).toFloat() * halfW
            val dz = kotlin.math.sin(rad).toFloat() * halfW

            CapturedPlaneSegment(
                id = "wall_${activeRoom}_${cardinal.side}",
                kind = SurfaceKind.WALL,
                centerX = round2(wx),
                centerY = 1.25f,
                centerZ = round2(wz),
                normalX = nX,
                normalY = 0f,
                normalZ = nZ,
                widthMeters = round2(segW),
                heightMeters = 2.50f,
                rotationYDegrees = cardinal.wallRotY,
                polygonXZ = listOf(
                    Point2D(round2(wx - dx), round2(wz - dz)),
                    Point2D(round2(wx + dx), round2(wz + dz)),
                ),
                dominantColorHex = appearance.dominantColorHex,
                roughness = appearance.roughness,
                texturePath = appearance.texturePath,
                lightIntensity = ambientIntensity,
                roomName = activeRoom,
                wallSide = cardinal.side,
            )
        } else {
            null
        }
        } finally {
            camBitmap.recycle()
        }
    }

    /**
     * Commits a live AI suggestion (or user-relabeled suggestion) straight into 2D/3D space,
     * cropping its exact normalized bounding box JPEG texture from the live camera frame.
     */
    fun commitSuggestionTo3D(
        suggestion: LiveSceneSuggestion,
        overrideCategory: ObjectCategory? = null,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        ambientIntensity: Float,
        activeRoom: String,
        texturesDir: File?,
        isWallStructureOverride: Boolean = false,
        isFloorStructureOverride: Boolean = false,
        roomHalfWidth: Float = 1.85f,
        roomHalfLength: Float = 1.85f,
    ): Pair<CapturedPlaneSegment?, ScannedObject3D?> {
        val targetCat = overrideCategory ?: suggestion.category
        if (isFloorStructureOverride || (overrideCategory == null && suggestion.surfaceKind == SurfaceKind.FLOOR)) {
            val floor = captureOrthogonalWallOrFloor(
                camX = camX, camY = camY, camZ = camZ,
                yawDegrees = yawDegrees, pitchDegrees = -42f,
                ambientIntensity = ambientIntensity,
                activeRoom = activeRoom, texturesDir = texturesDir,
                forceWall = false, roomHalfWidth = roomHalfWidth, roomHalfLength = roomHalfLength,
            )
            return floor to null
        }

        if (isWallStructureOverride || (overrideCategory == null && suggestion.surfaceKind == SurfaceKind.WALL && targetCat == ObjectCategory.UNKNOWN)) {
            val wall = captureOrthogonalWallOrFloor(
                camX = camX, camY = camY, camZ = camZ,
                yawDegrees = yawDegrees, pitchDegrees = 0f,
                ambientIntensity = ambientIntensity,
                activeRoom = activeRoom, texturesDir = texturesDir,
                forceWall = true, roomHalfWidth = roomHalfWidth, roomHalfLength = roomHalfLength,
            )
            return wall to null
        }

        val camBitmap = snapshotLastBitmap()
        val id = UUID.randomUUID().toString()
        val appearance = try {
            if (camBitmap != null) {
                val bmpBox = RectF(
                    suggestion.boxNorm.left * camBitmap.width,
                    suggestion.boxNorm.top * camBitmap.height,
                    suggestion.boxNorm.right * camBitmap.width,
                    suggestion.boxNorm.bottom * camBitmap.height,
                )
                SurfaceTextureExtractor.extractAppearanceFromBox(camBitmap, bmpBox, texturesDir, "sug_$id")
            } else null
        } finally {
            camBitmap?.recycle()
        }

        val fovH = horizontalFovDegrees(activeZoomRatio)
        val fovV = verticalFovDegrees(activeZoomRatio)
        val tanHalfV = kotlin.math.tan(Math.toRadians((fovV / 2f).toDouble())).toFloat()
        val tanHalfH = kotlin.math.tan(Math.toRadians((fovH / 2f).toDouble())).toFloat()

        val cardinal = snapToCardinal(yawDegrees)
        val isArchitectural = targetCat == ObjectCategory.DOOR || targetCat == ObjectCategory.WINDOW
        val normCenterX = suggestion.boxNorm.centerX() - 0.5f

        val ox: Float
        val oz: Float
        val oy: Float
        val rotY: Float
        val estW: Float
        val estH: Float
        val estD: Float
        if (isArchitectural) {
            // Snap Doors & Windows cleanly onto the nearest cardinal room wall with FOV-scaled position
            val alongOffset = (normCenterX * 2.8f * (fovH / 60f)).coerceIn(-roomHalfWidth + 0.55f, roomHalfWidth - 0.55f)
            when (cardinal.side) {
                "N" -> { ox = camX * 0.25f + alongOffset; oz = camZ * 0.25f - roomHalfLength + 0.04f }
                "S" -> { ox = camX * 0.25f - alongOffset; oz = camZ * 0.25f + roomHalfLength - 0.04f }
                "E" -> { ox = camX * 0.25f + roomHalfWidth - 0.04f; oz = camZ * 0.25f + alongOffset }
                else -> { ox = camX * 0.25f - roomHalfWidth + 0.04f; oz = camZ * 0.25f - alongOffset }
            }
            oy = if (targetCat == ObjectCategory.WINDOW) 1.0f else 0f
            rotY = cardinal.wallRotY
            estW = targetCat.defaultWidth
            estH = targetCat.defaultHeight
            estD = targetCat.defaultDepth
        } else {
            // True pinhole projection respecting active zoom FOV (0.5x ultrawide vs 1.0x standard)
            val boxH = suggestion.boxNorm.height().coerceIn(0.08f, 0.90f)
            val boxW = suggestion.boxNorm.width().coerceIn(0.08f, 0.92f)
            val estDist = (targetCat.defaultHeight / (2f * boxH * tanHalfV)).coerceIn(0.75f, 4.50f)
            val objYawRad = Math.toRadians((yawDegrees + normCenterX * fovH).toDouble())
            ox = camX + kotlin.math.sin(objYawRad).toFloat() * estDist
            oz = camZ - kotlin.math.cos(objYawRad).toFloat() * estDist
            oy = 0f
            rotY = cardinal.wallRotY
            estW = (2f * estDist * boxW * tanHalfH).coerceIn(targetCat.minWidth, targetCat.maxWidth)
            estH = (2f * estDist * boxH * tanHalfV).coerceIn(targetCat.minHeight, targetCat.maxHeight)
            estD = (targetCat.defaultDepth * (estW / targetCat.defaultWidth))
                .coerceIn(targetCat.defaultDepth * 0.65f, targetCat.defaultDepth * 1.40f)
        }

        val obj = ScannedObject3D(
            id = id,
            category = targetCat,
            displayName = targetCat.displayNamePt,
            confidence = suggestion.confidence.coerceAtLeast(0.60f),
            x = round2(ox),
            y = round2(oy),
            z = round2(oz),
            rotationYDegrees = rotY,
            widthMeters = round2(estW),
            depthMeters = round2(estD),
            heightMeters = round2(estH),
            roomName = activeRoom,
            detectionCount = 1,
            dominantColorHex = appearance?.dominantColorHex ?: suggestion.dominantColorHex,
            secondaryColorHex = appearance?.secondaryColorHex ?: suggestion.secondaryColorHex,
            roughness = appearance?.roughness ?: suggestion.roughness,
            texturePath = appearance?.texturePath,
            captureSource = if (suggestion.isFromMediaPipe) "IA_MEDIAPIPE" else "IA_AO_VIVO",
        )
        return null to obj
    }

    /**
     * Backward-compatible wrapper routing to clean orthogonal room wall/floor capture.
     */
    fun captureUniversalSector(
        sectorId: String,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        ambientIntensity: Float,
        activeRoom: String,
        texturesDir: File?,
    ): CapturedPlaneSegment? = captureOrthogonalWallOrFloor(
        camX = camX,
        camY = camY,
        camZ = camZ,
        yawDegrees = yawDegrees,
        pitchDegrees = pitchDegrees,
        ambientIntensity = ambientIntensity,
        activeRoom = activeRoom,
        texturesDir = texturesDir,
        forceWall = false,
    )

    /**
     * Projects a live MediaPipe detection into 3D space on non-ARCore devices using
     * IMU heading (yaw), tilt (pitch), and pinhole size scaling + real camera texture crop.
     */
    fun estimateObject3DFromAngles(
        detection: FrameDetection2D,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        activeRoom: String,
        texturesDir: File?,
    ): ScannedObject3D? = runCatching {
        val camBitmap = snapshotLastBitmap() ?: return null
        val box = detection.boundingBox
        val imgW = detection.imageWidth.coerceAtLeast(1).toFloat()
        val imgH = detection.imageHeight.coerceAtLeast(1).toFloat()
        val cat = detection.category

        val fovH = horizontalFovDegrees(activeZoomRatio)
        val fovV = verticalFovDegrees(activeZoomRatio)
        val tanHalfV = kotlin.math.tan(Math.toRadians((fovV / 2f).toDouble())).toFloat()
        val tanHalfH = kotlin.math.tan(Math.toRadians((fovH / 2f).toDouble())).toFloat()

        // Accurate depth-fused distance: prefer calibrated ARCore/LiteRT box median depth, fall back to zoom-adjusted pinhole
        val boxFracH = (box.height() / imgH).coerceIn(0.08f, 0.92f)
        val pinholeDist = (cat.defaultHeight / (2f * boxFracH * tanHalfV)).coerceIn(0.70f, 4.80f)
        val normBox = RectF(
            (box.left / imgW).coerceIn(0f, 1f),
            (box.top / imgH).coerceIn(0f, 1f),
            (box.right / imgW).coerceIn(0f, 1f),
            (box.bottom / imgH).coerceIn(0f, 1f),
        )
        val measuredDist = hybridDepthProvider.sampleBoxMedianDepthMeters(normBox)
        val estDist = if (measuredDist != null) {
            (0.75f * measuredDist + 0.25f * pinholeDist).coerceIn(0.55f, 5.40f)
        } else {
            pinholeDist
        }

        val normX = (box.centerX() / imgW) - 0.5f
        val objYawRad = Math.toRadians((yawDegrees + normX * fovH).toDouble())
        val ox = camX + kotlin.math.sin(objYawRad).toFloat() * estDist
        val oz = camZ - kotlin.math.cos(objYawRad).toFloat() * estDist

        val boxFracW = (box.width() / imgW).coerceIn(0.08f, 0.95f)
        val estW = (2f * estDist * boxFracW * tanHalfH).coerceIn(cat.minWidth, cat.maxWidth)
        val estH = (2f * estDist * boxFracH * tanHalfV).coerceIn(cat.minHeight, cat.maxHeight)
        val estD = (cat.defaultDepth * (estW / cat.defaultWidth)).coerceIn(cat.defaultDepth * 0.65f, cat.defaultDepth * 1.35f)

        val id = UUID.randomUUID().toString()
        val bmpBox = RectF(
            box.left * (camBitmap.width / imgW),
            box.top * (camBitmap.height / imgH),
            box.right * (camBitmap.width / imgW),
            box.bottom * (camBitmap.height / imgH),
        )
        val appearance = try {
            SurfaceTextureExtractor.extractAppearanceFromBox(camBitmap, bmpBox, texturesDir, "ump_$id")
        } finally {
            camBitmap.recycle()
        }

        val cardinalRot = snapToCardinal(yawDegrees).wallRotY
        ScannedObject3D(
            id = id,
            category = cat,
            displayName = cat.displayNamePt,
            confidence = detection.confidence,
            x = round2(ox),
            y = 0f,
            z = round2(oz),
            rotationYDegrees = cardinalRot,
            widthMeters = round2(estW),
            depthMeters = round2(estD),
            heightMeters = round2(estH),
            roomName = activeRoom,
            detectionCount = 1,
            dominantColorHex = appearance?.dominantColorHex,
            secondaryColorHex = appearance?.secondaryColorHex,
            roughness = appearance?.roughness ?: 0.65f,
            texturePath = appearance?.texturePath,
            captureSource = "CAMERAX+MEDIAPIPE",
        )
    }.getOrNull()

    /**
     * Allows user on ANY phone (no ARCore required) to tap directly on a real object in the live
     * CameraX feed to crop its real JPEG texture & RGB colors and place it in 3D via IMU angles.
     */
    fun captureObjectAtTapUniversal(
        screenX: Float,
        screenY: Float,
        viewWidth: Float,
        viewHeight: Float,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        activeRoom: String,
        texturesDir: File?,
    ): ScannedObject3D? {
        val camBitmap = snapshotLastBitmap() ?: return null
        val normX = (screenX / viewWidth.coerceAtLeast(1f)).coerceIn(0f, 1f)
        val normY = (screenY / viewHeight.coerceAtLeast(1f)).coerceIn(0f, 1f)

        val fovH = horizontalFovDegrees(activeZoomRatio)
        val fovV = verticalFovDegrees(activeZoomRatio)
        val yawOffsetDeg = (normX - 0.5f) * fovH
        val pitchOffsetDeg = (0.5f - normY) * fovV
        val totalPitchDeg = (pitchDegrees + pitchOffsetDeg).coerceIn(-80f, 35f)
        val dist = if (totalPitchDeg < -8f) {
            val downRad = Math.toRadians((-totalPitchDeg).toDouble()).coerceIn(0.16, 1.35)
            ((camY - 0.35f).coerceAtLeast(0.4f) / kotlin.math.tan(downRad)).toFloat().coerceIn(0.80f, 4.20f)
        } else {
            1.85f
        }

        val objYawRad = Math.toRadians((yawDegrees + yawOffsetDeg).toDouble())
        val ox = camX + kotlin.math.sin(objYawRad).toFloat() * dist
        val oz = camZ - kotlin.math.cos(objYawRad).toFloat() * dist

        val id = UUID.randomUUID().toString()
        val u = normX * camBitmap.width
        val v = normY * camBitmap.height
        val appearance = try {
            SurfaceTextureExtractor.extractAppearanceAtCenter(
                bitmap = camBitmap,
                centerU = u,
                centerV = v,
                patchHalfPx = min(camBitmap.width, camBitmap.height) * 0.14f,
                texturesDir = texturesDir,
                fileKey = "utap_$id",
            )
        } finally {
            camBitmap.recycle()
        }

        val approxH = if (totalPitchDeg > 5f) 1.45f else 0.78f
        val cat = inferCategoryFromDimensions(0.75f, 0.65f, approxH)
        return ScannedObject3D(
            id = id,
            category = cat,
            displayName = cat.displayNamePt,
            confidence = 0.75f,
            x = round2(ox),
            y = 0f,
            z = round2(oz),
            rotationYDegrees = snapToCardinal(yawDegrees).wallRotY,
            widthMeters = 0.75f,
            depthMeters = 0.65f,
            heightMeters = approxH,
            roomName = activeRoom,
            detectionCount = 1,
            dominantColorHex = appearance?.dominantColorHex,
            secondaryColorHex = appearance?.secondaryColorHex,
            roughness = appearance?.roughness ?: 0.65f,
            texturePath = appearance?.texturePath,
            captureSource = "CAMERAX+SENSORES",
        )
    }

    fun release() {
        runCatching { objectDetector?.close() }
        objectDetector = null
        runCatching { hybridDepthProvider.close() }
        synchronized(bitmapLock) {
            lastCameraBitmap?.recycle()
            lastCameraBitmap = null
        }
        isProcessing.set(false)
    }

    private fun samplePlaneAppearance(
        frame: Frame,
        camBitmap: Bitmap,
        wx: Float,
        wy: Float,
        wz: Float,
        texturesDir: File?,
        key: String,
    ): SurfaceAppearance? {
        val uv = SurfaceTextureExtractor.projectWorldPointToImage(
            frame, wx, wy, wz, camBitmap.width, camBitmap.height,
        ) ?: return null
        val patchHalf = min(camBitmap.width, camBitmap.height) * 0.12f
        return SurfaceTextureExtractor.extractAppearanceAtCenter(
            bitmap = camBitmap,
            centerU = uv[0],
            centerV = uv[1],
            patchHalfPx = patchHalf,
            texturesDir = texturesDir,
            fileKey = key,
        )
    }

    private fun sampleDepthMetersAt(frame: Frame, normU: Float, normV: Float): Float? = runCatching {
        frame.acquireDepthImage16Bits().use { depthImg ->
            val plane = depthImg.planes[0]
            val u = (normU * depthImg.width).roundToInt().coerceIn(0, depthImg.width - 1)
            val v = (normV * depthImg.height).roundToInt().coerceIn(0, depthImg.height - 1)
            val byteIndex = v * plane.rowStride + u * plane.pixelStride
            val buf = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            if (byteIndex + 1 >= buf.limit()) return null
            val mm = buf.getShort(byteIndex).toInt() and 0xFFFF
            if (mm <= 200 || mm > 12000) null else mm / 1000f
        }
    }.getOrNull()

    private fun extractWorldPolygonXZ(plane: Plane): List<Point2D> = runCatching {
        val pose = plane.centerPose
        val poly = plane.polygon
        val count = poly.limit() / 2
        val pts = mutableListOf<Point2D>()
        for (i in 0 until count) {
            val lx = poly.get(i * 2)
            val lz = poly.get(i * 2 + 1)
            val w = pose.transformPoint(floatArrayOf(lx, 0f, lz))
            pts += Point2D(round2(w[0]), round2(w[2]))
        }
        pts
    }.getOrDefault(emptyList())

    private fun inferCategoryFromDimensions(width: Float, depth: Float, height: Float): ObjectCategory {
        val maxSide = max(width, depth)
        val minSide = min(width, depth)
        val area = width * depth
        return when {
            height in 0.35f..0.72f && maxSide >= 1.65f && minSide >= 1.15f -> ObjectCategory.BED
            height in 0.35f..0.60f && maxSide >= 1.20f && minSide in 0.55f..1.10f -> ObjectCategory.SOFA
            height in 0.65f..0.90f && area >= 0.70f -> ObjectCategory.DINING_TABLE
            height in 0.65f..0.90f && maxSide >= 0.90f && minSide in 0.42f..0.75f -> ObjectCategory.DESK
            height in 0.38f..0.62f && maxSide <= 0.75f -> ObjectCategory.CHAIR
            height >= 1.40f && maxSide <= 1.05f -> ObjectCategory.REFRIGERATOR
            height >= 1.40f -> ObjectCategory.WARDROBE
            height in 0.75f..1.25f && area >= 0.30f -> ObjectCategory.COUNTER
            else -> ObjectCategory.UNKNOWN
        }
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

    data class CardinalInfo(val side: String, val wallRotY: Float)

    companion object {
        const val OBJECT_DETECTION_ENABLED = true
        const val MODEL_ASSET_NAME = "efficientdet_lite0.tflite"
        const val SCORE_THRESHOLD = 0.46f
        const val MAX_RESULTS = 6
        const val INFERENCE_INTERVAL_MS = 260L
        const val SURFACE_SAMPLE_INTERVAL_MS = 200L
        const val LIVE_SCENE_INTERVAL_MS = 180L
        const val VIDEO_MAP_INTERVAL_MS = 180L
        const val AR_DEPTH_INTERVAL_MS = 140L
        const val MEDIAPIPE_STALE_MS = 1100L
        const val SPATIAL_NMS_RADIUS_METERS = 0.85f
        const val MAX_ROOM_OBJECTS = 24

        fun horizontalFovDegrees(zoomRatio: Float): Float {
            val z = zoomRatio.coerceIn(0.45f, 4.0f)
            val halfRad = kotlin.math.atan(kotlin.math.tan(Math.toRadians(30.0)) / z)
            return Math.toDegrees(halfRad * 2.0).toFloat().coerceIn(22f, 118f)
        }

        fun verticalFovDegrees(zoomRatio: Float): Float {
            val z = zoomRatio.coerceIn(0.45f, 4.0f)
            val halfRad = kotlin.math.atan(kotlin.math.tan(Math.toRadians(23.0)) / z)
            return Math.toDegrees(halfRad * 2.0).toFloat().coerceIn(18f, 98f)
        }

        fun snapToCardinal(yawDegrees: Float): CardinalInfo {
            val norm = ((yawDegrees % 360f) + 360f) % 360f
            return when {
                norm >= 315f || norm < 45f -> CardinalInfo("N", 0f)
                norm in 45f..135f -> CardinalInfo("E", 90f)
                norm in 135f..225f -> CardinalInfo("S", 180f)
                else -> CardinalInfo("W", 270f)
            }
        }

        /**
         * 3D Spatial Non-Maximum Suppression (NMS):
         * Fuses duplicate detections by weighted average and prevents object spam ("50 obj" bug).
         */
        fun mergeWithSpatialNms(
            existing: List<ScannedObject3D>,
            candidate: ScannedObject3D,
            radiusMeters: Float = SPATIAL_NMS_RADIUS_METERS,
        ): List<ScannedObject3D> {
            val effectiveRadius = when (candidate.category) {
                ObjectCategory.CHAIR, ObjectCategory.PLANT -> minOf(radiusMeters, 0.62f)
                ObjectCategory.BICYCLE, ObjectCategory.SOFA, ObjectCategory.BED, ObjectCategory.DINING_TABLE -> maxOf(radiusMeters, 1.05f)
                else -> radiusMeters
            }
            val matchIndex = existing.indexOfFirst { item ->
                val dist = hypot((item.x - candidate.x).toDouble(), (item.z - candidate.z).toDouble())
                (item.category == candidate.category && dist < effectiveRadius) ||
                    (item.captureSource != candidate.captureSource && dist < 0.52)
            }
            if (matchIndex < 0) {
                if (existing.size >= MAX_ROOM_OBJECTS) return existing
                return existing + candidate
            }

            val current = existing[matchIndex]
            val prevW = current.detectionCount.toFloat()
            val totalW = prevW + 1f

            // Prefer MediaPipe semantic category or USER_TAP label over generic geometric label
            val preferCandidateCat = (candidate.captureSource.contains("MEDIAPIPE") && !current.captureSource.contains("MEDIAPIPE")) ||
                (candidate.captureSource == "TOQUE_AR" && current.captureSource == "ARCORE_PLANE+DEPTH") ||
                candidate.confidence > current.confidence + 0.08f

            val fused = current.copy(
                category = if (preferCandidateCat) candidate.category else current.category,
                displayName = if (preferCandidateCat) candidate.displayName else current.displayName,
                confidence = maxOf(current.confidence, ((current.confidence * prevW) + candidate.confidence) / totalW),
                x = round2(((current.x * prevW) + candidate.x) / totalW),
                y = round2(((current.y * prevW) + candidate.y) / totalW),
                z = round2(((current.z * prevW) + candidate.z) / totalW),
                widthMeters = round2(((current.widthMeters * prevW) + candidate.widthMeters) / totalW),
                depthMeters = round2(((current.depthMeters * prevW) + candidate.depthMeters) / totalW),
                heightMeters = round2(((current.heightMeters * prevW) + candidate.heightMeters) / totalW),
                detectionCount = current.detectionCount + 1,
                dominantColorHex = candidate.dominantColorHex ?: current.dominantColorHex,
                secondaryColorHex = candidate.secondaryColorHex ?: current.secondaryColorHex,
                roughness = if (candidate.dominantColorHex != null) candidate.roughness else current.roughness,
                texturePath = candidate.texturePath ?: current.texturePath,
                captureSource = if (preferCandidateCat) candidate.captureSource else current.captureSource,
            )

            return existing.toMutableList().apply { set(matchIndex, fused) }
        }

        private fun round2(value: Float): Float = (value * 100f).roundToInt() / 100f
    }
}
