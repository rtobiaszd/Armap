package com.example.render3d

import androidx.compose.ui.graphics.Color
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.ui.theme.BedFrame
import com.example.ui.theme.BedMattress
import com.example.ui.theme.BedPillow
import com.example.ui.theme.ChairSeat
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.FridgeBody
import com.example.ui.theme.FridgeHandle
import com.example.ui.theme.PlantFoliage
import com.example.ui.theme.PlantPot
import com.example.ui.theme.SofaCushion
import com.example.ui.theme.SofaFabric
import com.example.ui.theme.TvPanel
import com.example.ui.theme.TvStand
import com.example.ui.theme.UnknownBlock
import com.example.ui.theme.WardrobeWood
import com.example.ui.theme.WoodDark
import com.example.ui.theme.WoodTop
import com.google.android.filament.Engine
import io.github.sceneview.loaders.MaterialLoader
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Size
import io.github.sceneview.node.CubeNode
import io.github.sceneview.node.CylinderNode
import io.github.sceneview.node.Node

/**
 * Pure geometric box descriptor shared between Filament SceneView builder and Wavefront .OBJ exporter
 * so both 3D rendering and exported .OBJ meshes match in exact dimensions and part layout.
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
    val metallic: Float = 0.05f,
    val roughness: Float = 0.6f,
    val isCylinder: Boolean = false,
)

object FurnitureMeshFactory {

    fun buildPartLayout(obj: ScannedObject3D): List<PartBox> {
        val w = obj.widthMeters.coerceAtLeast(0.2f)
        val h = obj.heightMeters.coerceAtLeast(0.2f)
        val d = obj.depthMeters.coerceAtLeast(0.12f)

        return when (obj.category) {
            ObjectCategory.SOFA -> buildSofaParts(w, h, d)
            ObjectCategory.BED -> buildBedParts(w, h, d)
            ObjectCategory.DINING_TABLE, ObjectCategory.DESK -> buildTableParts(w, h, d)
            ObjectCategory.CHAIR -> buildChairParts(w, h, d)
            ObjectCategory.TV -> buildTvParts(w, h, d)
            ObjectCategory.REFRIGERATOR -> buildFridgeParts(w, h, d)
            ObjectCategory.WARDROBE -> buildWardrobeParts(w, h, d)
            ObjectCategory.PLANT -> buildPlantParts(w, h, d)
            ObjectCategory.UNKNOWN -> listOf(
                PartBox("block", 0f, h / 2f, 0f, w, h, d, UnknownBlock.copy(alpha = 0.85f))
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
            val tinted = if (isSelected) {
                Color(
                    red = (part.color.red * 0.65f + CyanAccent.red * 0.35f).coerceIn(0f, 1f),
                    green = (part.color.green * 0.65f + CyanAccent.green * 0.35f).coerceIn(0f, 1f),
                    blue = (part.color.blue * 0.65f + CyanAccent.blue * 0.35f).coerceIn(0f, 1f),
                    alpha = part.color.alpha,
                )
            } else {
                part.color
            }

            val mat = materialLoader.createColorInstance(
                color = tinted,
                metallic = part.metallic,
                roughness = part.roughness,
            )

            val childNode = if (part.isCylinder) {
                CylinderNode(
                    engine = engine,
                    radius = minOf(part.width, part.depth) / 2f,
                    height = part.height,
                    center = Position(part.centerX, part.centerY, part.centerZ),
                    materialInstance = mat,
                )
            } else {
                CubeNode(
                    engine = engine,
                    size = Size(part.width, part.height, part.depth),
                    center = Position(part.centerX, part.centerY, part.centerZ),
                    materialInstance = mat,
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
                    color = CyanAccent.copy(alpha = 0.55f),
                    metallic = 0.3f,
                    roughness = 0.2f,
                ),
            )
            basePad.name = obj.id
            root.addChildNode(basePad)
        }

        return root
    }

    private fun buildSofaParts(w: Float, h: Float, d: Float): List<PartBox> {
        val armW = (w * 0.11f).coerceIn(0.12f, 0.22f)
        val backD = (d * 0.22f).coerceIn(0.14f, 0.24f)
        val seatH = h * 0.42f
        val innerW = (w - armW * 2f).coerceAtLeast(0.4f)
        val legH = 0.07f
        val cushionCount = if (w >= 1.9f) 3 else 2
        val cushionW = (innerW - 0.04f) / cushionCount

        val parts = mutableListOf(
            // Seat base
            PartBox("seat_base", 0f, legH + (seatH - legH) / 2f, backD * 0.35f, innerW, seatH - legH, d - backD * 0.7f, SofaFabric),
            // High backrest
            PartBox("backrest", 0f, h / 2f + 0.02f, -d / 2f + backD / 2f, w, h - legH, backD, SofaFabric),
            // Left armrest
            PartBox("arm_left", -w / 2f + armW / 2f, legH + (h * 0.62f - legH) / 2f, 0f, armW, h * 0.62f - legH, d, SofaFabric),
            // Right armrest
            PartBox("arm_right", w / 2f - armW / 2f, legH + (h * 0.62f - legH) / 2f, 0f, armW, h * 0.62f - legH, d, SofaFabric),
            // 4 short legs
            PartBox("leg_fl", -w / 2f + 0.08f, legH / 2f, d / 2f - 0.08f, 0.06f, legH, 0.06f, WoodDark),
            PartBox("leg_fr", w / 2f - 0.08f, legH / 2f, d / 2f - 0.08f, 0.06f, legH, 0.06f, WoodDark),
            PartBox("leg_bl", -w / 2f + 0.08f, legH / 2f, -d / 2f + 0.08f, 0.06f, legH, 0.06f, WoodDark),
            PartBox("leg_br", w / 2f - 0.08f, legH / 2f, -d / 2f + 0.08f, 0.06f, legH, 0.06f, WoodDark),
        )
        // Seat & back cushions
        for (i in 0 until cushionCount) {
            val cx = -innerW / 2f + 0.02f + cushionW * (i + 0.5f)
            parts.add(
                PartBox("seat_cushion_$i", cx, seatH + 0.055f, backD * 0.35f, cushionW * 0.94f, 0.11f, d - backD - 0.08f, SofaCushion)
            )
            parts.add(
                PartBox("back_cushion_$i", cx, seatH + h * 0.28f, -d / 2f + backD + 0.07f, cushionW * 0.90f, h * 0.42f, 0.12f, SofaCushion)
            )
        }
        return parts
    }

    private fun buildBedParts(w: Float, h: Float, d: Float): List<PartBox> {
        val baseH = h * 0.34f
        val mattressH = h * 0.38f
        val headboardH = (h * 1.45f).coerceIn(0.95f, 1.35f)
        val pillowW = (w * 0.36f).coerceIn(0.35f, 0.65f)
        val pillowD = (d * 0.18f).coerceIn(0.28f, 0.42f)

        return listOf(
            // Wooden base / frame
            PartBox("frame", 0f, baseH / 2f, 0f, w, baseH, d, BedFrame),
            // White mattress
            PartBox("mattress", 0f, baseH + mattressH / 2f, 0.02f, w * 0.95f, mattressH, d * 0.94f, BedMattress, roughness = 0.85f),
            // Elevated headboard
            PartBox("headboard", 0f, headboardH / 2f, -d / 2f + 0.05f, w * 1.02f, headboardH, 0.10f, BedFrame),
            // Two pillows
            PartBox("pillow_l", -w * 0.24f, baseH + mattressH + 0.06f, -d / 2f + pillowD / 2f + 0.16f, pillowW, 0.12f, pillowD, BedPillow, roughness = 0.9f),
            PartBox("pillow_r", w * 0.24f, baseH + mattressH + 0.06f, -d / 2f + pillowD / 2f + 0.16f, pillowW, 0.12f, pillowD, BedPillow, roughness = 0.9f),
            // Foot accent blanket
            PartBox("blanket", 0f, baseH + mattressH + 0.02f, d * 0.20f, w * 0.96f, 0.04f, d * 0.50f, SofaFabric, roughness = 0.85f),
        )
    }

    private fun buildTableParts(w: Float, h: Float, d: Float): List<PartBox> {
        val topThick = 0.055f
        val legSize = 0.065f
        val legH = h - topThick
        val insetX = w / 2f - legSize * 0.9f
        val insetZ = d / 2f - legSize * 0.9f

        return listOf(
            PartBox("table_top", 0f, h - topThick / 2f, 0f, w, topThick, d, WoodTop, roughness = 0.45f),
            PartBox("apron", 0f, legH - 0.04f, 0f, w - 0.12f, 0.08f, d - 0.12f, WoodDark),
            PartBox("leg_fl", -insetX, legH / 2f, insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_fr", insetX, legH / 2f, insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_bl", -insetX, legH / 2f, -insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_br", insetX, legH / 2f, -insetZ, legSize, legH, legSize, WoodDark),
        )
    }

    private fun buildChairParts(w: Float, h: Float, d: Float): List<PartBox> {
        val seatY = h * 0.52f
        val seatThick = 0.05f
        val legSize = 0.04f
        val legH = seatY - seatThick / 2f
        val insetX = w / 2f - legSize * 0.9f
        val insetZ = d / 2f - legSize * 0.9f

        return listOf(
            PartBox("seat", 0f, seatY, 0f, w, seatThick, d, ChairSeat, roughness = 0.65f),
            PartBox("backrest", 0f, seatY + (h - seatY) / 2f, -d / 2f + 0.03f, w, h - seatY, 0.055f, ChairSeat),
            PartBox("leg_fl", -insetX, legH / 2f, insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_fr", insetX, legH / 2f, insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_bl", -insetX, legH / 2f, -insetZ, legSize, legH, legSize, WoodDark),
            PartBox("leg_br", insetX, legH / 2f, -insetZ, legSize, legH, legSize, WoodDark),
        )
    }

    private fun buildTvParts(w: Float, h: Float, d: Float): List<PartBox> {
        val baseH = 0.04f
        val neckH = (h * 0.18f).coerceAtLeast(0.08f)
        val panelH = (h - baseH - neckH * 0.5f).coerceAtLeast(0.32f)
        val panelD = minOf(d, 0.06f).coerceAtLeast(0.04f)
        val baseD = d.coerceAtLeast(0.18f)

        return listOf(
            // Stand base
            PartBox("stand_base", 0f, baseH / 2f, 0f, w * 0.42f, baseH, baseD, TvStand, metallic = 0.55f, roughness = 0.35f),
            // Neck support
            PartBox("stand_neck", 0f, baseH + neckH / 2f, -0.02f, 0.12f, neckH, 0.06f, TvStand, metallic = 0.55f, roughness = 0.35f),
            // Ultra-thin dark screen bezel
            PartBox("screen_panel", 0f, baseH + neckH * 0.5f + panelH / 2f, 0f, w, panelH, panelD, TvPanel, metallic = 0.3f, roughness = 0.18f),
        )
    }

    private fun buildFridgeParts(w: Float, h: Float, d: Float): List<PartBox> {
        val bodyD = d * 0.88f
        val doorD = d * 0.10f
        val lowerH = h * 0.66f
        val upperH = h * 0.31f
        val gap = h * 0.02f

        return listOf(
            // Main body
            PartBox("fridge_body", 0f, h / 2f, -doorD / 2f, w, h, bodyD, FridgeBody, metallic = 0.45f, roughness = 0.28f),
            // Lower refrigerator door
            PartBox("lower_door", 0f, lowerH / 2f, bodyD / 2f, w * 0.98f, lowerH, doorD, FridgeBody, metallic = 0.5f, roughness = 0.25f),
            // Upper freezer door
            PartBox("upper_door", 0f, lowerH + gap + upperH / 2f, bodyD / 2f, w * 0.98f, upperH, doorD, FridgeBody, metallic = 0.5f, roughness = 0.25f),
            // Handles
            PartBox("lower_handle", -w * 0.36f, lowerH * 0.72f, d / 2f + 0.015f, 0.035f, lowerH * 0.35f, 0.035f, FridgeHandle, metallic = 0.8f, roughness = 0.2f),
            PartBox("upper_handle", -w * 0.36f, lowerH + gap + upperH * 0.45f, d / 2f + 0.015f, 0.035f, upperH * 0.55f, 0.035f, FridgeHandle, metallic = 0.8f, roughness = 0.2f),
        )
    }

    private fun buildWardrobeParts(w: Float, h: Float, d: Float): List<PartBox> {
        val plinthH = 0.08f
        val doorH = h - plinthH
        return listOf(
            PartBox("plinth", 0f, plinthH / 2f, 0f, w * 0.96f, plinthH, d * 0.92f, WoodDark),
            PartBox("cabinet", 0f, plinthH + doorH / 2f, -0.02f, w, doorH, d * 0.94f, WardrobeWood),
            PartBox("door_left", -w * 0.245f, plinthH + doorH / 2f, d / 2f - 0.02f, w * 0.47f, doorH * 0.98f, 0.03f, WardrobeWood),
            PartBox("door_right", w * 0.245f, plinthH + doorH / 2f, d / 2f - 0.02f, w * 0.47f, doorH * 0.98f, 0.03f, WardrobeWood),
            PartBox("handle_l", -0.05f, plinthH + doorH * 0.5f, d / 2f + 0.015f, 0.025f, 0.28f, 0.025f, FridgeHandle, metallic = 0.7f, roughness = 0.25f),
            PartBox("handle_r", 0.05f, plinthH + doorH * 0.5f, d / 2f + 0.015f, 0.025f, 0.28f, 0.025f, FridgeHandle, metallic = 0.7f, roughness = 0.25f),
        )
    }

    private fun buildPlantParts(w: Float, h: Float, d: Float): List<PartBox> {
        val potH = h * 0.34f
        val potDiam = minOf(w, d) * 0.72f
        val stemH = h * 0.16f
        val crownH = h * 0.52f
        val crownW = minOf(w, d) * 0.95f
        return listOf(
            PartBox("pot", 0f, potH / 2f, 0f, potDiam, potH, potDiam, PlantPot, isCylinder = true, roughness = 0.8f),
            PartBox("stem", 0f, potH + stemH / 2f, 0f, 0.06f, stemH, 0.06f, WoodDark, isCylinder = true),
            PartBox("foliage_lower", 0f, potH + stemH + crownH * 0.3f, 0f, crownW, crownH * 0.55f, crownW, PlantFoliage, isCylinder = true, roughness = 0.75f),
            PartBox("foliage_top", 0f, potH + stemH + crownH * 0.72f, 0f, crownW * 0.68f, crownH * 0.45f, crownW * 0.68f, PlantFoliage, isCylinder = true, roughness = 0.75f),
        )
    }
}
