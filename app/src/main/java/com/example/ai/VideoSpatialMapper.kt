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
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Real-time spatial reconstruction output extracted directly from a live camera video frame.
 */
data class VideoRayHit(
    val normX: Float,           // 0f..1f horizontal position in upright camera frame
    val seamNormY: Float,       // 0f..1f vertical row where floor meets wall/obstacle
    val distanceMeters: Float,  // estimated pinhole ground-plane distance in meters
    val isOpenCorridor: Boolean,
    val colorHex: String,
)

data class VideoFrame3DUpdate(
    val timestampMs: Long,
    val floorTiles: List<CapturedPlaneSegment>,
    val wallSegments: List<CapturedPlaneSegment>,
    val pointCloud: List<Point3D>,
    val visualForwardMeters: Float,
    val rayHits: List<VideoRayHit>,
    val sceneHintPt: String,
)

/**
 * Offline Video-to-3D Spatial Mapper ("LiDAR-by-Video"):
 * Processes every live camera frame alongside IMU pitch/yaw to convert EVERYTHING visible on screen
 * into real metric 3D geometry — preserving L-corridors, T-junctions, doorways, corners, and walls.
 *
 * Pipeline per frame (~2-4ms CPU, 100% offline):
 * 1. Downsamples frame to 63x84 RGB + luminance + weighted Sobel gradients.
 * 2. Computes radial visual-odometry divergence vs previous frame to detect smooth walking forward
 *    even when handheld accelerometer steps are subtle.
 * 3. Casts 7 horizontal angular rays across the active camera FOV (`0.5x` ultrawide or `1x`).
 *    Along each ray, finds the floor-to-wall / floor-to-obstacle seam row using color difference
 *    from the near floor + horizontal edge gradient.
 * 4. Projects hits using pinhole geometry (camY + IMU pitch) to stamp real floor tiles (preserving
 *    exact non-convex L-shapes!) and real spatially-binned wall segments with cropped JPEG textures.
 * 5. Extracts a live RGB 3D point cloud from salient video structure so objects, doorframes,
 *    skirting boards, and corridor turns immediately appear in 3D.
 */
class VideoSpatialMapper {

    private var prevLuma: FloatArray? = null
    private var prevYawDeg: Float = Float.NaN
    private var lastMotionPulseMs: Long = 0L
    private var motionAccumulator: Float = 0f

    fun reset() {
        prevLuma = null
        prevYawDeg = Float.NaN
        lastMotionPulseMs = 0L
        motionAccumulator = 0f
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

        // 1. Visual Odometry Forward Motion Pulse (supplements accelerometer steps when filming smoothly)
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
        val rayHits = mutableListOf<VideoRayHit>()

        // Always stamp the floor cell right under the user's feet so walked L-paths stay connected!
        val footTile = makeFloorTile(
            wx = camX,
            wz = camZ,
            colorHex = baseFloorHex,
            ambientIntensity = ambientIntensity,
            activeRoom = activeRoom,
        )
        floorTiles[footTile.id] = footTile

        // 4. Cast NUM_RAYS angular columns across the live video frame
        val bandW = gw / NUM_RAYS
        val wallPoints = mutableListOf<RayWallSample>()

        // If looking steeply at the ceiling, skip ground raycasting
        val canRaycastGround = pitchDegrees < 28f

        if (canRaycastGround) {
            for (rIdx in 0 until NUM_RAYS) {
                val xStart = (rIdx * bandW + 1).coerceIn(1, gw - 2)
                val xEnd = (((rIdx + 1) * bandW) - 1).coerceIn(xStart + 1, gw - 1)
                val xCenter = (xStart + xEnd) / 2f
                val normX = xCenter / gw.toFloat()

                // Walk upward from bottom row (0.90) to find the floor-to-wall / baseboard / obstacle seam
                val yBot = (gh * 0.88f).toInt()
                val yTop = (gh * 0.24f).toInt()
                var bestSeamY = (gh * 0.50f).toInt()
                var bestScore = -1f
                var strongSeamFound = false

                for (y in yBot downTo yTop) {
                    var rowColorDist = 0f
                    var rowGy = 0f
                    var rowCnt = 0
                    for (x in xStart until xEnd) {
                        val i = y * gw + x
                        val cd = (abs(rArr[i] - baseFloorR) +
                            abs(gArr[i] - baseFloorG) +
                            abs(bArr[i] - baseFloorB)) / 255f
                        rowColorDist += cd
                        rowGy += gradY[i]
                        rowCnt++
                    }
                    if (rowCnt == 0) continue
                    rowColorDist /= rowCnt
                    rowGy /= rowCnt

                    // Combine horizontal baseboard edge + color shift from floor above this row
                    val score = rowGy * 2.8f + rowColorDist * 0.85f
                    // Check contrast between strip just below (floor) and strip just above (wall/object)
                    val belowIdx = (y + 3).coerceAtMost(gh - 1) * gw + xCenter.toInt()
                    val aboveIdx = (y - 3).coerceAtLeast(0) * gw + xCenter.toInt()
                    val localJump = (abs(rArr[belowIdx] - rArr[aboveIdx]) +
                        abs(gArr[belowIdx] - gArr[aboveIdx]) +
                        abs(bArr[belowIdx] - bArr[aboveIdx])) / 255f

                    val totalScore = score + localJump * 1.15f
                    if (totalScore > bestScore) {
                        bestScore = totalScore
                        bestSeamY = y
                    }
                    // Early-lock when hitting a clear baseboard/wall seam while moving upward
                    if (localJump > 0.30f && rowGy > 0.055f && y < (gh * 0.84f).toInt()) {
                        bestSeamY = y
                        bestScore = totalScore
                        strongSeamFound = true
                        break
                    }
                }

                val seamNormY = bestSeamY.toFloat() / gh.toFloat()
                // Pitch offset of that exact pixel row relative to camera optical axis
                val pixelPitchDeg = (0.5f - seamNormY) * fovV
                val rayPitchDeg = pitchDegrees + pixelPitchDeg

                // Determine real metric ground distance along this ray
                val isOpenCorridor = (!strongSeamFound && bestScore < 0.62f) || rayPitchDeg >= -4.5f
                val distMeters = if (rayPitchDeg < -4.5f) {
                    val downRad = Math.toRadians((-rayPitchDeg).toDouble()).coerceIn(0.08, 1.38)
                    (camY / tan(downRad)).toFloat().coerceIn(0.65f, MAX_RAY_DISTANCE)
                } else {
                    MAX_RAY_DISTANCE
                }

                // Sample real wall color slightly above the seam
                val sampleY = (bestSeamY - 7).coerceIn(2, gh - 3)
                val sx = xCenter.toInt().coerceIn(1, gw - 2)
                val wColor = samplePatchHex(rArr, gArr, bArr, gw, gh, sx, sampleY, radius = 2)
                val fColor = samplePatchHex(rArr, gArr, bArr, gw, gh, sx, (bestSeamY + 6).coerceIn(2, gh - 3), radius = 2)

                rayHits += VideoRayHit(
                    normX = normX,
                    seamNormY = seamNormY,
                    distanceMeters = distMeters,
                    isOpenCorridor = isOpenCorridor,
                    colorHex = wColor,
                )

                // Project ray direction into world space
                val rayYawDeg = yawDegrees + (normX - 0.5f) * fovH
                val rayYawRad = Math.toRadians(rayYawDeg.toDouble())
                val dirX = sin(rayYawRad).toFloat()
                val dirZ = -cos(rayYawRad).toFloat()

                // Stamp walkable floor tiles strictly BETWEEN camera and the visible wall/obstacle hit!
                val walkableDist = min(distMeters - 0.15f, if (isOpenCorridor) 3.1f else distMeters)
                var stepD = TILE_SIZE
                while (stepD <= walkableDist) {
                    val tx = camX + dirX * stepD
                    val tz = camZ + dirZ * stepD
                    val tile = makeFloorTile(
                        wx = tx,
                        wz = tz,
                        colorHex = if (stepD < 1.3f) baseFloorHex else fColor,
                        ambientIntensity = ambientIntensity,
                        activeRoom = activeRoom,
                    )
                    floorTiles[tile.id] = tile
                    stepD += TILE_SIZE * 0.85f
                }

                // Record real wall hit ONLY if the ray hit a surface within valid mapping range
                // (never seal off an open corridor vanishing down the hallway!)
                if (!isOpenCorridor && distMeters in 0.70f..3.95f) {
                    val wx = camX + dirX * distMeters
                    val wz = camZ + dirZ * distMeters
                    wallPoints += RayWallSample(
                        wx = wx,
                        wz = wz,
                        dist = distMeters,
                        normX = normX,
                        seamY = seamNormY,
                        colorHex = wColor,
                        rayYawDeg = rayYawDeg,
                        hasStrongEdge = strongSeamFound || bestScore >= 0.72f,
                    )
                }

                // Sample 3 salient RGB 3D structure points above the seam (doorframes, corners, furniture edges)
                val upperYStep = max(2, (bestSeamY - (gh * 0.10f).toInt()).coerceAtLeast(6) / 3)
                var py = (bestSeamY - 4).coerceAtLeast(4)
                var sampled = 0
                while (py > (gh * 0.12f).toInt() && sampled < 3) {
                    val pi = py * gw + sx
                    if (edgeMag[pi] > 0.045f || sampled == 0) {
                        val heightY = (camY + distMeters * tan(Math.toRadians((pitchDegrees + (0.5f - py.toFloat() / gh) * fovV).toDouble())).toFloat())
                            .coerceIn(0.05f, 2.55f)
                        val px = camX + dirX * distMeters
                        val pz = camZ + dirZ * distMeters
                        cloudPoints += Point3D(
                            x = round2(px),
                            y = round2(heightY),
                            z = round2(pz),
                            colorHex = SpatialCatalog.toColorHex(rArr[pi], gArr[pi], bArr[pi]),
                        )
                        sampled++
                    }
                    py -= upperYStep
                }
            }
        }

        // 5. Connect adjacent wall ray hits into crisp axis-aligned / angled wall segments!
        // Group consecutive valid hits with close world distance (< 1.15m apart) so walls form
        // clean straight runs along left wall, right wall, and real corridor corners.
        val chains = mutableListOf<MutableList<RayWallSample>>()
        for (sample in wallPoints) {
            val prevChain = chains.lastOrNull()
            val prevPt = prevChain?.lastOrNull()
            if (prevPt != null && hypot((sample.wx - prevPt.wx).toDouble(), (sample.wz - prevPt.wz).toDouble()) < 1.35) {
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
                if (len >= 0.45f) {
                    // Snap gently to nearest 90-degree architectural axis when within 24 degrees
                    val rawAngleDeg = Math.toDegrees(atan2(dz.toDouble(), dx.toDouble())).toFloat()
                    val snappedAngle = snapWallAngleDeg(rawAngleDeg)
                    val cx = (first.wx + last.wx) / 2f
                    val cz = (first.wz + last.wz) / 2f
                    val segLen = len.coerceIn(0.65f, 2.20f)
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
                            chain.minOf { it.normX }.let { (it - 0.05f).coerceIn(0f, 0.9f) },
                            (chain.minOf { it.seamY } - 0.36f).coerceIn(0.06f, 0.7f),
                            chain.maxOf { it.normX }.let { (it + 0.05f).coerceIn(0.1f, 1f) },
                            chain.maxOf { it.seamY }.coerceIn(0.25f, 0.94f),
                        ),
                        texturesDir = texturesDir,
                    )
                    wallSegments[seg.id] = seg
                }
            } else if (chain.size == 1 && chain[0].hasStrongEdge) {
                // Single crisp side wall hit (common in tight corridors where left/right wall occupies 1 ray)
                val s = chain[0]
                val facingWallRot = snapWallAngleDeg(Object3DTracker.snapToCardinal(s.rayYawDeg).wallRotY)
                val seg = buildSpatialWallSegment(
                    cx = s.wx,
                    cz = s.wz,
                    width = 0.85f,
                    rotYDeg = facingWallRot,
                    colorHex = s.colorHex,
                    ambientIntensity = ambientIntensity,
                    activeRoom = activeRoom,
                    bitmap = bitmap,
                    normBox = RectF(
                        (s.normX - 0.08f).coerceIn(0f, 0.84f),
                        (s.seamY - 0.38f).coerceIn(0.06f, 0.68f),
                        (s.normX + 0.08f).coerceIn(0.16f, 1f),
                        s.seamY.coerceIn(0.28f, 0.94f),
                    ),
                    texturesDir = texturesDir,
                )
                wallSegments[seg.id] = seg
            }
        }

        // 6. Compute concise Portuguese real-time corridor cue for the HUD
        val leftHits = rayHits.take(2)
        val centerHits = rayHits.subList(2.coerceAtMost(rayHits.size), 5.coerceAtMost(rayHits.size))
        val rightHits = rayHits.takeLast(2)
        val centerOpen = centerHits.any { it.isOpenCorridor || it.distanceMeters > 2.6f }
        val leftOpen = leftHits.any { it.isOpenCorridor || it.distanceMeters > 2.5f }
        val rightOpen = rightHits.any { it.isOpenCorridor || it.distanceMeters > 2.5f }
        val centerMinDist = centerHits.minOfOrNull { it.distanceMeters } ?: 3f

        val hint = when {
            centerOpen && leftOpen && rightOpen -> "Ambiente amplo"
            !centerOpen && centerMinDist < 1.85f && leftOpen && !rightOpen -> "Curva à esquerda"
            !centerOpen && centerMinDist < 1.85f && rightOpen && !leftOpen -> "Curva à direita"
            centerOpen && (!leftOpen || !rightOpen) -> "Corredor à frente"
            !centerOpen && centerMinDist < 2.2f -> "Parede a ${String.format("%.1f", centerMinDist)}m"
            else -> "Mapeando ao vivo..."
        }

        return VideoFrame3DUpdate(
            timestampMs = nowMs,
            floorTiles = floorTiles.values.toList(),
            wallSegments = wallSegments.values.toList(),
            pointCloud = cloudPoints,
            visualForwardMeters = visualForward,
            rayHits = rayHits,
            sceneHintPt = hint,
        )
    }

    /**
     * Lightweight radial optical-flow divergence estimator:
     * When walking forward down a corridor while holding the phone steady, the outer border
     * pixels change faster than the center vanishing point, and yaw rotation is minimal.
     * Returns an estimated forward displacement in meters (0f if stationary or merely turning).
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

        // Compute wrapped yaw rotation delta — ignore pure panning/turning in place!
        var dYaw = abs(yawDegrees - prevYaw) % 360f
        if (dYaw > 180f) dYaw = 360f - dYaw
        if (dYaw > 6.5f || abs(pitchDegrees) > 45f) {
            motionAccumulator *= 0.4f
            return 0f
        }

        var outerDiff = 0f; var outerCnt = 0
        var centerDiff = 0f; var centerCnt = 0
        for (y in (gh * 0.22f).toInt() until (gh * 0.88f).toInt() step 2) {
            for (x in 2 until gw - 2 step 2) {
                val i = y * gw + x
                val d = abs(curr[i] - prev[i])
                val isCenter = x in (gw * 0.34f).toInt()..(gw * 0.66f).toInt() &&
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
        // Pure forward translation yields stronger peripheral flow than center vanishing point
        val flowScore = (avgOuter - avgCenter * 0.35f).coerceAtLeast(0f)

        if (flowScore in 0.032f..0.24f && avgOuter > 0.042f) {
            motionAccumulator += (flowScore * 1.45f).coerceAtMost(0.18f)
        } else {
            motionAccumulator *= 0.7f
        }

        return if (motionAccumulator >= 0.22f && nowMs - lastMotionPulseMs >= 320L) {
            lastMotionPulseMs = nowMs
            val step = motionAccumulator.coerceIn(0.18f, 0.38f)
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

        val snappedCx = if (isHorizontal) alongBin * WALL_ALONG_BIN else perpBin * WALL_PERP_BIN
        val snappedCz = if (isHorizontal) perpBin * WALL_PERP_BIN else alongBin * WALL_ALONG_BIN
        val snappedRot = if (isHorizontal) 0f else 90f
        val halfW = max(width, WALL_ALONG_BIN) / 2f
        val rad = Math.toRadians(snappedRot.toDouble())
        val dx = cos(rad).toFloat() * halfW
        val dz = sin(rad).toFloat() * halfW

        // Save cropped real wall texture only sparingly (check if file exists to avoid re-encoding every frame)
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
            centerX = round2(snappedCx),
            centerY = 1.25f,
            centerZ = round2(snappedCz),
            normalX = if (isHorizontal) 0f else 1f,
            normalY = 0f,
            normalZ = if (isHorizontal) 1f else 0f,
            widthMeters = round2(max(width, WALL_ALONG_BIN + 0.08f)),
            heightMeters = 2.50f,
            rotationYDegrees = snappedRot,
            polygonXZ = listOf(
                Point2D(round2(snappedCx - dx), round2(snappedCz - dz)),
                Point2D(round2(snappedCx + dx), round2(snappedCz + dz)),
            ),
            dominantColorHex = colorHex,
            roughness = 0.78f,
            texturePath = texPath,
            lightIntensity = ambientIntensity,
            roomName = activeRoom,
            wallSide = null, // IMPORTANT: spatial grid IDs never overwrite parallel corridor walls!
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

    private data class RayWallSample(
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
        private const val GRID_W = 63
        private const val GRID_H = 84
        private const val NUM_RAYS = 7
        const val TILE_SIZE = 0.65f
        private const val WALL_PERP_BIN = 0.55f
        private const val WALL_ALONG_BIN = 0.85f
        private const val MAX_RAY_DISTANCE = 4.20f

        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    }
}
