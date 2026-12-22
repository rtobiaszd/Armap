package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ai.FrameDetection2D
import com.example.ai.Object3DTracker
import com.example.ai.TrackerStatus
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.WifiPoint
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
import com.google.ar.core.TrackingState
import io.github.sceneview.ar.ARScene
import io.github.sceneview.ar.node.AnchorNode
import io.github.sceneview.node.SphereNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import java.util.Locale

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

    LaunchedEffect(Unit) {
        tracker.initialize()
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

        if (!hasCameraPerm || !hasLocationPerm) {
            permLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
            )
        }
    }

    LaunchedEffect(trackerStatus) {
        viewModel.updateTrackerStatus(trackerStatus)
    }

    DisposableEffect(Unit) {
        onDispose { tracker.release() }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight)
    ) {
        // 1. Live ARCore Camera OR Clean Light Architectural Drafting Canvas
        if (hasCameraPerm && uiState.arAvailable) {
            AutoArCameraLayer(
                activeRoom = uiState.activeRoom,
                liveDetections = uiState.liveDetections,
                tracker = tracker,
                viewModel = viewModel,
            )
        } else {
            MinimalDraftingFallback(
                hasCameraPermission = hasCameraPerm,
                arAvailable = uiState.arAvailable,
                onRequestPermissions = {
                    permLauncher.launch(
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
                    )
                },
                onOpenDemo = viewModel::loadDemoHouseAndOpenViewer,
            )
        }

        // 2. Floating bounding labels on live camera AI detections
        if (uiState.liveDetections.isNotEmpty()) {
            MinimalDetectionOverlay(
                detections = uiState.liveDetections,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. Minimal floating top bar: Close button + live status pill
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
                activeRoom = uiState.activeRoom,
                objectCount = uiState.scannedObjects.size,
                wifiCount = uiState.wifiPoints.size,
                isArActive = hasCameraPerm && uiState.arAvailable,
            )

            // Spacer to visually balance close button
            Spacer(Modifier.size(48.dp))
        }

        // Discrete note when offline .tflite model isn't bundled yet
        AnimatedVisibility(
            visible = uiState.arAvailable && uiState.trackerStatus is TrackerStatus.ModelMissing,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp, start = 24.dp, end = 24.dp),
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
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }

        // 4. Subtle live 2D mini-map preview card (appears as soon as mapping starts)
        if (uiState.wifiPoints.isNotEmpty() || uiState.scannedObjects.isNotEmpty()) {
            LiveMiniMapCard(
                wifiPoints = uiState.wifiPoints,
                objects = uiState.scannedObjects,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 16.dp, bottom = 92.dp),
            )
        }

        // 5. Single bottom floating button: "Finalizar mapeamento"
        Button(
            onClick = viewModel::finishMappingAndOpenViewer,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = InkPrimary,
                contentColor = SurfaceWhite,
            ),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp)
                .fillMaxWidth()
                .height(56.dp)
                .testTag("finish_mapping_button"),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.btn_finish_mapping),
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}

@Composable
private fun LiveAutoStatusPill(
    activeRoom: String,
    objectCount: Int,
    wifiCount: Int,
    isArActive: Boolean,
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
                    .background((if (isArActive) AccentBlue else AccentEmerald).copy(alpha = alpha))
            )
            Text(
                text = if (objectCount > 0 || wifiCount > 0) {
                    "$activeRoom · $objectCount obj"
                } else {
                    stringResource(R.string.scanning_auto_label)
                },
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.5.sp),
                color = InkPrimary,
            )
        }
    }
}

@Composable
private fun AutoArCameraLayer(
    activeRoom: String,
    liveDetections: List<FrameDetection2D>,
    tracker: Object3DTracker,
    viewModel: ScanViewModel,
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)
    val childNodes = rememberNodes()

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
            if (frame.camera.trackingState == TrackingState.TRACKING) {
                val pose = frame.camera.pose
                val newWifi = viewModel.onCameraPoseUpdated(pose.tx(), pose.ty(), pose.tz())
                if (newWifi != null) {
                    runCatching {
                        val anchor = session.createAnchor(pose)
                        val anchorNode = AnchorNode(engine = engine, anchor = anchor)
                        val sphere = SphereNode(
                            engine = engine,
                            radius = 0.06f,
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

                // Fully automatic local AI object tracking + Spatial NMS fusion
                tracker.analyzeFrame(frame)
                liveDetections.forEach { det ->
                    tracker.estimateObject3DFromFrame(det, frame, activeRoom)?.let { candidate ->
                        viewModel.registerDetectedObject3D(candidate)
                    }
                }
            }
        },
    )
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

            val label = String.format(Locale.US, "%s · %.1fm", det.category.displayNamePt, det.estimatedWidthMeters)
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
    wifiPoints: List<WifiPoint>,
    objects: List<ScannedObject3D>,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = SurfaceGlassLight,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, HairlineBorder),
        modifier = modifier.size(width = 112.dp, height = 112.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize().padding(10.dp)) {
            val xs = wifiPoints.map { it.x } + objects.map { it.x }
            val zs = wifiPoints.map { it.z } + objects.map { it.z }
            val minX = (xs.minOrNull() ?: 0f) - 0.5f
            val maxX = (xs.maxOrNull() ?: 2f) + 0.5f
            val minZ = (zs.minOrNull() ?: 0f) - 0.5f
            val maxZ = (zs.maxOrNull() ?: 2f) + 0.5f
            val span = maxOf(maxX - minX, maxZ - minZ, 2f)
            val scale = minOf(size.width, size.height) / span
            val cx = (minX + maxX) / 2f
            val cz = (minZ + maxZ) / 2f

            fun mapPt(wx: Float, wz: Float) = Offset(
                size.width / 2f + (wx - cx) * scale,
                size.height / 2f + (wz - cz) * scale,
            )

            wifiPoints.forEach { pt ->
                drawCircle(
                    color = SpatialCatalog.signalColor(pt.rssiDbm).copy(alpha = 0.55f),
                    radius = 3.5.dp.toPx(),
                    center = mapPt(pt.x, pt.z),
                )
            }
            objects.forEach { obj ->
                val p = mapPt(obj.x, obj.z)
                val w = (obj.widthMeters * scale).coerceAtLeast(6f)
                val d = (obj.depthMeters * scale).coerceAtLeast(6f)
                drawRect(
                    color = WallOuter,
                    topLeft = Offset(p.x - w / 2f, p.y - d / 2f),
                    size = Size(w, d),
                )
            }
        }
    }
}

@Composable
private fun MinimalDraftingFallback(
    hasCameraPermission: Boolean,
    arAvailable: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenDemo: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "pulse")
    val sweep by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2800, easing = LinearEasing), RepeatMode.Restart),
        label = "sweep",
    )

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
            val rc = Offset(size.width / 2f, size.height * 0.44f)
            val maxR = minOf(size.width, size.height) * 0.30f
            drawCircle(AccentBlue.copy(alpha = 0.10f), maxR * 0.55f, rc, style = Stroke(1.5f))
            drawCircle(AccentBlue.copy(alpha = 0.08f), maxR, rc, style = Stroke(1.5f))
            drawCircle(AccentBlue.copy(alpha = (1f - sweep) * 0.28f), maxR * sweep, rc, style = Stroke(2f))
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
                if (!hasCameraPermission) {
                    Text(
                        text = stringResource(R.string.permission_needed_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = InkPrimary,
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
                } else if (!arAvailable) {
                    Text(
                        text = "Modo câmera indisponível",
                        style = MaterialTheme.typography.titleLarge,
                        color = InkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.ar_unavailable_short),
                        style = MaterialTheme.typography.bodyMedium,
                        color = InkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onOpenDemo,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue, contentColor = SurfaceWhite),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("fallback_demo_button"),
                    ) {
                        Text(stringResource(R.string.btn_view_demo))
                    }
                    TextButton(onClick = onRequestPermissions, modifier = Modifier.height(48.dp)) {
                        Text("Verificar novamente", style = MonoMetricSmall, color = InkSecondary)
                    }
                }
            }
        }
    }
}
