package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.DoorOpening
import com.example.model.HouseReconstruction
import com.example.model.RoomCatalog
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.DoorArc
import com.example.ui.theme.FurnitureFill
import com.example.ui.theme.FurnitureStroke
import com.example.ui.theme.GridLine
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WallInner
import com.example.ui.theme.WallOuter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

@Composable
fun FloorPlan2DCanvas(
    reconstruction: HouseReconstruction,
    showHeatmap: Boolean,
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
            // 1. Technical CAD blueprint grid
            val gridStep = 28.dp.toPx() * scale.coerceAtLeast(0.75f)
            val offsetX = ((panOffset.x % gridStep) + gridStep) % gridStep
            val offsetY = ((panOffset.y % gridStep) + gridStep) % gridStep
            var gx = offsetX
            while (gx < size.width) {
                drawLine(GridLine, Offset(gx, 0f), Offset(gx, size.height), strokeWidth = 1f)
                gx += gridStep
            }
            var gy = offsetY
            while (gy < size.height) {
                drawLine(GridLine, Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                gy += gridStep
            }

            if (reconstruction.rooms.isEmpty()) return@Canvas

            // 2. Compute world bounding box
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            for (room in reconstruction.rooms) {
                minX = min(minX, room.originX)
                maxX = max(maxX, room.originX + room.widthMeters)
                minZ = min(minZ, room.originZ)
                maxZ = max(maxZ, room.originZ + room.lengthMeters)
            }

            val worldW = (maxX - minX).coerceAtLeast(1f)
            val worldH = (maxZ - minZ).coerceAtLeast(1f)
            val marginPx = 56.dp.toPx()
            val basePxPerMeter = min(
                (size.width - marginPx * 2f) / worldW,
                (size.height - marginPx * 2f) / worldH,
            )
            val pxPerMeter = basePxPerMeter * scale

            val centerWorldX = (minX + maxX) / 2f
            val centerWorldZ = (minZ + maxZ) / 2f

            fun toScreen(wx: Float, wz: Float): Offset {
                val sx = size.width / 2f + (wx - centerWorldX) * pxPerMeter + panOffset.x
                val sy = size.height / 2f + (wz - centerWorldZ) * pxPerMeter + panOffset.y
                return Offset(sx, sy)
            }

            // 3. Draw room floors + optional Wi-Fi heatmap gradients
            reconstruction.rooms.forEach { room ->
                val topLeft = toScreen(room.originX, room.originZ)
                val rectW = room.widthMeters * pxPerMeter
                val rectH = room.lengthMeters * pxPerMeter
                val rectSize = Size(rectW, rectH)

                val baseTint = RoomCatalog.roomColor(room.name)
                drawRect(color = baseTint, topLeft = topLeft, size = rectSize)

                if (showHeatmap) {
                    val heatColor = RoomCatalog.signalColor(room.avgRssiDbm)
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                heatColor.copy(alpha = 0.42f),
                                heatColor.copy(alpha = 0.16f),
                            ),
                            center = Offset(topLeft.x + rectW / 2f, topLeft.y + rectH / 2f),
                            radius = max(rectW, rectH) * 0.72f,
                        ),
                        topLeft = topLeft,
                        size = rectSize,
                    )
                }
            }

            // 4. Optional fine Wi-Fi sample halos when heatmap enabled
            if (showHeatmap) {
                reconstruction.wifiSamples.forEach { pt ->
                    val center = toScreen(pt.x, pt.z)
                    val color = RoomCatalog.signalColor(pt.rssiDbm)
                    val haloRadius = (0.75f * pxPerMeter).coerceAtLeast(10f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(color.copy(alpha = 0.28f), Color.Transparent),
                            center = center,
                            radius = haloRadius,
                        ),
                        radius = haloRadius,
                        center = center,
                    )
                    drawCircle(
                        color = color,
                        radius = 3.2.dp.toPx(),
                        center = center,
                    )
                }
            }

            // 5. Draw furniture rectangles with labels
            val furnitureLabelStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = TextPrimary,
            )
            reconstruction.furniture.forEach { item ->
                val center = toScreen(item.x, item.z)
                val fw = item.widthMeters * pxPerMeter
                val fd = item.depthMeters * pxPerMeter
                val topLeft = Offset(center.x - fw / 2f, center.y - fd / 2f)

                drawRect(
                    color = FurnitureFill.copy(alpha = 0.90f),
                    topLeft = topLeft,
                    size = Size(fw, fd),
                )
                drawRect(
                    color = FurnitureStroke,
                    topLeft = topLeft,
                    size = Size(fw, fd),
                    style = Stroke(width = 1.4.dp.toPx()),
                )

                if (fw > 34f && fd > 18f) {
                    val label = RoomCatalog.displayLabel(item.label)
                    val measured = textMeasurer.measure(label, style = furnitureLabelStyle)
                    if (measured.size.width < fw + 16f) {
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(
                                center.x - measured.size.width / 2f,
                                center.y - measured.size.height / 2f,
                            ),
                        )
                    }
                }
            }

            // 6. Architectural walls (thick outer / medium inner)
            val wallThickness = (0.14f * pxPerMeter).coerceIn(3.5.dp.toPx(), 10.dp.toPx())
            reconstruction.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                drawRect(
                    color = WallOuter,
                    topLeft = tl,
                    size = Size(rw, rh),
                    style = Stroke(width = wallThickness),
                )
                drawRect(
                    color = WallInner.copy(alpha = 0.55f),
                    topLeft = Offset(tl.x + wallThickness * 0.5f, tl.y + wallThickness * 0.5f),
                    size = Size(
                        (rw - wallThickness).coerceAtLeast(1f),
                        (rh - wallThickness).coerceAtLeast(1f),
                    ),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            // 7. Doors with gap cutout and architectural swing arc
            val doorWidthPx = (0.82f * pxPerMeter).coerceAtLeast(16.dp.toPx())
            reconstruction.doors.forEach { door ->
                drawDoorOpening(
                    door = door,
                    center = toScreen(door.x, door.z),
                    doorWidthPx = doorWidthPx,
                    wallThickness = wallThickness,
                )
            }

            // 8. Room titles, area, avg RSSI, and dimension lines ("cotas")
            val titleStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
            )
            val metaStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = CyanAccent,
            )
            val dimStyle = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                color = CyanAccent.copy(alpha = 0.92f),
            )

            reconstruction.rooms.forEach { room ->
                val tl = toScreen(room.originX, room.originZ)
                val rw = room.widthMeters * pxPerMeter
                val rh = room.lengthMeters * pxPerMeter
                val cx = tl.x + rw / 2f
                val cy = tl.y + rh / 2f

                // Room Name & Stats
                val nameLayout = textMeasurer.measure(room.name, style = titleStyle)
                val infoText = String.format(Locale.US, "%.1f m² · %d dBm", room.areaSqMeters, room.avgRssiDbm)
                val rssiColor = RoomCatalog.signalColor(room.avgRssiDbm)
                val infoLayout = textMeasurer.measure(infoText, style = metaStyle.copy(color = rssiColor))

                val pillW = max(nameLayout.size.width, infoLayout.size.width) + 14.dp.toPx()
                val pillH = nameLayout.size.height + infoLayout.size.height + 8.dp.toPx()
                drawRoundRect(
                    color = BackgroundAbyss.copy(alpha = 0.78f),
                    topLeft = Offset(cx - pillW / 2f, cy - pillH / 2f),
                    size = Size(pillW, pillH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()),
                )
                drawText(
                    nameLayout,
                    topLeft = Offset(cx - nameLayout.size.width / 2f, cy - pillH / 2f + 3.dp.toPx()),
                )
                drawText(
                    infoLayout,
                    topLeft = Offset(cx - infoLayout.size.width / 2f, cy - pillH / 2f + nameLayout.size.height + 4.dp.toPx()),
                )

                // Dimension line — Top width
                val widthText = String.format(Locale.US, "%.2fm", room.widthMeters)
                drawDimensionLine(
                    textMeasurer = textMeasurer,
                    label = widthText,
                    style = dimStyle,
                    start = Offset(tl.x, tl.y - 12.dp.toPx()),
                    end = Offset(tl.x + rw, tl.y - 12.dp.toPx()),
                    isHorizontal = true,
                )

                // Dimension line — Left length
                val lengthText = String.format(Locale.US, "%.2fm", room.lengthMeters)
                drawDimensionLine(
                    textMeasurer = textMeasurer,
                    label = lengthText,
                    style = dimStyle,
                    start = Offset(tl.x - 14.dp.toPx(), tl.y),
                    end = Offset(tl.x - 14.dp.toPx(), tl.y + rh),
                    isHorizontal = false,
                )
            }

            // 9. Overall 1-meter scale indicator (bottom-left)
            val barLength = pxPerMeter.coerceIn(40f, 120.dp.toPx())
            val barY = size.height - 20.dp.toPx()
            val barX = 16.dp.toPx()
            drawLine(CyanAccent, Offset(barX, barY), Offset(barX + barLength, barY), strokeWidth = 2.dp.toPx())
            drawLine(CyanAccent, Offset(barX, barY - 5.dp.toPx()), Offset(barX, barY + 5.dp.toPx()), strokeWidth = 2.dp.toPx())
            drawLine(CyanAccent, Offset(barX + barLength, barY - 5.dp.toPx()), Offset(barX + barLength, barY + 5.dp.toPx()), strokeWidth = 2.dp.toPx())
            val scaleText = textMeasurer.measure(
                "1.0 m",
                style = dimStyle,
            )
            drawText(scaleText, topLeft = Offset(barX + barLength / 2f - scaleText.size.width / 2f, barY - 18.dp.toPx()))
        }

        // Reset Zoom pill button (48dp touch target)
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
                Icon(
                    imageVector = Icons.Filled.CenterFocusStrong,
                    contentDescription = "Centralizar planta",
                    tint = CyanAccent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = String.format(Locale.US, "%.0f%%", scale * 100f),
                    style = MonoMetricSmall,
                    color = TextPrimary,
                )
            }
        }
    }
}

private fun DrawScope.drawDoorOpening(
    door: DoorOpening,
    center: Offset,
    doorWidthPx: Float,
    wallThickness: Float,
) {
    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
    if (door.isHorizontalWall) {
        // Wall gap cutout
        drawRect(
            color = BackgroundAbyss,
            topLeft = Offset(center.x - doorWidthPx / 2f, center.y - wallThickness * 0.85f),
            size = Size(doorWidthPx, wallThickness * 1.7f),
        )
        val hinge = Offset(center.x - doorWidthPx / 2f, center.y)
        // Hinged door leaf
        drawLine(
            color = DoorArc,
            start = hinge,
            end = Offset(hinge.x, hinge.y + doorWidthPx),
            strokeWidth = 2.dp.toPx(),
        )
        // Swing arc
        drawArc(
            color = DoorArc.copy(alpha = 0.85f),
            startAngle = 0f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(hinge.x - doorWidthPx, hinge.y - doorWidthPx),
            size = Size(doorWidthPx * 2f, doorWidthPx * 2f),
            style = Stroke(width = 1.4.dp.toPx(), pathEffect = dashEffect),
        )
    } else {
        // Vertical wall gap cutout
        drawRect(
            color = BackgroundAbyss,
            topLeft = Offset(center.x - wallThickness * 0.85f, center.y - doorWidthPx / 2f),
            size = Size(wallThickness * 1.7f, doorWidthPx),
        )
        val hinge = Offset(center.x, center.y - doorWidthPx / 2f)
        drawLine(
            color = DoorArc,
            start = hinge,
            end = Offset(hinge.x + doorWidthPx, hinge.y),
            strokeWidth = 2.dp.toPx(),
        )
        drawArc(
            color = DoorArc.copy(alpha = 0.85f),
            startAngle = 0f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(hinge.x - doorWidthPx, hinge.y - doorWidthPx),
            size = Size(doorWidthPx * 2f, doorWidthPx * 2f),
            style = Stroke(width = 1.4.dp.toPx(), pathEffect = dashEffect),
        )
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
    if (isHorizontal) {
        drawLine(lineColor, Offset(start.x, start.y - tick), Offset(start.x, start.y + tick), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x, end.y - tick), Offset(end.x, end.y + tick), strokeWidth = 1.dp.toPx())
        val measured = textMeasurer.measure(label, style = style)
        val midX = (start.x + end.x) / 2f - measured.size.width / 2f
        drawRect(
            color = BackgroundAbyss.copy(alpha = 0.85f),
            topLeft = Offset(midX - 2f, start.y - measured.size.height / 2f),
            size = Size(measured.size.width + 4f, measured.size.height.toFloat()),
        )
        drawText(measured, topLeft = Offset(midX, start.y - measured.size.height / 2f))
    } else {
        drawLine(lineColor, Offset(start.x - tick, start.y), Offset(start.x + tick, start.y), strokeWidth = 1.dp.toPx())
        drawLine(lineColor, Offset(end.x - tick, end.y), Offset(end.x + tick, end.y), strokeWidth = 1.dp.toPx())
        val measured = textMeasurer.measure(label, style = style)
        val midY = (start.y + end.y) / 2f - measured.size.height / 2f
        drawRect(
            color = BackgroundAbyss.copy(alpha = 0.85f),
            topLeft = Offset(start.x - measured.size.width / 2f - 2f, midY - 1f),
            size = Size(measured.size.width + 4f, measured.size.height + 2f),
        )
        drawText(measured, topLeft = Offset(start.x - measured.size.width / 2f, midY))
    }
}
