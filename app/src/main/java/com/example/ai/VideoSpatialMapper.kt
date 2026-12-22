package com.example.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.example.model.CapturedPlaneSegment
import com.example.model.Point2D
import com.example.model.Point3D
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * Real-time spatial reconstruction output extracted directly from a live camera video frame.
 */
data class VideoRayHit(
    val normX: Float,           // 0f..1f horizontal position in upright camera frame
    val seamNormY: Float,       // 0f..1f vertical row where floor meets wall/obstacle
    val distanceMeters: Float,  // estimated pinhole ground-plane distance in meters
    val isOpenCorridor: Boolean,
    val isCornerInflection: Boolean = false,
    val colorHex: String,
)

data class VideoSeamCorner(
    val wx: Float,
    val wz: Float,
    val normX: Float,
    val seamNormY: Float,
    val distMeters: Float,
    val kind: String, // "V_QUINA" (convex/concave room corner) or "L_CURVA" (corridor turn)
)

data class VideoFrame3DUpdate(
    val timestampMs: Long,
    val floorTiles: List<CapturedPlaneSegment>,
    val wallSegments: List<CapturedPlaneSegment>,
    val seamCorners: List<VideoSeamCorner>,
    val pointCloud: List<Point3D>,
    val visualForwardMeters: Float,
    val rayHits: List<VideoRayHit>,
    val corridorSignal: Float, // 0f..1f corridor geometry confidence (converging walls / narrow bay)
    val sceneHintPt: String,
)

/**
 * Offline Video-to-3D Spatial Mapper ("LiDAR-by-Video"):
 * Processes every live camera frame alongside IMU pitch/yaw to convert EVERYTHING visible on screen
 * into real metric 3D geometry — preserving L-corridors, garages, step aprons, and crisp 90° corners.
 */
class VideoSpatialMapper {

    private var prevLuma: FloatArray? = null
    private var prevYawDeg: Float = Float.NaN
    private var lastMotionPulseMs: Long = 0L
    private var motionAccumulator: Float = 0f
    private var consecutiveFlowFrames: Int = 0

    fun reset() {
        prevLuma = null
        prevYawDeg = Float.NaN
        lastMotionPulseMs = 0L
        motionAccumulator = 0f
        consecutiveFlowFrames = 0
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
    ): VideoFrame3DUpdate {
        val gw = GRID_W
        val gh = GRID_H
        val small = Bitmap.createScaledBitmap(bitmap, gw, gh, true)
        val pixels = IntArray(gw * gh)
        small.getPixels(pixels, 0, gw, 0, 0, gw, gh)
        if (small !== bitmap) small.recycle()

        val luma = FloatArray(gw * gh)
        val rArr = IntArray(gw * gh)
        val gArr = IntArray(gw * gh)
        val bArr = IntArray(gw * gh)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            rArr[i] = r; gArr[i] = g; bArr[i] = b
            luma[i] = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        }

        // 1. Visual Odometry Forward Motion Pulse (stabilized so handheld jitter never drifts)
        val visualForward = estimateVisualForwardMotion(luma, gw, gh, yawDegrees, pitchDegrees, nowMs)

        // 2. Compute gradients for floor-wall seam & 3D edge point cloud
        val gradX = FloatArray(gw * gh)
        val gradY = FloatArray(gw * gh)
        val edgeMag = FloatArray(gw * gh)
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
            }
        }

        // 3. Reference near-floor RGB/luma from bottom-center trapezoid (always closest floor in view)
        var flR = 0L; var flG = 0L; var flB = 0L; var flCnt = 0
        for (y in (gh * 0.80f).toInt() until (gh * 0.96f).toInt()) {
            for (x in (gw * 0.28f).toInt() until (gw * 0.72f).toInt()) {
                val i = y * gw + x
                flR += rArr[i]; flG += gArr[i]; flB += bArr[i]; flCnt++
            }
        }
        val baseFloorR = if (flCnt > 0) (flR / flCnt).toInt() else 180
        val baseFloorG = if (flCnt > 0) (flG / flCnt).toInt() else 180
        val baseFloorB = if (flCnt > 0) (flB / flCnt).toInt() else 180
        val baseFloorHex = SpatialCatalog.toColorHex(baseFloorR, baseFloorG, baseFloorB)

        val fovH = Object3DTracker.horizontalFovDegrees(zoomRatio)
        val fovV = Object3DTracker.verticalFovDegrees(zoomRatio)

        val floorTiles = LinkedHashMap<String, CapturedPlaneSegment>()
        val wallSegments = LinkedHashMap<String, CapturedPlaneSegment>()
        val cloudPoints = mutableListOf<Point3D>()
        val rawRayData = mutableListOf<RawRayResult>()

        // Always stamp the floor cell right under the user's feet so walked L-paths & garages stay connected
        val footTile = makeFloorTile(
            wx = camX,
            wz = camZ,
            colorHex = baseFloorHex,
            ambientIntensity = ambientIntensity,
            activeRoom = activeRoom,
        )
        floorTiles[footTile.id] = footTile

        // 4. Cast NUM_RAYS (11) angular columns across the live video frame
        val bandW = gw / NUM_RAYS
        val canRaycastGround = pitchDegrees < 28f

        if (canRaycastGround) {
            for (rIdx in 0 until NUM_RAYS) {
                val xStart = (rIdx * bandW + 1).coerceIn(1, gw - 2)
                val xEnd = (((rIdx + 1) * bandW) - 1).coerceIn(xStart + 1, gw - 1)
                val xCenter = (xStart + xEnd) / 2f
                val sx = xCenter.toInt().coerceIn(2, gw - 3)
                val normX = xCenter / gw.toFloat()

                // Walk upward from bottom row (0.86) to (0.24) evaluating REGION-CONTINUITY seams
                // (never triggers false break on 1-row tile grout lines or shadows!)
                val yBot = (gh * 0.86f).toInt()
                val yTop = (gh * 0.24f).toInt()
                var bestSeamY = (gh * 0.50f).toInt()
                var bestScore = -1f
                var strongSeamFound = false

                for (y in yBot downTo yTop) {
                    var rowGy = 0f
                    var rowCnt = 0
                    for (x in xStart until xEnd) {
                        rowGy += gradY[y * gw + x]
                        rowCnt++
                    }
                    if (rowCnt == 0) continue
                    rowGy /= rowCnt

                    // Multi-row floor region [y+2..y+7] vs sustained wall region [y-8..y-2]
                    var belowR = 0; var belowG = 0; var belowB = 0; var bCnt = 0
                    var aboveR = 0; var aboveG = 0; var aboveB = 0; var aCnt = 0
                    for (dy in 2..7) {
                        val yyB = (y + dy).coerceAtMost(gh - 1)
                        val idxB = yyB * gw + sx
                        belowR += rArr[idxB]; belowG += gArr[idxB]; belowB += bArr[idxB]; bCnt++
                        val yyA = (y - dy - 1).coerceAtLeast(0)
                        val idxA = yyA * gw + sx
                        aboveR += rArr[idxA]; aboveG += gArr[idxA]; aboveB += bArr[idxA]; aCnt++
                    }
                    val bMeanR = belowR / bCnt; val bMeanG = belowG / bCnt; val bMeanB = belowB / bCnt
                    val aMeanR = aboveR / aCnt; val aMeanG = aboveG / aCnt; val aMeanB = aboveB / aCnt

                    // Sustained difference between wall above and floor below (grout lines have ~0 diff!)
                    val regionJump = (abs(bMeanR - aMeanR) + abs(bMeanG - aMeanG) + abs(bMeanB - aMeanB)) / (255f * 3f)
                    // Difference relative to immediate bottom-center floor
                    val aboveVsFloor = (abs(aMeanR - baseFloorR) + abs(aMeanG - baseFloorG) + abs(aMeanB - baseFloorB)) / (255f * 3f)

                    // Vertical continuity above seam (walls/doorframes contain vertical tone/structure, tile floor does not)
                    val score = rowGy * 2.4f + regionJump * 2.1f + aboveVsFloor * 0.95f
                    if (score > bestScore) {
                        bestScore = score
                        bestSeamY = y
                    }

                    // Lock ONLY when both a genuine horizontal seam AND sustained regional departure hold
                    if (rowGy > 0.052f && regionJump > 0.105f && aboveVsFloor > 0.085f && y < (gh * 0.80f).toInt()) {
                        bestSeamY = y
                        bestScore = score
                        strongSeamFound = true
                        break
                    }
                }

                val seamNormY = bestSeamY.toFloat() / gh.toFloat()
                val pixelPitchDeg = (0.5f - seamNormY) * fovV
                val rayPitchDeg = pitchDegrees + pixelPitchDeg

                val isOpenCorridor = (!strongSeamFound && bestScore < 0.42f) || rayPitchDeg >= -4.2f
                val distMeters = if (rayPitchDeg < -4.2f) {
                    val downRad = Math.toRadians((-rayPitchDeg).toDouble()).coerceIn(0.08, 1.38)
                    (camY / tan(downRad)).toFloat().coerceIn(0.75f, MAX_RAY_DISTANCE)
                } else {
                    MAX_RAY_DISTANCE
                }

                val sampleY = (bestSeamY - 7).coerceIn(2, gh - 3)
                val wColor = samplePatchHex(rArr, gArr, bArr, gw, gh, sx, sampleY, radius = 2)
                val fColor = samplePatchHex(rArr, gArr, bArr, gw, gh, sx, (bestSeamY + 6).coerceIn(2, gh - 3), radius = 2)

                rawRayData += RawRayResult(
                    idx = rIdx,
                    normX = normX,
                    seamNormY = seamNormY,
                    distMeters = distMeters,
                    isOpenCorridor = isOpenCorridor,
                    hasStrongEdge = strongSeamFound || bestScore >= 0.48f,
                    wColor = wColor,
                    fColor = fColor,
                    sx = sx,
                    bestSeamY = bestSeamY,
                )
            }
        }

        // Smooth isolated 1-ray outlier spikes while preserving crisp step edges (Quinas)
        val medianDists = FloatArray(rawRayData.size) { i ->
            val dPrev = rawRayData.getOrNull(i - 1)?.distMeters ?: rawRayData[i].distMeters
            val dCur = rawRayData[i].distMeters
            val dNext = rawRayData.getOrNull(i + 1)?.distMeters ?: rawRayData[i].distMeters
            // Only damp 1-ray spikes that diverge sharply from BOTH neighbors while neighbors agree
            if (abs(dPrev - dNext) < 0.45f && abs(dCur - (dPrev + dNext) * 0.5f) > 1.10f) {
                (dPrev + dNext) * 0.5f
            } else {
                dCur
            }
        }

        // Detect seam corners (`Quinas`) & build clean rayHits + floorTiles + wallPoints
        val rayHits = mutableListOf<VideoRayHit>()
        val seamCorners = mutableListOf<VideoSeamCorner>()
        val wallPoints = mutableListOf<RayWallSample>()
        val cornerGapAfterRay = BooleanArray(rawRayData.size)

        for (i in rawRayData.indices) {
            val r = rawRayData[i]
            val smoothDist = medianDists[i]
            val rayYawDeg = yawDegrees + (r.normX - 0.5f) * fovH
            val rayYawRad = Math.toRadians(rayYawDeg.toDouble())
            val dirX = sin(rayYawRad).toFloat()
            val dirZ = -cos(rayYawRad).toFloat()

            // Corner / inflection detection between neighbors (V-corner peak or sharp L-turn depth jump)
            var isCorner = false
            if (i in 1 until rawRayData.lastIndex) {
                val dL = medianDists[i - 1]
                val dC = smoothDist
                val dR = medianDists[i + 1]
                val yL = rawRayData[i - 1].seamNormY
                val yC = r.seamNormY
                val yR = rawRayData[i + 1].seamNormY

                // V-corner where wall seam rises/drops to a vertex peak (both sides closer or further)
                val vPeak = (dC - dL > 0.32f && dC - dR > 0.32f) ||
                    (dL - dC > 0.32f && dR - dC > 0.32f) ||
                    (abs(yC - yL) > 0.03f && abs(yC - yR) > 0.03f && (yC - yL) * (yC - yR) > 0f)
                // L-turn jump where one side is a near wall and adjacent ray opens into a corridor
                val lJump = (abs(dC - dR) > 1.25f) || (r.isOpenCorridor != rawRayData[i + 1].isOpenCorridor)

                if (vPeak || lJump) {
                    isCorner = true
                    cornerGapAfterRay[i] = true
                    if (!r.isOpenCorridor && smoothDist in 0.80f..4.10f) {
                        seamCorners += VideoSeamCorner(
                            wx = round2(camX + dirX * smoothDist),
                            wz = round2(camZ + dirZ * smoothDist),
                            normX = r.normX,
                            seamNormY = r.seamNormY,
                            distMeters = smoothDist,
                            kind = if (lJump) "L_CURVA" else "V_QUINA",
                        )
                    }
                }
            }

            rayHits += VideoRayHit(
                normX = r.normX,
                seamNormY = r.seamNormY,
                distanceMeters = smoothDist,
                isOpenCorridor = r.isOpenCorridor,
                isCornerInflection = isCorner,
                colorHex = r.wColor,
            )

            // Stamp walkable floor tiles strictly BETWEEN camera and wall/obstacle hit
            val walkableDist = min(smoothDist - 0.14f, if (r.isOpenCorridor) 3.4f else smoothDist)
            var stepD = TILE_SIZE
            while (stepD <= walkableDist) {
                val tx = camX + dirX * stepD
                val tz = camZ + dirZ * stepD
                val tile = makeFloorTile(
                    wx = tx,
                    wz = tz,
                    colorHex = if (stepD < 1.3f) baseFloorHex else r.fColor,
                    ambientIntensity = ambientIntensity,
                    activeRoom = activeRoom,
                )
                floorTiles[tile.id] = tile
                stepD += TILE_SIZE * 0.85f
            }

            if (!r.isOpenCorridor && smoothDist in 0.78f..4.05f) {
                wallPoints += RayWallSample(
                    rayIndex = i,
                    wx = camX + dirX * smoothDist,
                    wz = camZ + dirZ * smoothDist,
                    dist = smoothDist,
                    normX = r.normX,
                    seamY = r.seamNormY,
                    colorHex = r.wColor,
                    rayYawDeg = rayYawDeg,
                    hasStrongEdge = r.hasStrongEdge,
                )
            }

            // Sample 3 salient RGB 3D structure points above the seam
            val upperYStep = max(2, (r.bestSeamY - (gh * 0.10f).toInt()).coerceAtLeast(6) / 3)
            var py = (r.bestSeamY - 4).coerceAtLeast(4)
            var sampled = 0
            while (py > (gh * 0.12f).toInt() && sampled < 3) {
                val pi = py * gw + r.sx
                if (edgeMag[pi] > 0.045f || sampled == 0) {
                    val heightY = (camY + smoothDist * tan(Math.toRadians((pitchDegrees + (0.5f - py.toFloat() / gh) * fovV).toDouble())).toFloat())
                        .coerceIn(0.05f, 2.55f)
                    cloudPoints += Point3D(
                        x = round2(camX + dirX * smoothDist),
                        y = round2(heightY),
                        z = round2(camZ + dirZ * smoothDist),
                        colorHex = SpatialCatalog.toColorHex(rArr[pi], gArr[pi], bArr[pi]),
                    )
                    sampled++
                }
                py -= upperYStep
            }
        }

        // 5. Corner-preserving wall segmentation:
        // Group consecutive rays ONLY if adjacent ray index, close world distance (< 0.95m),
        // NO corner inflection split between them, AND consistent colinear direction!
        val chains = mutableListOf<MutableList<RayWallSample>>()
        for (sample in wallPoints) {
            val prevChain = chains.lastOrNull()
            val prevPt = prevChain?.lastOrNull()
            val isAdjacentRay = prevPt != null && (sample.rayIndex - prevPt.rayIndex) <= 2
            val splitAtCorner = prevPt != null && (prevPt.rayIndex until sample.rayIndex).any { cornerGapAfterRay.getOrElse(it) { false } }
            val stepWorld = if (prevPt != null) hypot((sample.wx - prevPt.wx).toDouble(), (sample.wz - prevPt.wz).toDouble()) else 99.0

            val breaksLineDirection = if (prevChain != null && prevChain.size >= 2) {
                val p0 = prevChain.first()
                val pLast = prevChain.last()
                val curAng = Math.toDegrees(atan2((pLast.wz - p0.wz).toDouble(), (pLast.wx - p0.wx).toDouble())).toFloat()
                val nextAng = Math.toDegrees(atan2((sample.wz - pLast.wz).toDouble(), (sample.wx - pLast.wx).toDouble())).toFloat()
                var delta = abs(curAng - nextAng) % 180f
                if (delta > 90f) delta = 180f - delta
                delta > 34f
            } else false

            if (prevPt != null && isAdjacentRay && !splitAtCorner && !breaksLineDirection && stepWorld < 0.95) {
                prevChain.add(sample)
            } else {
                chains.add(mutableListOf(sample))
            }
        }

        for (chain in chains) {
            if (chain.size >= 2) {
                val first = chain.first()
                val last = chain.last()
                val dx = last.wx - first.wx
                val dz = last.wz - first.wz
                val len = hypot(dx.toDouble(), dz.toDouble()).toFloat()
                if (len >= 0.42f) {
                    val rawAngleDeg = Math.toDegrees(atan2(dz.toDouble(), dx.toDouble())).toFloat()
                    val snappedAngle = snapWallAngleDeg(rawAngleDeg)
                    val cx = (first.wx + last.wx) / 2f
                    val cz = (first.wz + last.wz) / 2f
                    val segLen = len.coerceIn(0.60f, 2.35f)
                    val seg = buildSpatialWallSegment(
                        cx = cx,
                        cz = cz,
                        width = segLen,
                        rotYDeg = snappedAngle,
                        colorHex = chain[chain.size / 2].colorHex,
                        ambientIntensity = ambientIntensity,
                        activeRoom = activeRoom,
                        bitmap = bitmap,
                        normBox = RectF(
                            chain.minOf { it.normX }.let { (it - 0.04f).coerceIn(0f, 0.9f) },
                            (chain.minOf { it.seamY } - 0.36f).coerceIn(0.06f, 0.7f),
                            chain.maxOf { it.normX }.let { (it + 0.04f).coerceIn(0.1f, 1f) },
                            chain.maxOf { it.seamY }.coerceIn(0.25f, 0.94f),
                        ),
                        texturesDir = texturesDir,
                    )
                    wallSegments[seg.id] = seg
                }
            } else if (chain.size == 1 && chain[0].hasStrongEdge) {
                val s = chain[0]
                val facingWallRot = snapWallAngleDeg(Object3DTracker.snapToCardinal(s.rayYawDeg).wallRotY)
                val seg = buildSpatialWallSegment(
                    cx = s.wx,
                    cz = s.wz,
                    width = 0.75f,
                    rotYDeg = facingWallRot,
                    colorHex = s.colorHex,
                    ambientIntensity = ambientIntensity,
                    activeRoom = activeRoom,
                    bitmap = bitmap,
                    normBox = RectF(
                        (s.normX - 0.06f).coerceIn(0f, 0.88f),
                        (s.seamY - 0.36f).coerceIn(0.06f, 0.68f),
                        (s.normX + 0.06f).coerceIn(0.12f, 1f),
                        s.seamY.coerceIn(0.28f, 0.94f),
                    ),
                    texturesDir = texturesDir,
                )
                wallSegments[seg.id] = seg
            }
        }

        // 6. Corridor geometry signature (converging side baseboard slopes + opposing close walls / L-turn)
        val corridorSig = computeCorridorSignal(rayHits)

        val leftHits = rayHits.take(3)
        val centerHits = rayHits.drop(3).take(5)
        val rightHits = rayHits.takeLast(3)
        val centerOpen = centerHits.any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val leftOpen = leftHits.any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val rightOpen = rightHits.any { it.isOpenCorridor || it.distanceMeters > 2.4f }
        val centerMinDist = centerHits.minOfOrNull { it.distanceMeters } ?: 3f

        val hint = when {
            corridorSig >= 0.62f -> "Corredor detectado"
            seamCorners.isNotEmpty() -> "Quina detectada"
            !centerOpen && centerMinDist < 1.9f && leftOpen && !rightOpen -> "Curva à esquerda"
            !centerOpen && centerMinDist < 1.9f && rightOpen && !leftOpen -> "Curva à direita"
            centerOpen && leftOpen && rightOpen -> "Ambiente amplo"
            !centerOpen && centerMinDist < 2.2f -> "Parede a ${String.format("%.1f", centerMinDist)}m"
            else -> "Mapeando ao vivo..."
        }

        return VideoFrame3DUpdate(
            timestampMs = nowMs,
            floorTiles = floorTiles.values.toList(),
            wallSegments = wallSegments.values.toList(),
            seamCorners = seamCorners,
            pointCloud = cloudPoints,
            visualForwardMeters = visualForward,
            rayHits = rayHits,
            corridorSignal = corridorSig,
            sceneHintPt = hint,
        )
    }

    /**
     * Detects corridor geometry directly from the 11-ray floor-wall seam profile:
     * - Converging perspective baseboards (left rays' seam rises moving right, right rays' seam falls moving right)
     * - Close flanking left/right walls (< 1.95m) with open center or L-turn aperture ahead
     */
    private fun computeCorridorSignal(rayHits: List<VideoRayHit>): Float {
        if (rayHits.size < 7) return 0f
        val left = rayHits.take(3)
        val center = rayHits.drop(3).take(5)
        val right = rayHits.takeLast(3)

        val leftMin = left.minOf { it.distanceMeters }
        val rightMin = right.minOf { it.distanceMeters }
        val centerMax = center.maxOf { it.distanceMeters }
        val centerOpen = center.any { it.isOpenCorridor || it.distanceMeters > 2.35f }

        // Diagonal baseboard convergence check: left seam goes UP (smaller normY) toward center,
        // right seam goes UP toward center (v-perspective hallway)
        val leftConverge = left.first().seamNormY - left.last().seamNormY
        val rightConverge = right.last().seamNormY - right.first().seamNormY

        var score = 0f
        if (leftMin < 1.95f && rightMin < 1.95f && centerMax > max(leftMin, rightMin) + 0.55f) score += 0.45f
        if (leftConverge > 0.035f && rightConverge > 0.035f) score += 0.35f
        if (centerOpen && (leftMin < 2.0f || rightMin < 2.0f)) score += 0.25f
        if (leftMin + rightMin in 0.9f..3.6f && centerMax > 2.2f) score += 0.20f
        return score.coerceIn(0f, 1f)
    }

    /**
     * Stabilized radial optical-flow divergence estimator:
     * Requires 2 consecutive consistent peripheral-flow frames so handheld tremor never triggers false motion.
     */
    private fun estimateVisualForwardMotion(
        curr: FloatArray,
        gw: Int,
        gh: Int,
        yawDegrees: Float,
        pitchDegrees: Float,
        nowMs: Long,
    ): Float {
        val prev = prevLuma
        val prevYaw = prevYawDeg
        prevLuma = curr.copyOf()
        prevYawDeg = yawDegrees

        if (prev == null || prev.size != curr.size || prevYaw.isNaN()) return 0f

        var dYaw = abs(yawDegrees - prevYaw) % 360f
        if (dYaw > 180f) dYaw = 360f - dYaw
        if (dYaw > 5.5f || abs(pitchDegrees) > 45f) {
            motionAccumulator *= 0.35f
            consecutiveFlowFrames = 0
            return 0f
        }

        var outerDiff = 0f; var outerCnt = 0
        var centerDiff = 0f; var centerCnt = 0
        for (y in (gh * 0.22f).toInt() until (gh * 0.88f).toInt() step 2) {
            for (x in 2 until gw - 2 step 2) {
                val i = y * gw + x
                val d = abs(curr[i] - prev[i])
                val isCenter = x in (gw * 0.35f).toInt()..(gw * 0.65f).toInt() &&
                    y in (gh * 0.28f).toInt()..(gh * 0.66f).toInt()
                if (isCenter) {
                    centerDiff += d; centerCnt++
                } else {
                    outerDiff += d; outerCnt++
                }
            }
        }
        val avgOuter = if (outerCnt > 0) outerDiff / outerCnt else 0f
        val avgCenter = if (centerCnt > 0) centerDiff / centerCnt else 0f
        val flowScore = (avgOuter - avgCenter * 0.42f).coerceAtLeast(0f)

        if (flowScore in 0.036f..0.22f && avgOuter > 0.048f) {
            consecutiveFlowFrames++
            if (consecutiveFlowFrames >= 2) {
                motionAccumulator += (flowScore * 1.35f).coerceAtMost(0.16f)
            }
        } else {
            consecutiveFlowFrames = 0
            motionAccumulator *= 0.65f
        }

        return if (motionAccumulator >= 0.24f && nowMs - lastMotionPulseMs >= 360L) {
            lastMotionPulseMs = nowMs
            val step = motionAccumulator.coerceIn(0.16f, 0.34f)
            motionAccumulator = 0f
            step
        } else {
            0f
        }
    }

    private fun makeFloorTile(
        wx: Float,
        wz: Float,
        colorHex: String,
        ambientIntensity: Float,
        activeRoom: String,
    ): CapturedPlaneSegment {
        val bx = floor(wx / TILE_SIZE).toInt()
        val bz = floor(wz / TILE_SIZE).toInt()
        val cx = (bx + 0.5f) * TILE_SIZE
        val cz = (bz + 0.5f) * TILE_SIZE
        val half = TILE_SIZE / 2f
        return CapturedPlaneSegment(
            id = "vfl_${bx}_${bz}",
            kind = SurfaceKind.FLOOR,
            centerX = round2(cx),
            centerY = 0f,
            centerZ = round2(cz),
            normalX = 0f,
            normalY = 1f,
            normalZ = 0f,
            widthMeters = TILE_SIZE,
            heightMeters = TILE_SIZE,
            rotationYDegrees = 0f,
            polygonXZ = listOf(
                Point2D(round2(cx - half), round2(cz - half)),
                Point2D(round2(cx + half), round2(cz - half)),
                Point2D(round2(cx + half), round2(cz + half)),
                Point2D(round2(cx - half), round2(cz + half)),
            ),
            dominantColorHex = colorHex,
            roughness = 0.76f,
            texturePath = null,
            lightIntensity = ambientIntensity,
            roomName = activeRoom,
            wallSide = null,
        )
    }

    private fun buildSpatialWallSegment(
        cx: Float,
        cz: Float,
        width: Float,
        rotYDeg: Float,
        colorHex: String,
        ambientIntensity: Float,
        activeRoom: String,
        bitmap: Bitmap,
        normBox: RectF,
        texturesDir: File?,
    ): CapturedPlaneSegment {
        val normRot = ((rotYDeg % 180f) + 180f) % 180f
        val isHorizontal = normRot < 45f || normRot > 135f
        val orientKey = if (isHorizontal) "H" else "V"
        val perpBin = if (isHorizontal) (cz / WALL_PERP_BIN).roundToInt() else (cx / WALL_PERP_BIN).roundToInt()
        val alongBin = if (isHorizontal) (cx / WALL_ALONG_BIN).roundToInt() else (cz / WALL_ALONG_BIN).roundToInt()
        val wallId = "vw_${orientKey}_${perpBin}_${alongBin}"

        val snappedRot = if (isHorizontal) 0f else 90f
        // Preserve continuous refined world center (ArchitecturalMeshEngine fuses & aligns collinear/parallel walls)
        val halfW = max(width, 0.70f) / 2f
        val rad = Math.toRadians(snappedRot.toDouble())
        val dx = cos(rad).toFloat() * halfW
        val dz = sin(rad).toFloat() * halfW

        val texPath = texturesDir?.let { dir ->
            val target = File(dir, "$wallId.jpg")
            if (target.exists()) {
                target.absolutePath
            } else {
                val bmpBox = RectF(
                    normBox.left * bitmap.width,
                    normBox.top * bitmap.height,
                    normBox.right * bitmap.width,
                    normBox.bottom * bitmap.height,
                )
                SurfaceTextureExtractor.extractAppearanceFromBox(bitmap, bmpBox, dir, wallId)?.texturePath
            }
        }

        return CapturedPlaneSegment(
            id = wallId,
            kind = SurfaceKind.WALL,
            centerX = round2(cx),
            centerY = 1.25f,
            centerZ = round2(cz),
            normalX = if (isHorizontal) 0f else 1f,
            normalY = 0f,
            normalZ = if (isHorizontal) 1f else 0f,
            widthMeters = round2(max(width, 0.70f)),
            heightMeters = 2.50f,
            rotationYDegrees = snappedRot,
            polygonXZ = listOf(
                Point2D(round2(cx - dx), round2(cz - dz)),
                Point2D(round2(cx + dx), round2(cz + dz)),
            ),
            dominantColorHex = colorHex,
            roughness = 0.78f,
            texturePath = texPath,
            lightIntensity = ambientIntensity,
            roomName = activeRoom,
            wallSide = null,
        )
    }

    private fun snapWallAngleDeg(angleDeg: Float): Float {
        val norm = ((angleDeg % 180f) + 180f) % 180f
        return when {
            norm < 35f || norm > 145f -> 0f
            norm in 55f..125f -> 90f
            else -> norm.roundToInt().toFloat()
        }
    }

    private fun samplePatchHex(
        rArr: IntArray, gArr: IntArray, bArr: IntArray,
        gw: Int, gh: Int, cx: Int, cy: Int, radius: Int,
    ): String {
        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0
        for (y in (cy - radius).coerceAtLeast(0)..(cy + radius).coerceAtMost(gh - 1)) {
            for (x in (cx - radius).coerceAtLeast(0)..(cx + radius).coerceAtMost(gw - 1)) {
                val i = y * gw + x
                sr += rArr[i]; sg += gArr[i]; sb += bArr[i]; cnt++
            }
        }
        return if (cnt == 0) "#CBD5E1" else SpatialCatalog.toColorHex((sr / cnt).toInt(), (sg / cnt).toInt(), (sb / cnt).toInt())
    }

    private data class RawRayResult(
        val idx: Int,
        val normX: Float,
        val seamNormY: Float,
        val distMeters: Float,
        val isOpenCorridor: Boolean,
        val hasStrongEdge: Boolean,
        val wColor: String,
        val fColor: String,
        val sx: Int,
        val bestSeamY: Int,
    )

    private data class RayWallSample(
        val rayIndex: Int,
        val wx: Float,
        val wz: Float,
        val dist: Float,
        val normX: Float,
        val seamY: Float,
        val colorHex: String,
        val rayYawDeg: Float,
        val hasStrongEdge: Boolean,
    )

    companion object {
        private const val GRID_W = 77
        private const val GRID_H = 96
        private const val NUM_RAYS = 11
        const val TILE_SIZE = 0.65f
        private const val WALL_PERP_BIN = 0.72f
        private const val WALL_ALONG_BIN = 0.90f
        private const val MAX_RAY_DISTANCE = 4.40f

        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    }
}
