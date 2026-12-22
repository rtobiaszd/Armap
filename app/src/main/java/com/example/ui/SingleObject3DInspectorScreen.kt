package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ScannedObject3D
import com.example.render3d.FurnitureMeshFactory
import com.example.ui.theme.BackgroundAbyss
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.EmeraldAccent
import com.example.ui.theme.GridLine
import com.example.ui.theme.MonoMetricLarge
import com.example.ui.theme.MonoMetricSmall
import com.example.ui.theme.SurfaceElevated
import com.example.ui.theme.SurfaceOverlay
import com.example.ui.theme.SurfaceSlate
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import io.github.sceneview.Scene
import io.github.sceneview.math.Position
import io.github.sceneview.math.Size as SvSize
import io.github.sceneview.node.CubeNode
import io.github.sceneview.rememberCameraManipulator
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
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
    val context = LocalContext.current
    var useFilament by remember { mutableStateOf(true) }
    val partCount = remember(obj) { FurnitureMeshFactory.buildPartLayout(obj).size }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundAbyss)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top Header Bar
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
                    modifier = Modifier.testTag("inspector_back_button"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.btn_back), tint = TextPrimary)
                }
                Column {
                    Text(
                        text = obj.displayName,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = TextPrimary,
                    )
                    Text(
                        text = "${obj.roomName.uppercase()} · ${obj.category.name} · $partCount MALHAS",
                        style = MonoMetricSmall.copy(fontSize = 9.5.sp),
                        color = CyanAccent,
                    )
                }
            }

            Surface(
                onClick = { useFilament = !useFilament },
                color = SurfaceElevated,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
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
                        tint = CyanAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (useFilament) "3D" else "CAD",
                        style = MonoMetricSmall,
                        color = TextPrimary,
                    )
                }
            }
        }

        // Isolated 3D Stage with 0.5m Floor Scale Grid
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(BackgroundAbyss)
                .testTag("single_object_3d_stage"),
        ) {
            if (useFilament) {
                IsolatedFilamentStage(obj = obj)
            } else {
                IsolatedIsometricStage(obj = obj)
            }

            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
            ) {
                Text(
                    text = "GRADE: 1 quadrado = 0.50m",
                    style = MonoMetricSmall,
                    color = CyanAccent,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            Surface(
                color = SurfaceOverlay,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
            ) {
                Text(
                    text = "Arraste p/ girar 360° · Pinça p/ zoom",
                    style = MonoMetricSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        // Dimensions Callouts + Metadata + Export .OBJ CTA
        Surface(
            color = SurfaceSlate,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Width / Depth / Height Callout Cards
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DimensionCard(
                        label = stringResource(R.string.label_width),
                        value = String.format(Locale.US, "%.2fm", obj.widthMeters),
                        accent = CyanAccent,
                        modifier = Modifier.weight(1f),
                    )
                    DimensionCard(
                        label = stringResource(R.string.label_depth),
                        value = String.format(Locale.US, "%.2fm", obj.depthMeters),
                        accent = EmeraldAccent,
                        modifier = Modifier.weight(1f),
                    )
                    DimensionCard(
                        label = stringResource(R.string.label_height),
                        value = String.format(Locale.US, "%.2fm", obj.heightMeters),
                        accent = TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Technical Metadata row
                val volume = obj.widthMeters * obj.depthMeters * obj.heightMeters
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = String.format(Locale.US, "VOL ≈ %.2f m³ · ROT %.0f°", volume, obj.rotationYDegrees),
                        style = MonoMetricSmall,
                        color = TextSecondary,
                    )
                    Text(
                        text = "CONF ${(obj.confidence * 100).toInt()}% · ×${obj.detectionCount} frames",
                        style = MonoMetricSmall,
                        color = EmeraldAccent,
                    )
                }

                // Primary Export .OBJ Button
                Button(
                    onClick = { onExportObj(obj) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = BackgroundAbyss,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("export_single_obj_button"),
                ) {
                    Icon(Icons.Filled.Download, null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.btn_export_obj),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    )
                }
            }
        }
    }
}

@Composable
private fun IsolatedFilamentStage(obj: ScannedObject3D) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)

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

        // 0.5m x 0.5m floor grid spanning 4.0m (-2.0m to +2.0m)
        val gridHalf = 2.0f
        val step = 0.5f
        val lineThick = 0.012f
        val gridMat = materialLoader.createColorInstance(
            color = CyanAccent.copy(alpha = 0.35f),
            metallic = 0.2f,
            roughness = 0.4f,
        )
        val axisMat = materialLoader.createColorInstance(
            color = EmeraldAccent.copy(alpha = 0.65f),
            metallic = 0.3f,
            roughness = 0.3f,
        )

        var k = -gridHalf
        while (k <= gridHalf + 0.001f) {
            val mat = if (kotlin.math.abs(k) < 0.01f) axisMat else gridMat
            // Line along Z
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(lineThick, 0.004f, gridHalf * 2f),
                    center = Position(k, -0.002f, 0f),
                    materialInstance = mat,
                )
            )
            // Line along X
            nodes.add(
                CubeNode(
                    engine = engine,
                    size = SvSize(gridHalf * 2f, 0.004f, lineThick),
                    center = Position(0f, -0.002f, k),
                    materialInstance = mat,
                )
            )
            k += step
        }

        // Composite isolated object centered at origin (0, 0, 0)
        val centeredObj = obj.copy(x = 0f, y = 0f, z = 0f, rotationYDegrees = 0f)
        nodes.add(
            FurnitureMeshFactory.buildNode(
                engine = engine,
                materialLoader = materialLoader,
                obj = centeredObj,
                worldOffsetX = 0f,
                worldOffsetZ = 0f,
                isSelected = false,
            )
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
private fun IsolatedIsometricStage(obj: ScannedObject3D) {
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
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF132036), BackgroundAbyss),
                    center = center,
                    radius = size.maxDimension * 0.65f,
                )
            )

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

            // 0.5m floor grid
            val half = 2.0f
            var g = -half
            while (g <= half + 0.001f) {
                val col = if (kotlin.math.abs(g) < 0.01f) EmeraldAccent.copy(alpha = 0.6f) else CyanAccent.copy(alpha = 0.24f)
                drawLine(col, proj(g, 0f, -half), proj(g, 0f, half), strokeWidth = 1.2f)
                drawLine(col, proj(-half, 0f, g), proj(half, 0f, g), strokeWidth = 1.2f)
                g += 0.5f
            }

            // Composite furniture parts
            val parts = FurnitureMeshFactory.buildPartLayout(obj)
            parts.forEach { part ->
                val hx = part.width / 2f; val hy = part.height / 2f; val hz = part.depth / 2f
                fun c(dx: Float, dy: Float, dz: Float) = proj(part.centerX + dx, part.centerY + dy, part.centerZ + dz)
                val fill = part.color.copy(alpha = 0.94f)
                val stroke = BackgroundAbyss.copy(alpha = 0.55f)
                drawFace(c(-hx, hy, -hz), c(hx, hy, -hz), c(hx, hy, hz), c(-hx, hy, hz), fill, stroke)
                drawFace(c(-hx, -hy, hz), c(hx, -hy, hz), c(hx, hy, hz), c(-hx, hy, hz), fill.copy(alpha = 0.85f), stroke)
                drawFace(c(hx, -hy, -hz), c(hx, -hy, hz), c(hx, hy, hz), c(hx, hy, -hz), fill.copy(alpha = 0.72f), stroke)
                drawFace(c(-hx, -hy, -hz), c(-hx, -hy, hz), c(-hx, hy, hz), c(-hx, hy, -hz), fill.copy(alpha = 0.70f), stroke)
                drawFace(c(-hx, -hy, -hz), c(hx, -hy, -hz), c(hx, hy, -hz), c(-hx, hy, -hz), fill.copy(alpha = 0.66f), stroke)
            }
        }
    }
}

private fun DrawScope.drawFace(a: Offset, b: Offset, c: Offset, d: Offset, fill: Color, stroke: Color) {
    val path = Path().apply {
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
    }
    drawPath(path, fill)
    drawPath(path, stroke, style = Stroke(1.dp.toPx()))
}

@Composable
private fun DimensionCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = SurfaceElevated,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label.uppercase(),
                style = MonoMetricSmall.copy(fontSize = 9.sp),
                color = TextSecondary,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MonoMetricLarge.copy(fontSize = 18.sp),
                color = accent,
            )
        }
    }
}
