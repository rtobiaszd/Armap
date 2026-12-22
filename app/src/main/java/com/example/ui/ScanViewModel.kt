package com.example.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.FrameDetection2D
import com.example.ai.Object3DTracker
import com.example.ai.TrackerStatus
import com.example.domain.AutoRoomClassifier
import com.example.domain.LocalRoomBuilder
import com.example.export.ObjMeshExporter
import com.example.model.FullScanProject
import com.example.model.ScannedObject3D
import com.example.model.WifiPoint
import com.example.sensor.WifiMonitor
import com.example.sensor.WifiReading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.sqrt

enum class ScreenRoute {
    Home,
    LiveArScan,
    ProjectViewer,
    SingleObjectInspector,
}

data class ScanUiState(
    val currentRoute: ScreenRoute = ScreenRoute.Home,
    val activeRoom: String = "Sala",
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
    val showHeatmap: Boolean = false,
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

    fun updateTrackerStatus(status: TrackerStatus) {
        _uiState.update { it.copy(trackerStatus = status) }
    }

    fun updateLiveDetections(detections: List<FrameDetection2D>) {
        _uiState.update { it.copy(liveDetections = detections) }
    }

    fun startNewMapping() {
        lastWifiX = null
        lastWifiZ = null
        _uiState.update {
            it.copy(
                currentRoute = ScreenRoute.LiveArScan,
                wifiPoints = emptyList(),
                scannedObjects = emptyList(),
                liveDetections = emptyList(),
                project = null,
                selectedObjectId = null,
                inspectedObjectId = null,
                hiddenObjectIds = emptySet(),
                isDemoMode = false,
                activeRoom = "Sala",
            )
        }
    }

    fun onCameraPoseUpdated(x: Float, y: Float, z: Float): WifiPoint? {
        val currentRoom = AutoRoomClassifier.inferActiveRoomAt(x, z, _uiState.value.scannedObjects)
        _uiState.update { it.copy(cameraX = x, cameraY = y, cameraZ = z, activeRoom = currentRoom) }

        val px = lastWifiX
        val pz = lastWifiZ
        if (px != null && pz != null) {
            val dist = sqrt((x - px) * (x - px) + (z - pz) * (z - pz))
            if (dist < WIFI_STEP_METERS) return null
        }

        val st = _uiState.value
        val pt = WifiPoint(
            x = x,
            y = y,
            z = z,
            rssiDbm = st.wifiReading.rssiDbm,
            band = st.wifiReading.band,
            roomName = currentRoom,
        )
        lastWifiX = x
        lastWifiZ = z
        _uiState.update { it.copy(wifiPoints = it.wifiPoints + pt, isDemoMode = false) }
        return pt
    }

    fun registerDetectedObject3D(candidate: ScannedObject3D) {
        _uiState.update { st ->
            val merged = Object3DTracker.mergeWithSpatialNms(st.scannedObjects, candidate)
            val reclassified = AutoRoomClassifier.autoAssignRooms(merged)
            val activeRoom = AutoRoomClassifier.inferActiveRoomAt(st.cameraX, st.cameraZ, reclassified)
            st.copy(
                scannedObjects = reclassified,
                activeRoom = activeRoom,
            )
        }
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
            )
        }
    }

    fun finishMappingAndOpenViewer() {
        val st = _uiState.value
        if (st.wifiPoints.isEmpty() && st.scannedObjects.isEmpty()) {
            loadDemoHouseAndOpenViewer()
            return
        }
        val autoObjects = AutoRoomClassifier.autoAssignRooms(st.scannedObjects)
        val autoWifi = st.wifiPoints.map { pt ->
            pt.copy(roomName = AutoRoomClassifier.inferActiveRoomAt(pt.x, pt.z, autoObjects))
        }
        val built = LocalRoomBuilder.buildProject(autoWifi, autoObjects)
        _uiState.update { current ->
            current.copy(
                scannedObjects = autoObjects,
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
                ScreenRoute.ProjectViewer -> st.copy(currentRoute = ScreenRoute.Home)
                ScreenRoute.LiveArScan -> st.copy(currentRoute = ScreenRoute.Home)
                ScreenRoute.Home -> st
            }
        }
    }

    fun exportObjectObj(context: Context, obj: ScannedObject3D) {
        val result = ObjMeshExporter.exportAndShareObject(context, obj)
        _uiState.update {
            it.copy(
                toastMessage = result.fold(
                    onSuccess = { f -> "Exportado: ${f.name}" },
                    onFailure = { e -> "Erro: ${e.localizedMessage}" },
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
                    onSuccess = { f -> "Exportado: ${f.name}" },
                    onFailure = { e -> "Erro: ${e.localizedMessage}" },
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
