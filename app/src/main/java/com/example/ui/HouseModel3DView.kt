package com.example.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.FullScanProject
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.render3d.FurnitureMeshFactory
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceWhite
import com.google.android.filament.Texture
import io.github.sceneview.Scene
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Size as SvSize
import io.github.sceneview.node.CubeNode
import io.github.sceneview.node.SphereNode
import io.github.sceneview.rememberCameraManipulator
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import io.github.sceneview.rememberOnGestureListener
import java.io.File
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
    onExportObject: (ScannedObject3D) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasRealTextures = remember(project) {
        project.objects.any { !it.texturePath.isNullOrBlank() } ||
            project.walls.any { !it.texturePath.isNullOrBlank() } ||
            project.floorPlanes.any { !it.texturePath.isNullOrBlank() }
    }
    var useFilament by remember(hasRealTextures) { mutableStateOf(hasRealTextures) }
    val selectedObj = project.objects.firstOrNull { it.id == selectedObjectId }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight)
            .testTag("house_model_3d_view"),
    ) {
        if (useFilament) {
            FilamentTexturedHouseScene(
                project = project,
                showHeatmap = showHeatmap,
                selectedObjectId = selectedObjectId,
                hiddenObjectIds = hiddenObjectIds,
                onSelectObject = onSelectObject,
            )
        } else {
            LightIsometricHouseView(
                project = project,
                showHeatmap = showHeatmap,
                selectedObjectId = selectedObjectId,
                hiddenObjectIds = hiddenObjectIds,
                onSelectObject = onSelectObject,
            )
        }

        Surface(
            onClick = { useFilament = !useFilament },
            color = SurfaceWhite,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, HairlineBorder),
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
                    tint = AccentBlue,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (useFilament) "Textura 3D" else "Isométrico",
                    style = MonoMetricSmall,
                    color = InkPrimary,
                )
            }
        }

        if (selectedObj == null) {
            Surface(
                color = SurfaceWhite.copy(alpha = 0.92f),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(14.dp),
            ) {
                Text(
                    text = "Arraste p/ girar · Toque em um objeto p/ inspecionar e exportar",
                    style = MonoMetricSmall,
                    color = InkSecondary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = selectedObj != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            selectedObj?.let { obj ->
                val texBitmap = remember(obj.texturePath) {
                    obj.texturePath?.let { p ->
                        val f = File(p)
                        if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() else null
                    }
                }
                Surface(
                    color = SurfaceWhite,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, HairlineBorder),
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (texBitmap != null) {
                                    Image(
                                        bitmap = texBitmap,
                                        contentDescription = "Textura real capturada",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp)),
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(SpatialCatalog.parseColorHex(obj.dominantColorHex, InkSecondary)),
                                    )
                                }
                                Column {
                                    Text(
                                        text = obj.displayName,
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = InkPrimary,
                                    )
                                    Text(
                                        text = String.format(
                                            Locale.US,
                                            "%s · %.2f×%.2f×%.2fm · %s",
                                            obj.roomName,
                                            obj.widthMeters,
                                            obj.depthMeters,
                                            obj.heightMeters,
                                            obj.captureSource,
                                        ),
                                        style = MonoMetricSmall,
                                        color = AccentBlue,
                                    )
                                }
                            }
                            Row {
                                IconButton(onClick = { onHideObject(obj.id) }) {
                                    Icon(Icons.Filled.VisibilityOff, "Ocultar", tint = InkSecondary)
                                }
                                IconButton(onClick = { onSelectObject(null) }) {
                                    Icon(Icons.Filled.Close, "Fechar", tint = InkSecondary)
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onInspectIsolated(obj.id) },
                                colors = ButtonDefaults.buttonColors(containerColor = InkPrimary, contentColor = SurfaceWhite),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f).height(48.dp).testTag("inspect_selected_object_button"),
                            ) {
                                Icon(Icons.Filled.OpenInFull, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.btn_inspect))
                            }
                            OutlinedButton(
                                onClick = { onExportObject(obj) },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, HairlineBorder),
                                modifier = Modifier.weight(1f).height(48.dp).testTag("export_selected_object_button"),
                            ) {
                                Icon(Icons.Filled.Download, null, tint = InkPrimary, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(".OBJ+.MTL", color = InkPrimary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilamentTexturedHouseScene(
    project: FullScanProject,
    showHeatmap: Boolean,
    selectedObjectId: String?,
    hiddenObjectIds: Set<String>,
    onSelectObject: (String?) -> Unit,
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)
    val createdTextures = remember { mutableListOf<Texture>() }

    DisposableEffect(Unit) {
        onDispose {
            createdTextures.forEach { tex -> runCatching { engine.destroyTexture(tex) } }
            createdTextures.clear()
        }
    }

    val (cx, cz, span, floorY) = remember(project) {
        if (project.rooms.isEmpty()) {
            listOf(0f, 0f, 6f, 0f)
        } else {
            val minX = project.rooms.minOf { it.originX }
            val maxX = project.rooms.maxOf { it.originX + it.widthMeters }
            val minZ = project.rooms.minOf { it.originZ }
            val maxZ = project.rooms.maxOf { it.originZ + it.lengthMeters }
            listOf(
                (minX + maxX) / 2f,
                (minZ + maxZ) / 2f,
                max(maxX - minX, maxZ - minZ).coerceAtLeast(3.5f),
                project.rooms.minOf { it.floorY },
            )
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
        createdTextures.forEach { tex -> runCatching { engine.destroyTexture(tex) } }
        createdTextures.clear()

        val floorT = 0.06f

        // 1. Real floor tiles (preserves true L/T/U corridors!) or room floors fallback
        if (project.floorPlanes.size >= 2) {
            project.floorPlanes.forEach { fl ->
                val floorMat = materialLoader.createColorInstance(
                    color = SpatialCatalog.parseColorHex(fl.dominantColorHex, Color(0xFFE5E9EE)),
                    metallic = 0.02f,
                    roughness = fl.roughness,
                )
                nodes.add(
                    CubeNode(
                        engine = engine,
                        size = SvSize(fl.widthMeters + 0.02f, floorT, fl.heightMeters + 0.02f),
                        center = Position(fl.centerX - cx, -floorT / 2f, fl.centerZ - cz),
                        materialInstance = floorMat,
                    ),
                )
            }
        } else {
            project.rooms.forEach { room ->
                val rx = (room.originX + room.widthMeters / 2f) - cx
                val rz = (room.originZ + room.lengthMeters / 2f) - cz
                val rssi = room.avgRssiDbm
                val floorMat = if (showHeatmap && rssi != null) {
                    materialLoader.createColorInstance(
                        color = SpatialCatalog.signalColor(rssi).copy(alpha = 0.70f),
                        metallic = 0f,
                        roughness = 0.85f,
                    )
                } else {
                    FurnitureMeshFactory.createRealTextureMaterial(
                        engine = engine,
                        materialLoader = materialLoader,
                        texturePath = room.floorTexturePath,
                        fallbackColor = SpatialCatalog.parseColorHex(room.floorColorHex, Color(0xFFE5E9EE)),
                        metallic = 0.02f,
                        roughness = 0.78f,
                        createdTextures = createdTextures,
                    )
                }
                nodes.add(
                    CubeNode(
                        engine = engine,
                        size = SvSize(room.widthMeters, floorT, room.lengthMeters),
                        center = Position(rx, -floorT / 2f, rz),
                        materialInstance = floorMat,
                    ),
                )
            }
        }

        // 2. Real captured vertical ARCore walls with their actual camera JPEG textures
        if (project.walls.isNotEmpty()) {
            project.walls.forEach { wall ->
                val mat = FurnitureMeshFactory.createRealTextureMaterial(
                    engine = engine,
                    materialLoader = materialLoader,
                    texturePath = wall.texturePath,
                    fallbackColor = SpatialCatalog.parseColorHex(wall.dominantColorHex, Color(0xFFCBD5E1)),
                    metallic = 0.02f,
                    roughness = wall.roughness,
                    createdTextures = createdTextures,
                )
                val wallNode = CubeNode(
                    engine = engine,
                    size = SvSize(wall.widthMeters, wall.heightMeters, 0.09f),
                    materialInstance = mat,
                ).apply {
                    position = Position(wall.centerX - cx, wall.centerY - floorY, wall.centerZ - cz)
                    rotation = Rotation(0f, wall.rotationYDegrees, 0f)
                }
                nodes.add(wallNode)
            }
        } else {
            val wallT = 0.09f
            project.rooms.forEach { room ->
                val rx = (room.originX + room.widthMeters / 2f) - cx
                val rz = (room.originZ + room.lengthMeters / 2f) - cz
                val wallH = room.ceilingHeightMeters
                val mat = FurnitureMeshFactory.createRealTextureMaterial(
                    engine = engine,
                    materialLoader = materialLoader,
                    texturePath = room.wallTexturePath,
                    fallbackColor = SpatialCatalog.parseColorHex(room.wallColorHex, Color(0xFFCBD5E1)).copy(alpha = 0.55f),
                    metallic = 0.02f,
                    roughness = 0.78f,
                    createdTextures = createdTextures,
                )
                nodes.add(CubeNode(engine, SvSize(room.widthMeters, wallH, wallT), Position(rx, wallH / 2f, rz - room.lengthMeters / 2f), materialInstance = mat))
                nodes.add(CubeNode(engine, SvSize(room.widthMeters, wallH, wallT), Position(rx, wallH / 2f, rz + room.lengthMeters / 2f), materialInstance = mat))
                nodes.add(CubeNode(engine, SvSize(wallT, wallH, room.lengthMeters), Position(rx - room.widthMeters / 2f, wallH / 2f, rz), materialInstance = mat))
                nodes.add(CubeNode(engine, SvSize(wallT, wallH, room.lengthMeters), Position(rx + room.widthMeters / 2f, wallH / 2f, rz), materialInstance = mat))
            }
        }

        // 3. Real captured objects textured from camera frames
        project.objects.filter { it.id !in hiddenObjectIds }.forEach { obj ->
            nodes.add(
                FurnitureMeshFactory.buildNode(
                    engine = engine,
                    materialLoader = materialLoader,
                    obj = obj,
                    worldOffsetX = cx,
                    worldOffsetZ = cz,
                    isSelected = obj.id == selectedObjectId,
                    createdTextures = createdTextures,
                ),
            )
        }

        // 4. Real RGB-colored point cloud dots (sparse accent)
        project.pointCloudSample.take(120).forEach { pt ->
            val col = SpatialCatalog.parseColorHex(pt.colorHex, Color(0xFF64748B))
            nodes.add(
                SphereNode(
                    engine = engine,
                    radius = 0.025f,
                    center = Position(pt.x - cx, (pt.y - floorY).coerceIn(0f, 3.2f), pt.z - cz),
                    materialInstance = materialLoader.createColorInstance(col, metallic = 0f, roughness = 0.8f),
                ),
            )
        }

        // 5. Real Wi-Fi markers only when actually captured
        if (showHeatmap && project.wifiPoints.isNotEmpty()) {
            project.wifiPoints.forEach { pt ->
                val col = SpatialCatalog.signalColor(pt.rssiDbm)
                nodes.add(
                    SphereNode(
                        engine = engine,
                        radius = 0.09f,
                        center = Position(pt.x - cx, (pt.y - floorY).coerceIn(0.4f, 2.0f), pt.z - cz),
                        materialInstance = materialLoader.createColorInstance(col.copy(alpha = 0.85f), metallic = 0.1f, roughness = 0.3f),
                    ),
                )
            }
        }
        true
    }

    val gestureListener = rememberOnGestureListener(
        onSingleTapConfirmed = { _, node ->
            val id = node?.name ?: node?.parent?.name
            onSelectObject(if (id != null && project.objects.any { it.id == id }) id else null)
        },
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
private fun LightIsometricHouseView(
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
            drawRect(CanvasLight)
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

            val cosY = cos(yaw); val sinY = sin(yaw)
            val cosP = cos(pitch); val sinP = sin(pitch)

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

            // Render real captured floor tiles (preserves true L-shapes!)
            if (project.floorPlanes.size >= 2) {
                project.floorPlanes.forEach { fl ->
                    val hw = fl.widthMeters / 2f; val hd = fl.heightMeters / 2f
                    val fc = SpatialCatalog.parseColorHex(fl.dominantColorHex, SurfaceWhite)
                    drawLightQuad(
                        proj(fl.centerX - hw, 0f, fl.centerZ - hd),
                        proj(fl.centerX + hw, 0f, fl.centerZ - hd),
                        proj(fl.centerX + hw, 0f, fl.centerZ + hd),
                        proj(fl.centerX - hw, 0f, fl.centerZ + hd),
                        fc,
                        Color(0xFFCBD5E1).copy(alpha = 0.55f),
                    )
                }
            } else {
                project.rooms.forEach { room ->
                    val x0 = room.originX; val x1 = room.originX + room.widthMeters
                    val z0 = room.originZ; val z1 = room.originZ + room.lengthMeters
                    val rssi = room.avgRssiDbm
                    val fc = if (showHeatmap && rssi != null) {
                        SpatialCatalog.signalColor(rssi).copy(alpha = 0.28f)
                    } else {
                        SpatialCatalog.parseColorHex(room.floorColorHex, SurfaceWhite)
                    }
                    drawLightQuad(proj(x0, 0f, z0), proj(x1, 0f, z0), proj(x1, 0f, z1), proj(x0, 0f, z1), fc, Color(0xFF94A3B8))
                }
            }

            // Render real captured vertical wall segments (or room bounds fallback)
            val ws = Color(0xFF64748B).copy(alpha = 0.72f)
            if (project.walls.isNotEmpty()) {
                project.walls.forEach { wall ->
                    val rad = Math.toRadians(wall.rotationYDegrees.toDouble())
                    val dx = cos(rad).toFloat() * wall.widthMeters / 2f
                    val dz = sin(rad).toFloat() * wall.widthMeters / 2f
                    val wh = wall.heightMeters.coerceAtMost(2.35f)
                    val wallCol = SpatialCatalog.parseColorHex(wall.dominantColorHex, Color(0xFFE2E8F0)).copy(alpha = 0.44f)
                    drawLightQuad(
                        proj(wall.centerX - dx, 0f, wall.centerZ - dz),
                        proj(wall.centerX + dx, 0f, wall.centerZ + dz),
                        proj(wall.centerX + dx, wh, wall.centerZ + dz),
                        proj(wall.centerX - dx, wh, wall.centerZ - dz),
                        wallCol,
                        ws,
                    )
                }
            } else {
                project.rooms.forEach { room ->
                    val x0 = room.originX; val x1 = room.originX + room.widthMeters
                    val z0 = room.originZ; val z1 = room.originZ + room.lengthMeters
                    val wallCol = SpatialCatalog.parseColorHex(room.wallColorHex, Color(0xFFE2E8F0)).copy(alpha = 0.36f)
                    val wallH = room.ceilingHeightMeters.coerceAtMost(2.2f)
                    drawLightQuad(proj(x0, 0f, z0), proj(x1, 0f, z0), proj(x1, wallH, z0), proj(x0, wallH, z0), wallCol, ws)
                    drawLightQuad(proj(x0, 0f, z0), proj(x0, 0f, z1), proj(x0, wallH, z1), proj(x0, wallH, z0), wallCol, ws)
                    drawLightQuad(proj(x1, 0f, z0), proj(x1, 0f, z1), proj(x1, wallH, z1), proj(x1, wallH, z0), wallCol, ws)
                    drawLightQuad(proj(x0, 0f, z1), proj(x1, 0f, z1), proj(x1, wallH, z1), proj(x0, wallH, z1), wallCol, ws)
                }
            }

            // Render real captured RGB 3D points from video
            project.pointCloudSample.take(180).forEach { pt ->
                val p = proj(pt.x, pt.y.coerceIn(0f, 2.6f), pt.z)
                val col = SpatialCatalog.parseColorHex(pt.colorHex, Color(0xFF64748B))
                drawCircle(col.copy(alpha = 0.78f), 2.2.dp.toPx(), p)
            }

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
                    val fill = if (selected) AccentBlue.copy(alpha = 0.72f) else part.color
                    val stroke = if (selected) AccentBlue else Color(0xFF475569).copy(alpha = 0.45f)
                    drawLightQuad(corner(-hx, hy, -hz), corner(hx, hy, -hz), corner(hx, hy, hz), corner(-hx, hy, hz), fill, stroke)
                    drawLightQuad(corner(-hx, -hy, hz), corner(hx, -hy, hz), corner(hx, hy, hz), corner(-hx, hy, hz), fill.copy(alpha = 0.90f), stroke)
                    drawLightQuad(corner(hx, -hy, -hz), corner(hx, -hy, hz), corner(hx, hy, hz), corner(hx, hy, -hz), fill.copy(alpha = 0.80f), stroke)
                }
            }

            if (showHeatmap && project.wifiPoints.isNotEmpty()) {
                project.wifiPoints.forEach { pt ->
                    val p = proj(pt.x, pt.y.coerceIn(0.6f, 1.8f), pt.z)
                    val c = SpatialCatalog.signalColor(pt.rssiDbm)
                    drawCircle(c.copy(alpha = 0.25f), 8.dp.toPx(), p)
                    drawCircle(c, 4.dp.toPx(), p)
                }
            }
        }
    }
}

private fun DrawScope.drawLightQuad(a: Offset, b: Offset, c: Offset, d: Offset, fill: Color, stroke: Color) {
    val path = Path().apply {
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
    }
    drawPath(path, fill)
    drawPath(path, stroke, style = Stroke(1.dp.toPx()))
}
