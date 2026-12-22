package com.example.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.render3d.FurnitureMeshFactory
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.CanvasLight
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.InkSecondary
import com.example.ui.theme.MonoMetricLarge
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceSoft
import com.example.ui.theme.SurfaceWhite
import com.google.android.filament.Texture
import io.github.sceneview.Scene
import io.github.sceneview.math.Position
import io.github.sceneview.math.Size as SvSize
import io.github.sceneview.node.CubeNode
import io.github.sceneview.rememberCameraManipulator
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import java.io.File
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun SingleObject3DInspectorScreen(
    obj: ScannedObject3D,
    onBack: () -> Unit,
    onExportObj: (ScannedObject3D) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    val hasRealTexture = remember(obj.texturePath) {
        obj.texturePath?.let { File(it).exists() } == true
    }
    var useFilament by remember(hasRealTexture) { mutableStateOf(hasRealTexture) }

    val texturePreview = remember(obj.texturePath) {
        obj.texturePath?.let { p ->
            val f = File(p)
            if (f.exists()) runCatching { BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap() }.getOrNull() else null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CanvasLight)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("inspector_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.btn_back), tint = InkPrimary)
                }
                Column {
                    Text(
                        text = obj.displayName,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = InkPrimary,
                    )
                    Text(
                        text = "${obj.roomName} · ${obj.captureSource}",
                        style = MonoMetricSmall.copy(fontSize = 10.sp),
                        color = AccentBlue,
                    )
                }
            }

            Surface(
                onClick = { useFilament = !useFilament },
                color = SurfaceWhite,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .padding(end = 6.dp)
                    .testTag("inspector_toggle_renderer_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (useFilament) Icons.Filled.ViewInAr else Icons.Filled.RotateRight,
                        contentDescription = "Alternar motor 3D",
                        tint = AccentBlue,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(if (useFilament) "Textura 3D" else "CAD", style = MonoMetricSmall, color = InkPrimary)
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("single_object_3d_stage"),
        ) {
            if (useFilament) {
                IsolatedTexturedFilamentStage(obj = obj)
            } else {
                IsolatedLightIsometricStage(obj = obj)
            }

            Surface(
                color = SurfaceWhite.copy(alpha = 0.92f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp),
            ) {
                Text(
                    text = "Grade: 0.50m · Rugosidade: ${String.format(Locale.US, "%.2f", obj.roughness)}",
                    style = MonoMetricSmall,
                    color = InkSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            if (texturePreview != null) {
                Surface(
                    color = SurfaceWhite,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(14.dp),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(6.dp),
                    ) {
                        Image(
                            bitmap = texturePreview,
                            contentDescription = "Textura real capturada pela câmera",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text("Textura real", style = MonoMetricSmall.copy(fontSize = 8.sp), color = InkSecondary)
                    }
                }
            }
        }

        Surface(
            color = SurfaceWhite,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            border = BorderStroke(1.dp, HairlineBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Real captured RGB swatch strip
                if (obj.dominantColorHex != null || obj.secondaryColorHex != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ColorChip("Cor base", obj.dominantColorHex)
                        if (obj.secondaryColorHex != null) {
                            ColorChip("Secundária", obj.secondaryColorHex)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MinimalDimCard(stringResource(R.string.label_width), String.format(Locale.US, "%.2fm", obj.widthMeters), Modifier.weight(1f))
                    MinimalDimCard(stringResource(R.string.label_depth), String.format(Locale.US, "%.2fm", obj.depthMeters), Modifier.weight(1f))
                    MinimalDimCard(stringResource(R.string.label_height), String.format(Locale.US, "%.2fm", obj.heightMeters), Modifier.weight(1f))
                }

                Button(
                    onClick = { onExportObj(obj) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = InkPrimary, contentColor = SurfaceWhite),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("export_single_obj_button"),
                ) {
                    Icon(Icons.Filled.Download, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_export_obj),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorChip(label: String, hex: String?) {
    Surface(
        color = SurfaceSoft,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(SpatialCatalog.parseColorHex(hex, InkSecondary)),
            )
            Text(
                text = "$label ${hex ?: "—"}",
                style = MonoMetricSmall.copy(fontSize = 10.sp),
                color = InkPrimary,
            )
        }
    }
}

@Composable
private fun IsolatedTexturedFilamentStage(obj: ScannedObject3D) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)
    val createdTextures = remember { mutableListOf<Texture>() }

    DisposableEffect(Unit) {
        onDispose {
            createdTextures.forEach { runCatching { engine.destroyTexture(it) } }
            createdTextures.clear()
        }
    }

    val maxDim = maxOf(obj.widthMeters, obj.depthMeters, obj.heightMeters).coerceAtLeast(0.8f)
    val cameraNode = rememberCameraNode(engine) {
        position = Position(x = maxDim * 1.35f, y = maxDim * 1.05f, z = maxDim * 1.55f)
        lookAt(Position(0f, obj.heightMeters * 0.45f, 0f))
    }

    val manipulator = rememberCameraManipulator(
        orbitHomePosition = cameraNode.position,
        targetPosition = Position(0f, obj.heightMeters * 0.45f, 0f),
    )

    val nodes = rememberNodes()

    remember(obj) {
        nodes.clear()
        createdTextures.forEach { runCatching { engine.destroyTexture(it) } }
        createdTextures.clear()

        val gridHalf = 2.0f
        val step = 0.5f
        val gridMat = materialLoader.createColorInstance(Color(0xFFCBD5E1), metallic = 0f, roughness = 0.8f)
        val axisMat = materialLoader.createColorInstance(AccentBlue.copy(alpha = 0.55f), metallic = 0.1f, roughness = 0.5f)

        var k = -gridHalf
        while (k <= gridHalf + 0.001f) {
            val mat = if (kotlin.math.abs(k) < 0.01f) axisMat else gridMat
            nodes.add(CubeNode(engine, SvSize(0.01f, 0.004f, gridHalf * 2f), Position(k, -0.002f, 0f), materialInstance = mat))
            nodes.add(CubeNode(engine, SvSize(gridHalf * 2f, 0.004f, 0.01f), Position(0f, -0.002f, k), materialInstance = mat))
            k += step
        }

        val centeredObj = obj.copy(x = 0f, y = 0f, z = 0f, rotationYDegrees = 0f)
        nodes.add(
            FurnitureMeshFactory.buildNode(
                engine = engine,
                materialLoader = materialLoader,
                obj = centeredObj,
                createdTextures = createdTextures,
            ),
        )
        true
    }

    Scene(
        modifier = Modifier.fillMaxSize(),
        engine = engine,
        materialLoader = materialLoader,
        cameraNode = cameraNode,
        cameraManipulator = manipulator,
        childNodes = nodes,
    )
}

@Composable
private fun IsolatedLightIsometricStage(obj: ScannedObject3D) {
    var yaw by remember { mutableFloatStateOf(-0.65f) }
    var pitch by remember { mutableFloatStateOf(0.45f) }
    var zoom by remember { mutableFloatStateOf(1f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    yaw += pan.x * 0.01f
                    pitch = (pitch + pan.y * 0.008f).coerceIn(0.1f, 1.3f)
                    zoom = (zoom * gestureZoom).coerceIn(0.55f, 3.2f)
                }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(CanvasLight)
            val span = max(max(obj.widthMeters, obj.depthMeters), obj.heightMeters).coerceAtLeast(1f)
            val scale = (min(size.width, size.height) * 0.42f / span) * zoom
            val cosY = cos(yaw); val sinY = sin(yaw)
            val cosP = cos(pitch); val sinP = sin(pitch)

            fun proj(wx: Float, wy: Float, wz: Float): Offset {
                val rx = wx * cosY - wz * sinY
                val rz = wx * sinY + wz * cosY
                return Offset(
                    size.width / 2f + rx * scale,
                    size.height * 0.64f + (rz * sinP - wy * cosP) * scale,
                )
            }

            val half = 2.0f
            var g = -half
            while (g <= half + 0.001f) {
                val col = if (kotlin.math.abs(g) < 0.01f) AccentBlue.copy(alpha = 0.45f) else Color(0xFFCBD5E1)
                drawLine(col, proj(g, 0f, -half), proj(g, 0f, half), strokeWidth = 1.2f)
                drawLine(col, proj(-half, 0f, g), proj(half, 0f, g), strokeWidth = 1.2f)
                g += 0.5f
            }

            val parts = FurnitureMeshFactory.buildPartLayout(obj)
            parts.forEach { part ->
                val hx = part.width / 2f; val hy = part.height / 2f; val hz = part.depth / 2f
                fun c(dx: Float, dy: Float, dz: Float) = proj(part.centerX + dx, part.centerY + dy, part.centerZ + dz)
                val stroke = Color(0xFF334155).copy(alpha = 0.40f)
                drawLightFace(c(-hx, hy, -hz), c(hx, hy, -hz), c(hx, hy, hz), c(-hx, hy, hz), part.color, stroke)
                drawLightFace(c(-hx, -hy, hz), c(hx, -hy, hz), c(hx, hy, hz), c(-hx, hy, hz), part.color.copy(alpha = 0.90f), stroke)
                drawLightFace(c(hx, -hy, -hz), c(hx, -hy, hz), c(hx, hy, hz), c(hx, hy, -hz), part.color.copy(alpha = 0.80f), stroke)
                drawLightFace(c(-hx, -hy, -hz), c(-hx, -hy, hz), c(-hx, hy, hz), c(-hx, hy, -hz), part.color.copy(alpha = 0.78f), stroke)
                drawLightFace(c(-hx, -hy, -hz), c(hx, -hy, -hz), c(hx, hy, -hz), c(-hx, hy, -hz), part.color.copy(alpha = 0.74f), stroke)
            }
        }
    }
}

private fun DrawScope.drawLightFace(a: Offset, b: Offset, c: Offset, d: Offset, fill: Color, stroke: Color) {
    val path = Path().apply {
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
    }
    drawPath(path, fill)
    drawPath(path, stroke, style = Stroke(1.dp.toPx()))
}

@Composable
private fun MinimalDimCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        color = SurfaceSoft,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp), color = InkSecondary)
            Spacer(Modifier.height(2.dp))
            Text(value, style = MonoMetricLarge.copy(fontSize = 18.sp), color = InkPrimary)
        }
    }
}
