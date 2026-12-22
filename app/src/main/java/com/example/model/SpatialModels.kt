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
    SOFA("Sofá", 2.10f, 0.90f, 0.85f, 1.10f, 3.40f, 0.65f, 1.15f),
    BED("Cama", 1.60f, 2.00f, 0.62f, 0.90f, 2.20f, 0.45f, 1.35f),
    DINING_TABLE("Mesa de Jantar", 1.50f, 0.85f, 0.76f, 0.90f, 2.80f, 0.68f, 0.92f),
    CHAIR("Cadeira", 0.54f, 0.54f, 0.86f, 0.40f, 0.85f, 0.65f, 1.15f),
    TV("TV", 1.25f, 0.22f, 0.74f, 0.65f, 2.10f, 0.42f, 1.25f),
    REFRIGERATOR("Geladeira", 0.76f, 0.72f, 1.82f, 0.55f, 1.10f, 1.40f, 2.15f),
    DESK("Escrivaninha", 1.20f, 0.62f, 0.75f, 0.75f, 2.00f, 0.68f, 0.88f),
    WARDROBE("Guarda-Roupa", 1.60f, 0.58f, 2.10f, 0.80f, 2.80f, 1.60f, 2.50f),
    PLANT("Planta", 0.45f, 0.45f, 1.12f, 0.25f, 0.95f, 0.35f, 2.00f),
    UNKNOWN("Objeto", 0.70f, 0.70f, 0.80f, 0.25f, 2.20f, 0.25f, 2.20f);

    companion object {
        fun fromMediaPipeLabel(rawLabel: String): ObjectCategory = when (rawLabel.lowercase().trim()) {
            "couch", "sofa" -> SOFA
            "bed" -> BED
            "dining table", "table" -> DINING_TABLE
            "chair" -> CHAIR
            "tv", "monitor" -> TV
            "refrigerator", "fridge" -> REFRIGERATOR
            "desk" -> DESK
            "wardrobe", "cabinet" -> WARDROBE
            "potted plant", "plant" -> PLANT
            else -> UNKNOWN
        }

        val selectableCategories: List<ObjectCategory> = listOf(
            SOFA,
            BED,
            DINING_TABLE,
            CHAIR,
            TV,
            REFRIGERATOR,
            DESK,
            WARDROBE,
            PLANT,
        )

        val mediaPipeAllowlist: List<String> = listOf(
            "couch",
            "bed",
            "dining table",
            "chair",
            "tv",
            "refrigerator",
            "potted plant",
        )
    }
}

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
    val avgRssiDbm: Int,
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
    val rooms: List<RoomStructure>,
    val doors: List<DoorWay>,
    val objects: List<ScannedObject3D>,
    val wifiPoints: List<WifiPoint>,
    val totalAreaSqMeters: Float,
)

object SpatialCatalog {
    val defaultRooms = listOf("Sala", "Cozinha", "Quarto", "Banheiro")

    fun roomTint(roomName: String): Color = when (roomName) {
        "Sala" -> RoomTintSala
        "Cozinha" -> RoomTintCozinha
        "Quarto" -> RoomTintQuarto
        "Banheiro" -> RoomTintBanheiro
        else -> RoomTintSala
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
