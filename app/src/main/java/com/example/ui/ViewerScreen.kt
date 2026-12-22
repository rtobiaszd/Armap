package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewInAr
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.HouseReconstruction
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.CyanSoft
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
fun ViewerScreen(
    uiState: MainUiState,
    reconstruction: HouseReconstruction,
    onBack: () -> Unit,
    onToggleHeatmap: (Boolean) -> Unit,
    onExportJson: (Boolean, String) -> Unit,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // 1. Top Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("viewer_back_button"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.btn_back_scanner),
                        tint = TextPrimary,
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.app_title_full),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                    Text(
                        text = if (uiState.isSimulationMode) "SIMULAÇÃO OFFLINE · 100% LOCAL" else "RECONSTRUÇÃO ARCORE · 100% LOCAL",
                        style = MonoMetricSmall.copy(fontSize = 9.sp),
                        color = CyanAccent,
                    )
                }
            }

            Button(
                onClick = {
                    viewModel.exportAndShareJson(context, onExportJson)
                },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CyanSoft,
                    contentColor = CyanAccent,
                ),
                border = BorderStroke(1.dp, CyanAccent.copy(alpha = 0.65f)),
                modifier = Modifier
                    .height(48.dp)
                    .padding(end = 6.dp)
                    .testTag("export_json_button"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "JSON",
                    style = MonoMetricSmall.copy(fontWeight = FontWeight.Bold),
                )
            }
        }

        // 2. KPI Summary Strip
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
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceAround,
            ) {
                SummaryMetric(
                    label = stringResource(R.string.label_total_area),
                    value = String.format(Locale.US, "%.1f m²", reconstruction.totalAreaSqMeters),
                    accent = CyanAccent,
                )
                SummaryMetric(
                    label = stringResource(R.string.label_rooms),
                    value = reconstruction.rooms.size.toString(),
                    accent = TextPrimary,
                )
                SummaryMetric(
                    label = stringResource(R.string.label_furniture),
                    value = reconstruction.furniture.size.toString(),
                    accent = TextPrimary,
                )
                SummaryMetric(
                    label = stringResource(R.string.label_points),
                    value = reconstruction.wifiSamples.size.toString(),
                    accent = SignalGood,
                )
            }
        }

        // 3. Dual Viewer TabRow
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = BackgroundAbyss,
            contentColor = CyanAccent,
            indicator = { tabPositions ->
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(tabPositions[selectedTab]),
                    color = CyanAccent,
                    height = 2.5.dp,
                )
            },
            divider = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(BorderHairline)
                )
            },
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                modifier = Modifier
                    .height(48.dp)
                    .testTag("tab_floorplan_2d"),
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.tab_floor_plan),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                modifier = Modifier
                    .height(48.dp)
                    .testTag("tab_model_3d"),
                text = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ViewInAr,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.tab_model_3d),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                },
            )
        }

        // 4. Heatmap Switch & Signal Legend Bar
        Surface(
            color = SurfaceSlate,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LegendDot(color = SignalGood, label = ">-55")
                    LegendDot(color = SignalMedium, label = "-55/-70")
                    LegendDot(color = SignalWeak, label = "<-70")
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.label_wifi_heatmap),
                        style = MaterialTheme.typography.labelMedium,
                        color = TextPrimary,
                    )
                    Switch(
                        checked = uiState.showHeatmap,
                        onCheckedChange = onToggleHeatmap,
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

        // 5. Main Interactive Canvas (2D Blueprint OR 3D SceneView Dollhouse)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            if (selectedTab == 0) {
                FloorPlan2DCanvas(
                    reconstruction = reconstruction,
                    showHeatmap = uiState.showHeatmap,
                )
            } else {
                Model3DViewer(
                    reconstruction = reconstruction,
                    showHeatmap = uiState.showHeatmap,
                )
            }
        }

        // 6. Local Technical Mesh Placement Advice Card
        Surface(
            color = SurfaceSlate,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(CyanSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Router,
                        contentDescription = null,
                        tint = CyanAccent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.label_mesh_advice).uppercase(),
                        style = MonoMetricSmall,
                        color = CyanAccent,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = reconstruction.meshPlacementAdvice,
                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 16.sp),
                        color = TextPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryMetric(
    label: String,
    value: String,
    accent: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MonoMetricMedium,
            color = accent,
        )
        Text(
            text = label,
            style = MonoMetricSmall.copy(fontSize = 9.5.sp),
            color = TextSecondary,
        )
    }
}

@Composable
private fun LegendDot(
    color: Color,
    label: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MonoMetricSmall.copy(fontSize = 9.5.sp),
            color = TextSecondary,
        )
    }
}
