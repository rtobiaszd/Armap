package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.HomeWork
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ai.FrameDetection2D
import com.example.ai.Object3DTracker
import com.example.ai.TrackerStatus
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.WifiPoint
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.CyanSoft
import com.example.ui.theme.EmeraldAccent
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.GridLine
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricLarge
import com.example.ui.theme.MonoMetricMedium
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SignalMedium
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.SurfaceSlate
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarningAmberBg
import com.example.ui.theme.WarningAmberBorder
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveArScanScreen(
    uiState: ScanUiState,
    viewModel: ScanViewModel,
    modifier: Modifier = Modifier,
) {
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
    var showObjectSheet by remember { mutableStateOf(false) }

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
            .background(BackgroundAbyss)
    ) {
        // 1. Live ARCore Camera Layer OR Offline Spatial Radar Backdrop
        if (hasCameraPerm && uiState.arAvailable) {
            LiveArCameraLayer(
                activeRoom = uiState.activeRoom,
                liveDetections = uiState.liveDetections,
                tracker = tracker,
                viewModel = viewModel,
            )
        } else {
            OfflineSpatialRadar(
                wifiPoints = uiState.wifiPoints,
                objects = uiState.scannedObjects,
                hasCameraPermission = hasCameraPerm,
                arAvailable = uiState.arAvailable,
                onRequestPermissions = {
                    permLauncher.launch(
                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
                    )
                },
            )
        }

        // 2. Floating 2D/3D AR Bounding Boxes & Labels over live camera detections
        if (uiState.liveDetections.isNotEmpty()) {
            LiveDetectionOverlay(
                detections = uiState.liveDetections,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 3. Top Technical HUD
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ScanTelemetryHeader(
                uiState = uiState,
                onClear = viewModel::clearScan,
            )

            AnimatedVisibility(visible = uiState.trackerStatus is TrackerStatus.ModelMissing) {
                StatusNoticeBanner(text = stringResource(R.string.model_missing_warning), isWarning = true)
            }

            AnimatedVisibility(visible = !uiState.arAvailable) {
                StatusNoticeBanner(text = stringResource(R.string.ar_unavailable_warning), isWarning = false)
            }
        }

        // 4. Bottom Control Dock
        Surface(
            color = SurfaceOverlay,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // Live counter + active room label
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "CÔMODO ATIVO",
                        style = MonoMetricSmall,
                        color = TextSecondary,
                    )
                    Surface(
                        color = EmeraldSoft,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.55f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ViewInAr,
                                contentDescription = null,
                                tint = EmeraldAccent,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "${uiState.scannedObjects.size} objetos 3D · ${uiState.wifiPoints.size} pts",
                                style = MonoMetricSmall.copy(fontSize = 10.sp),
                                color = EmeraldAccent,
                            )
                        }
                    }
                }

                // Quick Room Selector Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SpatialCatalog.defaultRooms.forEach { room ->
                        val selected = uiState.activeRoom == room
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.selectRoom(room) },
                            label = {
                                Text(text = room, style = MaterialTheme.typography.labelLarge)
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyanSoft,
                                selectedLabelColor = CyanAccent,
                                containerColor = SurfaceElevated,
                                labelColor = TextSecondary,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = BorderHairline,
                                selectedBorderColor = CyanAccent,
                            ),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("room_chip_${room.lowercase()}"),
                        )
                    }
                }

                // Quick Manual Capture Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.captureManualWifiPoint() },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("manual_wifi_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AddLocationAlt,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Ponto Wi-Fi", color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    OutlinedButton(
                        onClick = { showObjectSheet = true },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("manual_object_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Chair,
                            contentDescription = null,
                            tint = EmeraldAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Adicionar Móvel", color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                // Demo House Button
                OutlinedButton(
                    onClick = { viewModel.loadDemoHouseAndOpenViewer() },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyanAccent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("demo_house_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.HomeWork,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(19.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_demo_house),
                        color = CyanAccent,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                // Finish Mapping CTA
                Button(
                    onClick = { viewModel.finishMappingAndOpenViewer() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = BackgroundAbyss,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("finish_mapping_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_finish_scan),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }

    if (showObjectSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showObjectSheet = false },
            sheetState = sheetState,
            containerColor = SurfaceSlate,
            contentColor = TextPrimary,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Adicionar Objeto 3D em ${uiState.activeRoom}",
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "O objeto será alinhado à parede mais próxima com dimensões reais padrão.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                Spacer(Modifier.height(12.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(270.dp),
                ) {
                    items(ObjectCategory.selectableCategories) { cat ->
                        Surface(
                            onClick = {
                                viewModel.addManualObject(cat)
                                showObjectSheet = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("pick_obj_${cat.name.lowercase()}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Chair,
                                    contentDescription = null,
                                    tint = EmeraldAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = cat.displayNamePt,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun LiveArCameraLayer(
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
                            radius = 0.08f,
                            materialInstance = materialLoader.createColorInstance(
                                color = SpatialCatalog.signalColor(newWifi.rssiDbm).copy(alpha = 0.78f),
                                metallic = 0.1f,
                                roughness = 0.3f,
                            ),
                        )
                        anchorNode.addChildNode(sphere)
                        childNodes += anchorNode
                    }
                }

                // Analyze live frame via MediaPipe
                tracker.analyzeFrame(frame)

                // Fuse live detections into 3D space with edge hitTest sizing + Spatial NMS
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
private fun LiveDetectionOverlay(
    detections: List<FrameDetection2D>,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = BackgroundAbyss,
    )

    Canvas(modifier = modifier) {
        detections.forEach { det ->
            val sx = size.width / det.imageWidth.coerceAtLeast(1)
            val sy = size.height / det.imageHeight.coerceAtLeast(1)
            val left = (det.boundingBox.left * sx).coerceIn(0f, size.width)
            val top = (det.boundingBox.top * sy).coerceIn(0f, size.height)
            val width = (det.boundingBox.width() * sx).coerceAtLeast(24f)
            val height = (det.boundingBox.height() * sy).coerceAtLeast(24f)

            drawRoundRect(
                color = CyanAccent,
                topLeft = Offset(left, top),
                size = Size(width, height),
                cornerRadius = CornerRadius(10f, 10f),
                style = Stroke(width = 2.5.dp.toPx()),
            )

            val caption = String.format(
                Locale.US,
                "%s • %.2fm × %.2fm",
                det.category.displayNamePt,
                det.estimatedWidthMeters,
                det.estimatedDepthMeters,
            )
            val measured = textMeasurer.measure(caption, style = labelStyle)
            val pillW = measured.size.width + 16f
            val pillH = measured.size.height + 10f
            val pillTop = (top - pillH - 6f).coerceAtLeast(8f)

            drawRoundRect(
                color = CyanAccent,
                topLeft = Offset(left, pillTop),
                size = Size(pillW, pillH),
                cornerRadius = CornerRadius(6f, 6f),
            )
            drawText(measured, topLeft = Offset(left + 8f, pillTop + 5f))
        }
    }
}

@Composable
private fun ScanTelemetryHeader(
    uiState: ScanUiState,
    onClear: () -> Unit,
) {
    val wifi = uiState.wifiReading
    val sigColor = SpatialCatalog.signalColor(wifi.rssiDbm)

    Surface(
        color = SurfaceOverlay,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "ROOMSCAN 3D OBJECTS",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                        ),
                        color = TextPrimary,
                    )
                    Surface(
                        color = CyanSoft,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.55f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(10.dp),
                            )
                            Text(
                                text = stringResource(R.string.offline_badge),
                                style = MonoMetricSmall.copy(fontSize = 8.5.sp),
                                color = CyanAccent,
                            )
                        }
                    }
                }

                IconButton(onClick = onClear, modifier = Modifier.testTag("clear_scan_button")) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = stringResource(R.string.btn_clear),
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(sigColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (wifi.isConnected) Icons.Filled.Wifi else Icons.Filled.WifiOff,
                            contentDescription = "Wi-Fi",
                            tint = sigColor,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(text = "${wifi.rssiDbm} dBm", style = MonoMetricLarge.copy(fontSize = 20.sp), color = sigColor)
                            Text(text = wifi.band, style = MonoMetricSmall, color = TextSecondary)
                        }
                        Text(
                            text = "${wifi.ssid} · ${wifi.linkSpeedMbps} Mbps",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "X:%.2f Z:%.2f", uiState.cameraX, uiState.cameraZ),
                        style = MonoMetricMedium.copy(fontSize = 11.5.sp),
                        color = CyanAccent,
                    )
                    val aiLabel = when (val st = uiState.trackerStatus) {
                        is TrackerStatus.Ready -> "IA ${st.delegate}"
                        is TrackerStatus.ModelMissing -> "IA Standby"
                        is TrackerStatus.Error -> "IA Off"
                        TrackerStatus.Idle -> "IA ..."
                    }
                    Text(
                        text = "$aiLabel · Depth AR",
                        style = MonoMetricSmall.copy(fontSize = 9.5.sp),
                        color = TextSecondary,
                    )
                }
            }

            LinearProgressIndicator(
                progress = { wifi.signalPercent / 100f },
                color = sigColor,
                trackColor = GridLine,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )
        }
    }
}

@Composable
private fun StatusNoticeBanner(text: String, isWarning: Boolean) {
    Surface(
        color = if (isWarning) WarningAmberBg else SurfaceOverlay,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (isWarning) WarningAmberBorder else BorderHairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (isWarning) Icons.Filled.Warning else Icons.Outlined.Info,
                contentDescription = null,
                tint = if (isWarning) SignalMedium else CyanAccent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = TextPrimary,
            )
        }
    }
}

@Composable
private fun OfflineSpatialRadar(
    wifiPoints: List<WifiPoint>,
    objects: List<ScannedObject3D>,
    hasCameraPermission: Boolean,
    arAvailable: Boolean,
    onRequestPermissions: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "radar")
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing), RepeatMode.Restart),
        label = "pulse",
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0E1D34), BackgroundAbyss),
                    center = center,
                    radius = size.maxDimension * 0.65f,
                )
            )
            val step = 38.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(GridLine, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(GridLine, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += step
            }

            val rc = Offset(size.width / 2f, size.height * 0.42f)
            val maxR = minOf(size.width, size.height) * 0.35f
            for (i in 1..3) {
                drawCircle(CyanAccent.copy(alpha = 0.14f), maxR * (i / 3f), rc, style = Stroke(1.5f))
            }
            drawCircle(CyanAccent.copy(alpha = (1f - pulse) * 0.42f), maxR * pulse, rc, style = Stroke(2.2f))

            val scale = 28.dp.toPx()
            wifiPoints.forEach { pt ->
                val p = Offset(rc.x + (pt.x - 1.5f) * scale, rc.y + (pt.z - 1.5f) * scale)
                val c = SpatialCatalog.signalColor(pt.rssiDbm)
                drawCircle(c.copy(alpha = 0.25f), 11.dp.toPx(), p)
                drawCircle(c, 4.5.dp.toPx(), p)
            }
            objects.forEach { obj ->
                val p = Offset(rc.x + (obj.x - 1.5f) * scale, rc.y + (obj.z - 1.5f) * scale)
                drawRect(
                    color = EmeraldAccent.copy(alpha = 0.35f),
                    topLeft = Offset(p.x - 8.dp.toPx(), p.y - 8.dp.toPx()),
                    size = Size(16.dp.toPx(), 16.dp.toPx()),
                )
                drawRect(
                    color = EmeraldAccent,
                    topLeft = Offset(p.x - 8.dp.toPx(), p.y - 8.dp.toPx()),
                    size = Size(16.dp.toPx(), 16.dp.toPx()),
                    style = Stroke(1.5.dp.toPx()),
                )
            }
        }

        if (!hasCameraPermission) {
            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Filled.Security, null, tint = CyanAccent, modifier = Modifier.size(30.dp))
                    Text(stringResource(R.string.permission_rationale_title), style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                    Text(stringResource(R.string.permission_rationale_body), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    Button(
                        onClick = onRequestPermissions,
                        colors = ButtonDefaults.buttonColors(containerColor = CyanAccent, contentColor = BackgroundAbyss),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("grant_permissions_button"),
                    ) {
                        Text(stringResource(R.string.btn_grant_permissions))
                    }
                }
            }
        } else if (!arAvailable && wifiPoints.isEmpty() && objects.isEmpty()) {
            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
            ) {
                Text(
                    text = "Radar offline ativo · toque em \"Modo Demo (Casa Completa)\"",
                    style = MonoMetricSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}
