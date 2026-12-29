package com.example.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.Bed
import androidx.compose.material.icons.filled.Chair
import androidx.compose.material.icons.filled.Checkroom
import androidx.compose.material.icons.filled.Countertops
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Desk
import androidx.compose.material.icons.filled.DirectionsBike
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fence
import androidx.compose.material.icons.filled.Kitchen
import androidx.compose.material.icons.filled.LocalFlorist
import androidx.compose.material.icons.filled.Roofing
import androidx.compose.material.icons.filled.SensorDoor
import androidx.compose.material.icons.filled.Stairs
import androidx.compose.material.icons.filled.TableRestaurant
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Weekend
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material.icons.filled.Window
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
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
import com.example.model.SpatialCatalog
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceSoft
import com.example.ui.theme.SurfaceWhite
import java.io.File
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

    val texturedCount = remember(project) {
        project.objects.count { !it.texturePath.isNullOrBlank() } +
            project.walls.count { !it.texturePath.isNullOrBlank() } +
            project.floorPlanes.count { !it.texturePath.isNullOrBlank() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Minimal Header with real captured counts + .ZIP (.OBJ+.MTL+Texturas) export
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                IconButton(onClick = viewModel::navigateBack, modifier = Modifier.testTag("viewer_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.btn_back), tint = InkPrimary)
                }
                Column {
                    Text(
                        text = String.format(Locale.US, "%.1f m² · %d paredes", project.totalAreaSqMeters, project.walls.size),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${project.objects.size} obj · $texturedCount texturas reais · ${project.pointCloudSample.size} pts",
                        style = MonoMetricSmall.copy(fontSize = 10.sp),
                        color = InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            OutlinedButton(
                onClick = { viewModel.exportFullHouseObj(context) },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .height(48.dp)
                    .padding(end = 6.dp)
                    .testTag("export_house_obj_button"),
            ) {
                Icon(Icons.Filled.Download, null, tint = InkPrimary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(stringResource(R.string.btn_export_house_obj), style = MonoMetricSmall, color = InkPrimary)
            }
        }

        // Honest sensor fusion pills (only show sensors that genuinely contributed data)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (project.usedDepthApi) FusionBadge("Depth API")
            if (project.usedMediaPipe) FusionBadge("MediaPipe IA")
            if (texturedCount > 0) FusionBadge("Texturas Câmera")
            if (project.usedWifi) FusionBadge("Wi-Fi Real")
        }

        // Minimalist Segmented Pill Tabs: 2D | 3D | Objetos
        Surface(
            color = SurfaceSoft,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val tabs = listOf(
                    stringResource(R.string.tab_2d) to "tab_floor_plan",
                    stringResource(R.string.tab_3d) to "tab_house_3d",
                    "${stringResource(R.string.tab_objects)} (${project.objects.size})" to "tab_objects_3d",
                )
                tabs.forEachIndexed { idx, (label, tag) ->
                    val selected = uiState.viewerTab == idx
                    Surface(
                        color = if (selected) SurfaceWhite else SurfaceSoft,
                        shape = RoundedCornerShape(10.dp),
                        shadowElevation = if (selected) 2.dp else 0.dp,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { viewModel.setViewerTab(idx) }
                            .testTag(tag),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) InkPrimary else InkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // Wi-Fi toggle bar shown ONLY when real Wi-Fi data was actually captured
        if ((uiState.viewerTab == 0 || uiState.viewerTab == 1) && project.wifiPoints.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = stringResource(R.string.label_wifi_heatmap),
                    style = MaterialTheme.typography.bodyMedium,
                    color = InkSecondary,
                )
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = uiState.showHeatmap,
                    onCheckedChange = viewModel::toggleHeatmap,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = SurfaceWhite,
                        checkedTrackColor = AccentBlue,
                        uncheckedThumbColor = SurfaceWhite,
                        uncheckedTrackColor = HairlineBorder,
                    ),
                    modifier = Modifier.testTag("wifi_heatmap_switch"),
                )
            }
        }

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
                    onExportObject = { viewModel.exportObjectObj(context, it) },
                )

                2 -> RealObjectsList(
                    objects = project.objects,
                    onOpenInspector = viewModel::openObjectInspector,
                    onExportObj = { viewModel.exportObjectObj(context, it) },
                )
            }
        }
    }
}

@Composable
private fun FusionBadge(text: String) {
    Surface(
        color = SurfaceWhite,
        shape = RoundedCornerShape(50.dp),
        border = BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.45f)),
    ) {
        Text(
            text = text,
            style = MonoMetricSmall.copy(fontSize = 10.sp),
            color = InkPrimary,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun RealObjectsList(
    objects: List<ScannedObject3D>,
    onOpenInspector: (String) -> Unit,
    onExportObj: (ScannedObject3D) -> Unit,
) {
    if (objects.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Nenhum objeto isolado detectado neste mapeamento.",
                style = MaterialTheme.typography.bodyLarge,
                color = InkSecondary,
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
            val texBitmap = remember(obj.texturePath) {
                obj.texturePath?.let { p ->
                    val f = File(p)
                    if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() else null
                }
            }

            Surface(
                color = SurfaceWhite,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { onOpenInspector(obj.id) },
                    ) {
                        if (texBitmap != null) {
                            Image(
                                bitmap = texBitmap,
                                contentDescription = "Textura real de ${obj.displayName}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(SpatialCatalog.parseColorHex(obj.dominantColorHex, SurfaceSoft)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = categoryIcon(obj.category),
                                    contentDescription = obj.displayName,
                                    tint = SurfaceWhite,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }

                        Column {
                            Text(
                                text = obj.displayName,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%s · %.2f×%.2f×%.2fm",
                                    obj.roomName,
                                    obj.widthMeters,
                                    obj.depthMeters,
                                    obj.heightMeters,
                                ),
                                style = MonoMetricSmall,
                                color = InkSecondary,
                            )
                            Text(
                                text = obj.captureSource,
                                style = MonoMetricSmall.copy(fontSize = 9.sp),
                                color = AccentBlue,
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = { onOpenInspector(obj.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = SurfaceSoft,
                                contentColor = InkPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_inspector_${obj.id}"),
                        ) {
                            Text(stringResource(R.string.btn_inspect), style = MaterialTheme.typography.labelLarge)
                        }

                        Surface(
                            onClick = { onExportObj(obj) },
                            color = InkPrimary,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("quick_export_obj_${obj.id}"),
                        ) {
                            Box(modifier = Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.Download, "Exportar .OBJ + Textura", tint = SurfaceWhite, modifier = Modifier.size(18.dp))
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
    ObjectCategory.BICYCLE -> Icons.Filled.DirectionsBike
    ObjectCategory.COUNTER -> Icons.Filled.Countertops
    ObjectCategory.DOOR -> Icons.Filled.SensorDoor
    ObjectCategory.WINDOW -> Icons.Filled.Window
    ObjectCategory.LOW_WALL -> Icons.Filled.Fence
    ObjectCategory.STAIRS -> Icons.Filled.Stairs
    ObjectCategory.ROOF -> Icons.Filled.Roofing
    ObjectCategory.FACADE -> Icons.Filled.Apartment
    ObjectCategory.CORNER -> Icons.Filled.CropFree
    ObjectCategory.UNKNOWN -> Icons.Filled.Widgets
}
