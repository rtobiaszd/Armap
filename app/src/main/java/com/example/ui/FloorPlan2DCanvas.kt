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
import androidx.compose.ui.graphics.Path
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
import com.example.ui.theme.BlueprintGrid
import com.example.ui.theme.DoorArc
import com.example.ui.theme.FurnitureStroke2D
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkMuted
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.SurfaceWhite
import com.example.ui.theme.WallOuter
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
        scale = (scale * zoomChange).coerceIn(0.6f, 4.5f)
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

            // 1. Real captured floor tiles (preserves true L/T/U corridors!) or room bounds fallback
            val hasMultiTiles = project.floorPlanes.size >= 2
            if (hasMultiTiles) {
                project.floorPlanes.forEach { fl ->
                    val col = SpatialCatalog.parseColorHex(fl.dominantColorHex, Color(0xFFEFF3F8)).copy(alpha = 0.85f)
                    if (fl.polygonXZ.size >= 3) {
                        val path = Path().apply {
                            val first = toScreen(fl.polygonXZ[0].x, fl.polygonXZ[0].z)
                            moveTo(first.x, first.y)
                            fl.polygonXZ.drop(1).forEach { p ->
                                val o = toScreen(p.x, p.z)
                                lineTo(o.x, o.y)
                            }
                            close()
                        }
                        drawPath(path, col)
                    } else {
                        val tl = toScreen(fl.centerX - fl.widthMeters / 2f, fl.centerZ - fl.heightMeters / 2f)
                        drawRect(col, tl, Size(fl.widthMeters * pxPerMeter + 1f, fl.heightMeters * pxPerMeter + 1f))
                    }
                }
            }

            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val sz = Size(room.widthMeters * pxPerMeter, room.lengthMeters * pxPerMeter)
                if (!hasMultiTiles) {
                    if (room.polygonXZ.size >= 3) {
                        val path = Path().apply {
                            val first = toScreen(room.polygonXZ[0].x, room.polygonXZ[0].z)
                            moveTo(first.x, first.y)
                            room.polygonXZ.drop(1).forEach { p ->
                                val o = toScreen(p.x, p.z)
                                lineTo(o.x, o.y)
                            }
                            close()
                        }
                        drawPath(path, SpatialCatalog.roomTint(room))
                    } else {
                        drawRect(color = SpatialCatalog.roomTint(room), topLeft = tl, size = sz)
                    }
                }

                val rssi = room.avgRssiDbm
                if (showHeatmap && rssi != null) {
                    val heat = SpatialCatalog.signalColor(rssi)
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

            // Optional real captured 3D point cloud projection (subtle dots colored from camera RGB)
            project.pointCloudSample.forEach { pt ->
                val p = toScreen(pt.x, pt.z)
                val col = SpatialCatalog.parseColorHex(pt.colorHex, InkMuted).copy(alpha = 0.38f)
                drawCircle(col, radius = 1.6.dp.toPx(), center = p)
            }

            // Real Wi-Fi readings heatmap (only drawn if actual Wi-Fi points exist)
            if (showHeatmap && project.wifiPoints.isNotEmpty()) {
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

            // 2. Furniture silhouettes tinted with real captured camera RGB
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
                drawRealFurniturePlan(obj, center, fw, fd, textMeasurer, objLabelStyle)
            }

            // 3. Real captured vertical ARCore wall segments (or derived room perimeter)
            val wallThick = (0.12f * pxPerMeter).coerceIn(3.dp.toPx(), 8.dp.toPx())
            if (project.walls.isNotEmpty()) {
                project.walls.forEach { wall ->
                    val rad = Math.toRadians(wall.rotationYDegrees.toDouble())
                    val dx = cos(rad).toFloat() * wall.widthMeters / 2f
                    val dz = sin(rad).toFloat() * wall.widthMeters / 2f
                    val wallCol = SpatialCatalog.parseColorHex(wall.dominantColorHex, WallOuter)
                    drawLine(
                        color = WallOuter,
                        start = toScreen(wall.centerX - dx, wall.centerZ - dz),
                        end = toScreen(wall.centerX + dx, wall.centerZ + dz),
                        strokeWidth = wallThick,
                    )
                    drawLine(
                        color = wallCol.copy(alpha = 0.85f),
                        start = toScreen(wall.centerX - dx, wall.centerZ - dz),
                        end = toScreen(wall.centerX + dx, wall.centerZ + dz),
                        strokeWidth = wallThick * 0.45f,
                    )
                }
            } else {
                project.rooms.forEach { room ->
                    val tl = toScreen(room.originX, room.originZ)
                    val rw = room.widthMeters * pxPerMeter
                    val rh = room.lengthMeters * pxPerMeter
                    drawRect(WallOuter, tl, Size(rw, rh), style = Stroke(width = wallThick))
                }
            }

            // 4. Door cutouts across real room transitions
            val doorW = (0.80f * pxPerMeter).coerceAtLeast(16.dp.toPx())
            project.doors.forEach { door ->
                drawMinimalDoor(door, toScreen(door.x, door.z), doorW, wallThick)
            }

            // 5. Room labels & exterior dimension lines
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
                val rssi = room.avgRssiDbm
                val infoText = if (showHeatmap && rssi != null) {
                    String.format(Locale.US, "%.1fm² · %ddBm", room.areaSqMeters, rssi)
                } else {
                    String.format(Locale.US, "%.1f m²", room.areaSqMeters)
                }
                val infoColor = if (showHeatmap && rssi != null) SpatialCatalog.signalColor(rssi) else InkSecondary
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

private fun DrawScope.drawRealFurniturePlan(
    obj: ScannedObject3D,
    center: Offset,
    w: Float,
    d: Float,
    textMeasurer: TextMeasurer,
    labelStyle: TextStyle,
) {
    val realFill = SpatialCatalog.parseColorHex(obj.dominantColorHex, InkMuted).copy(alpha = 0.42f)
    val realStroke = SpatialCatalog.parseColorHex(obj.secondaryColorHex, FurnitureStroke2D)

    rotate(degrees = obj.rotationYDegrees, pivot = center) {
        val tl = Offset(center.x - w / 2f, center.y - d / 2f)
        when (obj.category) {
            ObjectCategory.PLANT -> {
                val r = min(w, d) / 2f
                drawCircle(realFill, r, center)
                drawCircle(realStroke, r, center, style = Stroke(1.3.dp.toPx()))
            }
            ObjectCategory.SOFA -> {
                drawRoundRect(realFill, tl, Size(w, d), CornerRadius(4f, 4f))
                drawRoundRect(realStroke, tl, Size(w, d), CornerRadius(4f, 4f), style = Stroke(1.2.dp.toPx()))
            }
            ObjectCategory.WINDOW -> {
                val band = max(d, 7.dp.toPx())
                drawRect(Color(0xFFBAE6FD), Offset(center.x - w / 2f, center.y - band / 2f), Size(w, band))
                drawLine(AccentBlue, Offset(center.x - w / 2f, center.y - band / 2f), Offset(center.x + w / 2f, center.y - band / 2f), strokeWidth = 1.6.dp.toPx())
                drawLine(AccentBlue, Offset(center.x - w / 2f, center.y + band / 2f), Offset(center.x + w / 2f, center.y + band / 2f), strokeWidth = 1.6.dp.toPx())
                drawLine(SurfaceWhite, Offset(center.x - w / 2f, center.y), Offset(center.x + w / 2f, center.y), strokeWidth = 1.2.dp.toPx())
            }
            ObjectCategory.DOOR -> {
                val band = max(d, 6.dp.toPx())
                drawRect(DoorArc.copy(alpha = 0.25f), Offset(center.x - w / 2f, center.y - band / 2f), Size(w, band))
                drawLine(DoorArc, Offset(center.x - w / 2f, center.y), Offset(center.x + w / 2f, center.y), strokeWidth = 2.dp.toPx())
            }
            ObjectCategory.STAIRS -> {
                drawRect(realFill.copy(alpha = 0.55f), tl, Size(w, d))
                drawRect(InkPrimary, tl, Size(w, d), style = Stroke(1.3.dp.toPx()))
                val steps = 6
                for (i in 1 until steps) {
                    val sy = tl.y + (d * i / steps)
                    drawLine(InkPrimary.copy(alpha = 0.85f), Offset(tl.x, sy), Offset(tl.x + w, sy), strokeWidth = 1.2.dp.toPx())
                }
                // Direction arrow up the staircase
                drawLine(AccentBlue, Offset(center.x, tl.y + d * 0.85f), Offset(center.x, tl.y + d * 0.15f), strokeWidth = 1.6.dp.toPx())
            }
            ObjectCategory.LOW_WALL -> {
                val band = max(d, 7.dp.toPx())
                drawRect(realFill.copy(alpha = 0.72f), Offset(center.x - w / 2f, center.y - band / 2f), Size(w, band))
                drawRect(
                    InkSecondary,
                    Offset(center.x - w / 2f, center.y - band / 2f),
                    Size(w, band),
                    style = Stroke(1.2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))),
                )
            }
            ObjectCategory.ROOF -> {
                drawRect(realFill.copy(alpha = 0.40f), tl, Size(w, d))
                drawRect(Color(0xFFB45309).copy(alpha = 0.78f), tl, Size(w, d), style = Stroke(1.4.dp.toPx()))
                drawLine(Color(0xFFB45309), Offset(tl.x, center.y), Offset(tl.x + w, center.y), strokeWidth = 1.6.dp.toPx())
            }
            ObjectCategory.FACADE -> {
                drawRect(realFill.copy(alpha = 0.50f), tl, Size(w, d))
                drawRect(WallOuter, tl, Size(w, d), style = Stroke(2.2.dp.toPx()))
            }
            ObjectCategory.CORNER -> {
                val arm = max(min(w, d) * 1.3f, 9.dp.toPx())
                drawLine(Color(0xFF0EA5E9), Offset(center.x - arm / 2f, center.y), Offset(center.x + arm / 2f, center.y), strokeWidth = 2.4.dp.toPx())
                drawLine(Color(0xFF0EA5E9), Offset(center.x, center.y - arm / 2f), Offset(center.x, center.y + arm / 2f), strokeWidth = 2.4.dp.toPx())
                drawCircle(Color(0xFF0EA5E9), radius = 3.2.dp.toPx(), center = center)
            }
            else -> {
                drawRect(realFill, tl, Size(w, d))
                drawRect(realStroke, tl, Size(w, d), style = Stroke(1.2.dp.toPx()))
            }
        }
    }

    if (w > 28f && d > 16f && obj.category != ObjectCategory.PLANT && obj.category != ObjectCategory.DOOR && obj.category != ObjectCategory.WINDOW && obj.category != ObjectCategory.STAIRS && obj.category != ObjectCategory.CORNER) {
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
