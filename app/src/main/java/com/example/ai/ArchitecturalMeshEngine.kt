package com.example.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.example.model.CapturedPlaneSegment
import com.example.model.ObjectCategory
import com.example.model.Point2D
import com.example.model.Point3D
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import com.example.model.TerrainType
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * A live 2D-projected 3D wireframe mesh patch drawn right over the camera feed,
 * progressively subdivided & sharpened as the AI observes the same area across more frames.
 */
data class MeshPatchOverlay(
    val id: String,
    val labelPt: String,
    val boxNorm: RectF,
    val subdivisions: Int,          // 2 = draft, 3 = refining, 4 = high-precision mesh
    val observationCount: Int,
    val confidence: Float,
    val colorHex: String,
    val structureTag: String,       // "PAREDE", "MURETA", "PISO", "TERRENO", "PORTA", "JANELA", "ESCADA", "TELHADO", "FACHADA"
)

data class ArchMeshFrameResult(
    val timestampMs: Long,
    val terrainType: TerrainType,
    val terrainConfidence: Float,
    val buildingCount: Int,
    val globalRefinementPercent: Int,
    val totalMeshCells: Int,
    val suggestions: List<LiveSceneSuggestion>,
    val meshPatches: List<MeshPatchOverlay>,
    val rayHits: List<VideoRayHit>,
    val refinedFloors: List<CapturedPlaneSegment>,
    val refinedWalls: List<CapturedPlaneSegment>,
    val refinedStructures: List<ScannedObject3D>,
    val pointCloud: List<Point3D>,
    val visualForwardMeters: Float,
    val sceneHintPt: String,
)

/**
 * Terrain-first, architecture-only, progressive 3D mesh reconstruction engine (100% offline).
 * Furniture/object detection is intentionally disabled so all compute focuses on:
 * 1. Identifying the terrain/environment type FIRST (Interno, Corredor, Externo/Terreno, Fachada/Prédio, Escada, Telhado).
 * 2. Detecting architectural geometry sharply: Parede, Mureta, Porta, Janela, Escada, Telhado, Prédio/Fachada, Piso/Terreno.
 * 3. Drawing a progressive triangulated 3D mesh that REFINES continuously the longer the camera views each surface
 *    (running weighted average of position, height, color, and confidence across frames).
 */
class ArchitecturalMeshEngine {

    private val videoMapper = VideoSpatialMapper()

    // Rolling terrain votes for rock-solid Stage-1 classification
    private val terrainHistory = ArrayDeque<TerrainType>()

    // Progressive spatial accumulators keyed by world grid bin
    private val floorAccum = LinkedHashMap<String, PlaneAccumulator>()
    private val wallAccum = LinkedHashMap<String, PlaneAccumulator>()
    private val structAccum = LinkedHashMap<String, StructAccumulator>()
    private val labelObsCounts = mutableMapOf<String, Int>()
    private var prevPatches = mutableListOf<MeshPatchOverlay>()

    fun reset() {
        videoMapper.reset()
        terrainHistory.clear()
        floorAccum.clear()
        wallAccum.clear()
        structAccum.clear()
        labelObsCounts.clear()
        prevPatches.clear()
    }

    fun processFrame(
        bitmap: Bitmap,
        camX: Float,
        camY: Float,
        camZ: Float,
        yawDegrees: Float,
        pitchDegrees: Float,
        zoomRatio: Float,
        ambientIntensity: Float,
        activeRoom: String,
        texturesDir: File?,
        nowMs: Long,
    ): ArchMeshFrameResult {
        // Run low-level video-to-3D raycasting + optical-flow motion pulse
        val base3D = videoMapper.processFrame(
            bitmap = bitmap,
            camX = camX,
            camY = camY,
            camZ = camZ,
            yawDegrees = yawDegrees,
            pitchDegrees = pitchDegrees,
            zoomRatio = zoomRatio,
            ambientIntensity = ambientIntensity,
            activeRoom = activeRoom,
            texturesDir = texturesDir,
            nowMs = nowMs,
        )

        // Downsample once to 72x96 for high-precision architectural edge & periodicity detection
        val gw = GRID_W
        val gh = GRID_H
        val small = Bitmap.createScaledBitmap(bitmap, gw, gh, true)
        val pixels = IntArray(gw * gh)
        small.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (small !== bitmap) small.recycle()

        val rArr = IntArray(gw * gh)
        val gArr = IntArray(gw * gh)
        val bArr = IntArray(gw * gh)
        val luma = FloatArray(gw * gh)
        val sat = FloatArray(gw * gh)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            rArr[i] = r; gArr[i] = g; bArr[i] = b
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val mx = max(r, max(g, b)).toFloat()
            val mn = min(r, min(g, b)).toFloat()
            sat[i] = if (mx > 1f) (mx - mn) / mx else 0f
        }

        val gradX = FloatArray(gw * gh)
        val gradY = FloatArray(gw * gh)
        val edgeMag = FloatArray(gw * gh)
        val diagEdge = FloatArray(gw * gh)
        val colVertEdge = FloatArray(gw)
        val rowHorizEdge = FloatArray(gh)

        for (y in 1 until gh - 1) {
            for (x in 1 until gw - 1) {
                val i = y * gw + x
                val gx = abs(
                    (luma[i - gw + 1] + 2f * luma[i + 1] + luma[i + gw + 1]) -
                        (luma[i - gw - 1] + 2f * luma[i - 1] + luma[i + gw - 1]),
                ) * 0.25f
                val gy = abs(
                    (luma[i + gw - 1] + 2f * luma[i + gw] + luma[i + gw + 1]) -
                        (luma[i - gw - 1] + 2f * luma[i - gw] + luma[i - gw + 1]),
                ) * 0.25f
                gradX[i] = gx
                gradY[i] = gy
                edgeMag[i] = (gx + gy).coerceAtMost(1f)
                // Diagonal energy highlights pitched roofs & stair railings cleanly
                if (gx > 0.032f && gy > 0.032f && abs(gx - gy) < 0.08f) {
                    diagEdge[i] = (gx + gy) * 0.5f
                }
                if (y in (gh * 0.10f).toInt()..(gh * 0.88f).toInt()) colVertEdge[x] += gx
                if (x in (gw * 0.08f).toInt()..(gw * 0.92f).toInt()) rowHorizEdge[y] += gy
            }
        }

        val upperBand = sampleBand(rArr, gArr, bArr, luma, sat, edgeMag, gw, gh, 0, (gh * 0.26f).toInt())
        val midBand = sampleBand(rArr, gArr, bArr, luma, sat, edgeMag, gw, gh, (gh * 0.26f).toInt(), (gh * 0.62f).toInt())
        val lowerBand = sampleBand(rArr, gArr, bArr, luma, sat, edgeMag, gw, gh, (gh * 0.66f).toInt(), gh)

        // ─────────────────────────────────────────────────────────────────────
        // STAGE 1: Detect Terrain / Environment Type FIRST!
        // ─────────────────────────────────────────────────────────────────────
        val skyRatio = computeSkyRatio(rArr, gArr, bArr, luma, edgeMag, gw, gh)
        val hasOutdoorGround = isOutdoorGround(lowerBand)
        val roofCandidate = detectRoof(rArr, gArr, bArr, luma, diagEdge, rowHorizEdge, gw, gh, skyRatio, pitchDegrees)
        val stairsCandidate = detectStairs(rArr, gArr, bArr, luma, gradY, rowHorizEdge, gw, gh, pitchDegrees)
        val windows = detectWindowsMulti(rArr, gArr, bArr, luma, gradX, gradY, gw, gh, midBand.meanLuma, zoomRatio)
        val lowWallCandidate = detectLowWallMureta(rArr, gArr, bArr, luma, gradY, rowHorizEdge, gw, gh, lowerBand, upperBand, skyRatio, pitchDegrees)
        val doorCandidate = detectDoorSharp(rArr, gArr, bArr, luma, gradX, gradY, colVertEdge, gw, gh, midBand, zoomRatio)

        val facadeCandidate = if ((skyRatio > 0.08f || hasOutdoorGround || windows.size >= 2) && windows.size >= 2) {
            buildFacadeFromWindows(windows, rArr, gArr, bArr, luma, gw, gh)
        } else null

        val leftOpen = base3D.rayHits.take(2).any { it.isOpenCorridor || it.distanceMeters > 2.5f }
        val centerOpen = base3D.rayHits.drop(2).take(3).any { it.isOpenCorridor || it.distanceMeters > 2.6f }
        val rightOpen = base3D.rayHits.takeLast(2).any { it.isOpenCorridor || it.distanceMeters > 2.5f }

        val frameTerrain = when {
            stairsCandidate != null && stairsCandidate.confidence >= 0.56f -> TerrainType.STAIRWELL
            facadeCandidate != null -> TerrainType.BUILDING_FACADE
            roofCandidate != null && skyRatio > 0.08f -> TerrainType.ROOF_TERRACE
            skyRatio > 0.14f || (hasOutdoorGround && skyRatio > 0.05f) -> TerrainType.OUTDOOR_TERRAIN
            centerOpen && (!leftOpen || !rightOpen) -> TerrainType.CORRIDOR
            else -> TerrainType.INDOOR_ROOM
        }
        terrainHistory.addLast(frameTerrain)
        while (terrainHistory.size > TERRAIN_WINDOW) terrainHistory.removeFirst()

        val dominantTerrain = terrainHistory.groupingBy { it }.eachCount().maxByOrNull { it.value }
        val terrainType = dominantTerrain?.key ?: frameTerrain
        val terrainConfidence = ((dominantTerrain?.value ?: 1).toFloat() / terrainHistory.size.coerceAtLeast(1)).coerceIn(0.35f, 0.99f)

        // ─────────────────────────────────────────────────────────────────────
        // STAGE 2: Architectural Suggestions + Progressive 3D Mesh Patches
        // ─────────────────────────────────────────────────────────────────────
        val suggestions = mutableListOf<LiveSceneSuggestion>()
        val rawPatches = mutableListOf<MeshPatchOverlay>()

        val fovH = Object3DTracker.horizontalFovDegrees(zoomRatio)
        val fovV = Object3DTracker.verticalFovDegrees(zoomRatio)
        val tanHalfH = tan(Math.toRadians((fovH / 2f).toDouble())).toFloat()
        val tanHalfV = tan(Math.toRadians((fovV / 2f).toDouble())).toFloat()

        fun bumpObs(key: String): Int {
            val v = (labelObsCounts[key] ?: 0) + 1
            labelObsCounts[key] = v
            return v
        }

        // Ground / Floor / Outdoor Terrain
        val isOutdoor = terrainType == TerrainType.OUTDOOR_TERRAIN ||
            terrainType == TerrainType.BUILDING_FACADE ||
            terrainType == TerrainType.ROOF_TERRACE
        if (pitchDegrees < 22f) {
            val floorTop = (base3D.rayHits.map { it.seamNormY }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.62f)
                .coerceIn(0.46f, 0.78f)
            val fBox = RectF(0.06f, floorTop, 0.94f, 0.95f)
            val fTag = if (isOutdoor) "TERRENO" else "PISO"
            val fLabel = if (isOutdoor) "Terreno" else "Piso"
            val fKey = "patch_${fTag}_${(camX / 1.5f).roundToInt()}_${(camZ / 1.5f).roundToInt()}"
            val obs = bumpObs(fKey)
            val conf = progressiveConfidence(obs, 0.56f)
            suggestions += LiveSceneSuggestion(
                id = fKey, labelPt = fLabel, category = ObjectCategory.UNKNOWN, surfaceKind = SurfaceKind.FLOOR,
                confidence = conf, boxNorm = fBox, dominantColorHex = lowerBand.hex, secondaryColorHex = lowerBand.darkHex,
                roughness = if (isOutdoor) 0.88f else 0.65f, stabilityFrames = obs,
            )
            rawPatches += MeshPatchOverlay(
                id = fKey, labelPt = fLabel, boxNorm = fBox, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = lowerBand.hex, structureTag = fTag,
            )
        }

        // Parede (vertical structure above floor seam when NOT completely dominated by sky or low wall)
        if (pitchDegrees in -26f..34f && skyRatio < 0.68f && lowWallCandidate == null && facadeCandidate == null) {
            val wBottom = (base3D.rayHits.map { it.seamNormY }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.56f)
                .coerceIn(0.40f, 0.72f)
            val wBox = RectF(0.06f, 0.12f, 0.94f, wBottom)
            val cardinal = Object3DTracker.snapToCardinal(yawDegrees).side
            val wKey = "patch_PAREDE_${cardinal}_${(camX / 1.2f).roundToInt()}_${(camZ / 1.2f).roundToInt()}"
            val obs = bumpObs(wKey)
            val conf = progressiveConfidence(obs, 0.52f)
            suggestions += LiveSceneSuggestion(
                id = wKey, labelPt = "Parede", category = ObjectCategory.UNKNOWN, surfaceKind = SurfaceKind.WALL,
                confidence = conf, boxNorm = wBox, dominantColorHex = midBand.hex, secondaryColorHex = midBand.darkHex,
                roughness = 0.78f, stabilityFrames = obs,
            )
            rawPatches += MeshPatchOverlay(
                id = wKey, labelPt = "Parede", boxNorm = wBox, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = midBand.hex, structureTag = "PAREDE",
            )
        }

        // Mureta (Low wall / parapet)
        lowWallCandidate?.let { lw ->
            val key = "lw_${(camX / 1.4f).roundToInt()}_${(camZ / 1.4f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, lw.confidence)
            suggestions += lw.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Mureta", boxNorm = lw.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = lw.dominantColorHex, structureTag = "MURETA",
            )
            upsertStructure(
                key = key, cat = ObjectCategory.LOW_WALL, boxNorm = lw.boxNorm,
                camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                estDist = 2.15f, yFloor = 0f, colorHex = lw.dominantColorHex, secHex = lw.secondaryColorHex,
                rough = 0.80f, conf = conf, roomName = activeRoom,
            )
        }

        // Escada (Stairs)
        stairsCandidate?.let { st ->
            val key = "st_${(camX / 1.5f).roundToInt()}_${(camZ / 1.5f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, st.confidence)
            suggestions += st.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Escada", boxNorm = st.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = st.dominantColorHex, structureTag = "ESCADA",
            )
            upsertStructure(
                key = key, cat = ObjectCategory.STAIRS, boxNorm = st.boxNorm,
                camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                estDist = 2.35f, yFloor = 0f, colorHex = st.dominantColorHex, secHex = st.secondaryColorHex,
                rough = 0.74f, conf = conf, roomName = activeRoom,
            )
        }

        // Telhado (Roof)
        roofCandidate?.let { rf ->
            val key = "rf_${(camX / 2.2f).roundToInt()}_${(camZ / 2.2f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, rf.confidence)
            suggestions += rf.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Telhado", boxNorm = rf.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = rf.dominantColorHex, structureTag = "TELHADO",
            )
            upsertStructure(
                key = key, cat = ObjectCategory.ROOF, boxNorm = rf.boxNorm,
                camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                estDist = 3.20f, yFloor = 2.45f, colorHex = rf.dominantColorHex, secHex = rf.secondaryColorHex,
                rough = 0.72f, conf = conf, roomName = activeRoom,
            )
        }

        // Porta (Door)
        doorCandidate?.let { dr ->
            val cxBin = ((dr.boxNorm.centerX() - 0.5f) * 3f).roundToInt()
            val key = "dr_${(camX / 1.5f).roundToInt()}_${(camZ / 1.5f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}_$cxBin"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, dr.confidence)
            suggestions += dr.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Porta", boxNorm = dr.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = dr.dominantColorHex, structureTag = "PORTA",
            )
            if (obs >= 2) {
                upsertStructure(
                    key = key, cat = ObjectCategory.DOOR, boxNorm = dr.boxNorm,
                    camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                    fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                    estDist = 2.10f, yFloor = 0f, colorHex = dr.dominantColorHex, secHex = dr.secondaryColorHex,
                    rough = dr.roughness, conf = conf, roomName = activeRoom,
                )
            }
        }

        // Janelas (multi-window support!)
        windows.forEachIndexed { idx, win ->
            val cxBin = ((win.boxNorm.centerX() - 0.5f) * 4f).roundToInt()
            val key = "wn_${(camX / 1.8f).roundToInt()}_${(camZ / 1.8f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}_$cxBin"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, win.confidence)
            suggestions += win.copy(id = "${key}_$idx", confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = "${key}_$idx", labelPt = "Janela", boxNorm = win.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = win.dominantColorHex, structureTag = "JANELA",
            )
            if (obs >= 2) {
                upsertStructure(
                    key = key, cat = ObjectCategory.WINDOW, boxNorm = win.boxNorm,
                    camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                    fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                    estDist = 2.40f, yFloor = 1.05f, colorHex = win.dominantColorHex, secHex = win.secondaryColorHex,
                    rough = 0.20f, conf = conf, roomName = activeRoom,
                )
            }
        }

        // Prédio / Fachada
        facadeCandidate?.let { fc ->
            val key = "bld_${(camX / 3.0f).roundToInt()}_${(camZ / 3.0f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, fc.confidence)
            val bldCount = structAccum.values.count { it.category == ObjectCategory.FACADE }.coerceAtLeast(1)
            suggestions += fc.copy(id = key, labelPt = "Prédio $bldCount", confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Prédio $bldCount", boxNorm = fc.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = fc.dominantColorHex, structureTag = "FACHADA",
            )
            upsertStructure(
                key = key, cat = ObjectCategory.FACADE, boxNorm = fc.boxNorm,
                camX = camX, camY = camY, camZ = camZ, yawDeg = yawDegrees, pitchDeg = pitchDegrees,
                fovH = fovH, fovV = fovV, tanHalfH = tanHalfH, tanHalfV = tanHalfV,
                estDist = 4.20f, yFloor = 0f, colorHex = fc.dominantColorHex, secHex = fc.secondaryColorHex,
                rough = 0.82f, conf = conf, roomName = activeRoom,
            )
        }

        // ─────────────────────────────────────────────────────────────────────
        // STAGE 3: Progressively Refine Spatial Floor & Wall Mesh Accumulators
        // ─────────────────────────────────────────────────────────────────────
        val floorTag = if (isOutdoor) "TERRENO" else "PISO"
        base3D.floorTiles.forEach { tile ->
            val prev = floorAccum[tile.id]
            if (prev == null) {
                floorAccum[tile.id] = PlaneAccumulator.from(tile, floorTag, initialConf = 0.42f)
            } else {
                prev.refine(tile, tag = floorTag)
            }
        }
        base3D.wallSegments.forEach { wall ->
            val wallTag = when {
                lowWallCandidate != null -> "MURETA"
                facadeCandidate != null -> "FACHADA"
                else -> "PAREDE"
            }
            val adjusted = if (wallTag == "MURETA") wall.copy(heightMeters = 1.05f, centerY = 0.525f) else wall
            val prev = wallAccum[wall.id]
            if (prev == null) {
                wallAccum[wall.id] = PlaneAccumulator.from(adjusted, wallTag, initialConf = 0.36f)
            } else {
                prev.refine(adjusted, tag = wallTag)
            }
        }

        // Smooth wireframe patch boxes using EMA so the 3D overlay glides instead of flickering
        val smoothedPatches = rawPatches.map { p ->
            val prev = prevPatches.firstOrNull { it.structureTag == p.structureTag && iou(it.boxNorm, p.boxNorm) > 0.25f }
            if (prev != null) {
                val a = 0.42f
                p.copy(
                    boxNorm = RectF(
                        prev.boxNorm.left * (1f - a) + p.boxNorm.left * a,
                        prev.boxNorm.top * (1f - a) + p.boxNorm.top * a,
                        prev.boxNorm.right * (1f - a) + p.boxNorm.right * a,
                        prev.boxNorm.bottom * (1f - a) + p.boxNorm.bottom * a,
                    ),
                )
            } else p
        }
        prevPatches.clear()
        prevPatches.addAll(smoothedPatches)

        val avgWallConf = wallAccum.values.map { it.confidence }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0f
        val avgFloorConf = floorAccum.values.map { it.confidence }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0f
        val globalRefinement = ((avgWallConf * 0.6f + avgFloorConf * 0.4f) * 100f).roundToInt().coerceIn(0, 100)
        val totalCells = floorAccum.size + wallAccum.size + structAccum.size
        val buildings = structAccum.values.count { it.category == ObjectCategory.FACADE }

        val hint = buildString {
            append(terrainType.labelPt)
            if (globalRefinement > 0) append(" · Refino ${globalRefinement}%")
        }

        return ArchMeshFrameResult(
            timestampMs = nowMs,
            terrainType = terrainType,
            terrainConfidence = terrainConfidence,
            buildingCount = buildings,
            globalRefinementPercent = globalRefinement,
            totalMeshCells = totalCells,
            suggestions = suggestions.sortedByDescending { it.confidence }.take(6),
            meshPatches = smoothedPatches.take(7),
            rayHits = base3D.rayHits,
            refinedFloors = floorAccum.values.map { it.toSegment() },
            refinedWalls = wallAccum.values.map { it.toSegment() },
            refinedStructures = structAccum.values.map { it.toObject3D() },
            pointCloud = base3D.pointCloud,
            visualForwardMeters = base3D.visualForwardMeters,
            sceneHintPt = hint,
        )
    }

    // ─── High-Precision Architectural Detectors ────────────────────────────────

    private fun computeSkyRatio(
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        luma: FloatArray, edgeMag: FloatArray, gw: Int, gh: Int,
    ): Float {
        var sky = 0; var tot = 0
        for (y in 1 until (gh * 0.28f).toInt()) {
            for (x in 2 until gw - 2) {
                val i = y * gw + x
                val coolOrNeutral = bArr[i] >= rArr[i] - 20
                if (luma[i] > 0.72f && edgeMag[i] < 0.042f && coolOrNeutral) sky++
                tot++
            }
        }
        return if (tot == 0) 0f else sky.toFloat() / tot
    }

    private fun isOutdoorGround(lower: BandStats): Boolean {
        val isGrass = lower.meanG > lower.meanR * 1.12f && lower.meanG > lower.meanB * 1.12f
        val isAsphalt = lower.meanLuma < 0.42f && lower.edgeDensity > 0.06f && lower.meanSat < 0.16f
        val isDirtOrStone = lower.meanR > lower.meanB * 1.24f && lower.edgeDensity > 0.075f
        return isGrass || isAsphalt || isDirtOrStone
    }

    private fun detectLowWallMureta(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradY: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int,
        lowerBand: BandStats, upperBand: BandStats, skyRatio: Float, pitchDeg: Float,
    ): LiveSceneSuggestion? {
        if (pitchDeg < -26f || pitchDeg > 24f) return null
        val yStart = (gh * 0.34f).toInt()
        val yEnd = (gh * 0.68f).toInt()
        val avgRow = rowHorizEdge.slice(yStart..yEnd).average().toFloat().coerceAtLeast(0.01f)
        val capRow = (yStart..yEnd).maxByOrNull { rowHorizEdge[it] } ?: return null
        if (rowHorizEdge[capRow] < avgRow * 1.85f) return null

        // Count how many columns actually carry the horizontal cap edge across the width
        var spanHits = 0
        for (x in (gw * 0.08f).toInt() until (gw * 0.92f).toInt()) {
            val strength = gradY[capRow * gw + x] + gradY[(capRow + 1).coerceAtMost(gh - 1) * gw + x]
            if (strength > 0.065f) spanHits++
        }
        val spanFrac = spanHits.toFloat() / (gw * 0.84f)
        if (spanFrac < 0.50f) return null

        // Above the cap must be noticeably brighter / sky-like / more open than the solid wall below
        val belowCap = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, capRow + 3, (capRow + 18).coerceAtMost(gh - 1))
        val aboveCap = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, (capRow - 18).coerceAtLeast(1), capRow - 2)
        val brightnessJump = aboveCap.meanLuma - belowCap.meanLuma
        if (brightnessJump < 0.12f && skyRatio < 0.08f) return null

        val bottomNorm = ((capRow + 24f) / gh).coerceIn(0.68f, 0.92f)
        val box = RectF(0.08f, capRow.toFloat() / gh, 0.92f, bottomNorm)
        val conf = (0.50f + spanFrac * 0.22f + brightnessJump.coerceAtMost(0.25f) * 0.5f).coerceIn(0.50f, 0.88f)
        return LiveSceneSuggestion(
            id = "arch_low_wall", labelPt = "Mureta", category = ObjectCategory.LOW_WALL,
            surfaceKind = SurfaceKind.WALL, confidence = conf, boxNorm = box,
            dominantColorHex = belowCap.hex, secondaryColorHex = belowCap.darkHex, roughness = 0.80f,
        )
    }

    private fun detectStairs(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradY: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int, pitchDeg: Float,
    ): LiveSceneSuggestion? {
        if (pitchDeg > 28f || pitchDeg < -68f) return null
        val yStart = (gh * 0.26f).toInt()
        val yEnd = (gh * 0.90f).toInt()
        val avgRow = rowHorizEdge.slice(yStart..yEnd).average().toFloat().coerceAtLeast(0.01f)

        // Local maxima horizontal step edges
        val peaks = mutableListOf<Int>()
        for (y in yStart + 2..yEnd - 2) {
            val v = rowHorizEdge[y]
            if (v > avgRow * 1.38f && v >= rowHorizEdge[y - 1] && v >= rowHorizEdge[y + 1] &&
                v >= rowHorizEdge[y - 2] && v >= rowHorizEdge[y + 2]
            ) {
                if (peaks.isEmpty() || y - peaks.last() >= 5) {
                    peaks.add(y)
                } else if (v > rowHorizEdge[peaks.last()]) {
                    peaks[peaks.lastIndex] = y
                }
            }
        }
        if (peaks.size < 4) return null

        // Check consistent step spacing (periodic staircase signature!)
        val diffs = peaks.zipWithNext { a, b -> (b - a).toFloat() }
        val meanStep = diffs.average().toFloat()
        if (meanStep !in 5f..18f) return null
        val variance = diffs.map { (it - meanStep) * (it - meanStep) }.average().toFloat()
        val cv = sqrt(variance) / meanStep
        if (cv > 0.48f) return null

        // Verify horizontal span continuity on those peaks
        var strongPeaks = 0
        for (py in peaks) {
            var hits = 0
            for (x in (gw * 0.16f).toInt() until (gw * 0.84f).toInt()) {
                if (gradY[py * gw + x] > 0.042f) hits++
            }
            if (hits > gw * 0.30f) strongPeaks++
        }
        if (strongPeaks < 4) return null

        val topNorm = (peaks.first().toFloat() / gh).coerceIn(0.20f, 0.70f)
        val botNorm = (peaks.last().toFloat() / gh).coerceIn(topNorm + 0.18f, 0.94f)
        val box = RectF(0.14f, topNorm, 0.86f, botNorm)
        val stBand = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, peaks.first(), peaks.last())
        val conf = (0.54f + (strongPeaks - 3) * 0.06f + (0.48f - cv) * 0.25f).coerceIn(0.54f, 0.90f)
        return LiveSceneSuggestion(
            id = "arch_stairs", labelPt = "Escada", category = ObjectCategory.STAIRS,
            surfaceKind = SurfaceKind.OBJECT, confidence = conf, boxNorm = box,
            dominantColorHex = stBand.hex, secondaryColorHex = stBand.darkHex, roughness = 0.74f,
        )
    }

    private fun detectRoof(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        diagEdge: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int,
        skyRatio: Float, pitchDeg: Float,
    ): LiveSceneSuggestion? {
        if (pitchDeg < -8f && skyRatio < 0.08f) return null
        val yEnd = (gh * 0.48f).toInt()
        var diagSum = 0f; var diagCnt = 0
        var minX = gw; var maxX = -1; var minY = yEnd; var maxY = -1
        for (y in 2 until yEnd) {
            for (x in 2 until gw - 2) {
                val d = diagEdge[y * gw + x]
                if (d > 0.045f) {
                    diagSum += d; diagCnt++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        val topBand = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, 2, yEnd)
        val hasTileColor = (topBand.meanR > topBand.meanB * 1.28f && topBand.meanR > 85) || // terracotta clay tile
            (topBand.meanLuma < 0.36f && pitchDeg > 10f) // dark shingle/metal roof tilted up
        val strongSlopes = diagCnt >= 52 && maxX > minX && maxY > minY
        if (!strongSlopes && !(hasTileColor && skyRatio > 0.06f)) return null

        val box = if (strongSlopes) {
            RectF(
                (minX.toFloat() / gw).coerceIn(0.04f, 0.40f),
                (minY.toFloat() / gh).coerceIn(0.04f, 0.25f),
                ((maxX + 1f) / gw).coerceIn(0.55f, 0.96f),
                ((maxY + 1f) / gh).coerceIn(0.24f, 0.52f),
            )
        } else {
            RectF(0.08f, 0.06f, 0.92f, 0.40f)
        }
        val conf = (0.50f + (diagCnt / 220f).coerceAtMost(0.24f) + (if (hasTileColor) 0.10f else 0f)).coerceIn(0.50f, 0.86f)
        return LiveSceneSuggestion(
            id = "arch_roof", labelPt = "Telhado", category = ObjectCategory.ROOF,
            surfaceKind = SurfaceKind.WALL, confidence = conf, boxNorm = box,
            dominantColorHex = topBand.hex, secondaryColorHex = topBand.darkHex, roughness = 0.72f,
        )
    }

    private fun detectDoorSharp(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradX: FloatArray, gradY: FloatArray, colVertEdge: FloatArray,
        gw: Int, gh: Int, midWall: BandStats, zoomRatio: Float,
    ): LiveSceneSuggestion? {
        val avgEdge = colVertEdge.average().toFloat().coerceAtLeast(0.01f)
        val minSpan = if (zoomRatio < 0.75f) 0.13f else 0.20f
        val maxSpan = if (zoomRatio < 0.75f) 0.44f else 0.54f

        val lx = ((gw * 0.06f).toInt()..(gw * 0.46f).toInt()).maxByOrNull { colVertEdge[it] } ?: return null
        val rx = ((gw * 0.50f).toInt()..(gw * 0.94f).toInt()).maxByOrNull { colVertEdge[it] } ?: return null
        val spanFrac = (rx - lx).toFloat() / gw
        if (spanFrac !in minSpan..maxSpan) return null
        if (colVertEdge[lx] < avgEdge * 1.90f || colVertEdge[rx] < avgEdge * 1.90f) return null

        val yTop = (gh * 0.11f).toInt()
        val yBot = (gh * 0.89f).toInt()
        var contL = 0; var contR = 0
        for (y in yTop..yBot) {
            if (gradX[y * gw + lx] > 0.044f) contL++
            if (gradX[y * gw + rx] > 0.044f) contR++
        }
        val hSpan = (yBot - yTop + 1).coerceAtLeast(1)
        if (contL.toFloat() / hSpan < 0.56f || contR.toFloat() / hSpan < 0.56f) return null

        val inside = sampleRect(rArr, gArr, bArr, luma, gw, gh, lx, yTop, rx, yBot)
        val colorDelta = abs(inside.meanR - midWall.meanR) + abs(inside.meanG - midWall.meanG) + abs(inside.meanB - midWall.meanB)
        if (colorDelta < 26 && inside.lumaStd > 0.16f) return null

        var lintel = 0f
        for (x in lx..rx) lintel += gradY[yTop * gw + x] + gradY[(yTop + 2).coerceAtMost(gh - 1) * gw + x]
        val hasLintel = lintel / (rx - lx + 1).coerceAtLeast(1) > 0.055f

        val box = RectF(lx.toFloat() / gw, yTop.toFloat() / gh, rx.toFloat() / gw, yBot.toFloat() / gh)
        val conf = ((colVertEdge[lx] + colVertEdge[rx]) / (avgEdge * 5.2f) + (if (hasLintel) 0.10f else 0f)).coerceIn(0.54f, 0.89f)
        return LiveSceneSuggestion(
            id = "arch_door", labelPt = "Porta", category = ObjectCategory.DOOR,
            surfaceKind = SurfaceKind.WALL, confidence = conf, boxNorm = box,
            dominantColorHex = inside.hex, secondaryColorHex = inside.darkHex, roughness = 0.58f,
        )
    }

    /**
     * Multi-window detector: finds both bright daylight windows AND dark tinted/glass facade windows,
     * requiring crisp contrast on >= 3 of 4 framing borders.
     */
    private fun detectWindowsMulti(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradX: FloatArray, gradY: FloatArray, gw: Int, gh: Int,
        wallMeanLuma: Float, zoomRatio: Float,
    ): List<LiveSceneSuggestion> {
        val brightThr = max(0.79f, wallMeanLuma + 0.15f).coerceAtMost(0.95f)
        val darkThr = min(0.24f, wallMeanLuma - 0.18f).coerceAtLeast(0.08f)
        val isWindowPx = BooleanArray(gw * gh)
        val yMinScan = (gh * 0.06f).toInt()
        val yMaxScan = (gh * 0.64f).toInt()

        for (y in yMinScan until yMaxScan) {
            for (x in 3 until gw - 3) {
                val i = y * gw + x
                if (luma[i] >= brightThr || luma[i] <= darkThr) isWindowPx[i] = true
            }
        }

        val visited = BooleanArray(gw * gh)
        val queue = IntArray(gw * gh)
        val minArea = if (zoomRatio < 0.75f) 0.022f else 0.036f
        val results = mutableListOf<LiveSceneSuggestion>()

        for (sy in yMinScan until yMaxScan step 2) {
            for (sx in 4 until gw - 4 step 2) {
                val start = sy * gw + sx
                if (!isWindowPx[start] || visited[start]) continue
                var head = 0; var tail = 0
                queue[tail++] = start; visited[start] = true
                var minX = sx; var maxX = sx; var minY = sy; var maxY = sy; var cnt = 0
                while (head < tail) {
                    val cur = queue[head++]
                    val cx = cur % gw; val cy = cur / gw; cnt++
                    if (cx < minX) minX = cx; if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy; if (cy > maxY) maxY = cy
                    val nbs = intArrayOf(cur - 1, cur + 1, cur - gw, cur + gw)
                    for (nb in nbs) {
                        if (nb in 0 until gw * gh && !visited[nb] && isWindowPx[nb]) {
                            visited[nb] = true; queue[tail++] = nb
                        }
                    }
                }
                val bw = maxX - minX + 1; val bh = maxY - minY + 1
                val areaFrac = (bw * bh).toFloat() / (gw * gh)
                val fill = cnt.toFloat() / (bw * bh).coerceAtLeast(1)
                val aspect = bw.toFloat() / bh.coerceAtLeast(1)
                if (areaFrac !in minArea..0.34f || fill < 0.62f || aspect !in 0.42f..2.50f) continue

                var topG = 0f; var botG = 0f; var leftG = 0f; var rightG = 0f
                for (x in minX..maxX) {
                    if (minY > 1) topG += gradY[minY * gw + x] + gradY[(minY - 1) * gw + x]
                    if (maxY < gh - 2) botG += gradY[maxY * gw + x] + gradY[(maxY + 1) * gw + x]
                }
                for (y in minY..maxY) {
                    if (minX > 1) leftG += gradX[y * gw + minX] + gradX[y * gw + minX - 1]
                    if (maxX < gw - 2) rightG += gradX[y * gw + maxX] + gradX[y * gw + maxX + 1]
                }
                val strongBorders = listOf(
                    topG / bw > 0.085f,
                    botG / bw > 0.085f,
                    leftG / bh > 0.085f,
                    rightG / bh > 0.085f,
                ).count { it }
                if (strongBorders < 3) continue

                val st = sampleRect(rArr, gArr, bArr, luma, gw, gh, minX, minY, maxX + 1, maxY + 1)
                val box = RectF(minX.toFloat() / gw, minY.toFloat() / gh, (maxX + 1f) / gw, (maxY + 1f) / gh)
                results += LiveSceneSuggestion(
                    id = "arch_win_${minX}_${minY}", labelPt = "Janela", category = ObjectCategory.WINDOW,
                    surfaceKind = SurfaceKind.WALL, confidence = (0.58f + strongBorders * 0.06f).coerceIn(0.58f, 0.89f),
                    boxNorm = box, dominantColorHex = st.hex, secondaryColorHex = st.darkHex, roughness = 0.22f,
                )
            }
        }
        return results.sortedByDescending { it.confidence }.take(4)
    }

    private fun buildFacadeFromWindows(
        windows: List<LiveSceneSuggestion>,
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray, gw: Int, gh: Int,
    ): LiveSceneSuggestion {
        val left = (windows.minOf { it.boxNorm.left } - 0.08f).coerceIn(0.04f, 0.45f)
        val top = (windows.minOf { it.boxNorm.top } - 0.08f).coerceIn(0.04f, 0.45f)
        val right = (windows.maxOf { it.boxNorm.right } + 0.08f).coerceIn(0.55f, 0.96f)
        val bot = (windows.maxOf { it.boxNorm.bottom } + 0.14f).coerceIn(0.55f, 0.92f)
        val st = sampleRect(rArr, gArr, bArr, luma, gw, gh, (left * gw).toInt(), (top * gh).toInt(), (right * gw).toInt(), (bot * gh).toInt())
        return LiveSceneSuggestion(
            id = "arch_facade", labelPt = "Prédio", category = ObjectCategory.FACADE,
            surfaceKind = SurfaceKind.WALL, confidence = (0.62f + windows.size * 0.05f).coerceIn(0.62f, 0.90f),
            boxNorm = RectF(left, top, right, bot), dominantColorHex = st.hex, secondaryColorHex = st.darkHex, roughness = 0.82f,
        )
    }

    // ─── Progressive Spatial Accumulation Helpers ────────────────────────────

    private fun upsertStructure(
        key: String, cat: ObjectCategory, boxNorm: RectF,
        camX: Float, camY: Float, camZ: Float, yawDeg: Float, pitchDeg: Float,
        fovH: Float, fovV: Float, tanHalfH: Float, tanHalfV: Float,
        estDist: Float, yFloor: Float, colorHex: String, secHex: String,
        rough: Float, conf: Float, roomName: String,
    ) {
        val normCX = boxNorm.centerX() - 0.5f
        val objYawRad = Math.toRadians((yawDeg + normCX * fovH).toDouble())
        val ox = camX + sin(objYawRad).toFloat() * estDist
        val oz = camZ - cos(objYawRad).toFloat() * estDist
        val estW = (2f * estDist * boxNorm.width().coerceIn(0.10f, 0.92f) * tanHalfH).coerceIn(cat.minWidth, cat.maxWidth)
        val estH = (2f * estDist * boxNorm.height().coerceIn(0.10f, 0.88f) * tanHalfV).coerceIn(cat.minHeight, cat.maxHeight)
        val rotY = Object3DTracker.snapToCardinal(yawDeg).wallRotY

        val prev = structAccum[key]
        if (prev == null) {
            structAccum[key] = StructAccumulator(
                id = key, category = cat, x = ox, y = yFloor, z = oz, rotY = rotY,
                width = estW, depth = cat.defaultDepth, height = estH,
                colorHex = colorHex, secHex = secHex, roughness = rough,
                confidence = conf, obsCount = 1, roomName = roomName,
            )
        } else {
            prev.refine(ox, yFloor, oz, estW, estH, colorHex, conf)
        }
    }

    private class PlaneAccumulator(
        val id: String,
        val kind: SurfaceKind,
        var cx: Float, var cy: Float, var cz: Float,
        var nx: Float, var ny: Float, var nz: Float,
        var w: Float, var h: Float, var rotY: Float,
        var polygon: List<Point2D>,
        var r: Int, var g: Int, var b: Int,
        var roughness: Float,
        var texturePath: String?,
        var lightIntensity: Float,
        var roomName: String,
        var structureTag: String,
        var obsCount: Int,
        var confidence: Float,
    ) {
        fun refine(seg: CapturedPlaneSegment, tag: String) {
            val prevW = obsCount.toFloat().coerceAtMost(24f)
            val total = prevW + 1f
            cx = (cx * prevW + seg.centerX) / total
            cy = (cy * prevW + seg.centerY) / total
            cz = (cz * prevW + seg.centerZ) / total
            w = (w * prevW + seg.widthMeters) / total
            h = (h * prevW + seg.heightMeters) / total
            roughness = (roughness * prevW + seg.roughness) / total
            lightIntensity = (lightIntensity * prevW + seg.lightIntensity) / total
            val c = runCatching { Color.parseColor(seg.dominantColorHex ?: "#CBD5E1") }.getOrDefault(0xFFCBD5E1.toInt())
            r = ((r * prevW + Color.red(c)) / total).roundToInt()
            g = ((g * prevW + Color.green(c)) / total).roundToInt()
            b = ((b * prevW + Color.blue(c)) / total).roundToInt()
            if (texturePath == null && seg.texturePath != null) texturePath = seg.texturePath
            if (tag == "MURETA" || obsCount < 4) structureTag = tag
            obsCount++
            confidence = progressiveConfidence(obsCount, 0.40f)
        }

        fun toSegment(): CapturedPlaneSegment = CapturedPlaneSegment(
            id = id, kind = kind,
            centerX = round2(cx), centerY = round2(cy), centerZ = round2(cz),
            normalX = nx, normalY = ny, normalZ = nz,
            widthMeters = round2(w), heightMeters = round2(h), rotationYDegrees = rotY,
            polygonXZ = polygon,
            dominantColorHex = SpatialCatalog.toColorHex(r, g, b),
            roughness = roughness, texturePath = texturePath,
            lightIntensity = lightIntensity, roomName = roomName,
            wallSide = null,
            observationCount = obsCount,
            confidence = confidence,
            structureTag = structureTag,
        )

        companion object {
            fun from(seg: CapturedPlaneSegment, tag: String, initialConf: Float): PlaneAccumulator {
                val c = runCatching { Color.parseColor(seg.dominantColorHex ?: "#CBD5E1") }.getOrDefault(0xFFCBD5E1.toInt())
                return PlaneAccumulator(
                    id = seg.id, kind = seg.kind,
                    cx = seg.centerX, cy = seg.centerY, cz = seg.centerZ,
                    nx = seg.normalX, ny = seg.normalY, nz = seg.normalZ,
                    w = seg.widthMeters, h = seg.heightMeters, rotY = seg.rotationYDegrees,
                    polygon = seg.polygonXZ,
                    r = Color.red(c), g = Color.green(c), b = Color.blue(c),
                    roughness = seg.roughness, texturePath = seg.texturePath,
                    lightIntensity = seg.lightIntensity, roomName = seg.roomName,
                    structureTag = tag, obsCount = 1, confidence = initialConf,
                )
            }
        }
    }

    private class StructAccumulator(
        val id: String,
        val category: ObjectCategory,
        var x: Float, var y: Float, var z: Float,
        var rotY: Float,
        var width: Float, var depth: Float, var height: Float,
        var colorHex: String, var secHex: String,
        var roughness: Float, var confidence: Float,
        var obsCount: Int, var roomName: String,
    ) {
        fun refine(nx: Float, ny: Float, nz: Float, nw: Float, nh: Float, newHex: String, newConf: Float) {
            val prevW = obsCount.toFloat().coerceAtMost(20f)
            val total = prevW + 1f
            x = (x * prevW + nx) / total
            y = (y * prevW + ny) / total
            z = (z * prevW + nz) / total
            width = (width * prevW + nw) / total
            height = (height * prevW + nh) / total
            obsCount++
            confidence = max(confidence, newConf).coerceAtMost(0.98f)
            colorHex = newHex
        }

        fun toObject3D(): ScannedObject3D = ScannedObject3D(
            id = id, category = category, displayName = category.displayNamePt,
            confidence = confidence, x = round2(x), y = round2(y), z = round2(z),
            rotationYDegrees = rotY, widthMeters = round2(width),
            depthMeters = round2(depth), heightMeters = round2(height),
            roomName = roomName, detectionCount = obsCount,
            dominantColorHex = colorHex, secondaryColorHex = secHex,
            roughness = roughness, captureSource = "MALHA_3D_REFINADA",
        )
    }

    // ─── Band / Rect Stats ───────────────────────────────────────────────────

    private data class BandStats(
        val meanR: Int, val meanG: Int, val meanB: Int,
        val meanLuma: Float, val lumaStd: Float, val meanSat: Float,
        val edgeDensity: Float, val hex: String, val darkHex: String,
    )

    private fun sampleBand(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        sat: FloatArray, edgeMag: FloatArray, gw: Int, gh: Int, y0: Int, y1: Int,
    ): BandStats {
        val ys = y0.coerceIn(0, gh - 1); val ye = y1.coerceIn(ys + 1, gh)
        var sr = 0L; var sg = 0L; var sb = 0L; var sl = 0f; var ss = 0f; var se = 0f; var cnt = 0
        for (y in ys until ye) {
            for (x in 2 until gw - 2) {
                val i = y * gw + x
                sr += rArr[i]; sg += gArr[i]; sb += bArr[i]
                sl += luma[i]; ss += sat[i]; se += edgeMag[i]; cnt++
            }
        }
        if (cnt == 0) return BandStats(200, 205, 212, 0.78f, 0.08f, 0.05f, 0.04f, "#CBD5E1", "#94A3B8")
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = sl / cnt
        var vs = 0f
        for (y in ys until ye) for (x in 2 until gw - 2) { val d = luma[y * gw + x] - ml; vs += d * d }
        return BandStats(
            mr, mg, mb, ml, sqrt(vs / cnt), ss / cnt, se / cnt,
            SpatialCatalog.toColorHex(mr, mg, mb),
            SpatialCatalog.toColorHex((mr * 0.78f).toInt(), (mg * 0.78f).toInt(), (mb * 0.78f).toInt()),
        )
    }

    private fun sampleRect(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gw: Int, gh: Int, x0: Int, y0: Int, x1: Int, y1: Int,
    ): BandStats {
        val xs = x0.coerceIn(0, gw - 1); val xe = x1.coerceIn(xs + 1, gw)
        val ys = y0.coerceIn(0, gh - 1); val ye = y1.coerceIn(ys + 1, gh)
        var sr = 0L; var sg = 0L; var sb = 0L; var sl = 0f; var cnt = 0
        for (y in ys until ye) for (x in xs until xe) {
            val i = y * gw + x; sr += rArr[i]; sg += gArr[i]; sb += bArr[i]; sl += luma[i]; cnt++
        }
        if (cnt == 0) return BandStats(180, 188, 198, 0.70f, 0.08f, 0.05f, 0.05f, "#B4BCC6", "#8792A0")
        val mr = (sr / cnt).toInt(); val mg = (sg / cnt).toInt(); val mb = (sb / cnt).toInt()
        val ml = sl / cnt
        var vs = 0f
        for (y in ys until ye) for (x in xs until xe) { val d = luma[y * gw + x] - ml; vs += d * d }
        return BandStats(
            mr, mg, mb, ml, sqrt(vs / cnt), 0.1f, 0.05f,
            SpatialCatalog.toColorHex(mr, mg, mb),
            SpatialCatalog.toColorHex((mr * 0.76f).toInt(), (mg * 0.76f).toInt(), (mb * 0.76f).toInt()),
        )
    }

    private fun iou(a: RectF, b: RectF): Float {
        val l = max(a.left, b.left); val t = max(a.top, b.top)
        val r = min(a.right, b.right); val bt = min(a.bottom, b.bottom)
        if (r <= l || bt <= t) return 0f
        val inter = (r - l) * (bt - t)
        val union = max(0f, a.width()) * max(0f, a.height()) + max(0f, b.width()) * max(0f, b.height()) - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        private const val GRID_W = 72
        private const val GRID_H = 96
        private const val TERRAIN_WINDOW = 8

        private fun progressiveConfidence(obsCount: Int, baseConf: Float): Float =
            (1f - (1f - baseConf.coerceIn(0.28f, 0.78f)) * 0.80f.pow((obsCount - 1).coerceAtLeast(0).toFloat()))
                .coerceIn(0.35f, 0.98f)

        private fun subdivisionsFor(obsCount: Int): Int = when {
            obsCount >= 7 -> 4
            obsCount >= 3 -> 3
            else -> 2
        }

        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    }
}
