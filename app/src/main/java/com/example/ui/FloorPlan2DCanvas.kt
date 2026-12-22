package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.DoorWay
import com.example.model.FullScanProject
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.AccentEmerald
import com.example.ui.theme.BedMattress
import com.example.ui.theme.BedPillow
import com.example.ui.theme.BlueprintGrid
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.DoorArc
import com.example.ui.theme.FurnitureFill2D
import com.example.ui.theme.FurnitureStroke2D
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.PlantFoliage
import com.example.ui.theme.SofaCushion
import com.example.ui.theme.SofaFabric
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.SurfaceWhite
import com.example.ui.theme.WallOuter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

@Composable
fun FloorPlan2DCanvas(
    project: FullScanProject,
    showHeatmap: Boolean,
    hiddenObjectIds: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }
    val textMeasurer = rememberTextMeasurer()

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(0.6f, 4.0f)
        panOffset += panChange
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(SurfaceWhite)
            .transformable(state = transformState)
            .testTag("floorplan_2d_canvas"),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Subtle architectural drafting paper grid
            val gridStep = 28.dp.toPx() * scale.coerceAtLeast(0.75f)
            val ox = ((panOffset.x % gridStep) + gridStep) % gridStep
            val oy = ((panOffset.y % gridStep) + gridStep) % gridStep
            var gx = ox
            while (gx < size.width) {
                drawLine(BlueprintGrid, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = oy
            while (gy < size.height) {
                drawLine(BlueprintGrid, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += gridStep
            }

            if (project.rooms.isEmpty()) return@Canvas

            val minX = project.rooms.minOf { it.originX }
            val maxX = project.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = project.rooms.minOf { it.originZ }
            val maxZ = project.rooms.maxOf { it.originZ + it.lengthMeters }

            val worldW = (maxX - minX).coerceAtLeast(1f)
            val worldH = (maxZ - minZ).coerceAtLeast(1f)
            val marginPx = 56.dp.toPx()
            val pxPerMeter = min(
                (size.width - marginPx * 2f) / worldW,
                (size.height - marginPx * 2f) / worldH,
            ) * scale

            val centerX = (minX + maxX) / 2f
            val centerZ = (minZ + maxZ) / 2f

            fun toScreen(wx: Float, wz: Float): Offset = Offset(
                size.width / 2f + (wx - centerX) * pxPerMeter + panOffset.x,
                size.height / 2f + (wz - centerZ) * pxPerMeter + panOffset.y,
            )

            // 1. Clean room fills + optional subtle Wi-Fi heatmap
            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val sz = Size(room.widthMeters * pxPerMeter, room.lengthMeters * pxPerMeter)
                drawRect(color = SpatialCatalog.roomTint(room.name), topLeft = tl, size = sz)

                if (showHeatmap) {
                    val heat = SpatialCatalog.signalColor(room.avgRssiDbm)
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(heat.copy(alpha = 0.30f), heat.copy(alpha = 0.08f)),
                            center = Offset(tl.x + sz.width / 2f, tl.y + sz.height / 2f),
                            radius = max(sz.width, sz.height) * 0.72f,
                        ),
                        topLeft = tl,
                        size = sz,
                    )
                }
            }

            if (showHeatmap) {
                project.wifiPoints.forEach { pt ->
                    val c = toScreen(pt.x, pt.z)
                    val col = SpatialCatalog.signalColor(pt.rssiDbm)
                    val r = (0.7f * pxPerMeter).coerceAtLeast(10f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(col.copy(alpha = 0.22f), Color.Transparent),
                            center = c,
                            radius = r,
                        ),
                        radius = r,
                        center = c,
                    )
                    drawCircle(col, radius = 3.dp.toPx(), center = c)
                }
            }

            // 2. Furniture silhouettes
            val objLabelStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Medium,
                color = InkPrimary,
            )
            project.objects.filter { it.id !in hiddenObjectIds }.forEach { obj ->
                val center = toScreen(obj.x, obj.z)
                val fw = obj.widthMeters * pxPerMeter
                val fd = obj.depthMeters * pxPerMeter
                drawFurniturePlan(obj, center, fw, fd, textMeasurer, objLabelStyle)
            }

            // 3. Crisp dark architectural walls
            val wallThick = (0.13f * pxPerMeter).coerceIn(3.dp.toPx(), 8.dp.toPx())
            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                drawRect(WallOuter, tl, Size(rw, rh), style = Stroke(width = wallThick))
            }

            // 4. Door cutouts with light cerulean swing arc
            val doorW = (0.80f * pxPerMeter).coerceAtLeast(16.dp.toPx())
            project.doors.forEach { door ->
                drawMinimalDoor(door, toScreen(door.x, door.z), doorW, wallThick)
            }

            // 5. Minimalist room labels & exterior dimension lines
            val titleStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = InkPrimary,
            )
            val areaStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = InkSecondary,
            )
            val dimStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = AccentBlue,
            )

            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                val cx = tl.x + rw / 2f
                val cy = tl.y + rh / 2f

                val nameLayout = textMeasurer.measure(room.name, style = titleStyle)
                val infoText = if (showHeatmap) {
                    String.format(Locale.US, "%.1fm² · %ddBm", room.areaSqMeters, room.avgRssiDbm)
                } else {
                    String.format(Locale.US, "%.1f m²", room.areaSqMeters)
                }
                val infoColor = if (showHeatmap) SpatialCatalog.signalColor(room.avgRssiDbm) else InkSecondary
                val infoLayout = textMeasurer.measure(infoText, style = areaStyle.copy(color = infoColor))

                val pillW = max(nameLayout.size.width, infoLayout.size.width) + 12.dp.toPx()
                val pillH = nameLayout.size.height + infoLayout.size.height + 6.dp.toPx()
                drawRoundRect(
                    color = SurfaceWhite.copy(alpha = 0.88f),
                    topLeft = Offset(cx - pillW / 2f, cy - pillH / 2f),
                    size = Size(pillW, pillH),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                drawText(nameLayout, topLeft = Offset(cx - nameLayout.size.width / 2f, cy - pillH / 2f + 2.dp.toPx()))
                drawText(infoLayout, topLeft = Offset(cx - infoLayout.size.width / 2f, cy - pillH / 2f + nameLayout.size.height + 3.dp.toPx()))

                drawCleanDimLine(
                    textMeasurer,
                    String.format(Locale.US, "%.2fm", room.widthMeters),
                    dimStyle,
                    Offset(tl.x, tl.y - 12.dp.toPx()),
                    Offset(tl.x + rw, tl.y - 12.dp.toPx()),
                    isHorizontal = true,
                )
                drawCleanDimLine(
                    textMeasurer,
                    String.format(Locale.US, "%.2fm", room.lengthMeters),
                    dimStyle,
                    Offset(tl.x - 14.dp.toPx(), tl.y),
                    Offset(tl.x - 14.dp.toPx(), tl.y + rh),
                    isHorizontal = false,
                )
            }

            // 6. Scale bar
            val barLen = pxPerMeter.coerceIn(38f, 120.dp.toPx())
            val barX = 16.dp.toPx()
            val barY = size.height - 20.dp.toPx()
            drawLine(InkPrimary, Offset(barX, barY), Offset(barX + barLen, barY), strokeWidth = 2.dp.toPx())
            drawLine(InkPrimary, Offset(barX, barY - 4.dp.toPx()), Offset(barX, barY + 4.dp.toPx()), strokeWidth = 2.dp.toPx())
            drawLine(InkPrimary, Offset(barX + barLen, barY - 4.dp.toPx()), Offset(barX + barLen, barY + 4.dp.toPx()), strokeWidth = 2.dp.toPx())
            val scaleTxt = textMeasurer.measure("1.0 m", style = areaStyle.copy(color = InkPrimary))
            drawText(scaleTxt, topLeft = Offset(barX + barLen / 2f - scaleTxt.size.width / 2f, barY - 17.dp.toPx()))
        }

        // Minimal Reset Zoom pill
        Surface(
            onClick = {
                scale = 1f
                panOffset = Offset.Zero
            },
            color = SurfaceWhite,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
                .testTag("reset_floorplan_zoom_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.CenterFocusStrong, "Centralizar", tint = InkPrimary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(String.format(Locale.US, "%.0f%%", scale * 100f), style = MonoMetricSmall, color = InkPrimary)
            }
        }
    }
}

private fun DrawScope.drawFurniturePlan(
    obj: ScannedObject3D,
    center: Offset,
    w: Float,
    d: Float,
    textMeasurer: TextMeasurer,
    labelStyle: TextStyle,
) {
    rotate(degrees = obj.rotationYDegrees, pivot = center) {
        val tl = Offset(center.x - w / 2f, center.y - d / 2f)
        when (obj.category) {
            ObjectCategory.SOFA -> {
                drawRoundRect(SofaFabric.copy(alpha = 0.25f), tl, Size(w, d), CornerRadius(4f, 4f))
                drawRect(SofaCushion.copy(alpha = 0.35f), Offset(tl.x + w * 0.1f, tl.y + d * 0.25f), Size(w * 0.8f, d * 0.7f))
                drawRoundRect(FurnitureStroke2D, tl, Size(w, d), CornerRadius(4f, 4f), style = Stroke(1.2.dp.toPx()))
            }

            ObjectCategory.BED -> {
                drawRect(BedMattress, tl, Size(w, d))
                drawRect(SofaFabric.copy(alpha = 0.22f), Offset(tl.x, tl.y + d * 0.52f), Size(w, d * 0.48f))
                drawRoundRect(BedPillow, Offset(tl.x + w * 0.08f, tl.y + d * 0.08f), Size(w * 0.38f, d * 0.18f), CornerRadius(3f, 3f))
                drawRoundRect(BedPillow, Offset(tl.x + w * 0.54f, tl.y + d * 0.08f), Size(w * 0.38f, d * 0.18f), CornerRadius(3f, 3f))
                drawRect(FurnitureStroke2D, tl, Size(w, d), style = Stroke(1.2.dp.toPx()))
            }

            ObjectCategory.PLANT -> {
                val r = min(w, d) / 2f
                drawCircle(PlantFoliage.copy(alpha = 0.25f), r, center)
                drawCircle(AccentEmerald, r, center, style = Stroke(1.3.dp.toPx()))
            }

            else -> {
                drawRect(FurnitureFill2D, tl, Size(w, d))
                drawRect(FurnitureStroke2D, tl, Size(w, d), style = Stroke(1.1.dp.toPx()))
            }
        }
    }

    if (w > 30f && d > 18f && obj.category != ObjectCategory.PLANT) {
        val m = textMeasurer.measure(obj.category.displayNamePt, style = labelStyle)
        drawText(m, topLeft = Offset(center.x - m.size.width / 2f, center.y - m.size.height / 2f))
    }
}

private fun DrawScope.drawMinimalDoor(door: DoorWay, center: Offset, doorW: Float, wallThick: Float) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
    if (door.isHorizontal) {
        drawRect(SurfaceWhite, Offset(center.x - doorW / 2f, center.y - wallThick * 0.85f), Size(doorW, wallThick * 1.7f))
        val hinge = Offset(center.x - doorW / 2f, center.y)
        drawLine(DoorArc, hinge, Offset(hinge.x, hinge.y + doorW), strokeWidth = 1.8.dp.toPx())
        drawArc(DoorArc.copy(alpha = 0.65f), 0f, 90f, false, Offset(hinge.x - doorW, hinge.y - doorW), Size(doorW * 2f, doorW * 2f), style = Stroke(1.2.dp.toPx(), pathEffect = dash))
    } else {
        drawRect(SurfaceWhite, Offset(center.x - wallThick * 0.85f, center.y - doorW / 2f), Size(wallThick * 1.7f, doorW))
        val hinge = Offset(center.x, center.y - doorW / 2f)
        drawLine(DoorArc, hinge, Offset(hinge.x + doorW, hinge.y), strokeWidth = 1.8.dp.toPx())
        drawArc(DoorArc.copy(alpha = 0.65f), 0f, 90f, false, Offset(hinge.x - doorW, hinge.y - doorW), Size(doorW * 2f, doorW * 2f), style = Stroke(1.2.dp.toPx(), pathEffect = dash))
    }
}

private fun DrawScope.drawCleanDimLine(
    textMeasurer: TextMeasurer,
    label: String,
    style: TextStyle,
    start: Offset,
    end: Offset,
    isHorizontal: Boolean,
) {
    val tick = 4.dp.toPx()
    val lineColor = InkSecondary.copy(alpha = 0.45f)
    drawLine(lineColor, start, end, strokeWidth = 1.dp.toPx())
    val measured = textMeasurer.measure(label, style = style)
    if (isHorizontal) {
        drawLine(lineColor, Offset(start.x, start.y - tick), Offset(start.x, start.y + tick), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x, end.y - tick), Offset(end.x, end.y + tick), strokeWidth = 1.dp.toPx())
        val midX = (start.x + end.x) / 2f - measured.size.width / 2f
        drawRect(SurfaceWhite, Offset(midX - 3f, start.y - measured.size.height / 2f), Size(measured.size.width + 6f, measured.size.height.toFloat()))
        drawText(measured, topLeft = Offset(midX, start.y - measured.size.height / 2f))
    } else {
        drawLine(lineColor, Offset(start.x - tick, start.y), Offset(start.x + tick, start.y), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x - tick, end.y), Offset(end.x + tick, end.y), strokeWidth = 1.dp.toPx())
        val midY = (start.y + end.y) / 2f - measured.size.height / 2f
        drawRect(SurfaceWhite, Offset(start.x - measured.size.width / 2f - 3f, midY - 1f), Size(measured.size.width + 6f, measured.size.height + 2f))
        drawText(measured, topLeft = Offset(start.x - measured.size.width / 2f, midY))
    }
}
