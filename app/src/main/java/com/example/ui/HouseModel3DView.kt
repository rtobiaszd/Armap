package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.FullScanProject
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.render3d.FurnitureMeshFactory
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldAccent
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.SurfaceSlate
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
import io.github.sceneview.rememberOnGestureListener
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun HouseModel3DView(
    project: FullScanProject,
    showHeatmap: Boolean,
    selectedObjectId: String?,
    hiddenObjectIds: Set<String>,
    onSelectObject: (String?) -> Unit,
    onHideObject: (String) -> Unit,
    onInspectIsolated: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var useFilament by remember { mutableStateOf(true) }
    val selectedObj = project.objects.firstOrNull { it.id == selectedObjectId }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
            .testTag("house_model_3d_view"),
    ) {
        if (useFilament) {
            FilamentHouseScene(
                project = project,
                showHeatmap = showHeatmap,
                selectedObjectId = selectedObjectId,
                hiddenObjectIds = hiddenObjectIds,
                onSelectObject = onSelectObject,
            )
        } else {
            IsometricHouseOrbitView(
                project = project,
                showHeatmap = showHeatmap,
                selectedObjectId = selectedObjectId,
                hiddenObjectIds = hiddenObjectIds,
                onSelectObject = onSelectObject,
            )
        }

        // Renderer switch pill
        Surface(
            onClick = { useFilament = !useFilament },
            color = SurfaceOverlay,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(12.dp)
                .testTag("toggle_house_renderer_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (useFilament) Icons.Filled.ViewInAr else Icons.Filled.RotateRight,
                    contentDescription = "Alternar motor 3D",
                    tint = CyanAccent,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (useFilament) "Filament 3D" else "CAD Isométrico",
                    style = MonoMetricSmall,
                    color = TextPrimary,
                )
            }
        }

        // Hint pill when nothing selected
        if (selectedObj == null) {
            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
            ) {
                Text(
                    text = "Toque em um móvel p/ selecionar · Arraste p/ girar 360°",
                    style = MonoMetricSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        // Selected Object Floating Inspector Card
        AnimatedVisibility(
            visible = selectedObj != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(12.dp),
        ) {
            selectedObj?.let { obj ->
                Surface(
                    color = SurfaceSlate,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.5.dp, CyanAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = obj.displayName,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = TextPrimary,
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%s · %.2fm × %.2fm × %.2fm",
                                        obj.roomName,
                                        obj.widthMeters,
                                        obj.depthMeters,
                                        obj.heightMeters,
                                    ),
                                    style = MonoMetricSmall,
                                    color = CyanAccent,
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = { onHideObject(obj.id) },
                                    modifier = Modifier.testTag("hide_selected_object_button"),
                                ) {
                                    Icon(Icons.Filled.VisibilityOff, "Ocultar objeto", tint = TextSecondary)
                                }
                                IconButton(onClick = { onSelectObject(null) }) {
                                    Icon(Icons.Filled.Close, "Fechar seleção", tint = TextSecondary)
                                }
                            }
                        }

                        Button(
                            onClick = { onInspectIsolated(obj.id) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = EmeraldAccent,
                                contentColor = BackgroundAbyss,
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("inspect_selected_object_button"),
                        ) {
                            Icon(Icons.Filled.OpenInFull, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.btn_inspect_isolated),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilamentHouseScene(
    project: FullScanProject,
    showHeatmap: Boolean,
    selectedObjectId: String?,
    hiddenObjectIds: Set<String>,
    onSelectObject: (String?) -> Unit,
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)

    val (cx, cz, span) = remember(project) {
        if (project.rooms.isEmpty()) {
            Triple(0f, 0f, 6f)
        } else {
            val minX = project.rooms.minOf { it.originX }
            val maxX = project.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = project.rooms.minOf { it.originZ }
            val maxZ = project.rooms.maxOf { it.originZ + it.lengthMeters }
            Triple((minX + maxX) / 2f, (minZ + maxZ) / 2f, max(maxX - minX, maxZ - minZ).coerceAtLeast(4f))
        }
    }

    val cameraNode = rememberCameraNode(engine) {
        position = Position(x = span * 0.72f, y = span * 0.85f, z = span * 0.95f)
        lookAt(Position(0f, 0.5f, 0f))
    }

    val cameraManipulator = rememberCameraManipulator(
        orbitHomePosition = cameraNode.position,
        targetPosition = Position(0f, 0.5f, 0f),
    )

    val nodes = rememberNodes()

    remember(project, showHeatmap, selectedObjectId, hiddenObjectIds) {
        nodes.clear()
        val wallH = 2.35f
        val wallT = 0.11f
        val floorT = 0.08f
        val wallMat = materialLoader.createColorInstance(
            color = WallOuter.copy(alpha = 0.40f),
            metallic = 0.05f,
            roughness = 0.5f,
        )

        // Rooms: floor + 4 translucent perimeter walls
        project.rooms.forEach { room ->
            val rx = (room.originX + room.widthMeters / 2f) - cx
            val rz = (room.originZ + room.lengthMeters / 2f) - cz
            val floorColor = if (showHeatmap) {
                SpatialCatalog.signalColor(room.avgRssiDbm).copy(alpha = 0.82f)
            } else {
                SpatialCatalog.roomTint(room.name)
            }
            val floorMat = materialLoader.createColorInstance(floorColor, metallic = 0.05f, roughness = 0.75f)
            nodes.add(CubeNode(engine, SvSize(room.widthMeters, floorT, room.lengthMeters), Position(rx, -floorT / 2f, rz), materialInstance = floorMat))
            nodes.add(CubeNode(engine, SvSize(room.widthMeters, wallH, wallT), Position(rx, wallH / 2f, rz - room.lengthMeters / 2f), materialInstance = wallMat))
            nodes.add(CubeNode(engine, SvSize(room.widthMeters, wallH, wallT), Position(rx, wallH / 2f, rz + room.lengthMeters / 2f), materialInstance = wallMat))
            nodes.add(CubeNode(engine, SvSize(wallT, wallH, room.lengthMeters), Position(rx - room.widthMeters / 2f, wallH / 2f, rz), materialInstance = wallMat))
            nodes.add(CubeNode(engine, SvSize(wallT, wallH, room.lengthMeters), Position(rx + room.widthMeters / 2f, wallH / 2f, rz), materialInstance = wallMat))
        }

        // Composite realistic furniture models (independent & clickable via node.name = obj.id)
        project.objects.filter { it.id !in hiddenObjectIds }.forEach { obj ->
            val furnitureNode = FurnitureMeshFactory.buildNode(
                engine = engine,
                materialLoader = materialLoader,
                obj = obj,
                worldOffsetX = cx,
                worldOffsetZ = cz,
                isSelected = obj.id == selectedObjectId,
            )
            nodes.add(furnitureNode)
        }

        // Wi-Fi floating spheres
        project.wifiPoints.forEach { pt ->
            val col = SpatialCatalog.signalColor(pt.rssiDbm)
            nodes.add(
                SphereNode(
                    engine = engine,
                    radius = 0.10f,
                    center = Position(pt.x - cx, pt.y.coerceIn(0.6f, 1.8f), pt.z - cz),
                    materialInstance = materialLoader.createColorInstance(col.copy(alpha = 0.85f), metallic = 0.2f, roughness = 0.2f),
                )
            )
        }
        true
    }

    val gestureListener = rememberOnGestureListener(
        onSingleTapConfirmed = { _, node ->
            val tappedId = node?.name ?: node?.parent?.name
            val matchesObject = tappedId != null && project.objects.any { it.id == tappedId }
            onSelectObject(if (matchesObject) tappedId else null)
        }
    )

    Scene(
        modifier = Modifier.fillMaxSize(),
        engine = engine,
        materialLoader = materialLoader,
        cameraNode = cameraNode,
        cameraManipulator = cameraManipulator,
        onGestureListener = gestureListener,
        childNodes = nodes,
    )
}

@Composable
private fun IsometricHouseOrbitView(
    project: FullScanProject,
    showHeatmap: Boolean,
    selectedObjectId: String?,
    hiddenObjectIds: Set<String>,
    onSelectObject: (String?) -> Unit,
) {
    var yaw by remember { mutableFloatStateOf(-0.62f) }
    var pitch by remember { mutableFloatStateOf(0.56f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val projectedCenters = remember { mutableMapOf<String, Offset>() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(project, hiddenObjectIds) {
                detectTapGestures { tap ->
                    val hit = projectedCenters.entries.minByOrNull { hypot(it.value.x - tap.x, it.value.y - tap.y) }
                    if (hit != null && hypot(hit.value.x - tap.x, hit.value.y - tap.y) < 42.dp.toPx()) {
                        onSelectObject(hit.key)
                    } else {
                        onSelectObject(null)
                    }
                }
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    yaw += pan.x * 0.008f
                    pitch = (pitch + pan.y * 0.006f).coerceIn(0.2f, 1.25f)
                    zoom = (zoom * gestureZoom).coerceIn(0.55f, 3.0f)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            projectedCenters.clear()
            if (project.rooms.isEmpty()) return@Canvas

            val minX = project.rooms.minOf { it.originX }
            val maxX = project.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = project.rooms.minOf { it.originZ }
            val maxZ = project.rooms.maxOf { it.originZ + it.lengthMeters }
            val cx = (minX + maxX) / 2f
            val cz = (minZ + maxZ) / 2f
            val span = max(maxX - minX, maxZ - minZ).coerceAtLeast(3f)
            val scale = (min(size.width, size.height) * 0.56f / span) * zoom

            val cosY = cos(yaw)
            val sinY = sin(yaw)
            val cosP = cos(pitch)
            val sinP = sin(pitch)

            fun proj(wx: Float, wy: Float, wz: Float): Offset {
                val x = wx - cx
                val z = wz - cz
                val rx = x * cosY - z * sinY
                val rz = x * sinY + z * cosY
                return Offset(
                    size.width / 2f + rx * scale,
                    size.height * 0.54f + (rz * sinP - wy * cosP) * scale,
                )
            }

            // Room floors & walls
            val wallH = 1.9f
            project.rooms.forEach { room ->
                val x0 = room.originX; val x1 = room.originX + room.widthMeters
                val z0 = room.originZ; val z1 = room.originZ + room.lengthMeters
                val fc = if (showHeatmap) SpatialCatalog.signalColor(room.avgRssiDbm).copy(alpha = 0.45f) else SpatialCatalog.roomTint(room.name)
                drawIsoQuad(proj(x0, 0f, z0), proj(x1, 0f, z0), proj(x1, 0f, z1), proj(x0, 0f, z1), fc, CyanAccent.copy(alpha = 0.45f))
                val wf = WallOuter.copy(alpha = 0.12f)
                val ws = WallOuter.copy(alpha = 0.42f)
                drawIsoQuad(proj(x0, 0f, z0), proj(x1, 0f, z0), proj(x1, wallH, z0), proj(x0, wallH, z0), wf, ws)
                drawIsoQuad(proj(x0, 0f, z0), proj(x0, 0f, z1), proj(x0, wallH, z1), proj(x0, wallH, z0), wf, ws)
                drawIsoQuad(proj(x1, 0f, z0), proj(x1, 0f, z1), proj(x1, wallH, z1), proj(x1, wallH, z0), wf, ws)
                drawIsoQuad(proj(x0, 0f, z1), proj(x1, 0f, z1), proj(x1, wallH, z1), proj(x0, wallH, z1), wf, ws)
            }

            // Composite furniture parts
            project.objects.filter { it.id !in hiddenObjectIds }.forEach { obj ->
                val selected = obj.id == selectedObjectId
                projectedCenters[obj.id] = proj(obj.x, obj.heightMeters * 0.5f, obj.z)
                val rad = Math.toRadians(obj.rotationYDegrees.toDouble())
                val cr = cos(rad).toFloat()
                val sr = sin(rad).toFloat()
                FurnitureMeshFactory.buildPartLayout(obj).forEach { part ->
                    val hx = part.width / 2f; val hy = part.height / 2f; val hz = part.depth / 2f
                    fun corner(dx: Float, dy: Float, dz: Float): Offset {
                        val lx = part.centerX + dx
                        val ly = part.centerY + dy
                        val lz = part.centerZ + dz
                        return proj(obj.x + lx * cr - lz * sr, ly, obj.z + lx * sr + lz * cr)
                    }
                    val fill = if (selected) CyanAccent.copy(alpha = 0.72f) else part.color.copy(alpha = 0.9f)
                    val stroke = if (selected) CyanAccent else BackgroundAbyss.copy(alpha = 0.6f)
                    drawIsoQuad(corner(-hx, hy, -hz), corner(hx, hy, -hz), corner(hx, hy, hz), corner(-hx, hy, hz), fill, stroke)
                    drawIsoQuad(corner(-hx, -hy, hz), corner(hx, -hy, hz), corner(hx, hy, hz), corner(-hx, hy, hz), fill, stroke)
                    drawIsoQuad(corner(hx, -hy, -hz), corner(hx, -hy, hz), corner(hx, hy, hz), corner(hx, hy, -hz), fill, stroke)
                }
            }

            // Wi-Fi points
            project.wifiPoints.forEach { pt ->
                val p = proj(pt.x, pt.y.coerceIn(0.6f, 1.8f), pt.z)
                val c = SpatialCatalog.signalColor(pt.rssiDbm)
                drawCircle(c.copy(alpha = 0.25f), 9.dp.toPx(), p)
                drawCircle(c, 4.dp.toPx(), p)
            }
        }
    }
}

private fun DrawScope.drawIsoQuad(a: Offset, b: Offset, c: Offset, d: Offset, fill: Color, stroke: Color) {
    val path = Path().apply {
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
    }
    drawPath(path, fill)
    drawPath(path, stroke, style = Stroke(1.dp.toPx()))
}
