package com.example.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.DetectorStatus
import com.example.ai.LiveDetection
import com.example.domain.LocalSpatialReconstructor
import com.example.model.DetectedFurniture
import com.example.model.HouseReconstruction
import com.example.model.RoomCatalog
import com.example.model.WifiSamplePoint
import com.example.sensor.WifiTelemetry
import com.example.sensor.WifiTelemetryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.sqrt

enum class AppScreen {
    Scanner,
    Viewer,
}

data class MainUiState(
    val currentScreen: AppScreen = AppScreen.Scanner,
    val selectedRoom: String = RoomCatalog.defaultRooms.first(),
    val wifiTelemetry: WifiTelemetry = WifiTelemetry(),
    val cameraX: Float = 0f,
    val cameraY: Float = 1.2f,
    val cameraZ: Float = 0f,
    val wifiSamples: List<WifiSamplePoint> = emptyList(),
    val furnitureItems: List<DetectedFurniture> = emptyList(),
    val liveDetections: List<LiveDetection> = emptyList(),
    val detectorStatus: DetectorStatus = DetectorStatus.Idle,
    val arAvailable: Boolean = true,
    val isSimulationMode: Boolean = false,
    val showHeatmap: Boolean = true,
    val reconstruction: HouseReconstruction? = null,
    val wallDropWarning: String? = null,
    val snackMessage: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val wifiManager = WifiTelemetryManager(application.applicationContext)
    private val jsonFormatter = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var lastSampledX: Float? = null
    private var lastSampledZ: Float? = null

    init {
        viewModelScope.launch {
            wifiManager.telemetry.collect { telemetry ->
                _uiState.update { it.copy(wifiTelemetry = telemetry) }
            }
        }
    }

    fun startTelemetry() {
        wifiManager.start()
    }

    fun stopTelemetry() {
        wifiManager.stop()
    }

    fun setArAvailability(available: Boolean) {
        _uiState.update { it.copy(arAvailable = available) }
    }

    fun selectRoom(roomName: String) {
        _uiState.update { it.copy(selectedRoom = roomName, wallDropWarning = null) }
    }

    fun updateDetectorStatus(status: DetectorStatus) {
        _uiState.update { it.copy(detectorStatus = status) }
    }

    fun updateLiveDetections(detections: List<LiveDetection>) {
        _uiState.update { it.copy(liveDetections = detections) }
    }

    fun onCameraPoseUpdated(x: Float, y: Float, z: Float): WifiSamplePoint? {
        _uiState.update { it.copy(cameraX = x, cameraY = y, cameraZ = z) }

        val prevX = lastSampledX
        val prevZ = lastSampledZ
        if (prevX != null && prevZ != null) {
            val dx = x - prevX
            val dz = z - prevZ
            val dist = sqrt(dx * dx + dz * dz)
            if (dist < SAMPLE_STEP_METERS) return null
        }

        return recordWifiSampleAt(x, y, z)
    }

    fun recordManualSample(): WifiSamplePoint {
        val state = _uiState.value
        val nextOffset = state.wifiSamples.size * 0.45f
        val x = if (state.arAvailable) state.cameraX else nextOffset % 3.6f
        val y = if (state.arAvailable) state.cameraY else 1.2f
        val z = if (state.arAvailable) state.cameraZ else (nextOffset / 3.6f).toInt() * 0.9f
        _uiState.update { it.copy(cameraX = x, cameraY = y, cameraZ = z) }
        return recordWifiSampleAt(x, y, z)
    }

    private fun recordWifiSampleAt(x: Float, y: Float, z: Float): WifiSamplePoint {
        val state = _uiState.value
        val telemetry = state.wifiTelemetry
        val previousSample = state.wifiSamples.lastOrNull()
        val sample = WifiSamplePoint(
            x = x,
            y = y,
            z = z,
            rssiDbm = telemetry.rssiDbm,
            frequencyMhz = telemetry.frequencyMhz,
            linkSpeedMbps = telemetry.linkSpeedMbps,
            roomName = state.selectedRoom,
        )

        val dropWarning = if (
            previousSample != null &&
            wifiManager.isSignificantDrop(previousSample.rssiDbm, sample.rssiDbm)
        ) {
            val delta = previousSample.rssiDbm - sample.rssiDbm
            "Queda abrupta (-${delta} dBm) detectada — possível parede de alvenaria."
        } else {
            null
        }

        lastSampledX = x
        lastSampledZ = z

        _uiState.update { current ->
            current.copy(
                wifiSamples = current.wifiSamples + sample,
                wallDropWarning = dropWarning ?: current.wallDropWarning,
                isSimulationMode = false,
            )
        }
        return sample
    }

    fun pinFurniture(label: String, confidence: Float, worldCoords: FloatArray? = null) {
        val state = _uiState.value
        val (w, d, h) = LocalSpatialReconstructor.defaultDimensionsFor(label)
        val x = worldCoords?.getOrNull(0) ?: state.cameraX
        val y = worldCoords?.getOrNull(1) ?: 0f
        val z = worldCoords?.getOrNull(2) ?: state.cameraZ

        val newItem = DetectedFurniture(
            id = UUID.randomUUID().toString(),
            label = label.lowercase().trim(),
            confidence = confidence.coerceIn(0f, 1f),
            x = x,
            y = y,
            z = z,
            widthMeters = w,
            depthMeters = d,
            heightMeters = h,
            roomName = state.selectedRoom,
        )

        _uiState.update { current ->
            current.copy(
                furnitureItems = current.furnitureItems + newItem,
                snackMessage = "${RoomCatalog.displayLabel(label)} fixado em ${current.selectedRoom}.",
            )
        }
    }

    fun loadOfflineSimulationAndOpenViewer() {
        val (samples, furniture) = LocalSpatialReconstructor.buildSimulatedApartment()
        val reconstruction = LocalSpatialReconstructor.reconstruct(samples, furniture)
        lastSampledX = samples.lastOrNull()?.x
        lastSampledZ = samples.lastOrNull()?.z

        _uiState.update { current ->
            current.copy(
                wifiSamples = samples,
                furnitureItems = furniture,
                reconstruction = reconstruction,
                isSimulationMode = true,
                currentScreen = AppScreen.Viewer,
                wallDropWarning = null,
                snackMessage = "Simulação offline carregada (${reconstruction.rooms.size} cômodos, ${reconstruction.totalAreaSqMeters} m²).",
            )
        }
    }

    fun generateReconstructionAndOpenViewer() {
        val state = _uiState.value
        if (state.wifiSamples.isEmpty()) {
            loadOfflineSimulationAndOpenViewer()
            return
        }
        val reconstruction = LocalSpatialReconstructor.reconstruct(
            samples = state.wifiSamples,
            furniture = state.furnitureItems,
        )
        _uiState.update { current ->
            current.copy(
                reconstruction = reconstruction,
                currentScreen = AppScreen.Viewer,
            )
        }
    }

    fun navigateBackToScanner() {
        _uiState.update { it.copy(currentScreen = AppScreen.Scanner) }
    }

    fun toggleHeatmap(enabled: Boolean) {
        _uiState.update { it.copy(showHeatmap = enabled) }
    }

    fun clearScan() {
        lastSampledX = null
        lastSampledZ = null
        _uiState.update { current ->
            current.copy(
                wifiSamples = emptyList(),
                furnitureItems = emptyList(),
                reconstruction = null,
                isSimulationMode = false,
                wallDropWarning = null,
                snackMessage = "Varredura limpa. Pronto para novo escaneamento.",
            )
        }
    }

    fun clearSnackMessage() {
        _uiState.update { it.copy(snackMessage = null) }
    }

    fun exportAndShareJson(context: Context, onComplete: (Boolean, String) -> Unit) {
        val reconstruction = _uiState.value.reconstruction ?: run {
            onComplete(false, "Nenhuma reconstrução disponível.")
            return
        }

        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val exportsDir = File(context.filesDir, "exports").apply { mkdirs() }
                    val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    val outputFile = File(exportsDir, "roomscan_$timestamp.json")
                    val payload = jsonFormatter.encodeToString(reconstruction)
                    outputFile.writeText(payload)
                    outputFile
                }
            }

            result.onSuccess { file ->
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file,
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "RoomScan Offline 3D - Planta & Wi-Fi JSON")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Compartilhar reconstrução RoomScan JSON").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(chooser) }
                onComplete(true, "Salvo em ${file.name}")
            }.onFailure { err ->
                onComplete(false, err.localizedMessage ?: "Erro ao exportar JSON")
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        wifiManager.release()
    }

    companion object {
        const val SAMPLE_STEP_METERS = 0.8f
    }
}
