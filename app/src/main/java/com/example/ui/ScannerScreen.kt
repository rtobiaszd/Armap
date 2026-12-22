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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.Architecture
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ai.DetectorStatus
import com.example.ai.OfflineObjectDetector
import com.example.model.RoomCatalog
import com.example.model.WifiSamplePoint
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.CyanSoft
import com.example.ui.theme.GridLine
import com.example.ui.theme.MonoMetricLarge
import com.example.ui.theme.MonoMetricMedium
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SignalMedium
import com.example.ui.theme.SignalWeak
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.SurfaceSlate
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarningAmberBg
import com.example.ui.theme.WarningAmberBorder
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerScreen(
    uiState: MainUiState,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var showFurnitureSheet by remember { mutableStateOf(false) }
    var lastFrameRef by remember { mutableStateOf<Frame?>(null) }

    val objectDetector = remember(context) {
        OfflineObjectDetector(context) { detections ->
            viewModel.updateLiveDetections(detections)
        }
    }
    val detectorStatus by objectDetector.status.collectAsState()

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasCameraPermission = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasLocationPermission = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(Unit) {
        objectDetector.initialize()
        val availability = runCatching {
            ArCoreApk.getInstance().checkAvailability(context)
        }.getOrNull()
        val isSupported = availability == ArCoreApk.Availability.SUPPORTED_INSTALLED ||
            availability == ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD ||
            availability == ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED
        viewModel.setArAvailability(isSupported)

        if (!hasCameraPermission || !hasLocationPermission) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                )
            )
        }
    }

    LaunchedEffect(detectorStatus) {
        viewModel.updateDetectorStatus(detectorStatus)
    }

    DisposableEffect(Unit) {
        onDispose {
            objectDetector.release()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
    ) {
        // 1. Live ARCore Camera Layer OR Technical Radar Fallback Canvas
        if (hasCameraPermission && uiState.arAvailable) {
            ArCameraScannerView(
                viewModel = viewModel,
                objectDetector = objectDetector,
                onFrameUpdated = { lastFrameRef = it },
            )
        } else {
            OfflineRadarBackdrop(
                wifiSamples = uiState.wifiSamples,
                hasCameraPermission = hasCameraPermission,
                arAvailable = uiState.arAvailable,
                onRequestPermissions = {
                    permissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.CAMERA,
                            Manifest.permission.ACCESS_FINE_LOCATION,
                        )
                    )
                },
            )
        }

        // 2. Top Technical HUD Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TelemetryHudCard(
                uiState = uiState,
                onClearScan = viewModel::clearScan,
            )

            // Discreet warnings (missing .tflite model or sudden >= 12 dBm drop)
            AnimatedVisibility(visible = uiState.detectorStatus is DetectorStatus.ModelMissing) {
                DiscreetBanner(
                    text = stringResource(R.string.model_missing_warning),
                    isWarning = true,
                )
            }

            AnimatedVisibility(visible = !uiState.arAvailable) {
                DiscreetBanner(
                    text = stringResource(R.string.ar_unavailable_warning),
                    isWarning = false,
                )
            }

            AnimatedVisibility(visible = uiState.wallDropWarning != null) {
                uiState.wallDropWarning?.let { warning ->
                    DiscreetBanner(
                        text = warning,
                        isWarning = true,
                    )
                }
            }

            // Live detection pill when MediaPipe finds a furniture item
            AnimatedVisibility(visible = uiState.liveDetections.isNotEmpty()) {
                val top = uiState.liveDetections.firstOrNull()
                if (top != null) {
                    Surface(
                        color = SurfaceOverlay,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, CyanAccent),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Chair,
                                    contentDescription = null,
                                    tint = CyanAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "${RoomCatalog.displayLabel(top.label)} (${(top.confidence * 100).toInt()}%)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary,
                                )
                            }
                            Button(
                                onClick = {
                                    val worldCoords = lastFrameRef?.let { frame ->
                                        objectDetector.projectDetectionTo3D(top.boundingBox, frame)
                                    }
                                    viewModel.pinFurniture(top.label, top.confidence, worldCoords)
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("pin_detected_furniture_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.btn_pin_furniture),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Bottom Control Dock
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
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Room selector label + chips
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
                    Text(
                        text = "${uiState.wifiSamples.size} pts · ${uiState.furnitureItems.size} móveis",
                        style = MonoMetricSmall,
                        color = CyanAccent,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RoomCatalog.defaultRooms.forEach { room ->
                        val selected = uiState.selectedRoom == room
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.selectRoom(room) },
                            label = {
                                Text(
                                    text = room,
                                    style = MaterialTheme.typography.labelLarge,
                                )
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
                                .testTag("room_chip_${room.lowercase().replace(" ", "_")}"),
                        )
                    }
                }

                // Quick manual capture controls (useful on desks/emulators or manual pin)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { viewModel.recordManualSample() },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("capture_wifi_point_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AddLocationAlt,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Ponto Wi-Fi",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = TextPrimary,
                        )
                    }

                    OutlinedButton(
                        onClick = { showFurnitureSheet = true },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, BorderHairline),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("open_furniture_picker_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Chair,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Fixar Móvel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = TextPrimary,
                        )
                    }
                }

                // Simulation Mode Button
                OutlinedButton(
                    onClick = { viewModel.loadOfflineSimulationAndOpenViewer() },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, CyanAccent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("simulate_offline_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_simulate_offline),
                        color = CyanAccent,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                // Main CTA: Generate 2D Plan & 3D Model
                Button(
                    onClick = { viewModel.generateReconstructionAndOpenViewer() },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CyanAccent,
                        contentColor = BackgroundAbyss,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("generate_model_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Architecture,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_generate_model),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }

    if (showFurnitureSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFurnitureSheet = false },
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
                    text = "Fixar Móvel em ${uiState.selectedRoom}",
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Selecione uma categoria arquitetônica para ancorar nas coordenadas atuais.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                Spacer(Modifier.height(14.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.height(290.dp),
                ) {
                    items(RoomCatalog.furnitureCategories) { (key, label) ->
                        Surface(
                            onClick = {
                                viewModel.pinFurniture(key, 1.0f)
                                showFurnitureSheet = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceElevated,
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("pick_furniture_${key.replace(" ", "_")}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Chair,
                                    contentDescription = null,
                                    tint = CyanAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = label,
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
private fun ArCameraScannerView(
    viewModel: MainViewModel,
    objectDetector: OfflineObjectDetector,
    onFrameUpdated: (Frame) -> Unit,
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
            onFrameUpdated(frame)
            if (frame.camera.trackingState == TrackingState.TRACKING) {
                val pose = frame.camera.pose
                val newSample = viewModel.onCameraPoseUpdated(pose.tx(), pose.ty(), pose.tz())
                if (newSample != null) {
                    runCatching {
                        val anchor = session.createAnchor(pose)
                        val anchorNode = AnchorNode(engine = engine, anchor = anchor)
                        val sphereColor = RoomCatalog.signalColor(newSample.rssiDbm).copy(alpha = 0.72f)
                        val sphereNode = SphereNode(
                            engine = engine,
                            radius = 0.08f,
                            materialInstance = materialLoader.createColorInstance(
                                color = sphereColor,
                                metallic = 0.1f,
                                roughness = 0.35f,
                            ),
                        )
                        anchorNode.addChildNode(sphereNode)
                        childNodes += anchorNode
                    }
                }
                objectDetector.detectFrame(frame)
            }
        },
    )
}

@Composable
private fun TelemetryHudCard(
    uiState: MainUiState,
    onClearScan: () -> Unit,
) {
    val telemetry = uiState.wifiTelemetry
    val signalColor = RoomCatalog.signalColor(telemetry.rssiDbm)

    Surface(
        color = SurfaceOverlay,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header row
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
                        text = "ROOMSCAN 3D",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        ),
                        color = TextPrimary,
                    )
                    Surface(
                        color = CyanSoft,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = CyanAccent,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = stringResource(R.string.offline_badge),
                                style = MonoMetricSmall.copy(fontSize = 9.sp),
                                color = CyanAccent,
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onClearScan,
                    modifier = Modifier.testTag("clear_scan_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteSweep,
                        contentDescription = stringResource(R.string.btn_clear_scan),
                        tint = TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Main RSSI & Band metrics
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
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(signalColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (telemetry.isConnected) Icons.Filled.Wifi else Icons.Filled.WifiOff,
                            contentDescription = "Sinal Wi-Fi",
                            tint = signalColor,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "${telemetry.rssiDbm} dBm",
                                style = MonoMetricLarge,
                                color = signalColor,
                            )
                            Text(
                                text = "${telemetry.signalPercent}%",
                                style = MonoMetricSmall,
                                color = TextSecondary,
                            )
                        }
                        Text(
                            text = telemetry.ssid,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Band & Link Speed
                Column(horizontalAlignment = Alignment.End) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Memory,
                            contentDescription = null,
                            tint = CyanAccent,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = telemetry.band,
                            style = MonoMetricMedium,
                            color = TextPrimary,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Speed,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = "${telemetry.linkSpeedMbps} Mbps",
                            style = MonoMetricSmall,
                            color = TextSecondary,
                        )
                    }
                }
            }

            // Signal quality progress bar
            LinearProgressIndicator(
                progress = { telemetry.signalPercent / 100f },
                color = signalColor,
                trackColor = GridLine,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )

            // Coordinates & Counters Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "POS (%.2f, %.2f) m",
                        uiState.cameraX,
                        uiState.cameraZ,
                    ),
                    style = MonoMetricSmall,
                    color = CyanAccent,
                )
                val statusLabel = when (val st = uiState.detectorStatus) {
                    is DetectorStatus.Ready -> "IA ${st.delegate}"
                    is DetectorStatus.ModelMissing -> "IA Standby"
                    is DetectorStatus.Error -> "IA Off"
                    DetectorStatus.Idle -> "IA ..."
                }
                Text(
                    text = "$statusLabel · ${RoomCatalog.signalQualityLabel(telemetry.rssiDbm)}",
                    style = MonoMetricSmall,
                    color = TextSecondary,
                )
            }
        }
    }
}

@Composable
private fun DiscreetBanner(
    text: String,
    isWarning: Boolean,
) {
    val bg = if (isWarning) WarningAmberBg else SurfaceOverlay
    val border = if (isWarning) WarningAmberBorder else BorderHairline
    val iconTint = if (isWarning) SignalMedium else CyanAccent

    Surface(
        color = bg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, border),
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
                tint = iconTint,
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
private fun OfflineRadarBackdrop(
    wifiSamples: List<WifiSamplePoint>,
    hasCameraPermission: Boolean,
    arAvailable: Boolean,
    onRequestPermissions: () -> Unit,
) {
    val infinite = rememberInfiniteTransition(label = "radar")
    val sweep by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep",
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Subtle radial blueprint atmosphere
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF10203A), BackgroundAbyss),
                    center = center,
                    radius = size.maxDimension * 0.65f,
                )
            )

            // Architectural orthographic grid
            val step = 42.dp.toPx()
            var gx = 0f
            while (gx < size.width) {
                drawLine(GridLine, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += step
            }
            var gy = 0f
            while (gy < size.height) {
                drawLine(GridLine, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += step
            }

            // Concentric radar rings
            val radarCenter = Offset(size.width / 2f, size.height * 0.44f)
            val maxR = minOf(size.width, size.height) * 0.36f
            for (i in 1..3) {
                drawCircle(
                    color = CyanAccent.copy(alpha = 0.14f),
                    radius = maxR * (i / 3f),
                    center = radarCenter,
                    style = Stroke(width = 1.5f),
                )
            }
            // Crosshair
            drawLine(
                color = CyanAccent.copy(alpha = 0.18f),
                start = Offset(radarCenter.x - maxR, radarCenter.y),
                end = Offset(radarCenter.x + maxR, radarCenter.y),
                strokeWidth = 1f,
            )
            drawLine(
                color = CyanAccent.copy(alpha = 0.18f),
                start = Offset(radarCenter.x, radarCenter.y - maxR),
                end = Offset(radarCenter.x, radarCenter.y + maxR),
                strokeWidth = 1f,
            )

            // Expanding pulse ring
            val pulseR = maxR * sweep
            drawCircle(
                color = CyanAccent.copy(alpha = (1f - sweep) * 0.45f),
                radius = pulseR,
                center = radarCenter,
                style = Stroke(width = 2.5f),
            )

            // Plot captured sample dots relative to radar center
            val scale = 28.dp.toPx()
            wifiSamples.forEach { sample ->
                val sx = radarCenter.x + (sample.x - 1.5f) * scale
                val sy = radarCenter.y + (sample.z - 1.5f) * scale
                val dotColor = RoomCatalog.signalColor(sample.rssiDbm)
                drawCircle(
                    color = dotColor.copy(alpha = 0.25f),
                    radius = 12.dp.toPx(),
                    center = Offset(sx, sy),
                )
                drawCircle(
                    color = dotColor,
                    radius = 5.dp.toPx(),
                    center = Offset(sx, sy),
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
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = stringResource(R.string.permission_rationale_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    Text(
                        text = stringResource(R.string.permission_rationale_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                    Button(
                        onClick = onRequestPermissions,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("grant_permissions_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CyanAccent,
                            contentColor = BackgroundAbyss,
                        ),
                    ) {
                        Text(stringResource(R.string.btn_grant_permissions))
                    }
                }
            }
        } else if (!arAvailable && wifiSamples.isEmpty()) {
            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp),
            ) {
                Text(
                    text = "Radar offline ativo · toque em \"Ponto Wi-Fi\" ou \"Modo Simulação Offline\"",
                    style = MonoMetricSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
    }
}
