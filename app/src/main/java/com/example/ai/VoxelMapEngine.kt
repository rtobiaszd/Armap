package com.example.ai

import android.graphics.Bitmap
import com.example.model.CapturedPlaneSegment
import com.example.model.DenseMeshData
import com.example.model.Point2D
import com.example.model.Point3D
import com.example.model.SpatialCatalog
import com.example.model.SurfaceKind
import com.example.model.TerrainType
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Screen-projected 3D voxel vertex for the real-time camera overlay, colored by confidence & density.
 */
data class LiveVoxelPoint2D(
    val normX: Float,
    val normY: Float,
    val confidence: Float,
    val sampleCount: Int,
    val colorHex: String,
    val depthMeters: Float,
)

/**
 * Screen-projected wireframe triangle edge from the live triangulated mesh.
 */
data class LiveMeshEdge2D(
    val x0: Float,
    val y0: Float,
    val x1: Float,
    val y1: Float,
    val confidence: Float,
)

data class VoxelMapFrameResult(
    val timestampMs: Long,
    val sourceMode: DepthSourceMode,
    val terrainType: TerrainType,
    val globalRefinementPercent: Int,
    val totalVoxels: Int,
    val totalTriangles: Int,
    val isFrameRejected: Boolean,
    val liveVoxels2D: List<LiveVoxelPoint2D>,
    val liveMeshEdges2D: List<LiveMeshEdge2D>,
    val refinedFloors: List<CapturedPlaneSegment>,
    val refinedWalls: List<CapturedPlaneSegment>,
    val voxelPointCloud: List<Point3D>,
    val denseMesh: DenseMeshData,
    val floorY: Float,
    val sceneHintPt: String,
)

/**
 * 3D Spatial Voxel Grid (4 cm resolution) + Weighted Fusion + Selective Plane Snapping:
 *
 * - Accumulates calibrated world `(X, Y, Z, nx, ny, nz, R, G, B)` points in a continuous global hash grid.
 * - Applies **Plane Snapping ONLY** to large vertical surfaces (walls) and horizontal floor planes so
 *   long walls stay straight and duplicate-free without flattening real 3D geometry.
 * - Preserves detailed non-planar voxels (furniture, chairs, objects, architectural corners) freely
 *   and triangulates them alongside walls and floor into a continuous `DenseMeshData`.
 * - Rejects frames affected by rapid gyroscope motion blur or near-lens obstruction (`< 0.25m`).
 */
class VoxelMapEngine {

    private class VoxelCell(
        val key: Long,
        var sumX: Float = 0f,
        var sumY: Float = 0f,
        var sumZ: Float = 0f,
        var sumNx: Float = 0f,
        var sumNy: Float = 0f,
        var sumNz: Float = 0f,
        var sumR: Float = 0f,
        var sumG: Float = 0f,
        var sumB: Float = 0f,
        var weightSum: Float = 0f,
        var confSum: Float = 0f,
        var sampleCount: Int = 0,
        var objectVotes: Int = 0,
        var totalVotes: Int = 0,
        var lastSeenMs: Long = 0L,
        var isPlanarSnapped: Boolean = false,
    ) {
        fun add(v: DepthVertex3D, nowMs: Long) {
            val w = v.confidence.coerceIn(0.35f, 1.0f)
            sumX += v.x * w
            sumY += v.y * w
            sumZ += v.z * w
            sumNx += v.nx * w
            sumNy += v.ny * w
            sumNz += v.nz * w
            sumR += v.r * w
            sumG += v.g * w
            sumB += v.b * w
            weightSum += w
            confSum += v.confidence
            sampleCount += 1
            totalVotes += 1
            if (v.isForegroundObject) objectVotes += 1
            lastSeenMs = nowMs
        }

        val x: Float get() = sumX / weightSum.coerceAtLeast(1e-4f)
        val y: Float get() = sumY / weightSum.coerceAtLeast(1e-4f)
        val z: Float get() = sumZ / weightSum.coerceAtLeast(1e-4f)
        val nx: Float get() = sumNx / normalLen()
        val ny: Float get() = sumNy / normalLen()
        val nz: Float get() = sumNz / normalLen()
        val r: Int get() = (sumR / weightSum.coerceAtLeast(1e-4f)).roundToInt().coerceIn(0, 255)
        val g: Int get() = (sumG / weightSum.coerceAtLeast(1e-4f)).roundToInt().coerceIn(0, 255)
        val b: Int get() = (sumB / weightSum.coerceAtLeast(1e-4f)).roundToInt().coerceIn(0, 255)
        val avgConf: Float get() = (confSum / sampleCount.coerceAtLeast(1)).coerceIn(0f, 1f)
        val isObjectDominant: Boolean get() = totalVotes > 0 && objectVotes * 2 >= totalVotes
        val fusedConfidence: Float
            get() = (avgConf * 0.55f + min(1f, sampleCount / 6f) * 0.45f).coerceIn(0f, 1f)

        private fun normalLen(): Float =
            sqrt(sumNx * sumNx + sumNy * sumNy + sumNz * sumNz).coerceAtLeast(1e-4f)
    }

    private data class FittedWallPlane(
        val id: String,
        val nx: Float,
        val nz: Float,
        val tx: Float,
        val tz: Float,
        val originX: Float,
        val originZ: Float,
        val minT: Float,
        val maxT: Float,
        val minY: Float,
        val maxY: Float,
        val avgR: Int,
        val avgG: Int,
        val avgB: Int,
        val confidence: Float,
        val obsCount: Int,
        val inliers: List<VoxelCell>,
    ) {
        val length: Float get() = (maxT - minT).coerceAtLeast(0.25f)
        val centerX: Float get() = originX + tx * ((minT + maxT) * 0.5f)
        val centerZ: Float get() = originZ + tz * ((minT + maxT) * 0.5f)
        val rotYDeg: Float
            get() {
                var deg = Math.toDegrees(atan2(tz.toDouble(), tx.toDouble())).toFloat()
                if (deg < 0f) deg += 360f
                return deg
            }
    }

    private val voxelGrid = HashMap<Long, VoxelCell>(4096)
    private var integratedFrames = 0
    private var cachedFloors: List<CapturedPlaneSegment> = emptyList()
    private var cachedWalls: List<CapturedPlaneSegment> = emptyList()
    private var cachedDenseMesh: DenseMeshData = DenseMeshData()
    private var cachedFloorY: Float = 0f
    private var cachedCloud: List<Point3D> = emptyList()
    private var latestTexturePath: String? = null
    private val rng = Random(42)

    @Synchronized
    fun reset() {
        voxelGrid.clear()
        integratedFrames = 0
        cachedFloors = emptyList()
        cachedWalls = emptyList()
        cachedDenseMesh = DenseMeshData()
        cachedFloorY = 0f
        cachedCloud = emptyList()
        latestTexturePath = null
    }

    /**
     * Integrates a calibrated `DepthFrame3D` into the 4 cm 3D spatial voxel hash grid,
     * applies selective Plane Snapping to large walls & floor, preserves detailed non-planar
     * 3D objects/corners, builds the triangulated surface mesh, and projects the live overlay.
     */
    @Synchronized
    fun integrateDepthFrame(
        depthFrame: DepthFrame3D,
        cameraBitmapForTexture: Bitmap?,
        activeRoom: String,
        texturesDir: File?,
    ): VoxelMapFrameResult {
        val nowMs = depthFrame.timestampMs
        val rejected = depthFrame.isMotionBlurred || depthFrame.isNearOccluded

        if (!rejected && depthFrame.vertices.isNotEmpty()) {
            for (v in depthFrame.vertices) {
                val key = packVoxelKey(v.x, v.y, v.z)
                val cell = voxelGrid.getOrPut(key) { VoxelCell(key) }
                cell.add(v, nowMs)
            }
            integratedFrames++
            if (voxelGrid.size > MAX_ACTIVE_VOXELS) {
                pruneWeakestVoxels()
            }
            if (cameraBitmapForTexture != null && texturesDir != null && (latestTexturePath == null || integratedFrames % 16 == 1)) {
                saveEnvironmentSnapshotTexture(cameraBitmapForTexture, texturesDir)?.let {
                    latestTexturePath = it
                }
            }
        }

        val shouldRefit = !rejected && depthFrame.vertices.isNotEmpty() &&
            (integratedFrames <= 2 || integratedFrames % REFIT_INTERVAL_FRAMES == 0)

        if (shouldRefit && voxelGrid.size >= 24) {
            rebuildSelectivePlaneSnappedMesh(activeRoom, depthFrame.ambientIntensity)
        } else if (cachedCloud.isEmpty() && voxelGrid.isNotEmpty()) {
            cachedCloud = sampleVoxelCloud(maxPoints = 540)
        }

        val (livePts, liveEdges) = projectLiveOverlay(depthFrame)
        val totalTriangles = cachedDenseMesh.indices.size / 3
        val refinementPct = computeRefinementPercent()
        val terrain = inferTerrainFromGeometry(cachedWalls, cachedFloors, depthFrame.camPosY - cachedFloorY)

        val hint = if (rejected || depthFrame.vertices.isEmpty()) {
            depthFrame.sceneHintPt
        } else {
            String.format(
                Locale.US,
                "%s · %d voxels · %d tri",
                depthFrame.sourceMode.labelPt,
                voxelGrid.size,
                totalTriangles,
            )
        }

        return VoxelMapFrameResult(
            timestampMs = nowMs,
            sourceMode = depthFrame.sourceMode,
            terrainType = terrain,
            globalRefinementPercent = refinementPct,
            totalVoxels = voxelGrid.size,
            totalTriangles = totalTriangles,
            isFrameRejected = rejected,
            liveVoxels2D = livePts,
            liveMeshEdges2D = liveEdges,
            refinedFloors = cachedFloors,
            refinedWalls = cachedWalls,
            voxelPointCloud = cachedCloud,
            denseMesh = cachedDenseMesh,
            floorY = cachedFloorY,
            sceneHintPt = hint,
        )
    }

    @Synchronized
    fun exportCurrentDenseMesh(): DenseMeshData = cachedDenseMesh

    @Synchronized
    fun exportCurrentVoxelCloud(maxPoints: Int = 540): List<Point3D> =
        if (cachedCloud.isNotEmpty()) cachedCloud else sampleVoxelCloud(maxPoints)

    private fun rebuildSelectivePlaneSnappedMesh(activeRoom: String, ambientIntensity: Float) {
        val cells = voxelGrid.values.toList()
        if (cells.isEmpty()) return
        for (c in cells) c.isPlanarSnapped = false

        // 1. Horizontal Floor Plane Snapping (exclude foreground object voxels so furniture doesn't pull floor Y up)
        val backgroundCells = cells.filter { !it.isObjectDominant }
        val floorCandidates = backgroundCells.filter { it.ny > 0.55f }
            .ifEmpty { backgroundCells.sortedBy { it.y }.take(max(12, backgroundCells.size / 4)) }
        val floorY = fitFloorRansacY(floorCandidates)
        cachedFloorY = floorY

        val floorCells = backgroundCells.filter { abs(it.y - floorY) <= FLOOR_INLIER_TOLERANCE && it.ny >= 0.35f }
        for (fc in floorCells) {
            fc.isPlanarSnapped = true
        }
        val floorSegments = buildFloorGridSegments(floorCells, floorY, activeRoom, ambientIntensity)

        // 2. Large Vertical Wall Plane Snapping (exclude recognized objects like chairs/bicycles/tables from corrupting walls!)
        val wallCandidates = backgroundCells.filter {
            !it.isPlanarSnapped && abs(it.ny) <= 0.52f && it.y >= floorY + 0.14f && it.y <= floorY + 3.40f
        }
        val fittedWalls = fitLargeVerticalWallsRansac(wallCandidates, floorY)
        for (fw in fittedWalls) {
            for (inlier in fw.inliers) {
                inlier.isPlanarSnapped = true
            }
        }

        val wallSegments = fittedWalls.map { fw ->
            val h = (fw.maxY - floorY).coerceIn(1.20f, 3.20f)
            val cy = floorY + h * 0.5f
            val halfW = fw.length * 0.5f
            CapturedPlaneSegment(
                id = fw.id,
                kind = SurfaceKind.WALL,
                centerX = round2(fw.centerX),
                centerY = round2(cy),
                centerZ = round2(fw.centerZ),
                normalX = round2(fw.nx),
                normalY = 0f,
                normalZ = round2(fw.nz),
                widthMeters = round2(fw.length),
                heightMeters = round2(h),
                rotationYDegrees = round2(fw.rotYDeg),
                polygonXZ = listOf(
                    Point2D(round2(fw.centerX - fw.tx * halfW), round2(fw.centerZ - fw.tz * halfW)),
                    Point2D(round2(fw.centerX + fw.tx * halfW), round2(fw.centerZ + fw.tz * halfW)),
                ),
                dominantColorHex = SpatialCatalog.toColorHex(fw.avgR, fw.avgG, fw.avgB),
                roughness = 0.78f,
                texturePath = latestTexturePath,
                lightIntensity = ambientIntensity,
                roomName = activeRoom,
                observationCount = fw.obsCount,
                confidence = fw.confidence,
                structureTag = "PAREDE",
            )
        }

        // 3. Preserve non-planar & recognized object 3D geometry freely (furniture, bicycles, corners)
        val detailCells = cells.filter { cell ->
            !cell.isPlanarSnapped &&
                cell.y >= floorY + 0.04f &&
                cell.y <= floorY + 2.85f &&
                (cell.isObjectDominant || cell.sampleCount >= 2 || cell.fusedConfidence >= 0.68f)
        }

        // 4. Build unified triangulated DenseMeshData (Walls + Floor + Free 3D Object/Corner Surfaces)
        val mesh = buildTriangulatedSurfaceMesh(floorCells, floorY, fittedWalls, detailCells)

        cachedFloors = floorSegments
        cachedWalls = wallSegments
        cachedDenseMesh = mesh
        cachedCloud = sampleVoxelCloud(maxPoints = 540)
    }

    private fun fitFloorRansacY(candidates: List<VoxelCell>): Float {
        if (candidates.isEmpty()) return 0f
        var bestY = candidates.minOf { it.y }
        var bestScore = -1f

        val trials = min(35, candidates.size)
        for (t in 0 until trials) {
            val sampleY = candidates[rng.nextInt(candidates.size)].y
            var score = 0f
            for (c in candidates) {
                if (abs(c.y - sampleY) <= FLOOR_INLIER_TOLERANCE) {
                    score += c.fusedConfidence
                }
            }
            if (score > bestScore) {
                bestScore = score
                bestY = sampleY
            }
        }

        var wSum = 0f
        var ySum = 0f
        for (c in candidates) {
            if (abs(c.y - bestY) <= FLOOR_INLIER_TOLERANCE) {
                val w = c.fusedConfidence
                ySum += c.y * w
                wSum += w
            }
        }
        return if (wSum > 0f) ySum / wSum else bestY
    }

    private fun buildFloorGridSegments(
        floorCells: List<VoxelCell>,
        floorY: Float,
        activeRoom: String,
        ambientIntensity: Float,
    ): List<CapturedPlaneSegment> {
        if (floorCells.isEmpty()) return emptyList()
        val tileSize = 0.48f
        val bins = LinkedHashMap<Long, MutableList<VoxelCell>>()
        for (c in floorCells) {
            val bx = floor(c.x / tileSize).toInt()
            val bz = floor(c.z / tileSize).toInt()
            val k = ((bx.toLong() and 0xFFFFFFFFL) shl 32) or (bz.toLong() and 0xFFFFFFFFL)
            bins.getOrPut(k) { mutableListOf() }.add(c)
        }

        val out = ArrayList<CapturedPlaneSegment>(bins.size)
        val half = tileSize * 0.5f
        for ((k, group) in bins) {
            if (group.size < 2 && integratedFrames > 3) continue
            val bx = (k shr 32).toInt()
            val bz = k.toInt()
            val cx = (bx + 0.5f) * tileSize
            val cz = (bz + 0.5f) * tileSize
            var sr = 0; var sg = 0; var sb = 0; var cSum = 0f; var obsMax = 1
            for (v in group) {
                sr += v.r; sg += v.g; sb += v.b
                cSum += v.fusedConfidence
                if (v.sampleCount > obsMax) obsMax = v.sampleCount
            }
            val n = group.size
            out += CapturedPlaneSegment(
                id = "vfl_${bx}_${bz}",
                kind = SurfaceKind.FLOOR,
                centerX = round2(cx),
                centerY = round2(floorY),
                centerZ = round2(cz),
                normalX = 0f,
                normalY = 1f,
                normalZ = 0f,
                widthMeters = tileSize,
                heightMeters = tileSize,
                rotationYDegrees = 0f,
                polygonXZ = listOf(
                    Point2D(round2(cx - half), round2(cz - half)),
                    Point2D(round2(cx + half), round2(cz - half)),
                    Point2D(round2(cx + half), round2(cz + half)),
                    Point2D(round2(cx - half), round2(cz + half)),
                ),
                dominantColorHex = SpatialCatalog.toColorHex(sr / n, sg / n, sb / n),
                roughness = 0.74f,
                texturePath = latestTexturePath,
                lightIntensity = ambientIntensity,
                roomName = activeRoom,
                observationCount = obsMax,
                confidence = (cSum / n).coerceIn(0.35f, 0.98f),
                structureTag = "PISO",
            )
        }
        return out
    }

    /**
     * Selective Plane Snapping ONLY for large vertical walls (>= MIN_LARGE_WALL_LENGTH_METERS
     * and >= MIN_WALL_INLIERS). Small furniture/corners fail length/inlier thresholds cleanly
     * so their true 3D geometry remains free and unsnapped!
     */
    private fun fitLargeVerticalWallsRansac(
        candidates: List<VoxelCell>,
        floorY: Float,
    ): List<FittedWallPlane> {
        if (candidates.size < MIN_WALL_INLIERS) return emptyList()
        val remaining = candidates.toMutableList()
        val extracted = mutableListOf<FittedWallPlane>()

        for (planeIdx in 0 until MAX_RANSAC_PLANES) {
            if (remaining.size < MIN_WALL_INLIERS) break

            var bestNx = 0f
            var bestNz = 1f
            var bestInliers: MutableList<VoxelCell>? = null
            var bestScore = 0f

            val trials = min(RANSAC_ITERATIONS, remaining.size * 2)
            for (t in 0 until trials) {
                val p1 = remaining[rng.nextInt(remaining.size)]
                val p2 = remaining[rng.nextInt(remaining.size)]
                val dx = p2.x - p1.x
                val dz = p2.z - p1.z
                val len = hypot(dx, dz)
                if (len < 0.22f || len > 3.60f) continue

                val tx = dx / len
                val tz = dz / len
                var nx = -tz
                var nz = tx
                if (nx * p1.nx + nz * p1.nz < 0f) {
                    nx = -nx; nz = -nz
                }
                val d = nx * p1.x + nz * p1.z

                val inliers = mutableListOf<VoxelCell>()
                var score = 0f
                for (c in remaining) {
                    val dist = abs(nx * c.x + nz * c.z - d)
                    if (dist <= WALL_RANSAC_DIST_THRESHOLD) {
                        val nDot = abs(c.nx * nx + c.nz * nz)
                        if (nDot >= 0.50f) {
                            inliers.add(c)
                            score += c.fusedConfidence * (1f + nDot * 0.5f)
                        }
                    }
                }
                if (inliers.size >= MIN_WALL_INLIERS && score > bestScore) {
                    bestScore = score
                    bestNx = nx
                    bestNz = nz
                    bestInliers = inliers
                }
            }

            val inliers = bestInliers ?: break
            val (refNx, refNz, refCx, refCz) = refineLine2D(inliers, bestNx, bestNz)
            val refTx = -refNz
            val refTz = refNx

            val tightInliers = ArrayList<VoxelCell>(inliers.size)
            for (c in remaining) {
                val dist = abs(refNx * (c.x - refCx) + refNz * (c.z - refCz))
                if (dist <= WALL_RANSAC_DIST_THRESHOLD * 1.1f && abs(c.nx * refNx + c.nz * refNz) >= 0.45f) {
                    tightInliers.add(c)
                }
            }
            if (tightInliers.size < MIN_WALL_INLIERS) {
                remaining.removeAll(inliers.toSet())
                continue
            }

            val projected = tightInliers.map { c ->
                val t = (c.x - refCx) * refTx + (c.z - refCz) * refTz
                t to c
            }.sortedBy { it.first }

            val spans = mutableListOf<MutableList<Pair<Float, VoxelCell>>>()
            for (item in projected) {
                val curSpan = spans.lastOrNull()
                if (curSpan == null || (item.first - curSpan.last().first) <= DOOR_GAP_BREAK_METERS) {
                    (curSpan ?: mutableListOf<Pair<Float, VoxelCell>>().also { spans.add(it) }).add(item)
                } else {
                    spans.add(mutableListOf(item))
                }
            }

            for (sp in spans) {
                if (sp.size < MIN_WALL_INLIERS) continue
                val minT = sp.first().first
                val maxT = sp.last().first
                val minY = sp.minOf { it.second.y }
                val maxY = sp.maxOf { it.second.y }
                // Only snap surfaces tall & wide enough to be true room walls (preserves furniture/tables!)
                if (maxT - minT < MIN_LARGE_WALL_LENGTH_METERS) continue
                if (maxY - minY < MIN_LARGE_WALL_HEIGHT_SPAN && maxY < floorY + 1.35f) continue

                var sr = 0L; var sg = 0L; var sb = 0L
                var confSum = 0f; var obsMax = 1
                val spanCells = ArrayList<VoxelCell>(sp.size)
                for ((_, cell) in sp) {
                    spanCells.add(cell)
                    sr += cell.r; sg += cell.g; sb += cell.b
                    confSum += cell.fusedConfidence
                    if (cell.sampleCount > obsMax) obsMax = cell.sampleCount
                }
                val n = sp.size
                val segId = "rw_${planeIdx}_${((refCx * 10f).roundToInt())}_${((refCz * 10f).roundToInt())}"
                extracted.add(
                    FittedWallPlane(
                        id = segId,
                        nx = refNx,
                        nz = refNz,
                        tx = refTx,
                        tz = refTz,
                        originX = refCx,
                        originZ = refCz,
                        minT = minT,
                        maxT = maxT,
                        minY = min(minY, floorY),
                        maxY = max(maxY, floorY + 1.95f),
                        avgR = (sr / n).toInt().coerceIn(0, 255),
                        avgG = (sg / n).toInt().coerceIn(0, 255),
                        avgB = (sb / n).toInt().coerceIn(0, 255),
                        confidence = (confSum / n).coerceIn(0.45f, 0.99f),
                        obsCount = obsMax,
                        inliers = spanCells,
                    ),
                )
            }

            remaining.removeAll(tightInliers.toSet())
        }

        return mergeColinearWallSpans(extracted)
    }

    private fun mergeColinearWallSpans(walls: List<FittedWallPlane>): List<FittedWallPlane> {
        if (walls.size <= 1) return walls
        val merged = mutableListOf<FittedWallPlane>()
        val used = BooleanArray(walls.size)

        for (i in walls.indices) {
            if (used[i]) continue
            used[i] = true
            var acc = walls[i]
            val groupInliers = acc.inliers.toMutableList()

            var changed = true
            while (changed) {
                changed = false
                for (j in walls.indices) {
                    if (used[j]) continue
                    val cand = walls[j]
                    val dotN = abs(acc.nx * cand.nx + acc.nz * cand.nz)
                    if (dotN < 0.97f) continue

                    val perpDist = abs(acc.nx * (cand.centerX - acc.centerX) + acc.nz * (cand.centerZ - acc.centerZ))
                    if (perpDist > 0.16f) continue

                    val candT0 = (cand.originX + cand.tx * cand.minT - acc.originX) * acc.tx +
                        (cand.originZ + cand.tz * cand.minT - acc.originZ) * acc.tz
                    val candT1 = (cand.originX + cand.tx * cand.maxT - acc.originX) * acc.tx +
                        (cand.originZ + cand.tz * cand.maxT - acc.originZ) * acc.tz
                    val cMin = min(candT0, candT1)
                    val cMax = max(candT0, candT1)
                    val gap = max(cMin - acc.maxT, acc.minT - cMax)
                    if (gap > DOOR_GAP_BREAK_METERS) continue

                    used[j] = true
                    groupInliers.addAll(cand.inliers)
                    acc = acc.copy(
                        minT = min(acc.minT, cMin),
                        maxT = max(acc.maxT, cMax),
                        minY = min(acc.minY, cand.minY),
                        maxY = max(acc.maxY, cand.maxY),
                        obsCount = max(acc.obsCount, cand.obsCount),
                        confidence = max(acc.confidence, cand.confidence),
                        inliers = groupInliers,
                    )
                    changed = true
                }
            }
            merged.add(acc)
        }
        return merged
    }

    /**
     * Generates a unified indexed triangulated mesh combining:
     * 1. Snapped continuous RANSAC vertical walls,
     * 2. Snapped observed floor tiles (preserving L/T/U footprints),
     * 3. Preserved non-planar 3D detail geometry (furniture, chairs, objects, corners) as oriented surfels/quads.
     */
    private fun buildTriangulatedSurfaceMesh(
        floorCells: List<VoxelCell>,
        floorY: Float,
        walls: List<FittedWallPlane>,
        detailCells: List<VoxelCell>,
    ): DenseMeshData {
        val positions = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val uvs = ArrayList<Float>()
        val colors = ArrayList<Float>()
        val indices = ArrayList<Int>()
        var vertexCount = 0

        fun emitVertex(
            x: Float, y: Float, z: Float,
            nx: Float, ny: Float, nz: Float,
            u: Float, v: Float,
            r: Float, g: Float, b: Float,
        ): Int {
            positions.add(x); positions.add(y); positions.add(z)
            normals.add(nx); normals.add(ny); normals.add(nz)
            uvs.add(u); uvs.add(v)
            colors.add(r.coerceIn(0f, 1f)); colors.add(g.coerceIn(0f, 1f)); colors.add(b.coerceIn(0f, 1f))
            return vertexCount++
        }

        fun emitQuad(i00: Int, i10: Int, i11: Int, i01: Int) {
            indices.add(i00); indices.add(i10); indices.add(i11)
            indices.add(i00); indices.add(i11); indices.add(i01)
        }

        // 1. Snapped continuous walls
        val cellStep = 0.22f
        for (w in walls) {
            val cols = ((w.maxT - w.minT) / cellStep).roundToInt().coerceIn(2, 24)
            val wallTop = max(w.maxY, floorY + 2.20f).coerceAtMost(floorY + 3.20f)
            val rows = ((wallTop - floorY) / cellStep).roundToInt().coerceIn(3, 14)

            val vertGrid = IntArray((rows + 1) * (cols + 1))
            for (r in 0..rows) {
                val fy = floorY + (r.toFloat() / rows) * (wallTop - floorY)
                val vCoord = 1f - (r.toFloat() / rows)
                for (c in 0..cols) {
                    val t = w.minT + (c.toFloat() / cols) * (w.maxT - w.minT)
                    val uCoord = c.toFloat() / cols
                    val wx = w.originX + w.tx * t
                    val wz = w.originZ + w.tz * t

                    var rAcc = 0f; var gAcc = 0f; var bAcc = 0f; var wAcc = 0f
                    for (inlier in w.inliers) {
                        val it = (inlier.x - w.originX) * w.tx + (inlier.z - w.originZ) * w.tz
                        val dt = abs(it - t)
                        val dy = abs(inlier.y - fy)
                        if (dt <= cellStep * 1.4f && dy <= cellStep * 2.2f) {
                            val wt = inlier.fusedConfidence / (0.05f + dt + dy)
                            rAcc += (inlier.r / 255f) * wt
                            gAcc += (inlier.g / 255f) * wt
                            bAcc += (inlier.b / 255f) * wt
                            wAcc += wt
                        }
                    }
                    val cr = if (wAcc > 0f) rAcc / wAcc else w.avgR / 255f
                    val cg = if (wAcc > 0f) gAcc / wAcc else w.avgG / 255f
                    val cb = if (wAcc > 0f) bAcc / wAcc else w.avgB / 255f

                    vertGrid[r * (cols + 1) + c] = emitVertex(
                        wx, fy, wz,
                        w.nx, 0f, w.nz,
                        uCoord, vCoord,
                        cr, cg, cb,
                    )
                }
            }

            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val i00 = vertGrid[r * (cols + 1) + c]
                    val i10 = vertGrid[r * (cols + 1) + c + 1]
                    val i11 = vertGrid[(r + 1) * (cols + 1) + c + 1]
                    val i01 = vertGrid[(r + 1) * (cols + 1) + c]
                    emitQuad(i00, i10, i11, i01)
                }
            }
        }

        // 2. Observed Floor surface
        if (floorCells.isNotEmpty()) {
            val fStep = 0.28f
            val occupied = HashMap<Long, VoxelCell>()
            for (fc in floorCells) {
                val gx = floor(fc.x / fStep).toInt()
                val gz = floor(fc.z / fStep).toInt()
                val key = ((gx.toLong() and 0xFFFFFFFFL) shl 32) or (gz.toLong() and 0xFFFFFFFFL)
                val prev = occupied[key]
                if (prev == null || fc.fusedConfidence > prev.fusedConfidence) {
                    occupied[key] = fc
                }
            }

            val cornerCache = HashMap<Long, Int>(occupied.size * 2)
            fun getOrEmitFloorVertex(gx: Int, gz: Int, cell: VoxelCell): Int {
                val vKey = ((gx.toLong() and 0xFFFFFFFFL) shl 32) or (gz.toLong() and 0xFFFFFFFFL)
                return cornerCache.getOrPut(vKey) {
                    val wx = gx * fStep
                    val wz = gz * fStep
                    emitVertex(
                        wx, floorY, wz,
                        0f, 1f, 0f,
                        ((wx * 0.5f) % 1f + 1f) % 1f,
                        ((wz * 0.5f) % 1f + 1f) % 1f,
                        cell.r / 255f, cell.g / 255f, cell.b / 255f,
                    )
                }
            }

            for ((key, cell) in occupied) {
                val gx = (key shr 32).toInt()
                val gz = key.toInt()
                val i00 = getOrEmitFloorVertex(gx, gz, cell)
                val i10 = getOrEmitFloorVertex(gx + 1, gz, cell)
                val i11 = getOrEmitFloorVertex(gx + 1, gz + 1, cell)
                val i01 = getOrEmitFloorVertex(gx, gz + 1, cell)
                emitQuad(i00, i01, i11, i10)
            }
        }

        // 3. Detailed non-planar 3D geometry (furniture, chairs, objects & corners)
        if (detailCells.isNotEmpty()) {
            val dStep = 0.08f
            val binned = HashMap<Long, VoxelCell>(detailCells.size)
            for (dc in detailCells) {
                val bx = floor(dc.x / dStep).toInt()
                val by = floor(dc.y / dStep).toInt()
                val bz = floor(dc.z / dStep).toInt()
                val key = (bx + 4096L) or ((by + 4096L) shl 14) or ((bz + 4096L) shl 28)
                val prev = binned[key]
                if (prev == null || dc.fusedConfidence > prev.fusedConfidence) {
                    binned[key] = dc
                }
            }

            val half = dStep * 0.52f
            var count = 0
            for (cell in binned.values) {
                if (count++ >= MAX_DETAIL_SURFEL_QUADS) break
                val nx = cell.nx
                val ny = cell.ny
                val nz = cell.nz

                // Orthonormal tangent basis around the fused surface normal
                var ux = if (abs(ny) < 0.85f) 0f else 1f
                var uy = if (abs(ny) < 0.85f) 1f else 0f
                var uz = 0f
                // t1 = normalize(u x n)
                var t1x = uy * nz - uz * ny
                var t1y = uz * nx - ux * nz
                var t1z = ux * ny - uy * nx
                val l1 = sqrt(t1x * t1x + t1y * t1y + t1z * t1z).coerceAtLeast(1e-4f)
                t1x /= l1; t1y /= l1; t1z /= l1
                // t2 = n x t1
                val t2x = ny * t1z - nz * t1y
                val t2y = nz * t1x - nx * t1z
                val t2z = nx * t1y - ny * t1x

                val r = cell.r / 255f
                val g = cell.g / 255f
                val b = cell.b / 255f
                val cx = cell.x; val cy = cell.y; val cz = cell.z

                val i00 = emitVertex(cx - t1x * half - t2x * half, cy - t1y * half - t2y * half, cz - t1z * half - t2z * half, nx, ny, nz, 0f, 0f, r, g, b)
                val i10 = emitVertex(cx + t1x * half - t2x * half, cy + t1y * half - t2y * half, cz + t1z * half - t2z * half, nx, ny, nz, 1f, 0f, r, g, b)
                val i11 = emitVertex(cx + t1x * half + t2x * half, cy + t1y * half + t2y * half, cz + t1z * half + t2z * half, nx, ny, nz, 1f, 1f, r, g, b)
                val i01 = emitVertex(cx - t1x * half + t2x * half, cy - t1y * half + t2y * half, cz - t1z * half + t2z * half, nx, ny, nz, 0f, 1f, r, g, b)
                emitQuad(i00, i10, i11, i01)
            }
        }

        return DenseMeshData(
            positions = positions,
            normals = normals,
            uvs = uvs,
            colors = colors,
            indices = indices,
            texturePath = latestTexturePath,
        )
    }

    private fun projectLiveOverlay(frame: DepthFrame3D): Pair<List<LiveVoxelPoint2D>, List<LiveMeshEdge2D>> {
        val inv = frame.invPoseMatrix ?: return emptyList<LiveVoxelPoint2D>() to emptyList()
        if (voxelGrid.isEmpty()) return emptyList<LiveVoxelPoint2D>() to emptyList()

        fun projectWorld(wx: Float, wy: Float, wz: Float): Triple<Float, Float, Float>? {
            val xc = inv[0] * wx + inv[4] * wy + inv[8] * wz + inv[12]
            val yc = inv[1] * wx + inv[5] * wy + inv[9] * wz + inv[13]
            val zc = inv[2] * wx + inv[6] * wy + inv[10] * wz + inv[14]
            val depth = -zc
            if (depth <= 0.18f || depth > 7.2f) return null
            val u = frame.cxNorm + (xc / depth) * frame.fxNorm
            val v = frame.cyNorm - (yc / depth) * frame.fyNorm
            if (u < -0.02f || u > 1.02f || v < -0.02f || v > 1.02f) return null
            return Triple(u, v, depth)
        }

        val pts = ArrayList<LiveVoxelPoint2D>(280)
        val stride = max(1, voxelGrid.size / 280)
        var i = 0
        for (cell in voxelGrid.values) {
            if (i++ % stride != 0) continue
            val proj = projectWorld(cell.x, cell.y, cell.z) ?: continue
            pts.add(
                LiveVoxelPoint2D(
                    normX = proj.first,
                    normY = proj.second,
                    confidence = cell.fusedConfidence,
                    sampleCount = cell.sampleCount,
                    colorHex = SpatialCatalog.toColorHex(cell.r, cell.g, cell.b),
                    depthMeters = proj.third,
                ),
            )
            if (pts.size >= 280) break
        }

        val edges = ArrayList<LiveMeshEdge2D>(180)
        val mesh = cachedDenseMesh
        val triCount = mesh.indices.size / 3
        if (triCount > 0) {
            val triStride = max(1, triCount / 95)
            var t = 0
            while (t < triCount && edges.size < 180) {
                val i0 = mesh.indices[t * 3]
                val i1 = mesh.indices[t * 3 + 1]
                val i2 = mesh.indices[t * 3 + 2]
                val p0 = projectWorld(mesh.positions[i0 * 3], mesh.positions[i0 * 3 + 1], mesh.positions[i0 * 3 + 2])
                val p1 = projectWorld(mesh.positions[i1 * 3], mesh.positions[i1 * 3 + 1], mesh.positions[i1 * 3 + 2])
                val p2 = projectWorld(mesh.positions[i2 * 3], mesh.positions[i2 * 3 + 1], mesh.positions[i2 * 3 + 2])
                if (p0 != null && p1 != null) {
                    edges.add(LiveMeshEdge2D(p0.first, p0.second, p1.first, p1.second, 0.85f))
                }
                if (p1 != null && p2 != null) {
                    edges.add(LiveMeshEdge2D(p1.first, p1.second, p2.first, p2.second, 0.85f))
                }
                t += triStride
            }
        }

        return pts to edges
    }

    private fun refineLine2D(
        inliers: List<VoxelCell>,
        fallbackNx: Float,
        fallbackNz: Float,
    ): LineFit2D {
        var wSum = 0f; var mx = 0f; var mz = 0f
        for (c in inliers) {
            val w = c.fusedConfidence
            mx += c.x * w; mz += c.z * w; wSum += w
        }
        mx /= wSum.coerceAtLeast(1e-4f)
        mz /= wSum.coerceAtLeast(1e-4f)

        var sxx = 0f; var szz = 0f; var sxz = 0f
        for (c in inliers) {
            val w = c.fusedConfidence
            val dx = c.x - mx
            val dz = c.z - mz
            sxx += w * dx * dx
            szz += w * dz * dz
            sxz += w * dx * dz
        }
        val diff = sxx - szz
        val disc = sqrt(diff * diff + 4f * sxz * sxz)
        val lambdaMin = 0.5f * (sxx + szz - disc)
        var nx: Float
        var nz: Float
        if (abs(sxz) > 1e-6f) {
            nx = sxz
            nz = lambdaMin - sxx
        } else if (sxx < szz) {
            nx = 1f; nz = 0f
        } else {
            nx = 0f; nz = 1f
        }
        val len = hypot(nx, nz)
        if (len < 1e-5f) {
            nx = fallbackNx; nz = fallbackNz
        } else {
            nx /= len; nz /= len
            if (nx * fallbackNx + nz * fallbackNz < 0f) {
                nx = -nx; nz = -nz
            }
        }
        return LineFit2D(nx, nz, mx, mz)
    }

    private fun sampleVoxelCloud(maxPoints: Int): List<Point3D> {
        if (voxelGrid.isEmpty()) return emptyList()
        val stride = max(1, voxelGrid.size / maxPoints)
        val out = ArrayList<Point3D>(min(maxPoints, voxelGrid.size))
        var i = 0
        for (cell in voxelGrid.values) {
            if (i++ % stride != 0) continue
            out.add(
                Point3D(
                    x = round2(cell.x),
                    y = round2(cell.y),
                    z = round2(cell.z),
                    colorHex = SpatialCatalog.toColorHex(cell.r, cell.g, cell.b),
                    confidence = round2(cell.fusedConfidence),
                    sampleCount = cell.sampleCount,
                ),
            )
            if (out.size >= maxPoints) break
        }
        return out
    }

    private fun pruneWeakestVoxels() {
        val targetRemove = voxelGrid.size - (MAX_ACTIVE_VOXELS * 4 / 5)
        if (targetRemove <= 0) return
        val victims = voxelGrid.values
            .sortedWith(compareBy({ it.sampleCount }, { it.lastSeenMs }))
            .take(targetRemove)
        for (v in victims) {
            voxelGrid.remove(v.key)
        }
    }

    private fun computeRefinementPercent(): Int {
        if (voxelGrid.isEmpty()) return 0
        var sum = 0f
        var cnt = 0
        val stride = max(1, voxelGrid.size / 300)
        var i = 0
        for (cell in voxelGrid.values) {
            if (i++ % stride != 0) continue
            sum += cell.fusedConfidence
            cnt++
        }
        val avgConf = if (cnt > 0) sum / cnt else 0f
        val coverageFactor = min(1f, voxelGrid.size / 1400f)
        return ((avgConf * 0.65f + coverageFactor * 0.35f) * 100f).roundToInt().coerceIn(0, 100)
    }

    private fun inferTerrainFromGeometry(
        walls: List<CapturedPlaneSegment>,
        floors: List<CapturedPlaneSegment>,
        camHeight: Float,
    ): TerrainType {
        if (walls.isEmpty() && floors.isEmpty()) return TerrainType.UNKNOWN
        if (walls.size >= 2) {
            for (i in walls.indices) {
                for (j in i + 1 until walls.size) {
                    val a = walls[i]; val b = walls[j]
                    val dot = abs(a.normalX * b.normalX + a.normalZ * b.normalZ)
                    val dist = hypot(a.centerX - b.centerX, a.centerZ - b.centerZ)
                    if (dot > 0.90f && dist in 0.85f..2.15f) return TerrainType.CORRIDOR
                }
            }
        }
        val maxSpan = floors.maxOfOrNull { it.centerX }?.let { maxX ->
            val minX = floors.minOf { it.centerX }
            maxX - minX
        } ?: 0f
        return when {
            maxSpan > 5.0f && camHeight > 1.8f -> TerrainType.OUTDOOR_TERRAIN
            else -> TerrainType.INDOOR_ROOM
        }
    }

    private fun saveEnvironmentSnapshotTexture(bitmap: Bitmap, texturesDir: File): String? = runCatching {
        texturesDir.mkdirs()
        val file = File(texturesDir, "dense_env_atlas.jpg")
        val scaled = Bitmap.createScaledBitmap(bitmap, 512, 512, true)
        FileOutputStream(file).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 84, fos)
        }
        if (scaled !== bitmap) scaled.recycle()
        file.absolutePath
    }.getOrNull()

    private data class LineFit2D(val nx: Float, val nz: Float, val cx: Float, val cz: Float)

    companion object {
        const val VOXEL_SIZE_METERS = 0.04f // 4 cm spatial voxel cells
        private const val COORD_OFFSET = 1048576
        private const val MAX_ACTIVE_VOXELS = 20000
        private const val MAX_DETAIL_SURFEL_QUADS = 650
        private const val REFIT_INTERVAL_FRAMES = 3
        private const val FLOOR_INLIER_TOLERANCE = 0.07f
        private const val WALL_RANSAC_DIST_THRESHOLD = 0.075f
        private const val MIN_WALL_INLIERS = 18
        private const val MAX_RANSAC_PLANES = 14
        private const val RANSAC_ITERATIONS = 48
        private const val DOOR_GAP_BREAK_METERS = 0.65f
        private const val MIN_LARGE_WALL_LENGTH_METERS = 0.70f
        private const val MIN_LARGE_WALL_HEIGHT_SPAN = 0.75f

        fun packVoxelKey(x: Float, y: Float, z: Float): Long {
            val vx = (floor(x / VOXEL_SIZE_METERS).toInt() + COORD_OFFSET).coerceIn(0, 0x1FFFFF)
            val vy = (floor(y / VOXEL_SIZE_METERS).toInt() + COORD_OFFSET).coerceIn(0, 0x1FFFFF)
            val vz = (floor(z / VOXEL_SIZE_METERS).toInt() + COORD_OFFSET).coerceIn(0, 0x1FFFFF)
            return vx.toLong() or (vy.toLong() shl 21) or (vz.toLong() shl 42)
        }

        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
    }
}
