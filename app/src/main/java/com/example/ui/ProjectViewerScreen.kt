package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bed
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Desk
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.TableRestaurant
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.FullScanProject
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.CyanSoft
import com.example.ui.theme.EmeraldAccent
import com.example.ui.theme.EmeraldSoft
import com.example.ui.theme.MonoMetricMedium
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalMedium
import com.example.ui.theme.SignalWeak
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfaceSlate
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun ProjectViewerScreen(
    uiState: ScanUiState,
    project: FullScanProject,
    viewModel: ScanViewModel,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = viewModel::navigateBack)
    val context = LocalContext.current

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = viewModel::navigateBack, modifier = Modifier.testTag("viewer_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.btn_back), tint = TextPrimary)
                }
                Column {
                    Text(
                        text = stringResource(R.string.app_title_full),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                    Text(
                        text = if (uiState.isDemoMode) "CASA DEMO · 100% OFFLINE" else "PROJETO 3D LOCAL",
                        style = MonoMetricSmall.copy(fontSize = 9.sp),
                        color = EmeraldAccent,
                    )
                }
            }

            Button(
                onClick = { viewModel.exportFullHouseObj(context) },
                colors = ButtonDefaults.buttonColors(containerColor = CyanSoft, contentColor = CyanAccent),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .height(48.dp)
                    .padding(end = 6.dp)
                    .testTag("export_house_obj_button"),
            ) {
                Icon(Icons.Filled.Download, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Casa .OBJ", style = MonoMetricSmall.copy(fontWeight = FontWeight.Bold))
            }
        }

        // KPI Summary Strip
        Surface(
            color = SurfaceSlate,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceAround,
            ) {
                KpiItem(stringResource(R.string.label_total_area), String.format(Locale.US, "%.1fm²", project.totalAreaSqMeters), CyanAccent)
                KpiItem(stringResource(R.string.label_rooms), project.rooms.size.toString(), TextPrimary)
                KpiItem(stringResource(R.string.label_objects), project.objects.size.toString(), EmeraldAccent)
                KpiItem(stringResource(R.string.label_wifi_pts), project.wifiPoints.size.toString(), SignalGood)
            }
        }

        // 3-Tab Navigation Bar
        TabRow(
            selectedTabIndex = uiState.viewerTab,
            containerColor = BackgroundAbyss,
            contentColor = CyanAccent,
            indicator = { positions ->
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[uiState.viewerTab]),
                    color = CyanAccent,
                    height = 2.5.dp,
                )
            },
            divider = {
                Box(Modifier.fillMaxWidth().height(1.dp).background(BorderHairline))
            },
        ) {
            Tab(
                selected = uiState.viewerTab == 0,
                onClick = { viewModel.setViewerTab(0) },
                modifier = Modifier.height(48.dp).testTag("tab_floor_plan"),
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.Layers, null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.tab_floor_plan), maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp))
                    }
                },
            )
            Tab(
                selected = uiState.viewerTab == 1,
                onClick = { viewModel.setViewerTab(1) },
                modifier = Modifier.height(48.dp).testTag("tab_house_3d"),
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.ViewInAr, null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.tab_house_3d), maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp))
                    }
                },
            )
            Tab(
                selected = uiState.viewerTab == 2,
                onClick = { viewModel.setViewerTab(2) },
                modifier = Modifier.height(48.dp).testTag("tab_objects_3d"),
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Filled.Widgets, null, modifier = Modifier.size(16.dp))
                        Text(stringResource(R.string.tab_objects_3d), maxLines = 1, style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp))
                    }
                },
            )
        }

        // Heatmap toggle strip on Tabs 0 & 1
        if (uiState.viewerTab == 0 || uiState.viewerTab == 1) {
            Surface(color = SurfaceSlate, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SignalLegendDot(SignalGood, ">-55")
                        SignalLegendDot(SignalMedium, "-55/-70")
                        SignalLegendDot(SignalWeak, "<-70")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.label_wifi_heatmap), style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                        Switch(
                            checked = uiState.showHeatmap,
                            onCheckedChange = viewModel::toggleHeatmap,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = BackgroundAbyss,
                                checkedTrackColor = CyanAccent,
                                uncheckedThumbColor = TextSecondary,
                                uncheckedTrackColor = SurfaceElevated,
                            ),
                            modifier = Modifier.testTag("wifi_heatmap_switch"),
                        )
                    }
                }
            }
        }

        // Tab Body
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (uiState.viewerTab) {
                0 -> FloorPlan2DCanvas(
                    project = project,
                    showHeatmap = uiState.showHeatmap,
                    hiddenObjectIds = uiState.hiddenObjectIds,
                )

                1 -> HouseModel3DView(
                    project = project,
                    showHeatmap = uiState.showHeatmap,
                    selectedObjectId = uiState.selectedObjectId,
                    hiddenObjectIds = uiState.hiddenObjectIds,
                    onSelectObject = viewModel::selectObjectIn3D,
                    onHideObject = viewModel::toggleObjectVisibility,
                    onInspectIsolated = viewModel::openObjectInspector,
                )

                2 -> ObjectsGalleryTab(
                    objects = project.objects,
                    hiddenObjectIds = uiState.hiddenObjectIds,
                    onToggleVisibility = viewModel::toggleObjectVisibility,
                    onOpenInspector = viewModel::openObjectInspector,
                    onExportObj = { viewModel.exportObjectObj(context, it) },
                )
            }
        }
    }
}

@Composable
private fun ObjectsGalleryTab(
    objects: List<ScannedObject3D>,
    hiddenObjectIds: Set<String>,
    onToggleVisibility: (String) -> Unit,
    onOpenInspector: (String) -> Unit,
    onExportObj: (ScannedObject3D) -> Unit,
) {
    if (objects.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Nenhum objeto 3D mapeado ainda.",
                style = MaterialTheme.typography.bodyLarge,
                color = TextSecondary,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("objects_gallery_list"),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(objects, key = { it.id }) { obj ->
            val isHidden = obj.id in hiddenObjectIds
            Surface(
                color = SurfaceSlate,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, if (isHidden) BorderHairline else CyanAccent.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isHidden) SurfaceElevated else EmeraldSoft),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = categoryIcon(obj.category),
                                    contentDescription = obj.displayName,
                                    tint = if (isHidden) TextSecondary else EmeraldAccent,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                            Column {
                                Text(
                                    text = obj.displayName,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isHidden) TextSecondary else TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.2f × %.2f × %.2f m (L×P×A)",
                                        obj.widthMeters,
                                        obj.depthMeters,
                                        obj.heightMeters,
                                    ),
                                    style = MonoMetricSmall,
                                    color = CyanAccent,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = obj.roomName,
                                        style = MonoMetricSmall.copy(fontSize = 10.sp),
                                        color = EmeraldAccent,
                                    )
                                    Text(
                                        text = "· ${(obj.confidence * 100).toInt()}% · ×${obj.detectionCount} frames",
                                        style = MonoMetricSmall.copy(fontSize = 9.5.sp),
                                        color = TextSecondary,
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = { onToggleVisibility(obj.id) },
                            modifier = Modifier.testTag("toggle_visibility_${obj.id}"),
                        ) {
                            Icon(
                                imageVector = if (isHidden) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (isHidden) "Mostrar na maquete 3D" else "Ocultar na maquete 3D",
                                tint = if (isHidden) TextSecondary else CyanAccent,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onOpenInspector(obj.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CyanAccent,
                                contentColor = BackgroundAbyss,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("open_inspector_${obj.id}"),
                        ) {
                            Icon(Icons.Filled.OpenInFull, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.btn_open_obj),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 12.sp),
                            )
                        }

                        Surface(
                            onClick = { onExportObj(obj) },
                            color = SurfaceElevated,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("quick_export_obj_${obj.id}"),
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Download, "Exportar .OBJ", tint = EmeraldAccent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

fun categoryIcon(category: ObjectCategory): ImageVector = when (category) {
    ObjectCategory.SOFA -> Icons.Filled.Weekend
    ObjectCategory.BED -> Icons.Filled.Bed
    ObjectCategory.DINING_TABLE -> Icons.Filled.TableRestaurant
    ObjectCategory.CHAIR -> Icons.Filled.Chair
    ObjectCategory.TV -> Icons.Filled.Tv
    ObjectCategory.REFRIGERATOR -> Icons.Filled.Kitchen
    ObjectCategory.DESK -> Icons.Filled.Desk
    ObjectCategory.WARDROBE -> Icons.Filled.Checkroom
    ObjectCategory.PLANT -> Icons.Filled.LocalFlorist
    ObjectCategory.UNKNOWN -> Icons.Filled.Widgets
}

@Composable
private fun KpiItem(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MonoMetricMedium, color = color)
        Text(label, style = MonoMetricSmall.copy(fontSize = 9.5.sp), color = TextSecondary)
    }
}

@Composable
private fun SignalLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(label, style = MonoMetricSmall.copy(fontSize = 9.5.sp), color = TextSecondary)
    }
}
