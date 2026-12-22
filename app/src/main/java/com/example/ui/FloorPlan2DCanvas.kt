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
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BedMattress
import com.example.ui.theme.BedPillow
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DoorArc
import com.example.ui.theme.EmeraldAccent
import com.example.ui.theme.FurnitureFill
import com.example.ui.theme.FurnitureStroke
import com.example.ui.theme.GridLine
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.PlantFoliage
import com.example.ui.theme.SofaCushion
import com.example.ui.theme.SofaFabric
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.WallInner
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
            .background(BackgroundAbyss)
            .transformable(state = transformState)
            .testTag("floorplan_2d_canvas"),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // 1. Blueprint grid
            val gridStep = 28.dp.toPx() * scale.coerceAtLeast(0.75f)
            val ox = ((panOffset.x % gridStep) + gridStep) % gridStep
            val oy = ((panOffset.y % gridStep) + gridStep) % gridStep
            var gx = ox
            while (gx < size.width) {
                drawLine(GridLine, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = oy
            while (gy < size.height) {
                drawLine(GridLine, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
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

            // 2. Room floors + Wi-Fi heatmap gradient
            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val sz = Size(room.widthMeters * pxPerMeter, room.lengthMeters * pxPerMeter)
                drawRect(color = SpatialCatalog.roomTint(room.name), topLeft = tl, size = sz)

                if (showHeatmap) {
                    val heat = SpatialCatalog.signalColor(room.avgRssiDbm)
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(heat.copy(alpha = 0.42f), heat.copy(alpha = 0.14f)),
                            center = Offset(tl.x + sz.width / 2f, tl.y + sz.height / 2f),
                            radius = max(sz.width, sz.height) * 0.7f,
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
                            colors = listOf(col.copy(alpha = 0.28f), Color.Transparent),
                            center = c,
                            radius = r,
                        ),
                        radius = r,
                        center = c,
                    )
                    drawCircle(col, radius = 3.2.dp.toPx(), center = c)
                }
            }

            // 3. Detailed Furniture Silhouettes rotated to wall orientation
            val objLabelStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
            project.objects.filter { it.id !in hiddenObjectIds }.forEach { obj ->
                val center = toScreen(obj.x, obj.z)
                val fw = obj.widthMeters * pxPerMeter
                val fd = obj.depthMeters * pxPerMeter
                drawFurnitureSilhouette(obj, center, fw, fd, textMeasurer, objLabelStyle)
            }

            // 4. Walls
            val wallThick = (0.14f * pxPerMeter).coerceIn(3.5.dp.toPx(), 10.dp.toPx())
            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                drawRect(WallOuter, tl, Size(rw, rh), style = Stroke(width = wallThick))
                drawRect(
                    WallInner.copy(alpha = 0.55f),
                    Offset(tl.x + wallThick * 0.5f, tl.y + wallThick * 0.5f),
                    Size((rw - wallThick).coerceAtLeast(1f), (rh - wallThick).coerceAtLeast(1f)),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // 5. Doorway cutouts with dashed swing arcs
            val doorW = (0.82f * pxPerMeter).coerceAtLeast(16.dp.toPx())
            project.doors.forEach { door ->
                drawDoorWay(door, toScreen(door.x, door.z), doorW, wallThick)
            }

            // 6. Room titles, area, RSSI & exterior dimension lines ("cotas")
            val titleStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            val metaStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                color = EmeraldAccent,
            )
            val dimStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = CyanAccent,
            )

            project.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                val cx = tl.x + rw / 2f
                val cy = tl.y + rh / 2f

                val nameLayout = textMeasurer.measure(room.name, style = titleStyle)
                val infoText = String.format(Locale.US, "%.1fm² · %ddBm", room.areaSqMeters, room.avgRssiDbm)
                val infoLayout = textMeasurer.measure(infoText, style = metaStyle.copy(color = SpatialCatalog.signalColor(room.avgRssiDbm)))
                val pillW = max(nameLayout.size.width, infoLayout.size.width) + 12.dp.toPx()
                val pillH = nameLayout.size.height + infoLayout.size.height + 6.dp.toPx()

                drawRoundRect(
                    color = BackgroundAbyss.copy(alpha = 0.78f),
                    topLeft = Offset(cx - pillW / 2f, cy - pillH / 2f),
                    size = Size(pillW, pillH),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                )
                drawText(nameLayout, topLeft = Offset(cx - nameLayout.size.width / 2f, cy - pillH / 2f + 2.dp.toPx()))
                drawText(infoLayout, topLeft = Offset(cx - infoLayout.size.width / 2f, cy - pillH / 2f + nameLayout.size.height + 3.dp.toPx()))

                drawDimensionLine(
                    textMeasurer,
                    String.format(Locale.US, "%.2fm", room.widthMeters),
                    dimStyle,
                    Offset(tl.x, tl.y - 12.dp.toPx()),
                    Offset(tl.x + rw, tl.y - 12.dp.toPx()),
                    isHorizontal = true,
                )
                drawDimensionLine(
                    textMeasurer,
                    String.format(Locale.US, "%.2fm", room.lengthMeters),
                    dimStyle,
                    Offset(tl.x - 14.dp.toPx(), tl.y),
                    Offset(tl.x - 14.dp.toPx(), tl.y + rh),
                    isHorizontal = false,
                )
            }

            // 7. 1-meter scale bar
            val barLen = pxPerMeter.coerceIn(38f, 120.dp.toPx())
            val barX = 16.dp.toPx()
            val barY = size.height - 20.dp.toPx()
            drawLine(CyanAccent, Offset(barX, barY), Offset(barX + barLen, barY), strokeWidth = 2.dp.toPx())
            drawLine(CyanAccent, Offset(barX, barY - 5.dp.toPx()), Offset(barX, barY + 5.dp.toPx()), strokeWidth = 2.dp.toPx())
            drawLine(CyanAccent, Offset(barX + barLen, barY - 5.dp.toPx()), Offset(barX + barLen, barY + 5.dp.toPx()), strokeWidth = 2.dp.toPx())
            val scaleTxt = textMeasurer.measure("1.0 m", style = dimStyle)
            drawText(scaleTxt, topLeft = Offset(barX + barLen / 2f - scaleTxt.size.width / 2f, barY - 17.dp.toPx()))
        }

        // Reset Zoom pill (48dp touch target)
        Surface(
            onClick = {
                scale = 1f
                panOffset = Offset.Zero
            },
            color = SurfaceOverlay,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp)
                .testTag("reset_floorplan_zoom_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.CenterFocusStrong, "Centralizar", tint = CyanAccent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(String.format(Locale.US, "%.0f%%", scale * 100f), style = MonoMetricSmall, color = TextPrimary)
            }
        }
    }
}

private fun DrawScope.drawFurnitureSilhouette(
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
                drawRoundRect(SofaFabric, tl, Size(w, d), CornerRadius(4f, 4f))
                drawRect(SofaCushion, Offset(tl.x + w * 0.1f, tl.y + d * 0.25f), Size(w * 0.8f, d * 0.7f))
                // 3 cushion dividers
                drawLine(BackgroundAbyss.copy(alpha = 0.45f), Offset(tl.x + w * 0.37f, tl.y + d * 0.25f), Offset(tl.x + w * 0.37f, tl.y + d * 0.95f), 1.2f)
                drawLine(BackgroundAbyss.copy(alpha = 0.45f), Offset(tl.x + w * 0.63f, tl.y + d * 0.25f), Offset(tl.x + w * 0.63f, tl.y + d * 0.95f), 1.2f)
                drawRoundRect(FurnitureStroke, tl, Size(w, d), CornerRadius(4f, 4f), style = Stroke(1.3.dp.toPx()))
            }

            ObjectCategory.BED -> {
                drawRect(BedMattress.copy(alpha = 0.85f), tl, Size(w, d))
                drawRect(SofaFabric.copy(alpha = 0.75f), Offset(tl.x, tl.y + d * 0.52f), Size(w, d * 0.48f))
                // Two pillows at top edge
                drawRoundRect(BedPillow, Offset(tl.x + w * 0.08f, tl.y + d * 0.08f), Size(w * 0.38f, d * 0.18f), CornerRadius(3f, 3f))
                drawRoundRect(BedPillow, Offset(tl.x + w * 0.54f, tl.y + d * 0.08f), Size(w * 0.38f, d * 0.18f), CornerRadius(3f, 3f))
                drawRect(FurnitureStroke, tl, Size(w, d), style = Stroke(1.3.dp.toPx()))
            }

            ObjectCategory.PLANT -> {
                val r = min(w, d) / 2f
                drawCircle(PlantFoliage.copy(alpha = 0.55f), r, center)
                drawCircle(EmeraldAccent, r, center, style = Stroke(1.4.dp.toPx()))
            }

            ObjectCategory.REFRIGERATOR -> {
                drawRect(FurnitureFill, tl, Size(w, d))
                drawLine(CyanAccent.copy(alpha = 0.6f), Offset(tl.x, center.y), Offset(tl.x + w, center.y), 1f)
                drawRect(FurnitureStroke, tl, Size(w, d), style = Stroke(1.3.dp.toPx()))
            }

            else -> {
                drawRect(FurnitureFill.copy(alpha = 0.9f), tl, Size(w, d))
                drawRect(FurnitureStroke, tl, Size(w, d), style = Stroke(1.2.dp.toPx()))
            }
        }
    }

    if (w > 28f && d > 18f && obj.category != ObjectCategory.PLANT) {
        val m = textMeasurer.measure(obj.category.displayNamePt, style = labelStyle)
        drawText(m, topLeft = Offset(center.x - m.size.width / 2f, center.y - m.size.height / 2f))
    }
}

private fun DrawScope.drawDoorWay(door: DoorWay, center: Offset, doorW: Float, wallThick: Float) {
    val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
    if (door.isHorizontal) {
        drawRect(BackgroundAbyss, Offset(center.x - doorW / 2f, center.y - wallThick * 0.85f), Size(doorW, wallThick * 1.7f))
        val hinge = Offset(center.x - doorW / 2f, center.y)
        drawLine(DoorArc, hinge, Offset(hinge.x, hinge.y + doorW), strokeWidth = 2.dp.toPx())
        drawArc(DoorArc.copy(alpha = 0.85f), 0f, 90f, false, Offset(hinge.x - doorW, hinge.y - doorW), Size(doorW * 2f, doorW * 2f), style = Stroke(1.3.dp.toPx(), pathEffect = dash))
    } else {
        drawRect(BackgroundAbyss, Offset(center.x - wallThick * 0.85f, center.y - doorW / 2f), Size(wallThick * 1.7f, doorW))
        val hinge = Offset(center.x, center.y - doorW / 2f)
        drawLine(DoorArc, hinge, Offset(hinge.x + doorW, hinge.y), strokeWidth = 2.dp.toPx())
        drawArc(DoorArc.copy(alpha = 0.85f), 0f, 90f, false, Offset(hinge.x - doorW, hinge.y - doorW), Size(doorW * 2f, doorW * 2f), style = Stroke(1.3.dp.toPx(), pathEffect = dash))
    }
}

private fun DrawScope.drawDimensionLine(
    textMeasurer: TextMeasurer,
    label: String,
    style: TextStyle,
    start: Offset,
    end: Offset,
    isHorizontal: Boolean,
) {
    val tick = 4.dp.toPx()
    val lineColor = CyanAccent.copy(alpha = 0.45f)
    drawLine(lineColor, start, end, strokeWidth = 1.dp.toPx())
    val measured = textMeasurer.measure(label, style = style)
    if (isHorizontal) {
        drawLine(lineColor, Offset(start.x, start.y - tick), Offset(start.x, start.y + tick), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x, end.y - tick), Offset(end.x, end.y + tick), strokeWidth = 1.dp.toPx())
        val midX = (start.x + end.x) / 2f - measured.size.width / 2f
        drawRect(BackgroundAbyss.copy(alpha = 0.88f), Offset(midX - 2f, start.y - measured.size.height / 2f), Size(measured.size.width + 4f, measured.size.height.toFloat()))
        drawText(measured, topLeft = Offset(midX, start.y - measured.size.height / 2f))
    } else {
        drawLine(lineColor, Offset(start.x - tick, start.y), Offset(start.x + tick, start.y), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x - tick, end.y), Offset(end.x + tick, end.y), strokeWidth = 1.dp.toPx())
        val midY = (start.y + end.y) / 2f - measured.size.height / 2f
        drawRect(BackgroundAbyss.copy(alpha = 0.88f), Offset(start.x - measured.size.width / 2f - 2f, midY - 1f), Size(measured.size.width + 4f, measured.size.height + 2f))
        drawText(measured, topLeft = Offset(start.x - measured.size.width / 2f, midY))
    }
}
