package com.example.render3d

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.InkMuted
import com.google.android.filament.Engine
import com.google.android.filament.MaterialInstance
import com.google.android.filament.Texture
import com.google.android.filament.utils.TextureType
import io.github.sceneview.loaders.MaterialLoader
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Size
import io.github.sceneview.node.CubeNode
import io.github.sceneview.node.CylinderNode
import io.github.sceneview.node.Node
import io.github.sceneview.texture.ImageTexture
import java.io.File

/**
 * Shared geometric part descriptor between Filament SceneView renderer and Wavefront .OBJ/.MTL exporter.
 * Colors and roughness always come from the real captured camera image when available.
 */
data class PartBox(
    val name: String,
    val centerX: Float,
    val centerY: Float,
    val centerZ: Float,
    val width: Float,
    val height: Float,
    val depth: Float,
    val color: Color,
    val metallic: Float = 0.04f,
    val roughness: Float = 0.68f,
    val isCylinder: Boolean = false,
    val usePrimaryTexture: Boolean = false,
)

object FurnitureMeshFactory {

    /**
     * Loads a real captured camera texture from disk as a Filament [Texture] + [MaterialInstance].
     * Returns null safely if the file doesn't exist or cannot be decoded.
     */
    fun createRealTextureMaterial(
        engine: Engine,
        materialLoader: MaterialLoader,
        texturePath: String?,
        fallbackColor: Color,
        metallic: Float = 0.04f,
        roughness: Float = 0.68f,
        createdTextures: MutableList<Texture>? = null,
    ): MaterialInstance {
        if (!texturePath.isNullOrBlank()) {
            val file = File(texturePath)
            if (file.exists()) {
                val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
                if (decoded != null) {
                    val tex = runCatching {
                        ImageTexture.Builder()
                            .bitmap(decoded, TextureType.COLOR)
                            .build(engine)
                    }.getOrNull()
                    if (tex != null) {
                        createdTextures?.add(tex)
                        return materialLoader.createTextureInstance(
                            texture = tex,
                            isOpaque = true,
                            metallic = metallic,
                            roughness = roughness.coerceIn(0.15f, 0.96f),
                        )
                    }
                }
            }
        }
        return materialLoader.createColorInstance(
            color = fallbackColor,
            metallic = metallic,
            roughness = roughness.coerceIn(0.15f, 0.96f),
        )
    }

    fun buildPartLayout(obj: ScannedObject3D): List<PartBox> {
        val w = obj.widthMeters.coerceAtLeast(0.18f)
        val h = obj.heightMeters.coerceAtLeast(0.18f)
        val d = obj.depthMeters.coerceAtLeast(0.12f)

        // Use REAL captured RGB colors from camera frame; neutral gray only if camera sample unavailable.
        val primary = SpatialCatalog.parseColorHex(obj.dominantColorHex, InkMuted)
        val secondary = SpatialCatalog.parseColorHex(obj.secondaryColorHex, darken(primary, 0.80f))
        val accentDark = darken(secondary, 0.68f)
        val r = obj.roughness.coerceIn(0.25f, 0.94f)

        return when (obj.category) {
            ObjectCategory.SOFA -> buildSofaParts(w, h, d, primary, secondary, accentDark, r)
            ObjectCategory.BED -> buildBedParts(w, h, d, primary, secondary, accentDark, r)
            ObjectCategory.DINING_TABLE, ObjectCategory.DESK, ObjectCategory.COUNTER ->
                buildTableParts(w, h, d, primary, secondary, r)
            ObjectCategory.CHAIR -> buildChairParts(w, h, d, primary, secondary, r)
            ObjectCategory.TV -> buildTvParts(w, h, d, primary, secondary, r)
            ObjectCategory.REFRIGERATOR -> buildFridgeParts(w, h, d, primary, secondary, r)
            ObjectCategory.WARDROBE -> buildWardrobeParts(w, h, d, primary, secondary, r)
            ObjectCategory.PLANT -> buildPlantParts(w, h, d, primary, secondary, r)
            ObjectCategory.BICYCLE -> buildBicycleParts(w, h, d, primary, secondary, r)
            ObjectCategory.DOOR -> buildDoorParts(w, h, d, primary, secondary, r)
            ObjectCategory.WINDOW -> buildWindowParts(w, h, d, primary, secondary, r)
            ObjectCategory.LOW_WALL -> buildLowWallParts(w, h, d, primary, secondary, r)
            ObjectCategory.STAIRS -> buildStairsParts(w, h, d, primary, secondary, r)
            ObjectCategory.ROOF -> buildRoofParts(w, h, d, primary, secondary, r)
            ObjectCategory.FACADE -> buildFacadeParts(w, h, d, primary, secondary, r)
            ObjectCategory.CORNER -> buildCornerParts(w, h, d, primary, secondary, r)
            ObjectCategory.UNKNOWN -> listOf(
                PartBox("body", 0f, h / 2f, 0f, w, h, d, primary, roughness = r, usePrimaryTexture = true),
            )
        }
    }

    fun buildNode(
        engine: Engine,
        materialLoader: MaterialLoader,
        obj: ScannedObject3D,
        worldOffsetX: Float = 0f,
        worldOffsetZ: Float = 0f,
        isSelected: Boolean = false,
        createdTextures: MutableList<Texture>? = null,
    ): Node {
        val root = Node(engine = engine).apply {
            name = obj.id
            position = Position(
                x = obj.x - worldOffsetX,
                y = 0f,
                z = obj.z - worldOffsetZ,
            )
            rotation = Rotation(x = 0f, y = obj.rotationYDegrees, z = 0f)
        }

        val parts = buildPartLayout(obj)
        parts.forEach { part ->
            val material = if (part.usePrimaryTexture && !isSelected && !obj.texturePath.isNullOrBlank()) {
                createRealTextureMaterial(
                    engine = engine,
                    materialLoader = materialLoader,
                    texturePath = obj.texturePath,
                    fallbackColor = part.color,
                    metallic = part.metallic,
                    roughness = part.roughness,
                    createdTextures = createdTextures,
                )
            } else {
                val col = if (isSelected) blend(part.color, AccentBlue, 0.35f) else part.color
                materialLoader.createColorInstance(
                    color = col,
                    metallic = part.metallic,
                    roughness = part.roughness,
                )
            }

            val childNode = if (part.isCylinder) {
                CylinderNode(
                    engine = engine,
                    radius = minOf(part.width, part.depth) / 2f,
                    height = part.height,
                    center = Position(part.centerX, part.centerY, part.centerZ),
                    materialInstance = material,
                )
            } else {
                CubeNode(
                    engine = engine,
                    size = Size(part.width, part.height, part.depth),
                    center = Position(part.centerX, part.centerY, part.centerZ),
                    materialInstance = material,
                )
            }
            childNode.name = obj.id
            root.addChildNode(childNode)
        }

        if (isSelected) {
            val basePad = CubeNode(
                engine = engine,
                size = Size(obj.widthMeters + 0.14f, 0.025f, obj.depthMeters + 0.14f),
                center = Position(0f, 0.012f, 0f),
                materialInstance = materialLoader.createColorInstance(
                    color = AccentBlue.copy(alpha = 0.55f),
                    metallic = 0.25f,
                    roughness = 0.22f,
                ),
            )
            basePad.name = obj.id
            root.addChildNode(basePad)
        }

        return root
    }

    private fun buildSofaParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, legs: Color, r: Float,
    ): List<PartBox> {
        val armW = (w * 0.11f).coerceIn(0.11f, 0.22f)
        val backD = (d * 0.22f).coerceIn(0.13f, 0.24f)
        val seatH = h * 0.42f
        val innerW = (w - armW * 2f).coerceAtLeast(0.35f)
        val legH = 0.07f
        val cushionCount = if (w >= 1.9f) 3 else 2
        val cushionW = (innerW - 0.04f) / cushionCount

        val parts = mutableListOf(
            PartBox("seat_base", 0f, legH + (seatH - legH) / 2f, backD * 0.35f, innerW, seatH - legH, d - backD * 0.7f, secondary, roughness = r, usePrimaryTexture = true),
            PartBox("backrest", 0f, h / 2f + 0.02f, -d / 2f + backD / 2f, w, h - legH, backD, primary, roughness = r, usePrimaryTexture = true),
            PartBox("arm_left", -w / 2f + armW / 2f, legH + (h * 0.62f - legH) / 2f, 0f, armW, h * 0.62f - legH, d, primary, roughness = r, usePrimaryTexture = true),
            PartBox("arm_right", w / 2f - armW / 2f, legH + (h * 0.62f - legH) / 2f, 0f, armW, h * 0.62f - legH, d, primary, roughness = r, usePrimaryTexture = true),
            PartBox("leg_fl", -w / 2f + 0.08f, legH / 2f, d / 2f - 0.08f, 0.06f, legH, 0.06f, legs, roughness = 0.6f),
            PartBox("leg_fr", w / 2f - 0.08f, legH / 2f, d / 2f - 0.08f, 0.06f, legH, 0.06f, legs, roughness = 0.6f),
            PartBox("leg_bl", -w / 2f + 0.08f, legH / 2f, -d / 2f + 0.08f, 0.06f, legH, 0.06f, legs, roughness = 0.6f),
            PartBox("leg_br", w / 2f - 0.08f, legH / 2f, -d / 2f + 0.08f, 0.06f, legH, 0.06f, legs, roughness = 0.6f),
        )
        for (i in 0 until cushionCount) {
            val cx = -innerW / 2f + 0.02f + cushionW * (i + 0.5f)
            parts.add(PartBox("seat_cushion_$i", cx, seatH + 0.055f, backD * 0.35f, cushionW * 0.94f, 0.11f, d - backD - 0.08f, primary, roughness = r, usePrimaryTexture = true))
            parts.add(PartBox("back_cushion_$i", cx, seatH + h * 0.28f, -d / 2f + backD + 0.07f, cushionW * 0.90f, h * 0.42f, 0.12f, primary, roughness = r, usePrimaryTexture = true))
        }
        return parts
    }

    private fun buildBedParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, frame: Color, r: Float,
    ): List<PartBox> {
        val baseH = h * 0.34f
        val mattressH = h * 0.38f
        val headboardH = (h * 1.45f).coerceIn(0.85f, 1.35f)
        val pillowW = (w * 0.36f).coerceIn(0.32f, 0.65f)
        val pillowD = (d * 0.18f).coerceIn(0.25f, 0.42f)

        return listOf(
            PartBox("frame", 0f, baseH / 2f, 0f, w, baseH, d, frame, roughness = 0.65f),
            PartBox("mattress", 0f, baseH + mattressH / 2f, 0.02f, w * 0.95f, mattressH, d * 0.94f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("headboard", 0f, headboardH / 2f, -d / 2f + 0.05f, w * 1.02f, headboardH, 0.10f, secondary, roughness = r),
            PartBox("pillow_l", -w * 0.24f, baseH + mattressH + 0.06f, -d / 2f + pillowD / 2f + 0.14f, pillowW, 0.12f, pillowD, lighten(primary, 1.10f), roughness = 0.9f),
            PartBox("pillow_r", w * 0.24f, baseH + mattressH + 0.06f, -d / 2f + pillowD / 2f + 0.14f, pillowW, 0.12f, pillowD, lighten(primary, 1.10f), roughness = 0.9f),
            PartBox("blanket", 0f, baseH + mattressH + 0.02f, d * 0.20f, w * 0.96f, 0.04f, d * 0.50f, secondary, roughness = r, usePrimaryTexture = true),
        )
    }

    private fun buildTableParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val topThick = 0.055f
        val legSize = 0.06f
        val legH = (h - topThick).coerceAtLeast(0.15f)
        val insetX = (w / 2f - legSize * 0.9f).coerceAtLeast(0.05f)
        val insetZ = (d / 2f - legSize * 0.9f).coerceAtLeast(0.05f)

        return listOf(
            PartBox("table_top", 0f, h - topThick / 2f, 0f, w, topThick, d, primary, roughness = r, usePrimaryTexture = true),
            PartBox("apron", 0f, legH - 0.04f, 0f, (w - 0.12f).coerceAtLeast(0.1f), 0.08f, (d - 0.12f).coerceAtLeast(0.1f), secondary, roughness = r),
            PartBox("leg_fl", -insetX, legH / 2f, insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_fr", insetX, legH / 2f, insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_bl", -insetX, legH / 2f, -insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_br", insetX, legH / 2f, -insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
        )
    }

    private fun buildChairParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val seatY = h * 0.52f
        val seatThick = 0.05f
        val legSize = 0.04f
        val legH = (seatY - seatThick / 2f).coerceAtLeast(0.12f)
        val insetX = (w / 2f - legSize * 0.9f).coerceAtLeast(0.04f)
        val insetZ = (d / 2f - legSize * 0.9f).coerceAtLeast(0.04f)

        return listOf(
            PartBox("seat", 0f, seatY, 0f, w, seatThick, d, primary, roughness = r, usePrimaryTexture = true),
            PartBox("backrest", 0f, seatY + (h - seatY) / 2f, -d / 2f + 0.03f, w, (h - seatY).coerceAtLeast(0.1f), 0.055f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("leg_fl", -insetX, legH / 2f, insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_fr", insetX, legH / 2f, insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_bl", -insetX, legH / 2f, -insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
            PartBox("leg_br", insetX, legH / 2f, -insetZ, legSize, legH, legSize, secondary, roughness = 0.6f),
        )
    }

    private fun buildTvParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val baseH = 0.04f
        val neckH = (h * 0.18f).coerceAtLeast(0.08f)
        val panelH = (h - baseH - neckH * 0.5f).coerceAtLeast(0.28f)
        val panelD = minOf(d, 0.06f).coerceAtLeast(0.035f)
        val baseD = d.coerceAtLeast(0.16f)

        return listOf(
            PartBox("stand_base", 0f, baseH / 2f, 0f, w * 0.42f, baseH, baseD, secondary, metallic = 0.45f, roughness = 0.35f),
            PartBox("stand_neck", 0f, baseH + neckH / 2f, -0.02f, 0.11f, neckH, 0.06f, secondary, metallic = 0.45f, roughness = 0.35f),
            PartBox("screen_panel", 0f, baseH + neckH * 0.5f + panelH / 2f, 0f, w, panelH, panelD, primary, metallic = 0.25f, roughness = minOf(r, 0.35f), usePrimaryTexture = true),
        )
    }

    private fun buildFridgeParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val bodyD = d * 0.88f
        val doorD = d * 0.10f
        val lowerH = h * 0.66f
        val upperH = h * 0.31f
        val gap = h * 0.02f

        return listOf(
            PartBox("fridge_body", 0f, h / 2f, -doorD / 2f, w, h, bodyD, secondary, metallic = 0.35f, roughness = r),
            PartBox("lower_door", 0f, lowerH / 2f, bodyD / 2f, w * 0.98f, lowerH, doorD, primary, metallic = 0.40f, roughness = r, usePrimaryTexture = true),
            PartBox("upper_door", 0f, lowerH + gap + upperH / 2f, bodyD / 2f, w * 0.98f, upperH, doorD, primary, metallic = 0.40f, roughness = r, usePrimaryTexture = true),
            PartBox("lower_handle", -w * 0.36f, lowerH * 0.72f, d / 2f + 0.015f, 0.035f, lowerH * 0.35f, 0.035f, darken(secondary, 0.7f), metallic = 0.75f, roughness = 0.25f),
            PartBox("upper_handle", -w * 0.36f, lowerH + gap + upperH * 0.45f, d / 2f + 0.015f, 0.035f, upperH * 0.55f, 0.035f, darken(secondary, 0.7f), metallic = 0.75f, roughness = 0.25f),
        )
    }

    private fun buildWardrobeParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val plinthH = 0.08f
        val doorH = (h - plinthH).coerceAtLeast(0.4f)
        return listOf(
            PartBox("plinth", 0f, plinthH / 2f, 0f, w * 0.96f, plinthH, d * 0.92f, secondary, roughness = 0.7f),
            PartBox("cabinet", 0f, plinthH + doorH / 2f, -0.02f, w, doorH, d * 0.94f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("door_left", -w * 0.245f, plinthH + doorH / 2f, d / 2f - 0.02f, w * 0.47f, doorH * 0.98f, 0.03f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("door_right", w * 0.245f, plinthH + doorH / 2f, d / 2f - 0.02f, w * 0.47f, doorH * 0.98f, 0.03f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("handle_l", -0.05f, plinthH + doorH * 0.5f, d / 2f + 0.015f, 0.025f, 0.28f, 0.025f, darken(secondary, 0.7f), metallic = 0.7f, roughness = 0.25f),
            PartBox("handle_r", 0.05f, plinthH + doorH * 0.5f, d / 2f + 0.015f, 0.025f, 0.28f, 0.025f, darken(secondary, 0.7f), metallic = 0.7f, roughness = 0.25f),
        )
    }

    private fun buildPlantParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val potH = h * 0.34f
        val potDiam = minOf(w, d) * 0.72f
        val stemH = h * 0.16f
        val crownH = h * 0.52f
        val crownW = minOf(w, d) * 0.95f
        return listOf(
            PartBox("pot", 0f, potH / 2f, 0f, potDiam, potH, potDiam, secondary, isCylinder = true, roughness = 0.8f),
            PartBox("stem", 0f, potH + stemH / 2f, 0f, 0.06f, stemH, 0.06f, darken(secondary, 0.72f), isCylinder = true),
            PartBox("foliage_lower", 0f, potH + stemH + crownH * 0.3f, 0f, crownW, crownH * 0.55f, crownW, primary, isCylinder = true, roughness = r, usePrimaryTexture = true),
            PartBox("foliage_top", 0f, potH + stemH + crownH * 0.72f, 0f, crownW * 0.68f, crownH * 0.45f, crownW * 0.68f, primary, isCylinder = true, roughness = r, usePrimaryTexture = true),
        )
    }

    private fun buildDoorParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val frameT = 0.07f
        val frameD = d.coerceAtLeast(0.11f)
        val leafW = (w - frameT * 2f).coerceAtLeast(0.45f)
        val leafH = (h - frameT).coerceAtLeast(1.40f)
        return listOf(
            PartBox("frame_left", -w / 2f + frameT / 2f, h / 2f, 0f, frameT, h, frameD, secondary, roughness = 0.58f),
            PartBox("frame_right", w / 2f - frameT / 2f, h / 2f, 0f, frameT, h, frameD, secondary, roughness = 0.58f),
            PartBox("frame_top", 0f, h - frameT / 2f, 0f, w, frameT, frameD, secondary, roughness = 0.58f),
            PartBox("door_leaf", 0f, leafH / 2f, 0f, leafW, leafH, frameD * 0.48f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("handle", leafW * 0.34f, leafH * 0.46f, frameD * 0.38f, 0.11f, 0.035f, 0.06f, Color(0xFF94A3B8), metallic = 0.85f, roughness = 0.22f),
            PartBox("handle_back", leafW * 0.34f, leafH * 0.46f, -frameD * 0.38f, 0.11f, 0.035f, 0.06f, Color(0xFF94A3B8), metallic = 0.85f, roughness = 0.22f),
        )
    }

    private fun buildWindowParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val sillY = 0.95f
        val frameT = 0.06f
        val frameD = d.coerceAtLeast(0.12f)
        val innerW = (w - frameT * 2f).coerceAtLeast(0.30f)
        val innerH = (h - frameT * 2f).coerceAtLeast(0.30f)
        val glassTint = blend(primary, Color(0xFFBAE6FD), 0.60f)
        return listOf(
            PartBox("sill", 0f, sillY + frameT / 2f, 0f, w + 0.08f, frameT, frameD + 0.06f, secondary, roughness = 0.48f),
            PartBox("top_bar", 0f, sillY + h - frameT / 2f, 0f, w, frameT, frameD, secondary, roughness = 0.48f),
            PartBox("left_bar", -w / 2f + frameT / 2f, sillY + h / 2f, 0f, frameT, h, frameD, secondary, roughness = 0.48f),
            PartBox("right_bar", w / 2f - frameT / 2f, sillY + h / 2f, 0f, frameT, h, frameD, secondary, roughness = 0.48f),
            PartBox("mullion_v", 0f, sillY + h / 2f, 0f, 0.035f, innerH, frameD * 0.6f, secondary, roughness = 0.45f),
            PartBox("glass_pane", 0f, sillY + h / 2f, 0f, innerW, innerH, 0.025f, glassTint, metallic = 0.15f, roughness = minOf(r, 0.16f)),
        )
    }

    private fun buildLowWallParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val wallH = h.coerceIn(0.65f, 1.35f)
        val capH = 0.08f
        return listOf(
            PartBox("mureta_base", 0f, 0.07f, 0f, w, 0.14f, d + 0.03f, secondary, roughness = r),
            PartBox("mureta_body", 0f, wallH / 2f, 0f, w, wallH - capH, d, primary, roughness = r, usePrimaryTexture = true),
            PartBox("mureta_cap", 0f, wallH - capH / 2f, 0f, w + 0.06f, capH, d + 0.09f, lighten(secondary, 1.08f), roughness = 0.52f),
        )
    }

    private fun buildStairsParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val steps = 6
        val stepH = h / steps
        val stepD = d / steps
        val list = mutableListOf<PartBox>()
        for (i in 0 until steps) {
            val curH = stepH * (i + 1)
            val cz = d / 2f - stepD * (i + 0.5f)
            val col = if (i % 2 == 0) primary else secondary
            list.add(
                PartBox("step_$i", 0f, curH / 2f, cz, w, curH, stepD + 0.01f, col, roughness = r, usePrimaryTexture = i == 0),
            )
            // Crisp stair nosing trim
            list.add(
                PartBox("nosing_$i", 0f, curH - 0.02f, cz + stepD / 2f - 0.025f, w + 0.02f, 0.04f, 0.05f, darken(secondary, 0.78f), roughness = 0.62f),
            )
        }
        // Subtle side stringers
        list.add(PartBox("stringer_l", -w / 2f - 0.03f, h * 0.45f, 0f, 0.06f, h * 0.90f, d, darken(secondary, 0.85f), roughness = 0.68f))
        list.add(PartBox("stringer_r", w / 2f + 0.03f, h * 0.45f, 0f, 0.06f, h * 0.90f, d, darken(secondary, 0.85f), roughness = 0.68f))
        return list
    }

    private fun buildRoofParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val tiers = 5
        val list = mutableListOf<PartBox>()
        val baseY = 2.40f
        val tierH = (h / tiers).coerceAtLeast(0.08f)
        for (i in 0 until tiers) {
            val frac = 1f - (i.toFloat() / tiers) * 0.78f
            val col = if (i == tiers - 1) darken(secondary, 0.82f) else primary
            list.add(
                PartBox("roof_tier_$i", 0f, baseY + i * tierH + tierH / 2f, 0f, w, tierH + 0.02f, d * frac, col, roughness = r, usePrimaryTexture = i == 0),
            )
        }
        // Ridge beam along center apex
        list.add(PartBox("ridge", 0f, baseY + h + 0.05f, 0f, w + 0.08f, 0.10f, 0.16f, darken(secondary, 0.72f), roughness = 0.60f))
        return list
    }

    private fun buildFacadeParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val list = mutableListOf<PartBox>()
        list.add(PartBox("facade_body", 0f, h / 2f, 0f, w, h, d, primary, roughness = r, usePrimaryTexture = true))
        list.add(PartBox("cornice", 0f, h - 0.10f, d * 0.08f, w + 0.12f, 0.20f, d + 0.16f, darken(secondary, 0.84f), roughness = 0.68f))
        val cols = 3
        val rows = (h / 2.2f).toInt().coerceIn(1, 3)
        val winCol = Color(0xFF93C5FD)
        for (ry in 0 until rows) {
            for (cx in 0 until cols) {
                val wx = -w * 0.30f + cx * (w * 0.30f)
                val wy = (h / (rows + 0.6f)) * (ry + 0.85f)
                list.add(PartBox("bwin_${ry}_$cx", wx, wy, d / 2f + 0.02f, w * 0.16f, 0.85f, 0.05f, winCol, metallic = 0.2f, roughness = 0.16f))
            }
        }
        return list
    }

    private fun buildCornerParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val t = 0.14f
        val wing = (maxOf(w, d) * 1.45f).coerceIn(0.28f, 0.52f)
        return listOf(
            PartBox("corner_spine", 0f, h / 2f, 0f, t, h, t, darken(secondary, 0.85f), roughness = r),
            PartBox("corner_wing_x", wing / 2f, h / 2f, 0f, wing, h, t * 0.85f, primary, roughness = r, usePrimaryTexture = true),
            PartBox("corner_wing_z", 0f, h / 2f, wing / 2f, t * 0.85f, h, wing, secondary, roughness = r),
        )
    }

    private fun buildBicycleParts(
        w: Float, h: Float, d: Float,
        primary: Color, secondary: Color, r: Float,
    ): List<PartBox> {
        val wheelD = minOf(h * 0.62f, w * 0.38f).coerceIn(0.45f, 0.72f)
        val wheelY = wheelD / 2f
        val wheelSpan = (w * 0.32f).coerceAtLeast(0.42f)
        val tireCol = Color(0xFF1E293B)
        return listOf(
            PartBox("wheel_front", wheelSpan, wheelY, 0f, wheelD, wheelD, 0.07f, tireCol, roughness = 0.82f),
            PartBox("wheel_rear", -wheelSpan, wheelY, 0f, wheelD, wheelD, 0.07f, tireCol, roughness = 0.82f),
            PartBox("frame_main", 0f, h * 0.52f, 0f, wheelSpan * 1.65f, 0.07f, 0.06f, primary, metallic = 0.4f, roughness = r, usePrimaryTexture = true),
            PartBox("seat_post", -wheelSpan * 0.32f, h * 0.68f, 0f, 0.05f, h * 0.38f, 0.05f, secondary, metallic = 0.35f, roughness = 0.45f),
            PartBox("saddle", -wheelSpan * 0.34f, h * 0.88f, 0f, 0.24f, 0.07f, 0.14f, tireCol, roughness = 0.75f),
            PartBox("stem", wheelSpan * 0.72f, h * 0.70f, 0f, 0.05f, h * 0.46f, 0.05f, secondary, metallic = 0.4f, roughness = 0.40f),
            PartBox("handlebar", wheelSpan * 0.72f, h * 0.94f, 0f, 0.10f, 0.05f, d.coerceIn(0.42f, 0.62f), tireCol, roughness = 0.60f),
        )
    }

    private fun darken(c: Color, factor: Float): Color =
        Color((c.red * factor).coerceIn(0f, 1f), (c.green * factor).coerceIn(0f, 1f), (c.blue * factor).coerceIn(0f, 1f), c.alpha)

    private fun lighten(c: Color, factor: Float): Color =
        Color((c.red * factor).coerceIn(0f, 1f), (c.green * factor).coerceIn(0f, 1f), (c.blue * factor).coerceIn(0f, 1f), c.alpha)

    private fun blend(a: Color, b: Color, t: Float): Color =
        Color(
            red = (a.red * (1f - t) + b.red * t).coerceIn(0f, 1f),
            green = (a.green * (1f - t) + b.green * t).coerceIn(0f, 1f),
            blue = (a.blue * (1f - t) + b.blue * t).coerceIn(0f, 1f),
            alpha = a.alpha,
        )
}
