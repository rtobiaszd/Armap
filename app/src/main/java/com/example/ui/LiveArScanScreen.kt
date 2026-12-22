package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import com.example.ai.LiveSceneSuggestion
import com.example.ai.MeshPatchOverlay
import com.example.ai.Object3DTracker
import com.example.ai.RealFrameSnapshot
import com.example.ai.VideoRayHit
import com.example.ai.TrackerStatus
import com.example.model.CapturedPlaneSegment
import com.example.model.ObjectCategory
import com.example.model.Point3D
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import com.example.model.TerrainType
import com.example.model.WifiPoint
import com.example.sensor.UniversalSensorEngine
import com.example.sensor.UniversalSensorPose
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.BlueprintGrid
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.DoorArc
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceGlassLight
import com.example.ui.theme.SurfaceSoft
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
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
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
    val liveSuggestions by tracker.liveSuggestions.collectAsState()
    val archMesh by tracker.archMeshResult.collectAsState()

    val sensorEngine = remember(context) { UniversalSensorEngine(context) }
    val universalPose by sensorEngine.pose.collectAsState()

    var showManualLabelSheet by remember { mutableStateOf(false) }
    var miniMapShow3D by remember { mutableStateOf(true) }
    var activeArYawDeg by remember { mutableFloatStateOf(0f) }
    var requestedZoom by remember { mutableFloatStateOf(0.5f) }
    var actualZoomLabel by remember { mutableStateOf("1x") }
    var supportsUltraWide by remember { mutableStateOf(false) }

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
        tracker.resetVideoMapper()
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

    LaunchedEffect(liveSuggestions) {
        viewModel.updateLiveSuggestions(liveSuggestions)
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
    val currentYaw = if (isUsingArCore) activeArYawDeg else universalPose.yawDegrees
    val currentCardinal = Object3DTracker.snapToCardinal(currentYaw).side
    val capturedSides = remember(uiState.wallPlanes) {
        val sides = mutableSetOf<String>()
        uiState.wallPlanes.forEach { w ->
            if (!w.wallSide.isNullOrBlank()) {
                sides.add(w.wallSide)
            } else {
                val deg = Math.toDegrees(kotlin.math.atan2(w.centerX.toDouble(), (-w.centerZ).toDouble())).toFloat()
                sides.add(Object3DTracker.snapToCardinal(deg).side)
            }
        }
        sides
    }

    fun commitSuggestion(
        suggestion: LiveSceneSuggestion,
        overrideCategory: ObjectCategory? = null,
        isWallOverride: Boolean = false,
        isFloorOverride: Boolean = false,
    ) {
        val texturesDir = viewModel.activeTexturesDir()
        val poseX = if (isUsingArCore) uiState.cameraX else universalPose.x
        val poseY = if (isUsingArCore) uiState.cameraY else universalPose.y
        val poseZ = if (isUsingArCore) uiState.cameraZ else universalPose.z
        val yaw = if (isUsingArCore) activeArYawDeg else universalPose.yawDegrees
        val pitch = if (isUsingArCore) 0f else universalPose.pitchDegrees
        val ambient = if (isUsingArCore) uiState.ambientIntensity else universalPose.ambientIntensity

        val (planeSeg, obj) = tracker.commitSuggestionTo3D(
            suggestion = suggestion,
            overrideCategory = overrideCategory,
            camX = poseX,
            camY = poseY,
            camZ = poseZ,
            yawDegrees = yaw,
            pitchDegrees = pitch,
            ambientIntensity = ambient,
            activeRoom = uiState.activeRoom,
            texturesDir = texturesDir,
            isWallStructureOverride = isWallOverride,
            isFloorStructureOverride = isFloorOverride,
        )
        if (planeSeg != null) {
            viewModel.onCameraPoseUpdated(poseX, poseY, poseZ)
            viewModel.applyRealSpatialSnapshot(
                RealFrameSnapshot(
                    floors = if (planeSeg.kind == SurfaceKind.FLOOR) listOf(planeSeg) else emptyList(),
                    walls = if (planeSeg.kind == SurfaceKind.WALL) listOf(planeSeg) else emptyList(),
                    planeObjects = emptyList(),
                    pointCloudSamples = emptyList(),
                    ambientLight = AmbientLightData(ambient, "#FFFFFF"),
                    usedDepthApi = uiState.usedDepthApi,
                    trackingFloorY = uiState.floorY,
                ),
            )
            val label = if (planeSeg.kind == SurfaceKind.FLOOR) "Piso" else "Parede ${sidePt(planeSeg.wallSide)}"
            viewModel.showToast("Adicionado: $label")
        } else if (obj != null) {
            viewModel.registerDetectedObject3D(obj, toastOverride = "Adicionado: ${obj.displayName}")
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight),
    ) {
        // 1. Dual-Engine Live Camera
        when {
            isUsingArCore -> {
                AutoArCameraLayer(
                    uiState = uiState,
                    tracker = tracker,
                    viewModel = viewModel,
                    onYawUpdated = { activeArYawDeg = it },
                )
            }

            isUsingUniversal -> {
                UniversalCameraSensorLayer(
                    uiState = uiState,
                    pose = universalPose,
                    sensorEngine = sensorEngine,
                    liveSuggestions = liveSuggestions,
                    tracker = tracker,
                    viewModel = viewModel,
                    requestedZoom = requestedZoom,
                    onZoomCapabilitiesChanged = { hasUw, label ->
                        supportsUltraWide = hasUw
                        actualZoomLabel = label
                    },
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

        // 2. Live Progressive 3D Wireframe Mesh + Floor/Wall Contour Overlay
        if (hasCameraPerm && isUsingUniversal && archMesh != null) {
            VideoContourOverlay(
                rayHits = archMesh?.rayHits.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
            Live3DMeshOverlay(
                patches = archMesh?.meshPatches.orEmpty(),
                modifier = Modifier.fillMaxSize(),
            )
        } else if (hasCameraPerm && liveSuggestions.isNotEmpty()) {
            LiveSuggestionsOverlay(
                suggestions = liveSuggestions,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. Minimal floating top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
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

        // 4. Cardinal Wall Progress (N · L · S · O) + compact live telemetry row
        if (hasCameraPerm) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 64.dp, start = 12.dp, end = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                CardinalWallsProgressBar(
                    capturedSides = capturedSides,
                    currentSide = currentCardinal,
                    hasFloor = uiState.floorPlanes.isNotEmpty(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (isUsingUniversal && archMesh != null) {
                        SensorChip(label = archMesh!!.terrainType.labelPt, active = archMesh!!.terrainType != TerrainType.UNKNOWN)
                        SensorChip(
                            label = "Malha ${archMesh!!.totalMeshCells} · ${archMesh!!.globalRefinementPercent}%",
                            active = archMesh!!.globalRefinementPercent >= 40,
                        )
                        if (archMesh!!.buildingCount > 0) {
                            SensorChip(label = "Prédios: ${archMesh!!.buildingCount}", active = true)
                        }
                    } else if (trackerStatus is TrackerStatus.Ready) {
                        SensorChip(label = "Malha 3D", active = true)
                    }
                    if (isUsingArCore) {
                        SensorChip(label = "ARCore", active = true)
                        SensorChip(label = if (uiState.usedDepthApi) "Depth" else "Depth —", active = uiState.usedDepthApi)
                    } else {
                        SensorChip(label = "Zoom $actualZoomLabel", active = requestedZoom < 0.8f)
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
        }

        // Compact 0.5x | 1x Zoom Toggle Pill (CameraX Universal mode)
        if (isUsingUniversal) {
            Surface(
                color = SurfaceGlassLight,
                shape = RoundedCornerShape(50.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 14.dp, bottom = 160.dp),
            ) {
                Row(
                    modifier = Modifier.padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isWideSelected = requestedZoom < 0.8f
                    Surface(
                        onClick = {
                            requestedZoom = 0.5f
                            if (!supportsUltraWide) {
                                viewModel.showToast("Este aparelho não possui lente ultra-angular 0.5x")
                            }
                        },
                        color = if (isWideSelected) InkPrimary else Color.Transparent,
                        shape = RoundedCornerShape(50.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(48.dp)
                            .testTag("zoom_05x_button"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "0.5x",
                                style = MonoMetricSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                color = if (isWideSelected) SurfaceWhite else InkPrimary,
                            )
                        }
                    }
                    Surface(
                        onClick = { requestedZoom = 1.0f },
                        color = if (!isWideSelected) InkPrimary else Color.Transparent,
                        shape = RoundedCornerShape(50.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(48.dp)
                            .testTag("zoom_1x_button"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "1x",
                                style = MonoMetricSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                                color = if (!isWideSelected) SurfaceWhite else InkPrimary,
                            )
                        }
                    }
                }
            }
        }

        // 5. Floating Live Mini-Map with one-tap 2D | 3D toggle!
        val hasRealData = uiState.floorPlanes.isNotEmpty() ||
            uiState.wallPlanes.isNotEmpty() ||
            uiState.scannedObjects.isNotEmpty() ||
            uiState.trajectory.isNotEmpty()

        if (hasRealData) {
            LiveMiniMapCard(
                floors = uiState.floorPlanes,
                walls = uiState.wallPlanes,
                pointCloud = uiState.pointCloudSamples,
                trajectory = uiState.trajectory,
                wifiPoints = uiState.wifiPoints,
                objects = uiState.scannedObjects,
                cameraX = if (isUsingArCore) uiState.cameraX else universalPose.x,
                cameraZ = if (isUsingArCore) uiState.cameraZ else universalPose.z,
                cameraYawDeg = currentYaw,
                show3D = miniMapShow3D,
                onToggleMode = { miniMapShow3D = !miniMapShow3D },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 14.dp, bottom = 160.dp),
            )
        }

        // 6. Floating Bottom Instant Suggestions Strip + Action Controls
        if (hasCameraPerm) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // One-tap confirmation chips for what the local AI recognizes right now!
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = { showManualLabelSheet = true },
                        color = InkPrimary,
                        shape = RoundedCornerShape(50.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .height(48.dp)
                            .testTag("manual_label_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Filled.Add, "Marcar elemento", tint = SurfaceWhite, modifier = Modifier.size(16.dp))
                            Text(
                                text = "Marcar",
                                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                                color = SurfaceWhite,
                            )
                        }
                    }

                    liveSuggestions.forEach { sug ->
                        val isStable = sug.stabilityFrames >= 3 || sug.isFromMediaPipe
                        val swatch = SpatialCatalog.parseColorHex(sug.dominantColorHex, AccentBlue)
                        Surface(
                            onClick = { commitSuggestion(sug) },
                            color = SurfaceGlassLight,
                            shape = RoundedCornerShape(50.dp),
                            border = BorderStroke(
                                width = if (isStable) 1.5.dp else 1.dp,
                                color = if (isStable) AccentEmerald else AccentBlue.copy(alpha = 0.7f),
                            ),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .height(48.dp)
                                .testTag("suggestion_chip_${sug.labelPt}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(swatch),
                                )
                                Text(
                                    text = "+ ${sug.labelPt} ${(sug.confidence * 100).toInt()}%",
                                    style = MonoMetricSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                                    color = InkPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }

                // Bottom action row: Quick Orthogonal Wall Capture + Finalize
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isUsingUniversal) {
                        OutlinedButton(
                            onClick = {
                                val mesh = tracker.processArchMeshFrame(
                                    camX = universalPose.x,
                                    camY = universalPose.y,
                                    camZ = universalPose.z,
                                    yawDegrees = universalPose.yawDegrees,
                                    pitchDegrees = universalPose.pitchDegrees,
                                    ambientIntensity = universalPose.ambientIntensity,
                                    activeRoom = uiState.activeRoom,
                                    texturesDir = viewModel.activeTexturesDir(),
                                    minIntervalMs = 0L,
                                )
                                if (mesh != null) {
                                    viewModel.onCameraPoseUpdated(universalPose.x, universalPose.y, universalPose.z)
                                    viewModel.updateTerrainAndMeshStats(mesh.terrainType, mesh.globalRefinementPercent, mesh.totalMeshCells)
                                    viewModel.applyAuthoritativeArchMesh(
                                        floors = mesh.refinedFloors,
                                        walls = mesh.refinedWalls,
                                        structures = mesh.refinedStructures,
                                        pointCloud = mesh.pointCloud,
                                        ambientIntensity = universalPose.ambientIntensity,
                                    )
                                    viewModel.showToast("Malha refinada (${mesh.terrainType.labelPt} · ${mesh.globalRefinementPercent}%)")
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, HairlineBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = SurfaceGlassLight,
                                contentColor = InkPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier
                                .height(54.dp)
                                .testTag("capture_surface_button"),
                        ) {
                            Icon(Icons.Filled.CameraAlt, stringResource(R.string.btn_capture_surface), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = sidePt(currentCardinal),
                                style = MonoMetricSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            )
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
                            .height(54.dp)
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

    if (showManualLabelSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showManualLabelSheet = false },
            sheetState = sheetState,
            containerColor = SurfaceWhite,
        ) {
            ManualQuickLabelSheet(
                currentSideLabel = sidePt(currentCardinal),
                onPickStructure = { isFloor ->
                    val dummy = LiveSceneSuggestion(
                        id = "manual_struct",
                        labelPt = if (isFloor) "Piso" else "Parede",
                        category = ObjectCategory.UNKNOWN,
                        surfaceKind = if (isFloor) SurfaceKind.FLOOR else SurfaceKind.WALL,
                        confidence = 0.95f,
                        boxNorm = RectF(0.18f, 0.18f, 0.82f, 0.72f),
                        dominantColorHex = "#CBD5E1",
                        secondaryColorHex = "#94A3B8",
                        roughness = 0.72f,
                    )
                    commitSuggestion(
                        suggestion = dummy,
                        isWallOverride = !isFloor,
                        isFloorOverride = isFloor,
                    )
                    showManualLabelSheet = false
                },
                onPickCategory = { cat ->
                    val centerBox = liveSuggestions.firstOrNull { it.surfaceKind == SurfaceKind.OBJECT }?.boxNorm
                        ?: RectF(0.24f, 0.28f, 0.76f, 0.78f)
                    val dummy = LiveSceneSuggestion(
                        id = "manual_${cat.name}",
                        labelPt = cat.displayNamePt,
                        category = cat,
                        surfaceKind = if (cat == ObjectCategory.DOOR || cat == ObjectCategory.WINDOW) SurfaceKind.WALL else SurfaceKind.OBJECT,
                        confidence = 0.95f,
                        boxNorm = centerBox,
                        dominantColorHex = "#94A3B8",
                        secondaryColorHex = "#64748B",
                        roughness = 0.65f,
                    )
                    commitSuggestion(dummy, overrideCategory = cat)
                    showManualLabelSheet = false
                },
            )
        }
    }
}

@Composable
private fun ManualQuickLabelSheet(
    currentSideLabel: String,
    onPickStructure: (isFloor: Boolean) -> Unit,
    onPickCategory: (ObjectCategory) -> Unit,
) {
    val quickItems = listOf(
        ObjectCategory.CORNER,
        ObjectCategory.STAIRS,
        ObjectCategory.DOOR,
        ObjectCategory.WINDOW,
        ObjectCategory.LOW_WALL,
        ObjectCategory.ROOF,
        ObjectCategory.FACADE,
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .padding(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "O que está na câmera agora?",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = InkPrimary,
        )
        Text(
            text = "Captura a textura real da câmera e posiciona alinhado no mapa 2D e 3D.",
            style = MaterialTheme.typography.bodySmall,
            color = InkSecondary,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { onPickStructure(false) },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Text("Parede ($currentSideLabel)", color = InkPrimary, style = MaterialTheme.typography.labelLarge)
            }
            OutlinedButton(
                onClick = { onPickStructure(true) },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.weight(1f).height(48.dp),
            ) {
                Text("Piso", color = InkPrimary, style = MaterialTheme.typography.labelLarge)
            }
        }

        quickItems.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItems.forEach { cat ->
                    Surface(
                        onClick = { onPickCategory(cat) },
                        color = SurfaceSoft,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, HairlineBorder),
                        modifier = Modifier.weight(1f).height(52.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        ) {
                            Icon(categoryIcon(cat), null, tint = InkPrimary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = cat.displayNamePt,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = InkPrimary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardinalWallsProgressBar(
    capturedSides: Set<String>,
    currentSide: String,
    hasFloor: Boolean,
) {
    val sides = listOf("N" to "Norte", "E" to "Leste", "S" to "Sul", "W" to "Oeste")
    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(50.dp),
        border = BorderStroke(1.dp, HairlineBorder),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sides.forEach { (code, _) ->
                val done = code in capturedSides
                val facing = code == currentSide
                Surface(
                    color = when {
                        done -> AccentEmerald.copy(alpha = 0.20f)
                        facing -> AccentBlue.copy(alpha = 0.16f)
                        else -> Color.Transparent
                    },
                    shape = RoundedCornerShape(50.dp),
                    border = if (facing) BorderStroke(1.dp, AccentBlue) else null,
                ) {
                    Text(
                        text = if (done) "${shortSidePt(code)} ✓" else shortSidePt(code),
                        style = MonoMetricSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                        color = if (done) AccentEmerald else if (facing) AccentBlue else InkSecondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            Text(
                text = if (hasFloor) "Piso ✓" else "Piso",
                style = MonoMetricSmall.copy(fontSize = 10.sp),
                color = if (hasFloor) AccentEmerald else InkSecondary,
                modifier = Modifier.padding(start = 2.dp, end = 4.dp),
            )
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
 * Universal NON-ARCore engine: CameraX live preview + ImageAnalysis + LiveSceneAnalyzer +
 * Orthogonal cardinal N/E/S/W room assembly (zero spaghetti walls!).
 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun UniversalCameraSensorLayer(
    uiState: ScanUiState,
    pose: UniversalSensorPose,
    sensorEngine: UniversalSensorEngine,
    liveSuggestions: List<LiveSceneSuggestion>,
    tracker: Object3DTracker,
    viewModel: ScanViewModel,
    requestedZoom: Float,
    onZoomCapabilitiesChanged: (supportsUltraWide: Boolean, label: String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val texturesDir = remember(uiState.activeScanId) { viewModel.activeTexturesDir() }
    val lastAutoObjMs = remember(uiState.activeScanId) { mutableMapOf<ObjectCategory, Long>() }
    val latestPose by rememberUpdatedState(pose)
    val latestRoom by rememberUpdatedState(uiState.activeRoom)
    var cameraError by remember { mutableStateOf<String?>(null) }

    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var usingPhysicalWideLens by remember { mutableStateOf(false) }
    var lastAppliedPreferWide by remember { mutableStateOf<Boolean?>(null) }

    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    LaunchedEffect(pose.pitchDegrees) {
        tracker.updatePitchDegrees(pose.pitchDegrees)
    }

    // Update trajectory & real Wi-Fi on every real step or sensor update
    LaunchedEffect(pose.x, pose.z, pose.stepCount) {
        viewModel.onCameraPoseUpdated(pose.x, pose.y, pose.z)
    }

    // Helper: selects the physical back camera with the widest FOV (smallest focalLength/sensorWidth)
    fun findWidestBackCamera(provider: ProcessCameraProvider): Pair<CameraInfo?, Float> {
        var widestInfo: CameraInfo? = null
        var widestRatio = Float.MAX_VALUE
        var defaultRatio = 1f
        val backInfos = provider.availableCameraInfos.filter {
            it.lensFacing == CameraSelector.LENS_FACING_BACK
        }
        backInfos.forEachIndexed { idx, info ->
            val ratio = runCatching {
                val c2 = Camera2CameraInfo.from(info)
                val focals = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val sensor = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val f = focals?.minOrNull() ?: return@runCatching Float.MAX_VALUE
                val sw = sensor?.width?.takeIf { it > 0f } ?: return@runCatching Float.MAX_VALUE
                f / sw
            }.getOrDefault(Float.MAX_VALUE)
            if (idx == 0 && ratio < Float.MAX_VALUE) defaultRatio = ratio
            if (ratio < widestRatio) {
                widestRatio = ratio
                widestInfo = info
            }
        }
        val approxZoom = if (defaultRatio > 0f && widestRatio < Float.MAX_VALUE) {
            (widestRatio / defaultRatio).coerceIn(0.45f, 1.0f)
        } else 1.0f
        return widestInfo to approxZoom
    }

    fun bindCamera(provider: ProcessCameraProvider, previewView: PreviewView, preferWide: Boolean) {
        runCatching {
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
                            val p = latestPose
                            val mesh = tracker.processArchMeshFrame(
                                camX = p.x,
                                camY = p.y,
                                camZ = p.z,
                                yawDegrees = p.yawDegrees,
                                pitchDegrees = p.pitchDegrees,
                                ambientIntensity = p.ambientIntensity,
                                activeRoom = latestRoom,
                                texturesDir = texturesDir,
                            )
                            if (mesh != null) {
                                mainExecutor.execute {
                                    if (mesh.visualForwardMeters > 0f) {
                                        sensorEngine.applyVisualMotionDelta(mesh.visualForwardMeters)
                                    }
                                    viewModel.updateTerrainAndMeshStats(
                                        terrain = mesh.terrainType,
                                        refinementPercent = mesh.globalRefinementPercent,
                                        totalCells = mesh.totalMeshCells,
                                    )
                                    viewModel.applyAuthoritativeArchMesh(
                                        floors = mesh.refinedFloors,
                                        walls = mesh.refinedWalls,
                                        structures = mesh.refinedStructures,
                                        pointCloud = mesh.pointCloud,
                                        ambientIntensity = p.ambientIntensity,
                                    )
                                }
                            }
                            upright.recycle()
                        }
                        imageProxy.close()
                    }
                }

            val defaultSelector = CameraSelector.DEFAULT_BACK_CAMERA
            provider.unbindAll()
            val primaryCam = provider.bindToLifecycle(lifecycleOwner, defaultSelector, preview, analysis)
            val minZ = primaryCam.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f

            if (preferWide && minZ <= 0.78f) {
                val target = maxOf(0.5f, minZ)
                primaryCam.cameraControl.setZoomRatio(target)
                boundCamera = primaryCam
                usingPhysicalWideLens = false
                tracker.updateZoomRatio(target)
                onZoomCapabilitiesChanged(true, String.format(Locale.US, "%.1fx", target))
            } else if (preferWide) {
                // Default camera starts at 1.0x — probe for a separate physical ultrawide back lens!
                val (widestInfo, approxWideZoom) = findWidestBackCamera(provider)
                if (widestInfo != null && approxWideZoom < 0.80f) {
                    val wideId = runCatching { Camera2CameraInfo.from(widestInfo).cameraId }.getOrNull()
                    val wideSelector = if (wideId != null) {
                        CameraSelector.Builder()
                            .addCameraFilter { list ->
                                list.filter { info ->
                                    runCatching { Camera2CameraInfo.from(info).cameraId == wideId }.getOrDefault(false)
                                }
                            }
                            .build()
                    } else null

                    if (wideSelector != null) {
                        provider.unbindAll()
                        val wideCam = provider.bindToLifecycle(lifecycleOwner, wideSelector, preview, analysis)
                        boundCamera = wideCam
                        usingPhysicalWideLens = true
                        tracker.updateZoomRatio(approxWideZoom)
                        onZoomCapabilitiesChanged(true, String.format(Locale.US, "%.1fx", approxWideZoom))
                        return@runCatching
                    }
                }
                // Device genuinely lacks an ultrawide lens
                boundCamera = primaryCam
                usingPhysicalWideLens = false
                tracker.updateZoomRatio(1.0f)
                onZoomCapabilitiesChanged(false, "1x")
            } else {
                val hasLogicalUw = minZ <= 0.78f
                val (_, approxWideZoom) = findWidestBackCamera(provider)
                val hasAnyUw = hasLogicalUw || approxWideZoom < 0.80f
                primaryCam.cameraControl.setZoomRatio(1.0f)
                boundCamera = primaryCam
                usingPhysicalWideLens = false
                tracker.updateZoomRatio(1.0f)
                onZoomCapabilitiesChanged(hasAnyUw, "1x")
            }
        }.onFailure { err ->
            cameraError = err.localizedMessage ?: "Câmera indisponível"
        }
    }

    // Apply requested zoom dynamically whenever the user taps 0.5x / 1x
    LaunchedEffect(requestedZoom, cameraProviderRef, previewViewRef) {
        val provider = cameraProviderRef ?: return@LaunchedEffect
        val pv = previewViewRef ?: return@LaunchedEffect
        val preferWide = requestedZoom < 0.8f
        if (lastAppliedPreferWide == preferWide) return@LaunchedEffect
        lastAppliedPreferWide = preferWide
        val cam = boundCamera
        val minZ = cam?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
        if (cam != null && !usingPhysicalWideLens && minZ <= 0.78f) {
            val target = if (preferWide) maxOf(0.5f, minZ) else 1.0f
            cam.cameraControl.setZoomRatio(target)
            tracker.updateZoomRatio(target)
            onZoomCapabilitiesChanged(true, if (target < 0.8f) String.format(Locale.US, "%.1fx", target) else "1x")
        } else {
            bindCamera(provider, pv, preferWide = preferWide)
        }
    }

    // Furniture/object auto-detection intentionally disabled — ArchitecturalMeshEngine handles
    // progressive refinement of Parede, Mureta, Porta, Janela, Escada, Telhado, Prédio & Terreno.
    LaunchedEffect(Unit) { }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(pose.x, pose.z, pose.yawDegrees, pose.pitchDegrees, uiState.activeRoom) {
                detectTapGestures { tap ->
                    val normX = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val normY = (tap.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val hitSug = tracker.latestSuggestions().firstOrNull {
                        (it.surfaceKind == SurfaceKind.OBJECT || it.category == ObjectCategory.DOOR || it.category == ObjectCategory.WINDOW) &&
                            it.boxNorm.contains(normX, normY)
                    }
                    if (hitSug != null) {
                        val (_, obj) = tracker.commitSuggestionTo3D(
                            suggestion = hitSug,
                            camX = pose.x,
                            camY = pose.y,
                            camZ = pose.z,
                            yawDegrees = pose.yawDegrees,
                            pitchDegrees = pose.pitchDegrees,
                            ambientIntensity = pose.ambientIntensity,
                            activeRoom = uiState.activeRoom,
                            texturesDir = texturesDir,
                        )
                        if (obj != null) {
                            viewModel.registerDetectedObject3D(obj, toastOverride = "Adicionado: ${obj.displayName}")
                            return@detectTapGestures
                        }
                    }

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
                        viewModel.registerDetectedObject3D(captured, toastOverride = "Capturado: ${captured.displayName}")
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
                previewViewRef = previewView
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    runCatching {
                        val cameraProvider = cameraProviderFuture.get()
                        val initialPreferWide = requestedZoom < 0.8f
                        lastAppliedPreferWide = initialPreferWide
                        cameraProviderRef = cameraProvider
                        bindCamera(cameraProvider, previewView, preferWide = initialPreferWide)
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
            drawCircle(SurfaceWhite.copy(alpha = 0.65f), radius = 13.dp.toPx(), center = c, style = Stroke(1.4.dp.toPx()))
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
    onYawUpdated: (Float) -> Unit,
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
                    val zAxis = FloatArray(3)
                    pose.getTransformedAxis(2, 1f, zAxis, 0)
                    val yawDeg = Math.toDegrees(kotlin.math.atan2((-zAxis[0]).toDouble(), (-zAxis[2]).toDouble())).toFloat()
                    onYawUpdated((yawDeg + 360f) % 360f)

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
private fun LiveSuggestionsOverlay(
    suggestions: List<LiveSceneSuggestion>,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = SurfaceWhite,
    )

    Canvas(modifier = modifier) {
        suggestions.forEach { sug ->
            val left = (sug.boxNorm.left * size.width).coerceIn(8f, size.width - 24f)
            val top = (sug.boxNorm.top * size.height).coerceIn(110f, size.height - 140f)
            val right = (sug.boxNorm.right * size.width).coerceIn(left + 28f, size.width - 8f)
            val bottom = (sug.boxNorm.bottom * size.height).coerceIn(top + 28f, size.height - 110f)
            val w = right - left
            val h = bottom - top

            val isStable = sug.stabilityFrames >= 3 || sug.isFromMediaPipe
            val strokeColor = if (isStable) AccentEmerald else AccentBlue

            // Draw clean corner brackets instead of cluttered heavy rectangles
            val corner = minOf(w, h, 38.dp.toPx()) * 0.38f
            val sw = (if (isStable) 2.6.dp else 1.8.dp).toPx()
            // Top-left
            drawLine(strokeColor, Offset(left, top), Offset(left + corner, top), sw)
            drawLine(strokeColor, Offset(left, top), Offset(left, top + corner), sw)
            // Top-right
            drawLine(strokeColor, Offset(right, top), Offset(right - corner, top), sw)
            drawLine(strokeColor, Offset(right, top), Offset(right, top + corner), sw)
            // Bottom-left
            drawLine(strokeColor, Offset(left, bottom), Offset(left + corner, bottom), sw)
            drawLine(strokeColor, Offset(left, bottom), Offset(left, bottom - corner), sw)
            // Bottom-right
            drawLine(strokeColor, Offset(right, bottom), Offset(right - corner, bottom), sw)
            drawLine(strokeColor, Offset(right, bottom), Offset(right, bottom - corner), sw)

            // Very light tinted fill so objects stand out instantaneously
            drawRoundRect(
                color = strokeColor.copy(alpha = if (isStable) 0.11f else 0.06f),
                topLeft = Offset(left, top),
                size = Size(w, h),
                cornerRadius = CornerRadius(10f, 10f),
            )

            val suffix = if (isStable) " ✓" else ""
            val label = String.format(Locale.US, "%s %.0f%%%s", sug.labelPt, sug.confidence * 100f, suffix)
            val m = textMeasurer.measure(label, style = labelStyle)
            val pillW = m.size.width + 28f
            val pillH = m.size.height + 10f
            val pillTop = (top - pillH - 4f).coerceAtLeast(108f)
            val pillLeft = left.coerceIn(8f, (size.width - pillW - 8f).coerceAtLeast(8f))

            drawRoundRect(
                color = InkPrimary.copy(alpha = 0.86f),
                topLeft = Offset(pillLeft, pillTop),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(8f, 8f),
            )
            // Real sampled color dot inside the label pill
            val realCol = SpatialCatalog.parseColorHex(sug.dominantColorHex, strokeColor)
            drawCircle(
                color = realCol,
                radius = 5.dp.toPx() * 0.72f,
                center = Offset(pillLeft + 11f, pillTop + pillH / 2f),
            )
            drawText(m, topLeft = Offset(pillLeft + 21f, pillTop + 5f))
        }
    }
}

@Composable
private fun Live3DMeshOverlay(
    patches: List<MeshPatchOverlay>,
    modifier: Modifier = Modifier,
) {
    if (patches.isEmpty()) return
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = SurfaceWhite,
    )

    Canvas(modifier = modifier) {
        patches.forEach { p ->
            val meshCol = when {
                p.structureTag == "QUINA" -> Color(0xFF38BDF8)
                p.structureTag == "ESCADA" -> Color(0xFFA78BFA)
                p.observationCount >= 7 -> AccentEmerald
                p.observationCount >= 3 -> AccentBlue
                else -> Color(0xFF06B6D4)
            }
            val n = p.subdivisions.coerceIn(2, 6)
            val fillAlpha = when {
                p.observationCount >= 7 -> 0.13f
                p.observationCount >= 3 -> 0.08f
                else -> 0.04f
            }
            val lineAlpha = when {
                p.observationCount >= 7 -> 0.72f
                p.observationCount >= 3 -> 0.54f
                else -> 0.38f
            }
            val lineW = (if (p.observationCount >= 7) 1.5.dp else 1.dp).toPx()

            val tl: Offset
            val tr: Offset
            val br: Offset
            val bl: Offset
            if (p.quadNorm.size == 4) {
                tl = Offset((p.quadNorm[0].first * size.width).coerceIn(4f, size.width - 4f), (p.quadNorm[0].second * size.height).coerceIn(96f, size.height - 96f))
                tr = Offset((p.quadNorm[1].first * size.width).coerceIn(4f, size.width - 4f), (p.quadNorm[1].second * size.height).coerceIn(96f, size.height - 96f))
                br = Offset((p.quadNorm[2].first * size.width).coerceIn(4f, size.width - 4f), (p.quadNorm[2].second * size.height).coerceIn(96f, size.height - 96f))
                bl = Offset((p.quadNorm[3].first * size.width).coerceIn(4f, size.width - 4f), (p.quadNorm[3].second * size.height).coerceIn(96f, size.height - 96f))
            } else {
                val left = (p.boxNorm.left * size.width).coerceIn(6f, size.width - 28f)
                val top = (p.boxNorm.top * size.height).coerceIn(108f, size.height - 150f)
                val right = (p.boxNorm.right * size.width).coerceIn(left + 32f, size.width - 6f)
                val bottom = (p.boxNorm.bottom * size.height).coerceIn(top + 32f, size.height - 105f)
                tl = Offset(left, top); tr = Offset(right, top); br = Offset(right, bottom); bl = Offset(left, bottom)
            }

            fun bilerp(u: Float, v: Float): Offset {
                val topPt = Offset(tl.x + (tr.x - tl.x) * u, tl.y + (tr.y - tl.y) * u)
                val botPt = Offset(bl.x + (br.x - bl.x) * u, bl.y + (br.y - bl.y) * u)
                return Offset(topPt.x + (botPt.x - topPt.x) * v, topPt.y + (botPt.y - topPt.y) * v)
            }

            val quadPath = Path().apply {
                moveTo(tl.x, tl.y); lineTo(tr.x, tr.y); lineTo(br.x, br.y); lineTo(bl.x, bl.y); close()
            }
            drawPath(quadPath, meshCol.copy(alpha = fillAlpha))

            if (p.structureTag == "QUINA") {
                // Crisp vertical dihedral corner rib + two angled perspective wing edges
                val topMid = bilerp(0.5f, 0f)
                val botMid = bilerp(0.5f, 1f)
                drawLine(meshCol.copy(alpha = 0.92f), topMid, botMid, strokeWidth = 2.6.dp.toPx())
                drawLine(meshCol.copy(alpha = 0.55f), tl, topMid, strokeWidth = lineW)
                drawLine(meshCol.copy(alpha = 0.55f), topMid, tr, strokeWidth = lineW)
                drawLine(meshCol.copy(alpha = 0.55f), bl, botMid, strokeWidth = lineW)
                drawLine(meshCol.copy(alpha = 0.55f), botMid, br, strokeWidth = lineW)
                drawCircle(SurfaceWhite, 4.dp.toPx(), topMid)
                drawCircle(meshCol, 2.8.dp.toPx(), topMid)
                drawCircle(SurfaceWhite, 4.dp.toPx(), botMid)
                drawCircle(meshCol, 2.8.dp.toPx(), botMid)
            } else {
                // Perspective bilinear-warped 3D wireframe + diagonal triangle ribs
                val cols = if (p.structureTag == "ESCADA") 2 else n
                for (r in 0..n) {
                    val v = r.toFloat() / n
                    drawLine(meshCol.copy(alpha = lineAlpha), bilerp(0f, v), bilerp(1f, v), lineW)
                }
                for (c in 0..cols) {
                    val u = c.toFloat() / cols
                    drawLine(meshCol.copy(alpha = lineAlpha), bilerp(u, 0f), bilerp(u, 1f), lineW)
                }
                val diagAlpha = lineAlpha * 0.48f
                for (r in 0 until n) {
                    val v0 = r.toFloat() / n
                    val v1 = (r + 1).toFloat() / n
                    for (c in 0 until cols) {
                        val u0 = c.toFloat() / cols
                        val u1 = (c + 1).toFloat() / cols
                        drawLine(meshCol.copy(alpha = diagAlpha), bilerp(u0, v0), bilerp(u1, v1), lineW * 0.7f)
                    }
                }
                if (p.observationCount >= 3) {
                    val vr = (if (p.observationCount >= 7) 2.5.dp else 1.8.dp).toPx()
                    for (r in 0..n) {
                        val v = r.toFloat() / n
                        for (c in 0..cols) {
                            val u = c.toFloat() / cols
                            drawCircle(meshCol.copy(alpha = 0.85f), vr, bilerp(u, v))
                        }
                    }
                }
            }

            val stageTxt = when {
                p.observationCount >= 7 -> "Refinado"
                p.observationCount >= 3 -> "Refinando"
                else -> "Rascunho"
            }
            val label = String.format(Locale.US, "%s · %d%% (%s)", p.labelPt, (p.confidence * 100f).toInt(), stageTxt)
            val m = textMeasurer.measure(label, style = labelStyle)
            val pillW = m.size.width + 24f
            val pillH = m.size.height + 8f
            val anchorX = min(tl.x, bl.x)
            val anchorY = min(tl.y, tr.y)
            val pillTop = (anchorY - pillH - 4f).coerceAtLeast(106f)
            val pillLeft = anchorX.coerceIn(6f, (size.width - pillW - 6f).coerceAtLeast(6f))
            drawRoundRect(
                color = InkPrimary.copy(alpha = 0.86f),
                topLeft = Offset(pillLeft, pillTop),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(7f, 7f),
            )
            drawCircle(meshCol, 4.dp.toPx(), Offset(pillLeft + 10f, pillTop + pillH / 2f))
            drawText(m, topLeft = Offset(pillLeft + 18f, pillTop + 4f))
        }
    }
}

@Composable
private fun VideoContourOverlay(
    rayHits: List<VideoRayHit>,
    modifier: Modifier = Modifier,
) {
    if (rayHits.size < 2) return
    Canvas(modifier = modifier) {
        val path = Path()
        rayHits.forEachIndexed { idx, hit ->
            val x = hit.normX * size.width
            val y = hit.seamNormY * size.height
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = AccentEmerald.copy(alpha = 0.72f),
            style = Stroke(width = 2.4.dp.toPx()),
        )
        rayHits.forEach { hit ->
            val x = hit.normX * size.width
            val y = hit.seamNormY * size.height
            val dotColor = when {
                hit.isCornerInflection -> Color(0xFF38BDF8)
                hit.isOpenCorridor -> AccentBlue
                else -> AccentEmerald
            }
            if (hit.isCornerInflection) {
                // Vertical corner crease tick rising upward from seam corner
                drawLine(
                    color = dotColor.copy(alpha = 0.70f),
                    start = Offset(x, (y - 65.dp.toPx()).coerceAtLeast(100f)),
                    end = Offset(x, y),
                    strokeWidth = 2.dp.toPx(),
                )
            } else {
                drawLine(
                    color = dotColor.copy(alpha = 0.35f),
                    start = Offset(x, y),
                    end = Offset(x, (y + 26.dp.toPx()).coerceAtMost(size.height)),
                    strokeWidth = 1.2.dp.toPx(),
                )
            }
            drawCircle(
                color = SurfaceWhite,
                radius = (if (hit.isCornerInflection) 5.2.dp else 4.dp).toPx(),
                center = Offset(x, y),
            )
            drawCircle(
                color = dotColor,
                radius = (if (hit.isCornerInflection) 3.4.dp else 2.6.dp).toPx(),
                center = Offset(x, y),
            )
        }
    }
}

@Composable
private fun LiveMiniMapCard(
    floors: List<CapturedPlaneSegment>,
    walls: List<CapturedPlaneSegment>,
    pointCloud: List<Point3D>,
    trajectory: List<Point3D>,
    wifiPoints: List<WifiPoint>,
    objects: List<ScannedObject3D>,
    cameraX: Float,
    cameraZ: Float,
    cameraYawDeg: Float,
    show3D: Boolean,
    onToggleMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = modifier.size(width = 160.dp, height = 176.dp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact clickable 2D | 3D toggle header with generous touch area
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable(onClick = onToggleMode)
                    .padding(horizontal = 10.dp)
                    .testTag("minimap_toggle_2d_3d"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (show3D) "AO VIVO 3D" else "AO VIVO 2D",
                    style = MonoMetricSmall.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                    color = InkPrimary,
                )
                Surface(
                    color = AccentBlue.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = if (show3D) "Ver 2D" else "Ver 3D",
                        style = MonoMetricSmall.copy(fontSize = 9.sp, fontWeight = FontWeight.SemiBold),
                        color = AccentBlue,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                val xs = mutableListOf(cameraX)
                val zs = mutableListOf(cameraZ)
                floors.forEach { fl -> xs.add(fl.centerX); zs.add(fl.centerZ) }
                walls.forEach { w ->
                    xs.add(w.centerX - w.widthMeters / 2f)
                    xs.add(w.centerX + w.widthMeters / 2f)
                    zs.add(w.centerZ - w.widthMeters / 2f)
                    zs.add(w.centerZ + w.widthMeters / 2f)
                }
                trajectory.forEach { p -> xs.add(p.x); zs.add(p.z) }
                objects.forEach { o -> xs.add(o.x); zs.add(o.z) }

                val minX = (xs.minOrNull() ?: -1.8f) - 0.5f
                val maxX = (xs.maxOrNull() ?: 1.8f) + 0.5f
                val minZ = (zs.minOrNull() ?: -1.8f) - 0.5f
                val maxZ = (zs.maxOrNull() ?: 1.8f) + 0.5f
                val cx = (minX + maxX) / 2f
                val cz = (minZ + maxZ) / 2f
                val span = max(maxX - minX, maxZ - minZ).coerceAtLeast(3.2f)

                if (show3D) {
                    drawMiniIsometric3D(
                        floors = floors,
                        walls = walls,
                        pointCloud = pointCloud,
                        objects = objects,
                        camX = cameraX,
                        camZ = cameraZ,
                        camYawDeg = cameraYawDeg,
                        cx = cx,
                        cz = cz,
                        span = span,
                    )
                } else {
                    drawMiniPlan2D(
                        floors = floors,
                        walls = walls,
                        trajectory = trajectory,
                        wifiPoints = wifiPoints,
                        objects = objects,
                        camX = cameraX,
                        camZ = cameraZ,
                        camYawDeg = cameraYawDeg,
                        cx = cx,
                        cz = cz,
                        span = span,
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawMiniPlan2D(
    floors: List<CapturedPlaneSegment>,
    walls: List<CapturedPlaneSegment>,
    trajectory: List<Point3D>,
    wifiPoints: List<WifiPoint>,
    objects: List<ScannedObject3D>,
    camX: Float,
    camZ: Float,
    camYawDeg: Float,
    cx: Float,
    cz: Float,
    span: Float,
) {
    val scale = minOf(size.width, size.height) / span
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
        drawPath(path, AccentBlue.copy(alpha = 0.45f), style = Stroke(1.3.dp.toPx()))
    }

    wifiPoints.forEach { pt ->
        drawCircle(
            color = SpatialCatalog.signalColor(pt.rssiDbm).copy(alpha = 0.7f),
            radius = 2.4.dp.toPx(),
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
            strokeWidth = 2.4.dp.toPx(),
        )
    }

    objects.forEach { obj ->
        val p = mapPt(obj.x, obj.z)
        val w = (obj.widthMeters * scale).coerceAtLeast(6f)
        val d = (obj.depthMeters * scale).coerceAtLeast(6f)
        val col = when (obj.category) {
            ObjectCategory.DOOR -> DoorArc
            ObjectCategory.WINDOW -> Color(0xFF0284C7)
            ObjectCategory.LOW_WALL -> Color(0xFF64748B)
            ObjectCategory.STAIRS -> Color(0xFF7C3AED)
            ObjectCategory.ROOF -> Color(0xFFB45309)
            ObjectCategory.FACADE -> Color(0xFF0F172A)
            ObjectCategory.CORNER -> Color(0xFF0EA5E9)
            else -> SpatialCatalog.parseColorHex(obj.dominantColorHex, WallOuter)
        }
        drawRect(color = col, topLeft = Offset(p.x - w / 2f, p.y - d / 2f), size = Size(w, d))
    }

    // Live camera position + facing direction cone
    val cp = mapPt(camX, camZ)
    val yawRad = Math.toRadians(camYawDeg.toDouble())
    val dirEnd = Offset(cp.x + sin(yawRad).toFloat() * 14f, cp.y - cos(yawRad).toFloat() * 14f)
    drawLine(AccentBlue, cp, dirEnd, strokeWidth = 2.dp.toPx())
    drawCircle(AccentBlue, radius = 3.5.dp.toPx(), center = cp)
}

private fun DrawScope.drawMiniIsometric3D(
    floors: List<CapturedPlaneSegment>,
    walls: List<CapturedPlaneSegment>,
    pointCloud: List<Point3D>,
    objects: List<ScannedObject3D>,
    camX: Float,
    camZ: Float,
    camYawDeg: Float,
    cx: Float,
    cz: Float,
    span: Float,
) {
    val scale = (minOf(size.width, size.height) * 0.72f) / span
    fun iso(wx: Float, wy: Float, wz: Float): Offset {
        val rx = wx - cx
        val rz = wz - cz
        val ix = (rx - rz) * 0.76f * scale + size.width / 2f
        val iy = ((rx + rz) * 0.38f - wy * 0.56f) * scale + size.height * 0.68f
        return Offset(ix, iy)
    }

    // Real floor tiles (shows exact L/T/U corridor footprint without fake bounding box!)
    floors.forEach { fl ->
        val fCol = SpatialCatalog.parseColorHex(fl.dominantColorHex, Color(0xFFCBD5E1)).copy(alpha = 0.78f)
        val hw = fl.widthMeters / 2f
        val hd = fl.heightMeters / 2f
        val p = Path().apply {
            val a = iso(fl.centerX - hw, 0f, fl.centerZ - hd)
            val b = iso(fl.centerX + hw, 0f, fl.centerZ - hd)
            val c = iso(fl.centerX + hw, 0f, fl.centerZ + hd)
            val d = iso(fl.centerX - hw, 0f, fl.centerZ + hd)
            moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
        }
        drawPath(p, fCol)
    }

    // Real extruded walls & muretas (opacity/outline sharpens as confidence increases!)
    walls.forEach { wall ->
        val rad = Math.toRadians(wall.rotationYDegrees.toDouble())
        val dx = cos(rad).toFloat() * wall.widthMeters / 2f
        val dz = sin(rad).toFloat() * wall.widthMeters / 2f
        val h = if (wall.structureTag == "MURETA") 1.05f else wall.heightMeters.coerceAtMost(2.5f)
        val b0 = iso(wall.centerX - dx, 0f, wall.centerZ - dz)
        val b1 = iso(wall.centerX + dx, 0f, wall.centerZ + dz)
        val t1 = iso(wall.centerX + dx, h, wall.centerZ + dz)
        val t0 = iso(wall.centerX - dx, h, wall.centerZ - dz)
        val fillAlpha = (0.36f + wall.confidence * 0.42f).coerceIn(0.36f, 0.78f)
        val wallFill = SpatialCatalog.parseColorHex(wall.dominantColorHex, Color(0xFFCBD5E1)).copy(alpha = fillAlpha)
        val wp = Path().apply {
            moveTo(b0.x, b0.y); lineTo(b1.x, b1.y); lineTo(t1.x, t1.y); lineTo(t0.x, t0.y); close()
        }
        drawPath(wp, wallFill)
        val edgeCol = if (wall.observationCount >= 6) AccentEmerald else WallOuter.copy(alpha = 0.75f)
        drawPath(wp, edgeCol, style = Stroke(if (wall.observationCount >= 6) 1.5f else 1.0f))
    }

    // Live RGB 3D point cloud directly from video
    pointCloud.takeLast(90).forEach { pt ->
        val col = SpatialCatalog.parseColorHex(pt.colorHex, AccentBlue).copy(alpha = 0.78f)
        drawCircle(col, radius = 1.4.dp.toPx(), center = iso(pt.x, pt.y.coerceIn(0f, 2.5f), pt.z))
    }

    // Real extruded 3D architectural structures: Door, Window, Mureta, Escada, Telhado, Prédio
    objects.forEach { obj ->
        val baseCol = when (obj.category) {
            ObjectCategory.DOOR -> DoorArc
            ObjectCategory.WINDOW -> Color(0xFF38BDF8)
            ObjectCategory.LOW_WALL -> Color(0xFF64748B)
            ObjectCategory.STAIRS -> Color(0xFF7C3AED)
            ObjectCategory.ROOF -> Color(0xFFD97706)
            ObjectCategory.FACADE -> Color(0xFF334155)
            ObjectCategory.CORNER -> Color(0xFF0EA5E9)
            else -> SpatialCatalog.parseColorHex(obj.dominantColorHex, AccentBlue)
        }
        val hw = obj.widthMeters / 2f
        val hd = obj.depthMeters / 2f
        val y0 = when (obj.category) {
            ObjectCategory.WINDOW -> 0.9f
            ObjectCategory.ROOF -> 2.3f
            else -> 0f
        }
        val y1 = y0 + obj.heightMeters.coerceAtMost(3.2f)
        val t0 = iso(obj.x - hw, y1, obj.z - hd)
        val t1 = iso(obj.x + hw, y1, obj.z - hd)
        val t2 = iso(obj.x + hw, y1, obj.z + hd)
        val t3 = iso(obj.x - hw, y1, obj.z + hd)
        val b2 = iso(obj.x + hw, y0, obj.z + hd)
        val b3 = iso(obj.x - hw, y0, obj.z + hd)

        val front = Path().apply {
            moveTo(t3.x, t3.y); lineTo(t2.x, t2.y); lineTo(b2.x, b2.y); lineTo(b3.x, b3.y); close()
        }
        val top = Path().apply {
            moveTo(t0.x, t0.y); lineTo(t1.x, t1.y); lineTo(t2.x, t2.y); lineTo(t3.x, t3.y); close()
        }
        drawPath(front, baseCol.copy(alpha = 0.85f))
        drawPath(top, baseCol.copy(alpha = 0.65f))
        drawPath(top, InkPrimary.copy(alpha = 0.35f), style = Stroke(0.8f))
    }

    // Live camera dot + facing direction arrow
    val yawRad = Math.toRadians(camYawDeg.toDouble())
    val camBase = iso(camX, 0.25f, camZ)
    val camLook = iso(camX + sin(yawRad).toFloat() * 0.75f, 0.25f, camZ - cos(yawRad).toFloat() * 0.75f)
    drawLine(AccentBlue, camBase, camLook, strokeWidth = 2.dp.toPx())
    drawCircle(AccentBlue, radius = 3.2.dp.toPx(), center = camBase)
}

private fun sidePt(code: String?): String = when (code) {
    "N" -> "Norte"
    "E" -> "Leste"
    "S" -> "Sul"
    "W" -> "Oeste"
    else -> "Parede"
}

private fun shortSidePt(code: String): String = when (code) {
    "N" -> "N"
    "E" -> "L"
    "S" -> "S"
    "W" -> "O"
    else -> code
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
