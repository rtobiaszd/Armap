package com.example.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.RoomTintBanheiro
import com.example.ui.theme.RoomTintCozinha
import com.example.ui.theme.RoomTintQuarto
import com.example.ui.theme.RoomTintSala
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalMedium
import com.example.ui.theme.SignalWeak
import kotlinx.serialization.Serializable

@Serializable
enum class SurfaceKind {
    FLOOR,
    WALL,
    TABLE_TOP,
    OBJECT,
}

@Serializable
enum class TerrainType(val labelPt: String) {
    UNKNOWN("Analisando terreno..."),
    INDOOR_ROOM("Ambiente Interno"),
    CORRIDOR("Corredor"),
    GARAGE("Garagem"),
    STAIRWELL("Área com Escada"),
    OUTDOOR_TERRAIN("Externo / Terreno"),
    BUILDING_FACADE("Fachada / Prédio"),
    ROOF_TERRACE("Telhado / Terraço"),
}

@Serializable
data class Point2D(
    val x: Float,
    val z: Float,
)

@Serializable
data class Point3D(
    val x: Float,
    val y: Float,
    val z: Float,
    val colorHex: String? = null,
    val confidence: Float = 1.0f,
    val sampleCount: Int = 1,
)

@Serializable
data class DenseMeshData(
    val positions: List<Float> = emptyList(),   // flat [x, y, z, ...]
    val normals: List<Float> = emptyList(),     // flat [nx, ny, nz, ...]
    val uvs: List<Float> = emptyList(),         // flat [u, v, ...]
    val colors: List<Float> = emptyList(),      // flat [r, g, b, ...] in 0..1
    val indices: List<Int> = emptyList(),       // triangle index triples
    val texturePath: String? = null,
)

@Serializable
enum class ObjectCategory(
    val displayNamePt: String,
    val defaultWidth: Float,
    val defaultDepth: Float,
    val defaultHeight: Float,
    val minWidth: Float,
    val maxWidth: Float,
    val minHeight: Float,
    val maxHeight: Float,
) {
    SOFA("Sofá", 2.10f, 0.90f, 0.85f, 0.95f, 3.60f, 0.55f, 1.25f),
    BED("Cama", 1.60f, 2.00f, 0.62f, 0.80f, 2.40f, 0.40f, 1.40f),
    DINING_TABLE("Mesa", 1.50f, 0.85f, 0.76f, 0.60f, 3.20f, 0.40f, 1.10f),
    CHAIR("Cadeira", 0.54f, 0.54f, 0.86f, 0.35f, 0.95f, 0.55f, 1.25f),
    TV("TV", 1.25f, 0.22f, 0.74f, 0.50f, 2.40f, 0.35f, 1.40f),
    REFRIGERATOR("Geladeira", 0.76f, 0.72f, 1.82f, 0.50f, 1.20f, 1.30f, 2.20f),
    DESK("Escrivaninha", 1.20f, 0.62f, 0.75f, 0.65f, 2.20f, 0.60f, 1.05f),
    WARDROBE("Guarda-Roupa", 1.60f, 0.58f, 2.10f, 0.65f, 3.00f, 1.40f, 2.60f),
    PLANT("Planta", 0.45f, 0.45f, 1.12f, 0.20f, 1.10f, 0.30f, 2.20f),
    BICYCLE("Bicicleta", 1.70f, 0.58f, 1.05f, 1.10f, 2.10f, 0.70f, 1.35f),
    COUNTER("Bancada / Superfície", 1.10f, 0.65f, 0.88f, 0.35f, 3.50f, 0.30f, 1.50f),
    DOOR("Porta", 0.85f, 0.12f, 2.10f, 0.60f, 1.40f, 1.75f, 2.40f),
    WINDOW("Janela", 1.20f, 0.14f, 1.10f, 0.55f, 2.80f, 0.55f, 1.85f),
    LOW_WALL("Mureta", 1.80f, 0.22f, 1.05f, 0.60f, 5.00f, 0.55f, 1.45f),
    STAIRS("Escada / Degraus", 1.15f, 2.10f, 1.20f, 0.60f, 3.60f, 0.20f, 3.40f),
    ROOF("Telhado", 3.40f, 2.60f, 0.85f, 1.20f, 9.00f, 0.35f, 2.40f),
    FACADE("Prédio", 4.50f, 0.55f, 5.40f, 2.00f, 14.00f, 2.60f, 14.00f),
    CORNER("Quina", 0.24f, 0.24f, 2.50f, 0.14f, 0.45f, 1.10f, 3.20f),
    UNKNOWN("Estrutura", 0.65f, 0.65f, 0.75f, 0.20f, 3.00f, 0.20f, 2.50f);

    companion object {
        fun fromMediaPipeLabel(rawLabel: String): ObjectCategory = when (rawLabel.lowercase().trim()) {
            "couch", "sofa", "bench" -> SOFA
            "bed" -> BED
            "dining table", "table" -> DINING_TABLE
            "chair" -> CHAIR
            "tv", "monitor", "laptop" -> TV
            "refrigerator", "fridge" -> REFRIGERATOR
            "desk" -> DESK
            "wardrobe", "cabinet" -> WARDROBE
            "sink", "oven", "microwave", "toilet" -> COUNTER
            "potted plant", "plant" -> PLANT
            "bicycle" -> BICYCLE
            "door" -> DOOR
            "window" -> WINDOW
            else -> UNKNOWN
        }

        val mediaPipeAllowlist: List<String> = listOf(
            "bicycle",
            "couch",
            "bench",
            "bed",
            "dining table",
            "chair",
            "tv",
            "laptop",
            "refrigerator",
            "oven",
            "microwave",
            "sink",
            "toilet",
            "potted plant",
        )
    }
}

@Serializable
data class CapturedPlaneSegment(
    val id: String,
    val kind: SurfaceKind,
    val centerX: Float,
    val centerY: Float,
    val centerZ: Float,
    val normalX: Float,
    val normalY: Float,
    val normalZ: Float,
    val widthMeters: Float,
    val heightMeters: Float,
    val rotationYDegrees: Float,
    val polygonXZ: List<Point2D> = emptyList(),
    val dominantColorHex: String? = null,
    val roughness: Float = 0.72f,
    val texturePath: String? = null,
    val lightIntensity: Float = 1.0f,
    val roomName: String = "Ambiente 1",
    val wallSide: String? = null,
    val observationCount: Int = 1,
    val confidence: Float = 0.50f,
    val structureTag: String? = null, // "PAREDE", "MURETA", "PISO", "TERRENO", "TELHADO", "FACHADA"
)

@Serializable
data class ScannedObject3D(
    val id: String,
    val category: ObjectCategory,
    val displayName: String,
    val confidence: Float,
    val x: Float,
    val y: Float,
    val z: Float,
    val rotationYDegrees: Float = 0f,
    val widthMeters: Float,
    val depthMeters: Float,
    val heightMeters: Float,
    val roomName: String,
    val detectionCount: Int = 1,
    val dominantColorHex: String? = null,
    val secondaryColorHex: String? = null,
    val roughness: Float = 0.65f,
    val texturePath: String? = null,
    val captureSource: String = "ARCORE",
)

@Serializable
data class WifiPoint(
    val x: Float,
    val y: Float,
    val z: Float,
    val rssiDbm: Int,
    val band: String,
    val roomName: String,
)

@Serializable
data class RoomStructure(
    val name: String,
    val originX: Float,
    val originZ: Float,
    val widthMeters: Float,
    val lengthMeters: Float,
    val areaSqMeters: Float,
    val avgRssiDbm: Int? = null,
    val ceilingHeightMeters: Float = 2.60f,
    val floorY: Float = 0f,
    val floorColorHex: String? = null,
    val wallColorHex: String? = null,
    val floorTexturePath: String? = null,
    val wallTexturePath: String? = null,
    val polygonXZ: List<Point2D> = emptyList(),
)

@Serializable
data class DoorWay(
    val x: Float,
    val z: Float,
    val isHorizontal: Boolean,
    val betweenRooms: Pair<String, String>,
)

@Serializable
data class FullScanProject(
    val id: String,
    val name: String,
    val createdAtMillis: Long,
    val rooms: List<RoomStructure>,
    val walls: List<CapturedPlaneSegment> = emptyList(),
    val floorPlanes: List<CapturedPlaneSegment> = emptyList(),
    val doors: List<DoorWay>,
    val objects: List<ScannedObject3D>,
    val wifiPoints: List<WifiPoint>,
    val pointCloudSample: List<Point3D> = emptyList(),
    val denseMesh: DenseMeshData? = null,
    val totalAreaSqMeters: Float,
    val ambientIntensity: Float = 1.0f,
    val ambientColorHex: String? = null,
    val usedDepthApi: Boolean = false,
    val usedMediaPipe: Boolean = false,
    val usedWifi: Boolean = false,
    val terrainType: TerrainType = TerrainType.UNKNOWN,
    val refinementScore: Float = 0f,
)

object SpatialCatalog {

    fun parseColorHex(hex: String?, fallback: Color): Color {
        if (hex.isNullOrBlank()) return fallback
        return runCatching {
            Color(android.graphics.Color.parseColor(hex))
        }.getOrDefault(fallback)
    }

    fun toColorHex(r: Int, g: Int, b: Int): String =
        String.format("#%02X%02X%02X", r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))

    fun roomTint(room: RoomStructure): Color {
        val captured = room.floorColorHex
        if (!captured.isNullOrBlank()) {
            return parseColorHex(captured, RoomTintSala).copy(alpha = 0.22f)
        }
        return when {
            room.name.startsWith("Sala") -> RoomTintSala
            room.name.startsWith("Cozinha") -> RoomTintCozinha
            room.name.startsWith("Quarto") -> RoomTintQuarto
            room.name.startsWith("Banheiro") -> RoomTintBanheiro
            else -> RoomTintSala
        }
    }

    fun signalColor(rssiDbm: Int): Color = when {
        rssiDbm > -55 -> SignalGood
        rssiDbm >= -70 -> SignalMedium
        else -> SignalWeak
    }

    fun signalQuality(rssiDbm: Int): String = when {
        rssiDbm > -55 -> "FORTE"
        rssiDbm >= -70 -> "MÉDIO"
        else -> "FRACO"
    }

    fun rssiToPercent(rssiDbm: Int): Int {
        val clamped = rssiDbm.coerceIn(-95, -35)
        return ((clamped + 95) * 100) / 60
    }
}
