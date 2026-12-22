package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.ViewInAr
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.HouseReconstruction
import com.example.model.RoomCatalog
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.FurnitureFill
import com.example.ui.theme.FurnitureStroke
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SpaceGroteskFontFamily
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WallOuter
import io.github.sceneview.Scene
import io.github.sceneview.math.Position
import io.github.sceneview.math.Size as SvSize
import io.github.sceneview.node.CubeNode
import io.github.sceneview.node.SphereNode
import io.github.sceneview.rememberCameraManipulator
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun Model3DViewer(
    reconstruction: HouseReconstruction,
    showHeatmap: Boolean,
    modifier: Modifier = Modifier,
) {
    var useFilamentScene by remember { mutableStateOf(true) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
            .testTag("model_3d_viewer"),
    ) {
        if (useFilamentScene) {
            val filamentOk = remember { runCatching { true }.getOrDefault(false) }
            if (filamentOk) {
                SceneView3DDollhouse(
                    reconstruction = reconstruction,
                    showHeatmap = showHeatmap,
                )
            }
        } else {
            InteractiveIsometric3DFallback(
                reconstruction = reconstruction,
                showHeatmap = showHeatmap,
            )
        }

        // Toggle between Filament SceneView & Isometric CAD Orbit
        Surface(
            onClick = { useFilamentScene = !useFilamentScene },
            color = SurfaceOverlay,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
                .testTag("toggle_3d_renderer_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (useFilamentScene) Icons.Filled.ViewInAr else Icons.Filled.RotateRight,
                    contentDescription = "Alternar motor 3D",
                    tint = CyanAccent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (useFilamentScene) "Filament 3D" else "CAD Isométrico",
                    style = MonoMetricSmall,
                    color = TextPrimary,
                )
            }
        }

        // Gesture hint pill
        Surface(
            color = SurfaceOverlay,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp),
        ) {
            Text(
                text = "Arraste p/ girar 360° · Pinça p/ zoom",
                style = MonoMetricSmall,
                color = TextSecondary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun SceneView3DDollhouse(
    reconstruction: HouseReconstruction,
    showHeatmap: Boolean,
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)

    // Compute scene center to orbit cleanly around the house
    val (centerX, centerZ, span) = remember(reconstruction) {
        if (reconstruction.rooms.isEmpty()) {
            Triple(0f, 0f, 6f)
        } else {
            val minX = reconstruction.rooms.minOf { it.originX }
            val maxX = reconstruction.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = reconstruction.rooms.minOf { it.originZ }
            val maxZ = reconstruction.rooms.maxOf { it.originZ + it.lengthMeters }
            Triple((minX + maxX) / 2f, (minZ + maxZ) / 2f, max(maxX - minX, maxZ - minZ).coerceAtLeast(4f))
        }
    }

    val cameraNode = rememberCameraNode(engine) {
        position = Position(x = span * 0.7f, y = span * 0.85f, z = span * 0.95f)
        lookAt(Position(x = 0f, y = 0.5f, z = 0f))
    }

    val cameraManipulator = rememberCameraManipulator(
        orbitHomePosition = cameraNode.position,
        targetPosition = Position(x = 0f, y = 0.5f, z = 0f),
    )

    val nodes = rememberNodes()

    // Rebuild procedural 3D dollhouse whenever reconstruction or heatmap toggle changes
    remember(reconstruction, showHeatmap) {
        nodes.clear()

        val wallHeight = 2.4f
        val wallThick = 0.12f
        val floorThick = 0.08f

        // Reusable translucent wall material
        val wallMaterial = materialLoader.createColorInstance(
            color = WallOuter.copy(alpha = 0.45f),
            metallic = 0.05f,
            roughness = 0.5f,
        )

        // 1. Rooms: floor slabs + 4 translucent perimeter walls
        reconstruction.rooms.forEach { room ->
            val rx = (room.originX + room.widthMeters / 2f) - centerX
            val rz = (room.originZ + room.lengthMeters / 2f) - centerZ

            val floorColor = if (showHeatmap) {
                RoomCatalog.signalColor(room.avgRssiDbm).copy(alpha = 0.85f)
            } else {
                RoomCatalog.roomColor(room.name)
            }

            val floorMat = materialLoader.createColorInstance(
                color = floorColor,
                metallic = 0.05f,
                roughness = 0.7f,
            )

            // Floor slab
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(room.widthMeters, floorThick, room.lengthMeters),
                    center = Position(rx, -floorThick / 2f, rz),
                    materialInstance = floorMat,
                )
            )

            // North wall
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(room.widthMeters, wallHeight, wallThick),
                    center = Position(rx, wallHeight / 2f, rz - room.lengthMeters / 2f),
                    materialInstance = wallMaterial,
                )
            )
            // South wall
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(room.widthMeters, wallHeight, wallThick),
                    center = Position(rx, wallHeight / 2f, rz + room.lengthMeters / 2f),
                    materialInstance = wallMaterial,
                )
            )
            // West wall
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(wallThick, wallHeight, room.lengthMeters),
                    center = Position(rx - room.widthMeters / 2f, wallHeight / 2f, rz),
                    materialInstance = wallMaterial,
                )
            )
            // East wall
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(wallThick, wallHeight, room.lengthMeters),
                    center = Position(rx + room.widthMeters / 2f, wallHeight / 2f, rz),
                    materialInstance = wallMaterial,
                )
            )
        }

        // 2. Furniture 3D blocks
        val furnitureMat = materialLoader.createColorInstance(
            color = FurnitureStroke.copy(alpha = 0.90f),
            metallic = 0.15f,
            roughness = 0.4f,
        )
        reconstruction.furniture.forEach { item ->
            val fx = item.x - centerX
            val fz = item.z - centerZ
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(item.widthMeters, item.heightMeters, item.depthMeters),
                    center = Position(fx, item.heightMeters / 2f, fz),
                    materialInstance = furnitureMat,
                )
            )
        }

        // 3. Wi-Fi measurement spheres in exact 3D space
        reconstruction.wifiSamples.forEach { pt ->
            val sx = pt.x - centerX
            val sy = pt.y.coerceIn(0.6f, 1.8f)
            val sz = pt.z - centerZ
            val sampleColor = RoomCatalog.signalColor(pt.rssiDbm)
            val sphereMat = materialLoader.createColorInstance(
                color = sampleColor.copy(alpha = 0.9f),
                metallic = 0.2f,
                roughness = 0.2f,
            )
            nodes.add(
                SphereNode(
                    engine = engine,
                    radius = 0.11f,
                    center = Position(sx, sy, sz),
                    materialInstance = sphereMat,
                )
            )
        }
        true
    }

    Scene(
        modifier = Modifier.fillMaxSize(),
        engine = engine,
        materialLoader = materialLoader,
        cameraNode = cameraNode,
        cameraManipulator = cameraManipulator,
        childNodes = nodes,
    )
}

@Composable
private fun InteractiveIsometric3DFallback(
    reconstruction: HouseReconstruction,
    showHeatmap: Boolean,
) {
    var yaw by remember { mutableFloatStateOf(-0.62f) }
    var pitch by remember { mutableFloatStateOf(0.58f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val textMeasurer = rememberTextMeasurer()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    yaw += pan.x * 0.008f
                    pitch = (pitch + pan.y * 0.006f).coerceIn(0.18f, 1.25f)
                    zoom = (zoom * gestureZoom).coerceIn(0.55f, 3.0f)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (reconstruction.rooms.isEmpty()) return@Canvas

            val minX = reconstruction.rooms.minOf { it.originX }
            val maxX = reconstruction.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = reconstruction.rooms.minOf { it.originZ }
            val maxZ = reconstruction.rooms.maxOf { it.originZ + it.lengthMeters }
            val cx = (minX + maxX) / 2f
            val cz = (minZ + maxZ) / 2f
            val span = max(maxX - minX, maxZ - minZ).coerceAtLeast(3f)
            val scale = (min(size.width, size.height) * 0.58f / span) * zoom

            val cosY = cos(yaw)
            val sinY = sin(yaw)
            val cosP = cos(pitch)
            val sinP = sin(pitch)

            fun project(wx: Float, wy: Float, wz: Float): Offset {
                val x = wx - cx
                val z = wz - cz
                val rx = x * cosY - z * sinY
                val rz = x * sinY + z * cosY
                val sx = size.width / 2f + rx * scale
                val sy = size.height * 0.54f + (rz * sinP - wy * cosP) * scale
                return Offset(sx, sy)
            }

            // Floors and semi-transparent walls
            val wallH = 2.0f
            val labelStyle = TextStyle(
                fontFamily = SpaceGroteskFontFamily,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
            )

            reconstruction.rooms.forEach { room ->
                val x0 = room.originX
                val x1 = room.originX + room.widthMeters
                val z0 = room.originZ
                val z1 = room.originZ + room.lengthMeters

                val floorColor = if (showHeatmap) {
                    RoomCatalog.signalColor(room.avgRssiDbm).copy(alpha = 0.45f)
                } else {
                    RoomCatalog.roomColor(room.name).copy(alpha = 0.85f)
                }
                drawQuad(
                    project(x0, 0f, z0),
                    project(x1, 0f, z0),
                    project(x1, 0f, z1),
                    project(x0, 0f, z1),
                    fillColor = floorColor,
                    strokeColor = CyanAccent.copy(alpha = 0.55f),
                )

                val wallFill = WallOuter.copy(alpha = 0.14f)
                val wallStroke = WallOuter.copy(alpha = 0.48f)
                // Back/side vertical translucent walls
                drawQuad(project(x0, 0f, z0), project(x1, 0f, z0), project(x1, wallH, z0), project(x0, wallH, z0), wallFill, wallStroke)
                drawQuad(project(x0, 0f, z0), project(x0, 0f, z1), project(x0, wallH, z1), project(x0, wallH, z0), wallFill, wallStroke)
                drawQuad(project(x1, 0f, z0), project(x1, 0f, z1), project(x1, wallH, z1), project(x1, wallH, z0), wallFill, wallStroke)
                drawQuad(project(x0, 0f, z1), project(x1, 0f, z1), project(x1, wallH, z1), project(x0, wallH, z1), wallFill, wallStroke)

                val lblPos = project((x0 + x1) / 2f, 0.05f, (z0 + z1) / 2f)
                val measured = textMeasurer.measure(room.name, style = labelStyle)
                drawText(measured, topLeft = Offset(lblPos.x - measured.size.width / 2f, lblPos.y - measured.size.height / 2f))
            }

            // Furniture extruded blocks
            reconstruction.furniture.forEach { item ->
                val hx = item.widthMeters / 2f
                val hz = item.depthMeters / 2f
                val x0 = item.x - hx
                val x1 = item.x + hx
                val z0 = item.z - hz
                val z1 = item.z + hz
                val h = item.heightMeters

                drawQuad(
                    project(x0, h, z0),
                    project(x1, h, z0),
                    project(x1, h, z1),
                    project(x0, h, z1),
                    fillColor = FurnitureFill.copy(alpha = 0.92f),
                    strokeColor = FurnitureStroke,
                )
                drawQuad(
                    project(x0, 0f, z1),
                    project(x1, 0f, z1),
                    project(x1, h, z1),
                    project(x0, h, z1),
                    fillColor = FurnitureStroke.copy(alpha = 0.35f),
                    strokeColor = FurnitureStroke,
                )
                drawQuad(
                    project(x1, 0f, z0),
                    project(x1, 0f, z1),
                    project(x1, h, z1),
                    project(x1, h, z0),
                    fillColor = FurnitureStroke.copy(alpha = 0.25f),
                    strokeColor = FurnitureStroke,
                )
            }

            // Wi-Fi floating spheres
            reconstruction.wifiSamples.forEach { pt ->
                val pos = project(pt.x, pt.y.coerceIn(0.6f, 1.8f), pt.z)
                val c = RoomCatalog.signalColor(pt.rssiDbm)
                drawCircle(c.copy(alpha = 0.28f), radius = 10.dp.toPx(), center = pos)
                drawCircle(c, radius = 4.5.dp.toPx(), center = pos)
            }
        }
    }
}

private fun DrawScope.drawQuad(
    a: Offset,
    b: Offset,
    c: Offset,
    d: Offset,
    fillColor: Color,
    strokeColor: Color,
) {
    val path = Path().apply {
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        lineTo(c.x, c.y)
        lineTo(d.x, d.y)
        close()
    }
    drawPath(path, color = fillColor)
    drawPath(path, color = strokeColor, style = Stroke(width = 1.dp.toPx()))
}
