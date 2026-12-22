package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.ai.AmbientLightData
import com.example.ai.FrameDetection2D
import com.example.ai.Object3DTracker
import com.example.ai.RealFrameSnapshot
import com.example.ai.TrackerStatus
import com.example.model.CapturedPlaneSegment
import com.example.model.Point3D
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import com.example.model.WifiPoint
import com.example.sensor.UniversalSensorEngine
import com.example.sensor.UniversalSensorPose
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.BlueprintGrid
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceGlassLight
import com.example.ui.theme.SurfaceWhite
import com.example.ui.theme.WallOuter
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.TrackingState
import io.github.sceneview.ar.ARScene
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.node.SphereNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LiveArScanScreen(
    uiState: ScanUiState,
    viewModel: ScanViewModel,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = viewModel::navigateBack)
    val context = LocalContext.current

    var hasCameraPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasLocationPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val tracker = remember(context) {
        Object3DTracker(context) { dets ->
            viewModel.updateLiveDetections(dets)
        }
    }
    val trackerStatus by tracker.status.collectAsState()

    val sensorEngine = remember(context) { UniversalSensorEngine(context) }
    val universalPose by sensorEngine.pose.collectAsState()

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPerm = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasLocationPerm = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun checkArCoreAvailability() {
        val isArCorePackageInstalled = runCatching {
            context.packageManager.getPackageInfo("com.google.ar.core", 0)
            true
        }.getOrDefault(false)

        val isSupportedInstalled = if (isArCorePackageInstalled) {
            runCatching {
                ArCoreApk.getInstance().checkAvailability(context) ==
                    ArCoreApk.Availability.SUPPORTED_INSTALLED
            }.getOrDefault(false)
        } else {
            false
        }
        viewModel.setArAvailable(isSupportedInstalled)
    }

    LaunchedEffect(Unit) {
        tracker.initialize()
        checkArCoreAvailability()
        sensorEngine.resetOrigin()
        if (!hasCameraPerm || !hasLocationPerm) {
            permLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
            )
        }
    }

    LaunchedEffect(trackerStatus) {
        viewModel.updateTrackerStatus(trackerStatus)
    }

    // Activate universal IMU + step + light sensors automatically whenever ARCore is absent
    DisposableEffect(uiState.arAvailable, hasCameraPerm) {
        if (hasCameraPerm && !uiState.arAvailable) {
            sensorEngine.start()
        } else {
            sensorEngine.stop()
        }
        onDispose { sensorEngine.stop() }
    }

    DisposableEffect(Unit) {
        onDispose { tracker.release() }
    }

    val isUsingArCore = hasCameraPerm && uiState.arAvailable
    val isUsingUniversal = hasCameraPerm && !uiState.arAvailable

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight),
    ) {
        // 1. Dual-Engine Live Camera:
        //    - ARCore (when installed & supported)
        //    - Universal CameraX + IMU + Light + Step + Wi-Fi (on ALL other Android devices!)
        when {
            isUsingArCore -> {
                AutoArCameraLayer(
                    uiState = uiState,
                    tracker = tracker,
                    viewModel = viewModel,
                )
            }

            isUsingUniversal -> {
                UniversalCameraSensorLayer(
                    uiState = uiState,
                    pose = universalPose,
                    tracker = tracker,
                    viewModel = viewModel,
                )
            }

            else -> {
                PermissionNeededPanel(
                    onRequestPermissions = {
                        permLauncher.launch(
                            arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
                        )
                    },
                    onBack = viewModel::navigateBack,
                )
            }
        }

        // 2. Floating bounding labels on live MediaPipe AI detections (both engines!)
        if (uiState.liveDetections.isNotEmpty()) {
            MinimalDetectionOverlay(
                detections = uiState.liveDetections,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. Minimal floating top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                color = SurfaceGlassLight,
                shape = CircleShape,
                border = BorderStroke(1.dp, HairlineBorder),
            ) {
                IconButton(
                    onClick = viewModel::navigateBack,
                    modifier = Modifier.testTag("scan_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.btn_cancel),
                        tint = InkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            LiveAutoStatusPill(
                isUsingArCore = isUsingArCore,
                activeRoom = uiState.activeRoom,
                objectCount = uiState.scannedObjects.size,
                wallCount = uiState.wallPlanes.size,
                hasCamera = hasCameraPerm,
            )

            Spacer(Modifier.size(48.dp))
        }

        // Sensor telemetry pills reflecting the ACTUAL active engine
        if (hasCameraPerm) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 66.dp, start = 12.dp, end = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isUsingArCore) {
                    SensorChip(label = "ARCore", active = true)
                    SensorChip(label = "Pisos ${uiState.floorPlanes.size}", active = uiState.floorPlanes.isNotEmpty())
                    SensorChip(label = "Paredes ${uiState.wallPlanes.size}", active = uiState.wallPlanes.isNotEmpty())
                    SensorChip(label = if (uiState.usedDepthApi) "Depth" else "Depth —", active = uiState.usedDepthApi)
                } else {
                    SensorChip(label = "Câmera+IMU", active = true)
                    SensorChip(label = String.format(Locale.US, "%.0f°", universalPose.yawDegrees), active = universalPose.hasOrientationSensor)
                    SensorChip(label = "Passos ${universalPose.stepCount}", active = universalPose.stepCount > 0)
                    SensorChip(
                        label = universalPose.ambientLux?.let { "${it.toInt()} lx" } ?: "Luz —",
                        active = universalPose.hasLightSensor,
                    )
                }
                SensorChip(
                    label = if (uiState.wifiReading.isConnected && uiState.wifiReading.rssiDbm != null) {
                        "${uiState.wifiReading.rssiDbm}dBm"
                    } else "Sem Wi-Fi",
                    active = uiState.wifiReading.isConnected,
                )
            }
        }

        // Discrete notice when optional .tflite model isn't bundled in assets/
        AnimatedVisibility(
            visible = hasCameraPerm && uiState.trackerStatus is TrackerStatus.ModelMissing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 100.dp, start = 24.dp, end = 24.dp),
        ) {
            Surface(
                color = SurfaceGlassLight,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, HairlineBorder),
            ) {
                Text(
                    text = stringResource(R.string.model_missing_short),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                    color = InkSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // 4. Live 2D mini-map built from REAL captured floors, walls, trajectory, and objects
        val hasRealData = uiState.floorPlanes.isNotEmpty() ||
            uiState.wallPlanes.isNotEmpty() ||
            uiState.scannedObjects.isNotEmpty() ||
            uiState.trajectory.isNotEmpty()

        if (hasRealData) {
            LiveMiniMapCard(
                floors = uiState.floorPlanes,
                walls = uiState.wallPlanes,
                trajectory = uiState.trajectory,
                wifiPoints = uiState.wifiPoints,
                objects = uiState.scannedObjects,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 16.dp, bottom = 108.dp),
            )
        }

        // 5. Floating Controls (both ARCore and Universal CameraX+Sensors modes!)
        if (hasCameraPerm) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 18.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = SurfaceGlassLight,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, HairlineBorder),
                ) {
                    Text(
                        text = if (isUsingArCore) {
                            "Toque em um objeto na câmera p/ capturar textura e medidas"
                        } else {
                            "Gire 360° ou toque na câmera p/ capturar paredes e objetos"
                        },
                        style = MonoMetricSmall.copy(fontSize = 10.sp),
                        color = InkSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isUsingUniversal) {
                        OutlinedButton(
                            onClick = {
                                val texturesDir = viewModel.activeTexturesDir()
                                val seg = tracker.captureUniversalSector(
                                    sectorId = "manual_${UUID.randomUUID().toString().take(8)}",
                                    camX = universalPose.x,
                                    camY = universalPose.y,
                                    camZ = universalPose.z,
                                    yawDegrees = universalPose.yawDegrees,
                                    pitchDegrees = universalPose.pitchDegrees,
                                    ambientIntensity = universalPose.ambientIntensity,
                                    activeRoom = uiState.activeRoom,
                                    texturesDir = texturesDir,
                                )
                                if (seg != null) {
                                    viewModel.onCameraPoseUpdated(universalPose.x, universalPose.y, universalPose.z)
                                    viewModel.applyRealSpatialSnapshot(
                                        RealFrameSnapshot(
                                            floors = if (seg.kind == SurfaceKind.FLOOR) listOf(seg) else emptyList(),
                                            walls = if (seg.kind == SurfaceKind.WALL) listOf(seg) else emptyList(),
                                            planeObjects = emptyList(),
                                            pointCloudSamples = emptyList(),
                                            ambientLight = AmbientLightData(universalPose.ambientIntensity, "#FFFFFF"),
                                            usedDepthApi = false,
                                            trackingFloorY = 0f,
                                        ),
                                    )
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, HairlineBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = SurfaceGlassLight,
                                contentColor = InkPrimary,
                            ),
                            modifier = Modifier
                                .height(56.dp)
                                .testTag("capture_surface_button"),
                        ) {
                            Icon(Icons.Filled.CameraAlt, stringResource(R.string.btn_capture_surface), modifier = Modifier.size(18.dp))
                        }
                    }

                    Button(
                        onClick = viewModel::finishMappingAndOpenViewer,
                        enabled = hasRealData,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = InkPrimary,
                            contentColor = SurfaceWhite,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(56.dp)
                            .testTag("finish_mapping_button"),
                    ) {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.btn_finish_mapping),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SensorChip(label: String, active: Boolean) {
    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(50.dp),
        border = BorderStroke(1.dp, if (active) AccentEmerald.copy(alpha = 0.55f) else HairlineBorder),
    ) {
        Text(
            text = label,
            style = MonoMetricSmall.copy(fontSize = 9.5.sp),
            color = if (active) InkPrimary else InkSecondary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun LiveAutoStatusPill(
    isUsingArCore: Boolean,
    activeRoom: String,
    objectCount: Int,
    wallCount: Int,
    hasCamera: Boolean,
) {
    val infinite = rememberInfiniteTransition(label = "dot")
    val alpha by infinite.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulseAlpha",
    )

    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(50.dp),
        border = BorderStroke(1.dp, HairlineBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background((if (isUsingArCore) AccentBlue else AccentEmerald).copy(alpha = alpha)),
            )
            Text(
                text = if (!hasCamera) {
                    "Permissão necessária"
                } else if (wallCount > 0 || objectCount > 0) {
                    "$activeRoom · $wallCount par · $objectCount obj"
                } else {
                    stringResource(R.string.scanning_auto_label)
                },
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                color = InkPrimary,
            )
        }
    }
}

/**
 * Universal NON-ARCore engine: CameraX live preview + ImageAnalysis + RotationVector +
 * LinearAcceleration Step Dead-Reckoning + Light Sensor + Wi-Fi + Real JPEG Texture Sweep.
 */
@Composable
private fun UniversalCameraSensorLayer(
    uiState: ScanUiState,
    pose: UniversalSensorPose,
    tracker: Object3DTracker,
    viewModel: ScanViewModel,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val texturesDir = remember(uiState.activeScanId) { viewModel.activeTexturesDir() }
    val capturedSectors = remember(uiState.activeScanId) { mutableSetOf<String>() }
    var lastAutoSweepMs by remember { mutableStateOf(0L) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    // Update trajectory & real Wi-Fi on every real step or sensor update
    LaunchedEffect(pose.x, pose.z, pose.stepCount) {
        viewModel.onCameraPoseUpdated(pose.x, pose.y, pose.z)
    }

    // Automatic 360° real wall & floor texture sweep as the user rotates the phone
    LaunchedEffect(pose.yawDegrees, pose.pitchDegrees, pose.stepCount) {
        val now = SystemClock.uptimeMillis()
        if (now - lastAutoSweepMs < 650L) return@LaunchedEffect

        val yawBucket = ((pose.yawDegrees / 36f).toInt()) % 10
        val posBucketX = (pose.x / 1.5f).toInt()
        val posBucketZ = (pose.z / 1.5f).toInt()
        val kindTag = if (pose.pitchDegrees < -25f) "fl" else "wl"
        val sectorKey = "${kindTag}_${posBucketX}_${posBucketZ}_$yawBucket"

        if (sectorKey !in capturedSectors) {
            val seg = tracker.captureUniversalSector(
                sectorId = sectorKey,
                camX = pose.x,
                camY = pose.y,
                camZ = pose.z,
                yawDegrees = pose.yawDegrees,
                pitchDegrees = pose.pitchDegrees,
                ambientIntensity = pose.ambientIntensity,
                activeRoom = uiState.activeRoom,
                texturesDir = texturesDir,
            )
            if (seg != null) {
                capturedSectors.add(sectorKey)
                lastAutoSweepMs = now
                viewModel.applyRealSpatialSnapshot(
                    RealFrameSnapshot(
                        floors = if (seg.kind == SurfaceKind.FLOOR) listOf(seg) else emptyList(),
                        walls = if (seg.kind == SurfaceKind.WALL) listOf(seg) else emptyList(),
                        planeObjects = emptyList(),
                        pointCloudSamples = emptyList(),
                        ambientLight = AmbientLightData(pose.ambientIntensity, "#FFFFFF"),
                        usedDepthApi = false,
                        trackingFloorY = 0f,
                    ),
                )
            }
        }

        // Fuse live MediaPipe detections (if .tflite exists) using real IMU angles
        uiState.liveDetections.forEach { det ->
            tracker.estimateObject3DFromAngles(
                detection = det,
                camX = pose.x,
                camY = pose.y,
                camZ = pose.z,
                yawDegrees = pose.yawDegrees,
                pitchDegrees = pose.pitchDegrees,
                activeRoom = uiState.activeRoom,
                texturesDir = texturesDir,
            )?.let { obj ->
                viewModel.registerDetectedObject3D(obj)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(pose.x, pose.z, pose.yawDegrees, pose.pitchDegrees, uiState.activeRoom) {
                detectTapGestures { tap ->
                    val captured = tracker.captureObjectAtTapUniversal(
                        screenX = tap.x,
                        screenY = tap.y,
                        viewWidth = size.width.toFloat(),
                        viewHeight = size.height.toFloat(),
                        camX = pose.x,
                        camY = pose.y,
                        camZ = pose.z,
                        yawDegrees = pose.yawDegrees,
                        pitchDegrees = pose.pitchDegrees,
                        activeRoom = uiState.activeRoom,
                        texturesDir = texturesDir,
                    )
                    if (captured != null) {
                        viewModel.registerDetectedObject3D(captured)
                    }
                }
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val previewView = PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    runCatching {
                        val cameraProvider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                            .also { imgAnalysis ->
                                imgAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
                                    runCatching {
                                        val bmp = imageProxy.toBitmap()
                                        val rotDeg = imageProxy.imageInfo.rotationDegrees.toFloat()
                                        val upright = if (rotDeg != 0f) {
                                            val m = Matrix().apply { postRotate(rotDeg) }
                                            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true).also {
                                                if (it !== bmp) bmp.recycle()
                                            }
                                        } else bmp
                                        tracker.analyzeBitmap(upright)
                                        upright.recycle()
                                    }
                                    imageProxy.close()
                                }
                            }

                        cameraProvider.unbindAll()
                        cameraProvider.bindToLifecycle(
                            lifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview,
                            analysis,
                        )
                    }.onFailure { err ->
                        cameraError = err.localizedMessage ?: "Câmera indisponível"
                    }
                }, ContextCompat.getMainExecutor(ctx))
                previewView
            },
        )

        // Subtle center reticle for accurate tap-to-capture
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            drawCircle(SurfaceWhite.copy(alpha = 0.7f), radius = 14.dp.toPx(), center = c, style = Stroke(1.5.dp.toPx()))
            drawCircle(AccentEmerald, radius = 2.5.dp.toPx(), center = c)
        }

        cameraError?.let { err ->
            Surface(
                color = SurfaceWhite,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.align(Alignment.Center).padding(24.dp),
            ) {
                Text(
                    text = "Erro ao abrir câmera: $err",
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun AutoArCameraLayer(
    uiState: ScanUiState,
    tracker: Object3DTracker,
    viewModel: ScanViewModel,
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)
    val childNodes = rememberNodes()

    var latestFrame by remember { mutableStateOf<Frame?>(null) }
    var lastSnapshotMs by remember { mutableStateOf(0L) }
    val texturesDir = remember(uiState.activeScanId) { viewModel.activeTexturesDir() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(uiState.activeRoom, uiState.floorY) {
                detectTapGestures { tap ->
                    val frame = latestFrame ?: return@detectTapGestures
                    val captured = tracker.captureObjectAtTap(
                        frame = frame,
                        screenX = tap.x,
                        screenY = tap.y,
                        viewWidth = size.width.toFloat(),
                        viewHeight = size.height.toFloat(),
                        activeRoom = uiState.activeRoom,
                        floorY = uiState.floorY,
                        texturesDir = texturesDir,
                    )
                    if (captured != null) {
                        viewModel.registerDetectedObject3D(captured)
                    }
                }
            },
    ) {
        ARScene(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            materialLoader = materialLoader,
            planeRenderer = true,
            childNodes = childNodes,
            sessionConfiguration = { session, config ->
                config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                config.lightEstimationMode = Config.LightEstimationMode.ENVIRONMENTAL_HDR
                config.depthMode = if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                    Config.DepthMode.AUTOMATIC
                } else {
                    Config.DepthMode.DISABLED
                }
            },
            onSessionUpdated = { session, frame ->
                latestFrame = frame
                if (frame.camera.trackingState == TrackingState.TRACKING) {
                    val pose = frame.camera.pose
                    val newWifi = viewModel.onCameraPoseUpdated(pose.tx(), pose.ty(), pose.tz())
                    if (newWifi != null) {
                        runCatching {
                            val anchor = session.createAnchor(pose)
                            val anchorNode = AnchorNode(engine = engine, anchor = anchor)
                            val sphere = SphereNode(
                                engine = engine,
                                radius = 0.055f,
                                materialInstance = materialLoader.createColorInstance(
                                    color = SpatialCatalog.signalColor(newWifi.rssiDbm).copy(alpha = 0.72f),
                                    metallic = 0.05f,
                                    roughness = 0.35f,
                                ),
                            )
                            anchorNode.addChildNode(sphere)
                            childNodes += anchorNode
                        }
                    }

                    tracker.analyzeFrame(frame)

                    val now = SystemClock.uptimeMillis()
                    if (now - lastSnapshotMs >= 650L) {
                        lastSnapshotMs = now
                        val snapshot = tracker.captureRealSpatialSnapshot(
                            session = session,
                            frame = frame,
                            activeRoom = uiState.activeRoom,
                            texturesDir = texturesDir,
                            existingFloorTextures = viewModel.existingFloorTextureMap(),
                            existingWallTextures = viewModel.existingWallTextureMap(),
                            existingObjTextures = viewModel.existingObjTextureMap(),
                        )
                        viewModel.applyRealSpatialSnapshot(snapshot)
                    }

                    uiState.liveDetections.forEach { det ->
                        tracker.estimateObject3DFromFrame(
                            detection = det,
                            frame = frame,
                            activeRoom = uiState.activeRoom,
                            floorY = uiState.floorY,
                            texturesDir = texturesDir,
                        )?.let { candidate ->
                            viewModel.registerDetectedObject3D(candidate)
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun MinimalDetectionOverlay(
    detections: List<FrameDetection2D>,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = SurfaceWhite,
    )

    Canvas(modifier = modifier) {
        detections.forEach { det ->
            val sx = size.width / det.imageWidth.coerceAtLeast(1)
            val sy = size.height / det.imageHeight.coerceAtLeast(1)
            val left = (det.boundingBox.left * sx).coerceIn(0f, size.width)
            val top = (det.boundingBox.top * sy).coerceIn(0f, size.height)
            val w = (det.boundingBox.width() * sx).coerceAtLeast(24f)
            val h = (det.boundingBox.height() * sy).coerceAtLeast(24f)

            drawRoundRect(
                color = AccentBlue,
                topLeft = Offset(left, top),
                size = Size(w, h),
                cornerRadius = CornerRadius(12f, 12f),
                style = Stroke(width = 2.dp.toPx()),
            )

            val label = String.format(Locale.US, "%s · %.0f%%", det.category.displayNamePt, det.confidence * 100f)
            val m = textMeasurer.measure(label, style = labelStyle)
            val pillTop = (top - m.size.height - 16f).coerceAtLeast(12f)
            drawRoundRect(
                color = InkPrimary.copy(alpha = 0.88f),
                topLeft = Offset(left, pillTop),
                size = Size(m.size.width + 18f, m.size.height + 10f),
                cornerRadius = CornerRadius(8f, 8f),
            )
            drawText(m, topLeft = Offset(left + 9f, pillTop + 5f))
        }
    }
}

@Composable
private fun LiveMiniMapCard(
    floors: List<CapturedPlaneSegment>,
    walls: List<CapturedPlaneSegment>,
    trajectory: List<Point3D>,
    wifiPoints: List<WifiPoint>,
    objects: List<ScannedObject3D>,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = modifier.size(width = 120.dp, height = 120.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val xs = mutableListOf<Float>()
            val zs = mutableListOf<Float>()
            floors.forEach { fl -> xs.add(fl.centerX); zs.add(fl.centerZ) }
            walls.forEach { w -> xs.add(w.centerX); zs.add(w.centerZ) }
            trajectory.forEach { p -> xs.add(p.x); zs.add(p.z) }
            objects.forEach { o -> xs.add(o.x); zs.add(o.z) }

            val minX = (xs.minOrNull() ?: 0f) - 0.8f
            val maxX = (xs.maxOrNull() ?: 2f) + 0.8f
            val minZ = (zs.minOrNull() ?: 0f) - 0.8f
            val maxZ = (zs.maxOrNull() ?: 2f) + 0.8f
            val span = maxOf(maxX - minX, maxZ - minZ, 2f)
            val scale = minOf(size.width, size.height) / span
            val cx = (minX + maxX) / 2f
            val cz = (minZ + maxZ) / 2f

            fun mapPt(wx: Float, wz: Float) = Offset(
                size.width / 2f + (wx - cx) * scale,
                size.height / 2f + (wz - cz) * scale,
            )

            floors.forEach { fl ->
                if (fl.polygonXZ.size >= 3) {
                    val path = Path().apply {
                        val first = mapPt(fl.polygonXZ[0].x, fl.polygonXZ[0].z)
                        moveTo(first.x, first.y)
                        fl.polygonXZ.drop(1).forEach { pt ->
                            val o = mapPt(pt.x, pt.z)
                            lineTo(o.x, o.y)
                        }
                        close()
                    }
                    val fill = SpatialCatalog.parseColorHex(fl.dominantColorHex, Color(0xFFE2E8F0)).copy(alpha = 0.45f)
                    drawPath(path, fill)
                }
            }

            if (trajectory.size >= 2) {
                val path = Path().apply {
                    val f = mapPt(trajectory[0].x, trajectory[0].z)
                    moveTo(f.x, f.y)
                    trajectory.drop(1).forEach { pt ->
                        val o = mapPt(pt.x, pt.z)
                        lineTo(o.x, o.y)
                    }
                }
                drawPath(path, AccentBlue.copy(alpha = 0.5f), style = Stroke(1.5.dp.toPx()))
            }

            wifiPoints.forEach { pt ->
                drawCircle(
                    color = SpatialCatalog.signalColor(pt.rssiDbm).copy(alpha = 0.7f),
                    radius = 2.8.dp.toPx(),
                    center = mapPt(pt.x, pt.z),
                )
            }

            walls.forEach { wall ->
                val rad = Math.toRadians(wall.rotationYDegrees.toDouble())
                val dx = cos(rad).toFloat() * wall.widthMeters / 2f
                val dz = sin(rad).toFloat() * wall.widthMeters / 2f
                drawLine(
                    color = WallOuter,
                    start = mapPt(wall.centerX - dx, wall.centerZ - dz),
                    end = mapPt(wall.centerX + dx, wall.centerZ + dz),
                    strokeWidth = 2.dp.toPx(),
                )
            }

            objects.forEach { obj ->
                val p = mapPt(obj.x, obj.z)
                val w = (obj.widthMeters * scale).coerceAtLeast(6f)
                val d = (obj.depthMeters * scale).coerceAtLeast(6f)
                val col = SpatialCatalog.parseColorHex(obj.dominantColorHex, WallOuter)
                drawRect(
                    color = col,
                    topLeft = Offset(p.x - w / 2f, p.y - d / 2f),
                    size = Size(w, d),
                )
            }
        }
    }
}

@Composable
private fun PermissionNeededPanel(
    onRequestPermissions: () -> Unit,
    onBack: () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(CanvasLight)
            val step = 36.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(BlueprintGrid, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(BlueprintGrid, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += step
            }
        }

        Surface(
            color = SurfaceWhite,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 28.dp),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.permission_needed_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = InkPrimary,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.permission_needed_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onRequestPermissions,
                    colors = ButtonDefaults.buttonColors(containerColor = InkPrimary, contentColor = SurfaceWhite),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("grant_permissions_button"),
                ) {
                    Text(stringResource(R.string.btn_grant_permissions))
                }
                OutlinedButton(
                    onClick = onBack,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text(stringResource(R.string.btn_back), color = InkPrimary)
                }
            }
        }
    }
}
