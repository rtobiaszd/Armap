package com.example.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.RoomTintBanheiro
import com.example.ui.theme.RoomTintCorredor
import com.example.ui.theme.RoomTintCozinha
import com.example.ui.theme.RoomTintQuarto1
import com.example.ui.theme.RoomTintQuarto2
import com.example.ui.theme.RoomTintSala
import com.example.ui.theme.SignalGood
import com.example.ui.theme.SignalMedium
import com.example.ui.theme.SignalWeak
import kotlinx.serialization.Serializable

@Serializable
data class WifiSamplePoint(
    val x: Float,
    val y: Float,
    val z: Float,
    val rssiDbm: Int,
    val frequencyMhz: Int,
    val linkSpeedMbps: Int,
    val roomName: String,
)

@Serializable
data class DetectedFurniture(
    val id: String,
    val label: String,
    val confidence: Float,
    val x: Float,
    val y: Float,
    val z: Float,
    val widthMeters: Float,
    val depthMeters: Float,
    val heightMeters: Float,
    val roomName: String,
)

@Serializable
data class RoomBox(
    val name: String,
    val originX: Float,
    val originZ: Float,
    val widthMeters: Float,
    val lengthMeters: Float,
    val areaSqMeters: Float,
    val avgRssiDbm: Int,
    val minRssiDbm: Int,
)

@Serializable
data class DoorOpening(
    val x: Float,
    val z: Float,
    val isHorizontalWall: Boolean,
    val connectsRooms: Pair<String, String>,
)

@Serializable
data class HouseReconstruction(
    val rooms: List<RoomBox>,
    val doors: List<DoorOpening>,
    val furniture: List<DetectedFurniture>,
    val wifiSamples: List<WifiSamplePoint>,
    val totalAreaSqMeters: Float,
    val meshPlacementAdvice: String,
)

object RoomCatalog {
    val defaultRooms = listOf(
        "Sala",
        "Cozinha",
        "Quarto 1",
        "Quarto 2",
        "Banheiro",
        "Corredor",
    )

    val furnitureCategories = listOf(
        "chair" to "Cadeira",
        "couch" to "Sofá",
        "bed" to "Cama",
        "dining table" to "Mesa de Jantar",
        "tv" to "TV",
        "refrigerator" to "Geladeira",
        "oven" to "Fogão",
        "sink" to "Pia",
        "toilet" to "Vaso",
        "potted plant" to "Planta",
    )

    fun displayLabel(rawLabel: String): String {
        val key = rawLabel.lowercase().trim()
        return furnitureCategories.firstOrNull { it.first == key }?.second
            ?: rawLabel.replaceFirstChar { it.uppercase() }
    }

    fun roomColor(roomName: String): Color = when (roomName) {
        "Sala" -> RoomTintSala
        "Cozinha" -> RoomTintCozinha
        "Quarto 1" -> RoomTintQuarto1
        "Quarto 2" -> RoomTintQuarto2
        "Banheiro" -> RoomTintBanheiro
        "Corredor" -> RoomTintCorredor
        else -> RoomTintSala
    }

    fun signalColor(rssiDbm: Int): Color = when {
        rssiDbm > -55 -> SignalGood
        rssiDbm >= -70 -> SignalMedium
        else -> SignalWeak
    }

    fun signalQualityLabel(rssiDbm: Int): String = when {
        rssiDbm > -55 -> "FORTE"
        rssiDbm >= -70 -> "MÉDIO"
        else -> "FRACO"
    }

    fun rssiToPercent(rssiDbm: Int): Int {
        // Maps -95 dBm -> 0%, -35 dBm -> 100%
        val clamped = rssiDbm.coerceIn(-95, -35)
        return ((clamped + 95) * 100) / 60
    }
}
