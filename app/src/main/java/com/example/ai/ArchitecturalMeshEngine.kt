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
import kotlin.math.cos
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
 * Includes optional perspective [quadNorm] vertices (4 corners: TL, TR, BR, BL) so walls,
 * floors, corners (quinas), and stairs conform to real 3D camera perspective.
 */
data class MeshPatchOverlay(
    val id: String,
    val labelPt: String,
    val boxNorm: RectF,
    val quadNorm: List<Pair<Float, Float>> = emptyList(),
    val subdivisions: Int,          // 2 = draft, 3 = refining, 4 = high-precision mesh
    val observationCount: Int,
    val confidence: Float,
    val colorHex: String,
    val structureTag: String,       // "PAREDE", "QUINA", "MURETA", "PISO", "TERRENO", "PORTA", "JANELA", "ESCADA", "TELHADO", "FACHADA"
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
    val seamCorners: List<VideoSeamCorner>,
    val refinedFloors: List<CapturedPlaneSegment>,
    val refinedWalls: List<CapturedPlaneSegment>,
    val refinedStructures: List<ScannedObject3D>,
    val pointCloud: List<Point3D>,
    val visualForwardMeters: Float,
    val sceneHintPt: String,
)

/**
 * Terrain-first, architecture-only, progressive 3D mesh reconstruction engine (100% offline).
 * Furniture/object detection is disabled so compute focuses 100% on:
 * 1. Terrain/environment classification: Garagem, Corredor, Área com Escada, Ambiente Interno, Externo/Terreno, Fachada/Prédio, Telhado.
 * 2. Architectural geometry: Quinas (corners), Degraus/Escadas, Paredes, Muretas, Portas/Portões, Janelas, Telhados, Prédios.
 * 3. True progressive convergence: fuses nearby coplanar segments instead of duplicating parallel walls,
 *    requires multi-frame confirmation before locking 3D geometry, and prunes transient ghosts so
 *    reprocessing continuously sharpens and cleans the 3D model.
 */
class ArchitecturalMeshEngine {

    private val videoMapper = VideoSpatialMapper()

    private val terrainHistory = ArrayDeque<TerrainType>()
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
                if (gx > 0.032f && gy > 0.032f && abs(gx - gy) < 0.08f) {
                    diagEdge[i] = (gx + gy) * 0.5f
                }
                if (y in (gh * 0.10f).toInt()..(gh * 0.86f).toInt()) colVertEdge[x] += gx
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
        val roofCandidate = detectRoof(rArr, gArr, bArr, luma, diagEdge, gw, gh, skyRatio, pitchDegrees)
        val stairsResult = detectStepsAndStairs(rArr, gArr, bArr, luma, gradY, rowHorizEdge, gw, gh, pitchDegrees)
        val garageSignal = detectGarageSignal(rArr, gArr, bArr, luma, gradY, rowHorizEdge, gw, gh, lowerBand, midBand, upperBand, base3D.rayHits, skyRatio)
        val windows = detectWindowsMulti(rArr, gArr, bArr, luma, gradX, gradY, gw, gh, midBand.meanLuma, zoomRatio)
        val lowWallCandidate = detectLowWallMureta(rArr, gArr, bArr, luma, gradY, rowHorizEdge, gw, gh, skyRatio, pitchDegrees)
        val doorCandidate = detectDoorSharp(rArr, gArr, bArr, luma, gradX, gradY, colVertEdge, gw, gh, midBand, zoomRatio)
        val corners = detectCornersQuinas(
            rArr = rArr, gArr = gArr, bArr = bArr, luma = luma,
            gradX = gradX, colVertEdge = colVertEdge, gw = gw, gh = gh,
            seamCorners = base3D.seamCorners, rayHits = base3D.rayHits,
        )

        val facadeCandidate = if ((skyRatio > 0.08f || hasOutdoorGround || windows.size >= 2) && windows.size >= 2) {
            buildFacadeFromWindows(windows, rArr, gArr, bArr, luma, gw, gh)
        } else null

        val leftOpen = base3D.rayHits.take(3).any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val centerOpen = base3D.rayHits.drop(3).take(5).any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val rightOpen = base3D.rayHits.takeLast(3).any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val hasLTurnCorridor = base3D.seamCorners.any { it.kind == "L_CURVA" }

        val frameTerrain = when {
            stairsResult != null && stairsResult.stepCount >= 3 && stairsResult.suggestion.confidence >= 0.56f -> TerrainType.STAIRWELL
            facadeCandidate != null -> TerrainType.BUILDING_FACADE
            roofCandidate != null && skyRatio > 0.08f -> TerrainType.ROOF_TERRACE
            garageSignal.isGarage -> TerrainType.GARAGE
            base3D.corridorSignal >= 0.45f || (centerOpen && (!leftOpen || !rightOpen)) || hasLTurnCorridor -> TerrainType.CORRIDOR
            skyRatio > 0.16f || (hasOutdoorGround && skyRatio > 0.06f) -> TerrainType.OUTDOOR_TERRAIN
            else -> TerrainType.INDOOR_ROOM
        }
        terrainHistory.addLast(frameTerrain)
        while (terrainHistory.size > TERRAIN_WINDOW) terrainHistory.removeFirst()

        val dominantTerrain = terrainHistory.groupingBy { it }.eachCount().maxByOrNull { it.value }
        val terrainType = dominantTerrain?.key ?: frameTerrain
        val terrainConfidence = ((dominantTerrain?.value ?: 1).toFloat() / terrainHistory.size.coerceAtLeast(1)).coerceIn(0.35f, 0.99f)

        // ─────────────────────────────────────────────────────────────────────
        // STAGE 2: Architectural Suggestions + Perspective 3D Wireframe Patches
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

        // Ground / Floor / Concrete Garage Slab / Outdoor Terrain (trapezoidal perspective mesh aligned with rayHits!)
        val isOutdoor = terrainType == TerrainType.OUTDOOR_TERRAIN ||
            terrainType == TerrainType.BUILDING_FACADE ||
            terrainType == TerrainType.ROOF_TERRACE
        if (pitchDegrees < 24f) {
            val leftSeamY = (base3D.rayHits.take(3).map { it.seamNormY }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.62f).coerceIn(0.38f, 0.80f)
            val rightSeamY = (base3D.rayHits.takeLast(3).map { it.seamNormY }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0.62f).coerceIn(0.38f, 0.80f)
            val floorTop = min(leftSeamY, rightSeamY)
            val fBox = RectF(0.05f, floorTop, 0.95f, 0.95f)
            val fQuad = listOf(
                0.16f to leftSeamY,
                0.84f to rightSeamY,
                0.96f to 0.95f,
                0.04f to 0.95f,
            )
            val fTag = if (isOutdoor) "TERRENO" else "PISO"
            val fLabel = when {
                isOutdoor -> "Terreno"
                terrainType == TerrainType.GARAGE -> "Piso Garagem"
                else -> "Piso"
            }
            val fKey = "patch_${fTag}_${(camX / 1.8f).roundToInt()}_${(camZ / 1.8f).roundToInt()}"
            val obs = bumpObs(fKey)
            val conf = progressiveConfidence(obs, 0.56f)
            suggestions += LiveSceneSuggestion(
                id = fKey, labelPt = fLabel, category = ObjectCategory.UNKNOWN, surfaceKind = SurfaceKind.FLOOR,
                confidence = conf, boxNorm = fBox, dominantColorHex = lowerBand.hex, secondaryColorHex = lowerBand.darkHex,
                roughness = if (isOutdoor) 0.88f else 0.68f, stabilityFrames = obs,
            )
            rawPatches += MeshPatchOverlay(
                id = fKey, labelPt = fLabel, boxNorm = fBox, quadNorm = fQuad, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = lowerBand.hex, structureTag = fTag,
            )
        }

        // Wall perspective mesh directly conforming to the detected rayHits floor-wall seam!
        if (pitchDegrees in -26f..34f && skyRatio < 0.66f && lowWallCandidate == null && facadeCandidate == null) {
            val wallHits = base3D.rayHits.filter { !it.isOpenCorridor }
            val leftW = wallHits.firstOrNull() ?: base3D.rayHits.firstOrNull()
            val rightW = wallHits.lastOrNull() ?: base3D.rayHits.lastOrNull()
            val bLY = (leftW?.seamNormY ?: 0.58f).coerceIn(0.34f, 0.78f)
            val bRY = (rightW?.seamNormY ?: 0.58f).coerceIn(0.34f, 0.78f)
            val tLY = (bLY - 0.36f).coerceIn(0.08f, bLY - 0.14f)
            val tRY = (bRY - 0.36f).coerceIn(0.08f, bRY - 0.14f)
            val lx = (leftW?.normX ?: 0.08f).coerceIn(0.04f, 0.35f)
            val rx = (rightW?.normX ?: 0.92f).coerceIn(0.65f, 0.96f)
            val wBox = RectF(lx, min(tLY, tRY), rx, max(bLY, bRY))
            val wQuad = listOf(lx to tLY, rx to tRY, rx to bRY, lx to bLY)
            val cardinal = Object3DTracker.snapToCardinal(yawDegrees).side
            val wKey = "patch_PAREDE_${cardinal}_${(camX / 1.4f).roundToInt()}_${(camZ / 1.4f).roundToInt()}"
            val obs = bumpObs(wKey)
            val conf = progressiveConfidence(obs, 0.54f)
            suggestions += LiveSceneSuggestion(
                id = wKey, labelPt = "Parede", category = ObjectCategory.UNKNOWN, surfaceKind = SurfaceKind.WALL,
                confidence = conf, boxNorm = wBox, dominantColorHex = midBand.hex, secondaryColorHex = midBand.darkHex,
                roughness = 0.78f, stabilityFrames = obs,
            )
            rawPatches += MeshPatchOverlay(
                id = wKey, labelPt = "Parede", boxNorm = wBox, quadNorm = wQuad, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = midBand.hex, structureTag = "PAREDE",
            )
        }

        // Quinas (Dihedral Wall / Building Corners)
        corners.forEachIndexed { idx, cn ->
            val yawBin = ((yawDegrees + (cn.boxNorm.centerX() - 0.5f) * fovH) / 30f).roundToInt()
            val key = "qn_${(camX / 1.4f).roundToInt()}_${(camZ / 1.4f).roundToInt()}_$yawBin"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, cn.confidence)
            suggestions += cn.copy(id = "${key}_$idx", confidence = conf, stabilityFrames = obs)
            val cx = cn.boxNorm.centerX()
            val topY = cn.boxNorm.top
            val botY = cn.boxNorm.bottom
            // Wing perspective quad centered along the vertical corner crease
            val wingSpread = 0.08f
            val wingLift = 0.03f
            val qQuad = listOf(
                (cx - wingSpread).coerceIn(0.02f, 0.98f) to (topY - wingLift).coerceIn(0.04f, 0.8f),
                (cx + wingSpread).coerceIn(0.02f, 0.98f) to (topY - wingLift).coerceIn(0.04f, 0.8f),
                (cx + wingSpread).coerceIn(0.02f, 0.98f) to (botY + wingLift).coerceIn(0.2f, 0.94f),
                (cx - wingSpread).coerceIn(0.02f, 0.98f) to (botY + wingLift).coerceIn(0.2f, 0.94f),
            )
            rawPatches += MeshPatchOverlay(
                id = "${key}_$idx", labelPt = "Quina", boxNorm = cn.boxNorm, quadNorm = qQuad,
                subdivisions = subdivisionsFor(obs), observationCount = obs, confidence = conf,
                colorHex = cn.dominantColorHex, structureTag = "QUINA",
            )
            if (obs >= 2) {
                val cornerRay = base3D.rayHits.minByOrNull { abs(it.normX - cx) }
                val estDist = cornerRay?.distanceMeters?.takeIf { !cornerRay.isOpenCorridor }?.coerceIn(0.8f, 3.8f) ?: 2.15f
                upsertStructure(
                    key = key, cat = ObjectCategory.CORNER, boxNorm = cn.boxNorm,
                    camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                    tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = estDist, yFloor = 0f,
                    colorHex = cn.dominantColorHex, secHex = cn.secondaryColorHex,
                    rough = 0.78f, conf = conf, roomName = activeRoom, nowMs = nowMs,
                )
            }
        }

        // Mureta (Low wall / parapet)
        lowWallCandidate?.let { lw ->
            val key = "lw_${(camX / 1.5f).roundToInt()}_${(camZ / 1.5f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, lw.confidence)
            suggestions += lw.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Mureta", boxNorm = lw.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = lw.dominantColorHex, structureTag = "MURETA",
            )
            upsertStructure(
                key = key, cat = ObjectCategory.LOW_WALL, boxNorm = lw.boxNorm,
                camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 2.15f, yFloor = 0f,
                colorHex = lw.dominantColorHex, secHex = lw.secondaryColorHex,
                rough = 0.80f, conf = conf, roomName = activeRoom, nowMs = nowMs,
            )
        }

        // Degraus & Escadas (supports 2+ steps!)
        stairsResult?.let { sr ->
            val st = sr.suggestion
            val key = "st_${(camX / 1.6f).roundToInt()}_${(camZ / 1.6f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, st.confidence)
            val label = if (sr.stepCount <= 3) "Degraus (${sr.stepCount})" else "Escada (${sr.stepCount})"
            suggestions += st.copy(id = key, labelPt = label, confidence = conf, stabilityFrames = obs)
            val sQuad = listOf(
                (st.boxNorm.left + 0.08f) to st.boxNorm.top,
                (st.boxNorm.right - 0.08f) to st.boxNorm.top,
                st.boxNorm.right to st.boxNorm.bottom,
                st.boxNorm.left to st.boxNorm.bottom,
            )
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = label, boxNorm = st.boxNorm, quadNorm = sQuad,
                subdivisions = sr.stepCount.coerceIn(2, 6), observationCount = obs,
                confidence = conf, colorHex = st.dominantColorHex, structureTag = "ESCADA",
            )
            val stepHeightM = (sr.stepCount * 0.18f).coerceIn(0.24f, 3.20f)
            upsertStructure(
                key = key, cat = ObjectCategory.STAIRS, boxNorm = st.boxNorm,
                camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 2.25f, yFloor = 0f,
                colorHex = st.dominantColorHex, secHex = st.secondaryColorHex,
                rough = 0.74f, conf = conf, roomName = activeRoom, nowMs = nowMs,
                overrideHeightMeters = stepHeightM,
            )
        }

        // Portão de Garagem (when slatted garage gate is observed)
        garageSignal.gateSuggestion?.let { gs ->
            val key = "gar_${(camX / 2.0f).roundToInt()}_${(camZ / 2.0f).roundToInt()}_${Object3DTracker.snapToCardinal(yawDegrees).side}"
            val obs = bumpObs(key)
            val conf = progressiveConfidence(obs, gs.confidence)
            suggestions += gs.copy(id = key, confidence = conf, stabilityFrames = obs)
            rawPatches += MeshPatchOverlay(
                id = key, labelPt = "Portão Garagem", boxNorm = gs.boxNorm, subdivisions = subdivisionsFor(obs),
                observationCount = obs, confidence = conf, colorHex = gs.dominantColorHex, structureTag = "PORTA",
            )
            if (obs >= 2) {
                upsertStructure(
                    key = key, cat = ObjectCategory.DOOR, boxNorm = gs.boxNorm,
                    camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                    tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 2.70f, yFloor = 0f,
                    colorHex = gs.dominantColorHex, secHex = gs.secondaryColorHex,
                    rough = 0.55f, conf = conf, roomName = activeRoom, nowMs = nowMs,
                    overrideWidthMeters = 2.65f, overrideHeightMeters = 2.20f,
                )
            }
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
                camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 3.20f, yFloor = 2.45f,
                colorHex = rf.dominantColorHex, secHex = rf.secondaryColorHex,
                rough = 0.72f, conf = conf, roomName = activeRoom, nowMs = nowMs,
            )
        }

        // Porta (Door)
        if (garageSignal.gateSuggestion == null) {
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
                        camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                        tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 2.10f, yFloor = 0f,
                        colorHex = dr.dominantColorHex, secHex = dr.secondaryColorHex,
                        rough = dr.roughness, conf = conf, roomName = activeRoom, nowMs = nowMs,
                    )
                }
            }
        }

        // Janelas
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
                    camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                    tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 2.40f, yFloor = 1.05f,
                    colorHex = win.dominantColorHex, secHex = win.secondaryColorHex,
                    rough = 0.20f, conf = conf, roomName = activeRoom, nowMs = nowMs,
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
                camX = camX, camZ = camZ, yawDeg = yawDegrees, fovH = fovH,
                tanHalfH = tanHalfH, tanHalfV = tanHalfV, estDist = 4.20f, yFloor = 0f,
                colorHex = fc.dominantColorHex, secHex = fc.secondaryColorHex,
                rough = 0.82f, conf = conf, roomName = activeRoom, nowMs = nowMs,
            )
        }

        // ─────────────────────────────────────────────────────────────────────
        // STAGE 3: Progressive Spatial Fusion + Ghost Pruning (Strictly Converges!)
        // ─────────────────────────────────────────────────────────────────────
        val floorTag = if (isOutdoor) "TERRENO" else "PISO"
        base3D.floorTiles.forEach { tile ->
            val prev = floorAccum[tile.id]
            if (prev == null) {
                floorAccum[tile.id] = PlaneAccumulator.from(tile, floorTag, initialConf = 0.44f, nowMs = nowMs)
            } else {
                prev.refine(tile, tag = floorTag, nowMs = nowMs, clampShift = false)
            }
        }

        base3D.wallSegments.forEach { wall ->
            val wallTag = when {
                lowWallCandidate != null -> "MURETA"
                facadeCandidate != null -> "FACHADA"
                else -> "PAREDE"
            }
            val adjusted = if (wallTag == "MURETA") wall.copy(heightMeters = 1.05f, centerY = 0.525f) else wall
            // Spatially fuse into any nearby coplanar wall instead of creating double/triple phantom walls!
            val match = wallAccum[wall.id] ?: findCoplanarWallAccumulator(adjusted)
            if (match == null) {
                wallAccum[wall.id] = PlaneAccumulator.from(adjusted, wallTag, initialConf = 0.36f, nowMs = nowMs)
            } else {
                match.refine(adjusted, tag = wallTag, nowMs = nowMs, clampShift = true)
            }
        }

        // Prune stale single-frame ghost walls & unconfirmed structures (> 4.5s unseen)
        pruneUnconfirmedAccumulators(nowMs)

        // Smooth wireframe patch boxes + perspective quads using EMA so overlay glides cleanly
        val smoothedPatches = rawPatches.map { p ->
            val prev = prevPatches.firstOrNull { it.structureTag == p.structureTag && iou(it.boxNorm, p.boxNorm) > 0.22f }
            if (prev != null) {
                val a = 0.40f
                val smoothedQuad = if (p.quadNorm.size == 4 && prev.quadNorm.size == 4) {
                    p.quadNorm.indices.map { i ->
                        (prev.quadNorm[i].first * (1f - a) + p.quadNorm[i].first * a) to
                            (prev.quadNorm[i].second * (1f - a) + p.quadNorm[i].second * a)
                    }
                } else p.quadNorm
                p.copy(
                    boxNorm = RectF(
                        prev.boxNorm.left * (1f - a) + p.boxNorm.left * a,
                        prev.boxNorm.top * (1f - a) + p.boxNorm.top * a,
                        prev.boxNorm.right * (1f - a) + p.boxNorm.right * a,
                        prev.boxNorm.bottom * (1f - a) + p.boxNorm.bottom * a,
                    ),
                    quadNorm = smoothedQuad,
                )
            } else p
        }
        prevPatches.clear()
        prevPatches.addAll(smoothedPatches)

        // Only export confirmed walls (>= 2 obs) and confirmed structures (>= 2 obs) to the 2D/3D model!
        val confirmedWalls = wallAccum.values.filter { it.obsCount >= 2 }.map { it.toSegment() }
        val confirmedFloors = floorAccum.values.map { it.toSegment() }
        val confirmedStructs = structAccum.values.filter { it.obsCount >= 2 }.map { it.toObject3D() }

        val avgWallConf = wallAccum.values.filter { it.obsCount >= 2 }.map { it.confidence }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0f
        val avgFloorConf = floorAccum.values.map { it.confidence }.average().takeIf { !it.isNaN() }?.toFloat() ?: 0f
        val globalRefinement = ((avgWallConf * 0.6f + avgFloorConf * 0.4f) * 100f).roundToInt().coerceIn(0, 100)
        val totalCells = confirmedFloors.size + confirmedWalls.size + confirmedStructs.size
        val buildings = confirmedStructs.count { it.category == ObjectCategory.FACADE }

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
            meshPatches = smoothedPatches.take(8),
            rayHits = base3D.rayHits,
            seamCorners = base3D.seamCorners,
            refinedFloors = confirmedFloors,
            refinedWalls = confirmedWalls,
            refinedStructures = confirmedStructs,
            pointCloud = base3D.pointCloud,
            visualForwardMeters = base3D.visualForwardMeters,
            sceneHintPt = hint,
        )
    }

    /**
     * Finds an existing coplanar wall segment with the same orientation within 0.65m perpendicular
     * and overlapping/adjacent along its axis so moving the camera FUSES & REFINES walls cleanly
     * instead of stacking duplicate parallel walls.
     */
    private fun findCoplanarWallAccumulator(candidate: CapturedPlaneSegment): PlaneAccumulator? {
        val candHoriz = candidate.rotationYDegrees < 45f || candidate.rotationYDegrees > 135f
        var best: PlaneAccumulator? = null
        var bestScore = Float.MAX_VALUE
        for (acc in wallAccum.values) {
            val accHoriz = acc.rotY < 45f || acc.rotY > 135f
            if (accHoriz != candHoriz) continue

            val perpDist = if (candHoriz) abs(acc.cz - candidate.centerZ) else abs(acc.cx - candidate.centerX)
            if (perpDist > 0.65f) continue

            val alongDist = if (candHoriz) abs(acc.cx - candidate.centerX) else abs(acc.cz - candidate.centerZ)
            val maxAlongGap = (acc.w + candidate.widthMeters) * 0.5f + 0.42f
            if (alongDist > maxAlongGap) continue

            val score = perpDist + alongDist * 0.25f
            if (score < bestScore) {
                bestScore = score
                best = acc
            }
        }
        return best
    }

    private fun pruneUnconfirmedAccumulators(nowMs: Long) {
        val wallIt = wallAccum.entries.iterator()
        while (wallIt.hasNext()) {
            val e = wallIt.next()
            if (e.value.obsCount == 1 && nowMs - e.value.lastSeenMs > 4200L) {
                wallIt.remove()
            }
        }
        val structIt = structAccum.entries.iterator()
        while (structIt.hasNext()) {
            val e = structIt.next()
            if (e.value.obsCount == 1 && nowMs - e.value.lastSeenMs > 4800L) {
                structIt.remove()
            }
        }
    }

    // ─── High-Precision Architectural Detectors ────────────────────────────────

    /**
     * Detects vertical dihedral corners ("Quinas") where two walls or exterior building faces meet:
     * Combines strong continuous vertical column gradient peaks + left-vs-right face shading contrast
     * + cross-validation with VideoSpatialMapper seam corner vertices.
     */
    private fun detectCornersQuinas(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradX: FloatArray, colVertEdge: FloatArray, gw: Int, gh: Int,
        seamCorners: List<VideoSeamCorner>, rayHits: List<VideoRayHit>,
    ): List<LiveSceneSuggestion> {
        val xMin = (gw * 0.12f).toInt()
        val xMax = (gw * 0.88f).toInt()
        val avgEdge = colVertEdge.slice(xMin..xMax).average().toFloat().coerceAtLeast(0.01f)

        val peaks = mutableListOf<Int>()
        for (x in xMin + 2..xMax - 2) {
            val v = colVertEdge[x]
            if (v > avgEdge * 1.48f && v >= colVertEdge[x - 1] && v >= colVertEdge[x + 1] &&
                v >= colVertEdge[x - 2] && v >= colVertEdge[x + 2]
            ) {
                if (peaks.isEmpty() || x - peaks.last() >= 8) {
                    peaks.add(x)
                } else if (v > colVertEdge[peaks.last()]) {
                    peaks[peaks.lastIndex] = x
                }
            }
        }

        val yTop = (gh * 0.14f).toInt()
        val yBot = (gh * 0.72f).toInt()
        val spanY = (yBot - yTop + 1).coerceAtLeast(1)
        val found = mutableListOf<LiveSceneSuggestion>()

        for (px in peaks) {
            var vertHits = 0
            for (y in yTop..yBot) {
                val gxMax = max(gradX[y * gw + px], max(gradX[y * gw + px - 1], gradX[y * gw + px + 1]))
                if (gxMax > 0.036f) vertHits++
            }
            val continuity = vertHits.toFloat() / spanY
            if (continuity < 0.42f) continue

            // Cosine shading difference between left wall face and right wall face at the corner!
            val leftFace = sampleRect(rArr, gArr, bArr, luma, gw, gh, (px - 10).coerceAtLeast(1), yTop + 4, (px - 2).coerceAtLeast(2), yBot - 4)
            val rightFace = sampleRect(rArr, gArr, bArr, luma, gw, gh, (px + 2).coerceAtMost(gw - 2), yTop + 4, (px + 10).coerceAtMost(gw - 1), yBot - 4)
            val lumaContrast = abs(leftFace.meanLuma - rightFace.meanLuma)
            val colorContrast = abs(leftFace.meanR - rightFace.meanR) + abs(leftFace.meanG - rightFace.meanG) + abs(leftFace.meanB - rightFace.meanB)

            val normX = px.toFloat() / gw
            val matchingSeamCorner = seamCorners.minByOrNull { abs(it.normX - normX) }?.takeIf { abs(it.normX - normX) < 0.14f }
            if (lumaContrast < 0.042f && colorContrast < 16 && matchingSeamCorner == null) continue

            val raySeamY = rayHits.minByOrNull { abs(it.normX - normX) }?.seamNormY?.coerceIn(0.45f, 0.85f) ?: 0.72f
            val box = RectF(
                (normX - 0.055f).coerceIn(0.04f, 0.88f),
                0.14f,
                (normX + 0.055f).coerceIn(0.12f, 0.96f),
                raySeamY,
            )
            val seamBoost = if (matchingSeamCorner != null) 0.16f else 0f
            val conf = (0.50f + continuity * 0.24f + lumaContrast.coerceAtMost(0.22f) * 0.7f + seamBoost).coerceIn(0.52f, 0.92f)
            found += LiveSceneSuggestion(
                id = "arch_corner_$px",
                labelPt = "Quina",
                category = ObjectCategory.CORNER,
                surfaceKind = SurfaceKind.WALL,
                confidence = conf,
                boxNorm = box,
                dominantColorHex = leftFace.hex,
                secondaryColorHex = rightFace.hex,
                roughness = 0.78f,
            )
        }

        // If optical seam corner was clear even without strong texture shading, still emit the top seam corner
        if (found.isEmpty() && seamCorners.isNotEmpty()) {
            val sc = seamCorners.first()
            val normX = sc.normX.coerceIn(0.08f, 0.92f)
            val bot = sc.seamNormY.coerceIn(0.42f, 0.84f)
            val midColor = sampleRect(rArr, gArr, bArr, luma, gw, gh, ((normX - 0.06f) * gw).toInt(), (gh * 0.25f).toInt(), ((normX + 0.06f) * gw).toInt(), (bot * gh).toInt())
            found += LiveSceneSuggestion(
                id = "arch_seam_corner",
                labelPt = "Quina",
                category = ObjectCategory.CORNER,
                surfaceKind = SurfaceKind.WALL,
                confidence = 0.60f,
                boxNorm = RectF((normX - 0.05f).coerceAtLeast(0.04f), (bot - 0.42f).coerceAtLeast(0.10f), (normX + 0.05f).coerceAtMost(0.96f), bot),
                dominantColorHex = midColor.hex,
                secondaryColorHex = midColor.darkHex,
                roughness = 0.78f,
            )
        }

        return found.sortedByDescending { it.confidence }.take(2)
    }

    private data class StairsDetectionResult(
        val suggestion: LiveSceneSuggestion,
        val stepCount: Int,
    )

    /**
     * Detects BOTH 2–3 Degraus (steps/curbs/porch risers) AND 4+ full Escada flights,
     * handling perspective foreshortening where upper steps appear progressively narrower in screen Y.
     */
    private fun detectStepsAndStairs(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradY: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int, pitchDeg: Float,
    ): StairsDetectionResult? {
        if (pitchDeg > 22f || pitchDeg < -68f) return null
        val yStart = (gh * 0.22f).toInt()
        val yEnd = (gh * 0.92f).toInt()
        val avgRow = rowHorizEdge.slice(yStart..yEnd).average().toFloat().coerceAtLeast(0.01f)

        val peaks = mutableListOf<Int>()
        for (y in yStart + 2..yEnd - 2) {
            val v = rowHorizEdge[y]
            if (v > avgRow * 1.28f && v >= rowHorizEdge[y - 1] && v >= rowHorizEdge[y + 1] &&
                v >= rowHorizEdge[y - 2] && v >= rowHorizEdge[y + 2]
            ) {
                if (peaks.isEmpty() || y - peaks.last() >= 4) {
                    peaks.add(y)
                } else if (v > rowHorizEdge[peaks.last()]) {
                    peaks[peaks.lastIndex] = y
                }
            }
        }
        if (peaks.size < 2) return null

        // Filter peaks that genuinely span horizontally across the step width
        val validPeaks = peaks.filter { py ->
            var hits = 0
            for (x in (gw * 0.14f).toInt() until (gw * 0.86f).toInt()) {
                if (gradY[py * gw + x] > 0.036f) hits++
            }
            hits >= gw * 0.26f
        }
        if (validPeaks.size < 2) return null

        // Find longest sub-sequence with realistic perspective step spacing (4..28 rows)
        // Perspective rule: upper gaps <= lower gaps * 1.45 + 2 (steps compress slightly toward horizon!)
        var bestSeq = mutableListOf<Int>()
        for (start in validPeaks.indices) {
            val seq = mutableListOf(validPeaks[start])
            for (j in start + 1 until validPeaks.size) {
                val gap = validPeaks[j] - seq.last()
                if (gap !in 4..28) continue
                if (seq.size >= 2) {
                    val prevGap = seq.last() - seq[seq.size - 2]
                    // Upper gap (smaller Y -> prevGap) must not wildly exceed lower gap (larger Y -> gap)
                    if (prevGap > gap * 1.55f + 3f && gap > prevGap * 1.65f + 3f) continue
                }
                seq.add(validPeaks[j])
            }
            if (seq.size > bestSeq.size) bestSeq = seq
        }
        if (bestSeq.size < 2) return null

        // Verify riser/tread alternating luminance contrast between step edges
        var contrastPairs = 0
        for (k in 0 until bestSeq.lastIndex) {
            val yA = bestSeq[k]; val yB = bestSeq[k + 1]
            val midY = (yA + yB) / 2
            val above = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, yA.coerceAtLeast(1), midY.coerceAtLeast(yA + 1))
            val below = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, midY, yB.coerceAtMost(gh - 1))
            if (abs(above.meanLuma - below.meanLuma) > 0.025f || rowHorizEdge[yA] > avgRow * 1.45f) {
                contrastPairs++
            }
        }
        if (bestSeq.size == 2 && contrastPairs == 0) return null
        if (bestSeq.size >= 3 && contrastPairs < 2) return null

        val topNorm = (bestSeq.first().toFloat() / gh).coerceIn(0.18f, 0.78f)
        val botNorm = (bestSeq.last().toFloat() / gh).coerceIn(topNorm + 0.10f, 0.94f)
        val box = RectF(0.14f, topNorm, 0.86f, botNorm)
        val stBand = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, bestSeq.first(), bestSeq.last())
        val stepCnt = bestSeq.size.coerceIn(2, 14)
        val conf = when {
            stepCnt >= 4 -> (0.58f + (stepCnt - 3) * 0.055f).coerceIn(0.58f, 0.92f)
            else -> (0.53f + contrastPairs * 0.06f).coerceIn(0.53f, 0.76f)
        }
        val sug = LiveSceneSuggestion(
            id = "arch_stairs",
            labelPt = if (stepCnt <= 3) "Degraus" else "Escada",
            category = ObjectCategory.STAIRS,
            surfaceKind = SurfaceKind.OBJECT,
            confidence = conf,
            boxNorm = box,
            dominantColorHex = stBand.hex,
            secondaryColorHex = stBand.darkHex,
            roughness = 0.74f,
        )
        return StairsDetectionResult(suggestion = sug, stepCount = stepCnt)
    }

    private data class GarageSignal(
        val isGarage: Boolean,
        val gateSuggestion: LiveSceneSuggestion?,
    )

    /**
     * Detects Garage terrain & slatted garage doors (Portão basculante/enrolar):
     * - Neutral low-saturation concrete/cement/epoxy floor (saturation < 0.20, luma 0.20..0.72)
     * - EITHER wide bay between walls OR periodic slatted horizontal garage gate ribs OR bright exterior portal framed by darker garage bay.
     */
    private fun detectGarageSignal(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradY: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int,
        lowerBand: BandStats, midBand: BandStats, upperBand: BandStats,
        rayHits: List<VideoRayHit>, skyRatio: Float,
    ): GarageSignal {
        val concreteFloor = lowerBand.meanSat < 0.20f && lowerBand.meanLuma in 0.20f..0.74f && lowerBand.edgeDensity < 0.095f
        val leftDist = rayHits.take(3).minOfOrNull { it.distanceMeters } ?: 3f
        val rightDist = rayHits.takeLast(3).minOfOrNull { it.distanceMeters } ?: 3f
        val wideBay = (leftDist + rightDist) >= 2.65f && leftDist < 3.5f && rightDist < 3.5f

        // Detect periodic slatted horizontal ribs of a garage gate across >= 52% screen width in upper-mid frame
        val gTop = (gh * 0.14f).toInt()
        val gBot = (gh * 0.62f).toInt()
        val avgRow = rowHorizEdge.slice(gTop..gBot).average().toFloat().coerceAtLeast(0.01f)
        val slats = mutableListOf<Int>()
        for (y in gTop + 1..gBot - 1) {
            if (rowHorizEdge[y] > avgRow * 1.25f && rowHorizEdge[y] >= rowHorizEdge[y - 1] && rowHorizEdge[y] >= rowHorizEdge[y + 1]) {
                var spanHits = 0
                for (x in (gw * 0.16f).toInt() until (gw * 0.84f).toInt()) {
                    if (gradY[y * gw + x] > 0.032f) spanHits++
                }
                if (spanHits > gw * 0.44f && (slats.isEmpty() || y - slats.last() >= 3)) {
                    slats.add(y)
                }
            }
        }
        val hasSlattedGate = slats.size >= 4 && midBand.meanSat < 0.28f && skyRatio < 0.10f
        val brightPortalAhead = upperBand.meanLuma < 0.42f && rayHits.drop(3).take(5).any { it.isOpenCorridor } &&
            midBand.meanLuma > upperBand.meanLuma + 0.18f && concreteFloor

        val isGarage = (concreteFloor && hasSlattedGate) || (concreteFloor && wideBay && brightPortalAhead) || (hasSlattedGate && slats.size >= 5)
        val gateSug = if (hasSlattedGate) {
            val box = RectF(0.10f, (slats.first().toFloat() / gh).coerceIn(0.10f, 0.40f), 0.90f, (slats.last().toFloat() / gh).coerceIn(0.48f, 0.78f))
            LiveSceneSuggestion(
                id = "arch_garage_gate",
                labelPt = "Portão Garagem",
                category = ObjectCategory.DOOR,
                surfaceKind = SurfaceKind.WALL,
                confidence = (0.58f + (slats.size - 3) * 0.05f).coerceIn(0.58f, 0.88f),
                boxNorm = box,
                dominantColorHex = midBand.hex,
                secondaryColorHex = midBand.darkHex,
                roughness = 0.55f,
            )
        } else null

        return GarageSignal(isGarage = isGarage, gateSuggestion = gateSug)
    }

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
        val isAsphalt = lower.meanLuma < 0.40f && lower.edgeDensity > 0.065f && lower.meanSat < 0.16f
        val isDirtOrStone = lower.meanR > lower.meanB * 1.24f && lower.edgeDensity > 0.075f
        return isGrass || isAsphalt || isDirtOrStone
    }

    private fun detectLowWallMureta(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        gradY: FloatArray, rowHorizEdge: FloatArray, gw: Int, gh: Int,
        skyRatio: Float, pitchDeg: Float,
    ): LiveSceneSuggestion? {
        if (pitchDeg < -26f || pitchDeg > 24f) return null
        val yStart = (gh * 0.34f).toInt()
        val yEnd = (gh * 0.68f).toInt()
        val avgRow = rowHorizEdge.slice(yStart..yEnd).average().toFloat().coerceAtLeast(0.01f)
        val capRow = (yStart..yEnd).maxByOrNull { rowHorizEdge[it] } ?: return null
        if (rowHorizEdge[capRow] < avgRow * 1.85f) return null

        var spanHits = 0
        for (x in (gw * 0.08f).toInt() until (gw * 0.92f).toInt()) {
            val strength = gradY[capRow * gw + x] + gradY[(capRow + 1).coerceAtMost(gh - 1) * gw + x]
            if (strength > 0.065f) spanHits++
        }
        val spanFrac = spanHits.toFloat() / (gw * 0.84f)
        if (spanFrac < 0.50f) return null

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

    private fun detectRoof(
        rArr: IntArray, gArr: IntArray, bArr: IntArray, luma: FloatArray,
        diagEdge: FloatArray, gw: Int, gh: Int,
        skyRatio: Float, pitchDeg: Float,
    ): LiveSceneSuggestion? {
        if (pitchDeg < -8f && skyRatio < 0.08f) return null
        val yEnd = (gh * 0.48f).toInt()
        var diagCnt = 0
        var minX = gw; var maxX = -1; var minY = yEnd; var maxY = -1
        for (y in 2 until yEnd) {
            for (x in 2 until gw - 2) {
                val d = diagEdge[y * gw + x]
                if (d > 0.045f) {
                    diagCnt++
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        val topBand = sampleBand(rArr, gArr, bArr, luma, FloatArray(gw * gh), FloatArray(gw * gh), gw, gh, 2, yEnd)
        val hasTileColor = (topBand.meanR > topBand.meanB * 1.28f && topBand.meanR > 85) ||
            (topBand.meanLuma < 0.36f && pitchDeg > 10f)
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

    // ─── Progressive Spatial Accumulation + Convergence Helpers ────────────────

    private fun upsertStructure(
        key: String, cat: ObjectCategory, boxNorm: RectF,
        camX: Float, camZ: Float, yawDeg: Float, fovH: Float,
        tanHalfH: Float, tanHalfV: Float,
        estDist: Float, yFloor: Float, colorHex: String, secHex: String,
        rough: Float, conf: Float, roomName: String, nowMs: Long,
        overrideWidthMeters: Float? = null,
        overrideHeightMeters: Float? = null,
    ) {
        val normCX = boxNorm.centerX() - 0.5f
        val objYawRad = Math.toRadians((yawDeg + normCX * fovH).toDouble())
        val ox = camX + sin(objYawRad).toFloat() * estDist
        val oz = camZ - cos(objYawRad).toFloat() * estDist
        val estW = overrideWidthMeters ?: (2f * estDist * boxNorm.width().coerceIn(0.10f, 0.92f) * tanHalfH).coerceIn(cat.minWidth, cat.maxWidth)
        val estH = overrideHeightMeters ?: (2f * estDist * boxNorm.height().coerceIn(0.10f, 0.88f) * tanHalfV).coerceIn(cat.minHeight, cat.maxHeight)
        val rotY = Object3DTracker.snapToCardinal(yawDeg).wallRotY

        // Spatial fusion: merge into ANY existing structure of same category within 0.82m!
        val mergeRadius = if (cat == ObjectCategory.CORNER) 0.58f else 0.82f
        val prev = structAccum[key] ?: structAccum.values.firstOrNull {
            it.category == cat && hypot((it.x - ox).toDouble(), (it.z - oz).toDouble()) <= mergeRadius
        }
        if (prev == null) {
            structAccum[key] = StructAccumulator(
                id = key, category = cat, x = ox, y = yFloor, z = oz, rotY = rotY,
                width = estW, depth = cat.defaultDepth, height = estH,
                colorHex = colorHex, secHex = secHex, roughness = rough,
                confidence = conf, obsCount = 1, roomName = roomName, lastSeenMs = nowMs,
            )
        } else {
            prev.refine(ox, yFloor, oz, estW, estH, colorHex, conf, nowMs)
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
        var lastSeenMs: Long,
    ) {
        fun refine(seg: CapturedPlaneSegment, tag: String, nowMs: Long, clampShift: Boolean) {
            lastSeenMs = nowMs
            // Damped Kalman-like gain: more observations -> smaller step, plus outlier clamping!
            val gain = (1f / (obsCount + 1f).coerceAtMost(14f)).coerceIn(0.08f, 0.35f)
            val dx = (seg.centerX - cx).let { if (clampShift) it.coerceIn(-0.42f, 0.42f) else it }
            val dz = (seg.centerZ - cz).let { if (clampShift) it.coerceIn(-0.42f, 0.42f) else it }
            cx += dx * gain
            cy += (seg.centerY - cy) * gain
            cz += dz * gain
            // Gradually tighten/extend wall width smoothly without wild jumps
            w += (seg.widthMeters - w).coerceIn(-0.35f, 0.45f) * gain
            h += (seg.heightMeters - h) * gain
            roughness += (seg.roughness - roughness) * gain
            lightIntensity += (seg.lightIntensity - lightIntensity) * gain

            val c = runCatching { Color.parseColor(seg.dominantColorHex ?: "#CBD5E1") }.getOrDefault(0xFFCBD5E1.toInt())
            r = (r + (Color.red(c) - r) * gain).roundToInt().coerceIn(0, 255)
            g = (g + (Color.green(c) - g) * gain).roundToInt().coerceIn(0, 255)
            b = (b + (Color.blue(c) - b) * gain).roundToInt().coerceIn(0, 255)

            if (texturePath == null && seg.texturePath != null) texturePath = seg.texturePath
            if (tag == "MURETA" || obsCount < 4) structureTag = tag

            // Recompute clean polygon from stabilized center & width
            if (kind == SurfaceKind.WALL) {
                val rad = Math.toRadians(rotY.toDouble())
                val vx = cos(rad).toFloat() * (w / 2f)
                val vz = sin(rad).toFloat() * (w / 2f)
                polygon = listOf(
                    Point2D(round2(cx - vx), round2(cz - vz)),
                    Point2D(round2(cx + vx), round2(cz + vz)),
                )
            }
            obsCount++
            confidence = progressiveConfidence(obsCount, 0.42f)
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
            fun from(seg: CapturedPlaneSegment, tag: String, initialConf: Float, nowMs: Long): PlaneAccumulator {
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
                    lastSeenMs = nowMs,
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
        var lastSeenMs: Long,
    ) {
        fun refine(nx: Float, ny: Float, nz: Float, nw: Float, nh: Float, newHex: String, newConf: Float, nowMs: Long) {
            lastSeenMs = nowMs
            val gain = (1f / (obsCount + 1f).coerceAtMost(12f)).coerceIn(0.10f, 0.35f)
            x += (nx - x).coerceIn(-0.45f, 0.45f) * gain
            y += (ny - y) * gain
            z += (nz - z).coerceIn(-0.45f, 0.45f) * gain
            width += (nw - width) * gain
            height += (nh - height) * gain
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
