package com.example.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.FrameDetection2D
import com.example.ai.Object3DTracker
import com.example.ai.TrackerStatus
import com.example.domain.LocalRoomBuilder
import com.example.export.ObjMeshExporter
import com.example.model.FullScanProject
import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.WifiPoint
import com.example.sensor.WifiMonitor
import com.example.sensor.WifiReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.sqrt

enum class ScreenRoute {
    LiveArScan,
    ProjectViewer,
    SingleObjectInspector,
}

data class ScanUiState(
    val currentRoute: ScreenRoute = ScreenRoute.LiveArScan,
    val activeRoom: String = SpatialCatalog.defaultRooms.first(),
    val wifiReading: WifiReading = WifiReading(),
    val cameraX: Float = 0f,
    val cameraY: Float = 1.2f,
    val cameraZ: Float = 0f,
    val wifiPoints: List<WifiPoint> = emptyList(),
    val scannedObjects: List<ScannedObject3D> = emptyList(),
    val liveDetections: List<FrameDetection2D> = emptyList(),
    val trackerStatus: TrackerStatus = TrackerStatus.Idle,
    val arAvailable: Boolean = false,
    val isDemoMode: Boolean = false,
    val showHeatmap: Boolean = true,
    val project: FullScanProject? = null,
    val selectedObjectId: String? = null,
    val inspectedObjectId: String? = null,
    val hiddenObjectIds: Set<String> = emptySet(),
    val viewerTab: Int = 0,
    val toastMessage: String? = null,
)

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    private val wifiMonitor = WifiMonitor(application.applicationContext)

    private val _uiState = MutableStateFlow(ScanUiState())
    val uiState: StateFlow<ScanUiState> = _uiState.asStateFlow()

    private var lastWifiX: Float? = null
    private var lastWifiZ: Float? = null

    init {
        viewModelScope.launch {
            wifiMonitor.reading.collect { reading ->
                _uiState.update { it.copy(wifiReading = reading) }
            }
        }
    }

    fun startWifiMonitoring() = wifiMonitor.start()
    fun stopWifiMonitoring() = wifiMonitor.stop()

    fun setArAvailable(available: Boolean) {
        _uiState.update { it.copy(arAvailable = available) }
    }

    fun selectRoom(roomName: String) {
        _uiState.update { it.copy(activeRoom = roomName) }
    }

    fun updateTrackerStatus(status: TrackerStatus) {
        _uiState.update { it.copy(trackerStatus = status) }
    }

    fun updateLiveDetections(detections: List<FrameDetection2D>) {
        _uiState.update { it.copy(liveDetections = detections) }
    }

    fun onCameraPoseUpdated(x: Float, y: Float, z: Float): WifiPoint? {
        _uiState.update { it.copy(cameraX = x, cameraY = y, cameraZ = z) }
        val px = lastWifiX
        val pz = lastWifiZ
        if (px != null && pz != null) {
            val dist = sqrt((x - px) * (x - px) + (z - pz) * (z - pz))
            if (dist < WIFI_STEP_METERS) return null
        }
        return recordWifiPoint(x, y, z)
    }

    fun captureManualWifiPoint(): WifiPoint {
        val st = _uiState.value
        val idx = st.wifiPoints.size
        val x = if (st.arAvailable) st.cameraX else (idx % 4) * 0.9f
        val y = if (st.arAvailable) st.cameraY else 1.2f
        val z = if (st.arAvailable) st.cameraZ else (idx / 4) * 1.1f
        _uiState.update { it.copy(cameraX = x, cameraY = y, cameraZ = z) }
        return recordWifiPoint(x, y, z)
    }

    private fun recordWifiPoint(x: Float, y: Float, z: Float): WifiPoint {
        val st = _uiState.value
        val pt = WifiPoint(
            x = x,
            y = y,
            z = z,
            rssiDbm = st.wifiReading.rssiDbm,
            band = st.wifiReading.band,
            roomName = st.activeRoom,
        )
        lastWifiX = x
        lastWifiZ = z
        _uiState.update { it.copy(wifiPoints = it.wifiPoints + pt, isDemoMode = false) }
        return pt
    }

    fun registerDetectedObject3D(candidate: ScannedObject3D) {
        _uiState.update { st ->
            val merged = Object3DTracker.mergeWithSpatialNms(st.scannedObjects, candidate)
            val addedNew = merged.size > st.scannedObjects.size
            st.copy(
                scannedObjects = merged,
                toastMessage = if (addedNew) {
                    "${candidate.displayName} mapeado em ${candidate.roomName}."
                } else {
                    null
                },
            )
        }
    }

    fun addManualObject(category: ObjectCategory) {
        val st = _uiState.value
        val idx = st.scannedObjects.size
        val obj = ScannedObject3D(
            id = UUID.randomUUID().toString(),
            category = category,
            displayName = category.displayNamePt,
            confidence = 1.0f,
            x = if (st.arAvailable) st.cameraX else (idx % 3) * 1.3f,
            y = 0f,
            z = if (st.arAvailable) st.cameraZ else (idx / 3) * 1.4f,
            rotationYDegrees = 0f,
            widthMeters = category.defaultWidth,
            depthMeters = category.defaultDepth,
            heightMeters = category.defaultHeight,
            roomName = st.activeRoom,
            detectionCount = 1,
        )
        registerDetectedObject3D(obj)
    }

    fun loadDemoHouseAndOpenViewer() {
        val demo = LocalRoomBuilder.buildDemoHouseProject()
        _uiState.update { st ->
            st.copy(
                wifiPoints = demo.wifiPoints,
                scannedObjects = demo.objects,
                project = demo,
                isDemoMode = true,
                selectedObjectId = null,
                hiddenObjectIds = emptySet(),
                viewerTab = 0,
                currentRoute = ScreenRoute.ProjectViewer,
                toastMessage = "Casa Demo carregada: ${demo.rooms.size} cômodos e ${demo.objects.size} objetos 3D.",
            )
        }
    }

    fun finishMappingAndOpenViewer() {
        val st = _uiState.value
        if (st.wifiPoints.isEmpty() && st.scannedObjects.isEmpty()) {
            loadDemoHouseAndOpenViewer()
            return
        }
        val built = LocalRoomBuilder.buildProject(st.wifiPoints, st.scannedObjects)
        _uiState.update { current ->
            current.copy(
                project = built,
                selectedObjectId = null,
                viewerTab = 0,
                currentRoute = ScreenRoute.ProjectViewer,
            )
        }
    }

    fun setViewerTab(tab: Int) {
        _uiState.update { it.copy(viewerTab = tab) }
    }

    fun toggleHeatmap(enabled: Boolean) {
        _uiState.update { it.copy(showHeatmap = enabled) }
    }

    fun selectObjectIn3D(objectId: String?) {
        _uiState.update { it.copy(selectedObjectId = objectId) }
    }

    fun toggleObjectVisibility(objectId: String) {
        _uiState.update { st ->
            val updated = if (objectId in st.hiddenObjectIds) {
                st.hiddenObjectIds - objectId
            } else {
                st.hiddenObjectIds + objectId
            }
            st.copy(hiddenObjectIds = updated)
        }
    }

    fun openObjectInspector(objectId: String) {
        _uiState.update {
            it.copy(
                inspectedObjectId = objectId,
                selectedObjectId = objectId,
                currentRoute = ScreenRoute.SingleObjectInspector,
            )
        }
    }

    fun navigateBack() {
        _uiState.update { st ->
            when (st.currentRoute) {
                ScreenRoute.SingleObjectInspector -> st.copy(currentRoute = ScreenRoute.ProjectViewer)
                ScreenRoute.ProjectViewer -> st.copy(currentRoute = ScreenRoute.LiveArScan)
                ScreenRoute.LiveArScan -> st
            }
        }
    }

    fun clearScan() {
        lastWifiX = null
        lastWifiZ = null
        _uiState.update {
            it.copy(
                wifiPoints = emptyList(),
                scannedObjects = emptyList(),
                project = null,
                selectedObjectId = null,
                inspectedObjectId = null,
                hiddenObjectIds = emptySet(),
                isDemoMode = false,
                toastMessage = "Escaneamento limpo.",
            )
        }
    }

    fun exportObjectObj(context: Context, obj: ScannedObject3D) {
        val result = ObjMeshExporter.exportAndShareObject(context, obj)
        _uiState.update {
            it.copy(
                toastMessage = result.fold(
                    onSuccess = { f -> "Modelo .OBJ salvo: ${f.name}" },
                    onFailure = { e -> "Erro ao exportar .OBJ: ${e.localizedMessage}" },
                )
            )
        }
    }

    fun exportFullHouseObj(context: Context) {
        val proj = _uiState.value.project ?: return
        val result = ObjMeshExporter.exportAndShareFullProject(context, proj)
        _uiState.update {
            it.copy(
                toastMessage = result.fold(
                    onSuccess = { f -> "Casa completa .OBJ salva: ${f.name}" },
                    onFailure = { e -> "Erro ao exportar casa .OBJ: ${e.localizedMessage}" },
                )
            )
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        wifiMonitor.release()
    }

    companion object {
        const val WIFI_STEP_METERS = 0.8f
    }
}
