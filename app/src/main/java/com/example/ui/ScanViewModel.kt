package com.example.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.FrameDetection2D
import com.example.ai.LiveSceneSuggestion
import com.example.ai.Object3DTracker
import com.example.ai.RealFrameSnapshot
import com.example.ai.TrackerStatus
import com.example.data.ScanRepository
import com.example.domain.AutoRoomClassifier
import com.example.domain.LocalRoomBuilder
import com.example.export.ObjMeshExporter
import com.example.model.CapturedPlaneSegment
import com.example.model.FullScanProject
import com.example.model.Point3D
import com.example.model.ScannedObject3D
import com.example.model.TerrainType
import com.example.model.WifiPoint
import com.example.sensor.WifiMonitor
import com.example.sensor.WifiReading
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.sqrt

enum class ScreenRoute {
    Home,
    LiveArScan,
    ProjectViewer,
    SingleObjectInspector,
}

data class ScanUiState(
    val currentRoute: ScreenRoute = ScreenRoute.Home,
    val activeScanId: String = UUID.randomUUID().toString(),
    val activeRoom: String = "Ambiente 1",
    val wifiReading: WifiReading = WifiReading(),
    val cameraX: Float = 0f,
    val cameraY: Float = 1.2f,
    val cameraZ: Float = 0f,
    val trajectory: List<Point3D> = emptyList(),
    val wifiPoints: List<WifiPoint> = emptyList(),
    val floorPlanes: List<CapturedPlaneSegment> = emptyList(),
    val wallPlanes: List<CapturedPlaneSegment> = emptyList(),
    val pointCloudSamples: List<Point3D> = emptyList(),
    val scannedObjects: List<ScannedObject3D> = emptyList(),
    val liveDetections: List<FrameDetection2D> = emptyList(),
    val liveSuggestions: List<LiveSceneSuggestion> = emptyList(),
    val trackerStatus: TrackerStatus = TrackerStatus.Idle,
    val arAvailable: Boolean = false,
    val usedDepthApi: Boolean = false,
    val ambientIntensity: Float = 1.0f,
    val ambientColorHex: String? = null,
    val floorY: Float = 0f,
    val terrainType: TerrainType = TerrainType.UNKNOWN,
    val refinementPercent: Int = 0,
    val meshCellCount: Int = 0,
    val showHeatmap: Boolean = false,
    val project: FullScanProject? = null,
    val savedProjects: List<FullScanProject> = emptyList(),
    val selectedObjectId: String? = null,
    val inspectedObjectId: String? = null,
    val hiddenObjectIds: Set<String> = emptySet(),
    val viewerTab: Int = 0,
    val toastMessage: String? = null,
)

class ScanViewModel(application: Application) : AndroidViewModel(application) {

    private val wifiMonitor = WifiMonitor(application.applicationContext)
    private val repository = ScanRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(ScanUiState())
    val uiState: StateFlow<ScanUiState> = _uiState.asStateFlow()

    private var lastWifiX: Float? = null
    private var lastWifiZ: Float? = null
    private var lastTrajX: Float? = null
    private var lastTrajZ: Float? = null

    private val seenFloorIds = LinkedHashMap<String, CapturedPlaneSegment>()
    private val seenWallIds = LinkedHashMap<String, CapturedPlaneSegment>()

    init {
        viewModelScope.launch {
            wifiMonitor.reading.collect { reading ->
                _uiState.update { it.copy(wifiReading = reading) }
            }
        }
        refreshSavedProjects()
    }

    fun startWifiMonitoring() = wifiMonitor.start()
    fun stopWifiMonitoring() = wifiMonitor.stop()

    fun activeTexturesDir(): File = repository.texturesDir(_uiState.value.activeScanId)

    fun refreshSavedProjects() {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { repository.loadAllProjects() }
            _uiState.update { it.copy(savedProjects = loaded) }
        }
    }

    fun setArAvailable(available: Boolean) {
        _uiState.update { it.copy(arAvailable = available) }
    }

    fun updateTrackerStatus(status: TrackerStatus) {
        _uiState.update { it.copy(trackerStatus = status) }
    }

    fun updateLiveDetections(detections: List<FrameDetection2D>) {
        _uiState.update { it.copy(liveDetections = detections) }
    }

    fun updateLiveSuggestions(suggestions: List<LiveSceneSuggestion>) {
        _uiState.update { it.copy(liveSuggestions = suggestions) }
    }

    fun updateTerrainAndMeshStats(terrain: TerrainType, refinementPercent: Int, totalCells: Int) {
        _uiState.update {
            it.copy(
                terrainType = terrain,
                refinementPercent = refinementPercent,
                meshCellCount = totalCells,
            )
        }
    }

    /**
     * Authoritatively mirrors ArchitecturalMeshEngine's fused & ghost-pruned state so
     * reprocessing cleans and sharpens walls/corners/floors instead of piling up duplicate segments.
     */
    fun applyAuthoritativeArchMesh(
        floors: List<CapturedPlaneSegment>,
        walls: List<CapturedPlaneSegment>,
        structures: List<ScannedObject3D>,
        pointCloud: List<Point3D>,
        ambientIntensity: Float,
    ) {
        seenFloorIds.clear()
        floors.forEach { seenFloorIds[it.id] = it }

        seenWallIds.clear()
        walls.forEach { seenWallIds[it.id] = it }

        _uiState.update { st ->
            // Preserve user-tapped/manually committed objects while authoritatively syncing MALHA_3D_REFINADA structures
            val manualObjs = st.scannedObjects.filter { it.captureSource != "MALHA_3D_REFINADA" }
            val mergedObjs = (manualObjs + structures)
            val reclassified = AutoRoomClassifier.autoAssignRooms(mergedObjs)
            val activeRoom = AutoRoomClassifier.inferActiveRoomAt(st.cameraX, st.cameraZ, reclassified)

            val mergedCloud = if (pointCloud.isNotEmpty()) {
                val combined = st.pointCloudSamples + pointCloud
                if (combined.size > 480) combined.takeLast(480) else combined
            } else st.pointCloudSamples

            st.copy(
                floorPlanes = seenFloorIds.values.toList(),
                wallPlanes = seenWallIds.values.toList(),
                scannedObjects = reclassified,
                pointCloudSamples = mergedCloud,
                activeRoom = activeRoom,
                ambientIntensity = ambientIntensity,
            )
        }
    }

    fun syncArchitecturalStructures(structures: List<ScannedObject3D>) {
        if (structures.isEmpty()) return
        _uiState.update { st ->
            var objs = st.scannedObjects
            structures.forEach { candidate ->
                val idx = objs.indexOfFirst { it.id == candidate.id }
                objs = if (idx >= 0) {
                    objs.toMutableList().apply { set(idx, candidate) }
                } else {
                    Object3DTracker.mergeWithSpatialNms(objs, candidate, radiusMeters = 0.72f)
                }
            }
            st.copy(scannedObjects = objs)
        }
    }

    fun capturedWallSides(): Set<String> =
        seenWallIds.values.mapNotNull { it.wallSide }.toSet()

    fun startNewMapping() {
        lastWifiX = null
        lastWifiZ = null
        lastTrajX = null
        lastTrajZ = null
        seenFloorIds.clear()
        seenWallIds.clear()

        val newId = UUID.randomUUID().toString()
        _uiState.update {
            it.copy(
                currentRoute = ScreenRoute.LiveArScan,
                activeScanId = newId,
                activeRoom = "Ambiente 1",
                trajectory = emptyList(),
                wifiPoints = emptyList(),
                floorPlanes = emptyList(),
                wallPlanes = emptyList(),
                pointCloudSamples = emptyList(),
                scannedObjects = emptyList(),
                liveDetections = emptyList(),
                liveSuggestions = emptyList(),
                usedDepthApi = false,
                ambientIntensity = 1.0f,
                ambientColorHex = null,
                floorY = 0f,
                terrainType = TerrainType.UNKNOWN,
                refinementPercent = 0,
                meshCellCount = 0,
                project = null,
                selectedObjectId = null,
                inspectedObjectId = null,
                hiddenObjectIds = emptySet(),
            )
        }
    }

    fun onCameraPoseUpdated(x: Float, y: Float, z: Float): WifiPoint? {
        val st = _uiState.value
        val currentRoom = AutoRoomClassifier.inferActiveRoomAt(x, z, st.scannedObjects)

        val ltx = lastTrajX
        val ltz = lastTrajZ
        val shouldLogTraj = ltx == null || ltz == null || hypot((x - ltx).toDouble(), (z - ltz).toDouble()) >= 0.30
        val newTraj = if (shouldLogTraj) {
            lastTrajX = x
            lastTrajZ = z
            st.trajectory + Point3D(x, y, z)
        } else st.trajectory

        // Record Wi-Fi sample ONLY when Wi-Fi hardware is genuinely connected with a real RSSI reading.
        val realWifi = st.wifiReading
        var emittedWifi: WifiPoint? = null
        if (realWifi.isConnected && realWifi.rssiDbm != null) {
            val px = lastWifiX
            val pz = lastWifiZ
            val dist = if (px != null && pz != null) sqrt((x - px) * (x - px) + (z - pz) * (z - pz)) else Float.MAX_VALUE
            if (dist >= WIFI_STEP_METERS) {
                emittedWifi = WifiPoint(
                    x = x,
                    y = y,
                    z = z,
                    rssiDbm = realWifi.rssiDbm,
                    band = realWifi.band,
                    roomName = currentRoom,
                )
                lastWifiX = x
                lastWifiZ = z
            }
        }

        _uiState.update {
            it.copy(
                cameraX = x,
                cameraY = y,
                cameraZ = z,
                activeRoom = currentRoom,
                trajectory = newTraj,
                wifiPoints = if (emittedWifi != null) it.wifiPoints + emittedWifi else it.wifiPoints,
            )
        }
        return emittedWifi
    }

    fun applyRealSpatialSnapshot(snapshot: RealFrameSnapshot) {
        snapshot.floors.forEach { fl ->
            val prev = seenFloorIds[fl.id]
            seenFloorIds[fl.id] = fl.copy(
                dominantColorHex = fl.dominantColorHex ?: prev?.dominantColorHex,
                texturePath = fl.texturePath ?: prev?.texturePath,
            )
        }
        snapshot.walls.forEach { wall ->
            val wallKey = if (!wall.wallSide.isNullOrBlank()) "${wall.roomName}_${wall.wallSide}" else wall.id
            val prev = seenWallIds[wallKey]
            seenWallIds[wallKey] = wall.copy(
                dominantColorHex = wall.dominantColorHex ?: prev?.dominantColorHex,
                texturePath = wall.texturePath ?: prev?.texturePath,
            )
        }

        _uiState.update { st ->
            var objs = st.scannedObjects
            snapshot.planeObjects.forEach { candidate ->
                objs = Object3DTracker.mergeWithSpatialNms(objs, candidate)
            }
            val reclassified = AutoRoomClassifier.autoAssignRooms(objs)
            val activeRoom = AutoRoomClassifier.inferActiveRoomAt(st.cameraX, st.cameraZ, reclassified)

            // Keep a bounded, deduplicated real 3D point cloud sample
            val mergedCloud = if (snapshot.pointCloudSamples.isNotEmpty()) {
                val combined = (st.pointCloudSamples + snapshot.pointCloudSamples)
                if (combined.size > 450) combined.takeLast(450) else combined
            } else st.pointCloudSamples

            st.copy(
                floorPlanes = seenFloorIds.values.toList(),
                wallPlanes = seenWallIds.values.toList(),
                scannedObjects = reclassified,
                pointCloudSamples = mergedCloud,
                activeRoom = activeRoom,
                usedDepthApi = st.usedDepthApi || snapshot.usedDepthApi,
                ambientIntensity = snapshot.ambientLight?.intensity ?: st.ambientIntensity,
                ambientColorHex = snapshot.ambientLight?.colorHex ?: st.ambientColorHex,
                floorY = snapshot.trackingFloorY,
            )
        }
    }

    fun registerDetectedObject3D(candidate: ScannedObject3D, toastOverride: String? = null) {
        _uiState.update { st ->
            val merged = Object3DTracker.mergeWithSpatialNms(st.scannedObjects, candidate)
            val reclassified = AutoRoomClassifier.autoAssignRooms(merged)
            val activeRoom = AutoRoomClassifier.inferActiveRoomAt(st.cameraX, st.cameraZ, reclassified)
            st.copy(
                scannedObjects = reclassified,
                activeRoom = activeRoom,
                toastMessage = toastOverride ?: if (candidate.captureSource == "TOQUE_AR") "Capturado: ${candidate.displayName}" else st.toastMessage,
            )
        }
    }

    fun showToast(message: String) {
        _uiState.update { it.copy(toastMessage = message) }
    }

    fun existingFloorTextureMap(): Map<String, String?> =
        seenFloorIds.mapValues { it.value.texturePath }

    fun existingWallTextureMap(): Map<String, String?> =
        seenWallIds.mapValues { it.value.texturePath }

    fun existingObjTextureMap(): Map<String, String?> =
        _uiState.value.scannedObjects.associate { it.id.removePrefix("geo_") to it.texturePath }

    fun finishMappingAndOpenViewer() {
        val st = _uiState.value
        val autoObjects = AutoRoomClassifier.autoAssignRooms(st.scannedObjects)
        val autoWifi = st.wifiPoints.map { pt ->
            pt.copy(roomName = AutoRoomClassifier.inferActiveRoomAt(pt.x, pt.z, autoObjects))
        }
        val built = LocalRoomBuilder.buildProject(
            scanId = st.activeScanId,
            floorPlanes = st.floorPlanes,
            wallPlanes = st.wallPlanes,
            pointCloudSamples = st.pointCloudSamples,
            trajectory = st.trajectory,
            wifiPoints = autoWifi,
            objects = autoObjects,
            ambientIntensity = st.ambientIntensity,
            ambientColorHex = st.ambientColorHex,
            usedDepthApi = st.usedDepthApi,
            usedMediaPipe = st.trackerStatus is TrackerStatus.Ready,
            terrainType = st.terrainType,
            refinementScore = st.refinementPercent / 100f,
        )

        if (built == null) {
            _uiState.update {
                it.copy(toastMessage = "Nenhum dado espacial capturado ainda. Mova a câmera lentamente pelo cômodo.")
            }
            return
        }

        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.saveProject(built) }
            val updatedList = withContext(Dispatchers.IO) { repository.loadAllProjects() }
            _uiState.update { current ->
                current.copy(
                    scannedObjects = built.objects,
                    project = built,
                    savedProjects = updatedList,
                    showHeatmap = false,
                    selectedObjectId = null,
                    hiddenObjectIds = emptySet(),
                    viewerTab = 0,
                    currentRoute = ScreenRoute.ProjectViewer,
                )
            }
        }
    }

    fun openSavedProject(project: FullScanProject) {
        _uiState.update {
            it.copy(
                project = project,
                scannedObjects = project.objects,
                showHeatmap = false,
                selectedObjectId = null,
                hiddenObjectIds = emptySet(),
                viewerTab = 0,
                currentRoute = ScreenRoute.ProjectViewer,
            )
        }
    }

    fun deleteSavedProject(scanId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { repository.deleteProject(scanId) }
            val updatedList = withContext(Dispatchers.IO) { repository.loadAllProjects() }
            _uiState.update { st ->
                st.copy(
                    savedProjects = updatedList,
                    toastMessage = "Mapeamento removido",
                )
            }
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
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { ObjMeshExporter.exportAndShareObject(context, obj) }
            _uiState.update {
                it.copy(
                    toastMessage = result.fold(
                        onSuccess = { f -> "Exportado: ${f.name}" },
                        onFailure = { e -> "Erro: ${e.localizedMessage}" },
                    )
                )
            }
        }
    }

    fun exportFullHouseObj(context: Context) {
        val proj = _uiState.value.project ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { ObjMeshExporter.exportAndShareFullProject(context, proj) }
            _uiState.update {
                it.copy(
                    toastMessage = result.fold(
                        onSuccess = { f -> "Exportado: ${f.name}" },
                        onFailure = { e -> "Erro: ${e.localizedMessage}" },
                    )
                )
            }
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
        const val WIFI_STEP_METERS = 0.7f
    }
}
