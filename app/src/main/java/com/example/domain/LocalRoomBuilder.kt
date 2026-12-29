package com.example.domain

import com.example.model.CapturedPlaneSegment
import com.example.model.DenseMeshData
import com.example.model.DoorWay
import com.example.model.FullScanProject
import com.example.model.ObjectCategory
import com.example.model.Point2D
import com.example.model.Point3D
import com.example.model.RoomStructure
import com.example.model.ScannedObject3D
import com.example.model.TerrainType
import com.example.model.WifiPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Reconstructs real 2D & 3D architecture strictly from captured sensor data:
 * ARCore floor planes, vertical wall planes, 3D point cloud, camera trajectory,
 * real Wi-Fi readings (when connected), and detected objects with real textures.
 * Zero mock data or demo generators.
 */
object LocalRoomBuilder {

    private const val WALL_MARGIN_METERS = 0.25f
    private const val SNAP_STEP = 0.05f
    private const val MIN_ROOM_SIDE = 1.20f

    fun buildProject(
        scanId: String = UUID.randomUUID().toString(),
        floorPlanes: List<CapturedPlaneSegment>,
        wallPlanes: List<CapturedPlaneSegment>,
        pointCloudSamples: List<Point3D>,
        denseMesh: DenseMeshData? = null,
        trajectory: List<Point3D>,
        wifiPoints: List<WifiPoint>,
        objects: List<ScannedObject3D>,
        ambientIntensity: Float,
        ambientColorHex: String?,
        usedDepthApi: Boolean,
        usedMediaPipe: Boolean,
        terrainType: TerrainType = TerrainType.UNKNOWN,
        refinementScore: Float = 0f,
    ): FullScanProject? {
        val hasAnyData = floorPlanes.isNotEmpty() ||
            wallPlanes.isNotEmpty() ||
            objects.isNotEmpty() ||
            pointCloudSamples.isNotEmpty() ||
            (denseMesh != null && denseMesh.indices.isNotEmpty()) ||
            trajectory.isNotEmpty()

        if (!hasAnyData) return null

        val assignedObjects = AutoRoomClassifier.autoAssignRooms(objects)

        // Deduplicate walls spatially (preserving distinct parallel walls in L-corridors & rooms!)
        val mergedWalls = mutableListOf<CapturedPlaneSegment>()
        val wallSeen = mutableMapOf<String, Int>()
        wallPlanes.forEach { w ->
            val key = if (!w.wallSide.isNullOrBlank()) "${w.roomName}_${w.wallSide}" else w.id
            val existingIdx = wallSeen[key]
            if (existingIdx == null) {
                wallSeen[key] = mergedWalls.size
                mergedWalls.add(w)
            } else {
                val prev = mergedWalls[existingIdx]
                if (w.texturePath != null || prev.texturePath == null) {
                    mergedWalls[existingIdx] = w.copy(
                        dominantColorHex = w.dominantColorHex ?: prev.dominantColorHex,
                        texturePath = w.texturePath ?: prev.texturePath,
                    )
                }
            }
        }

        // Collect all room keys from objects, floor planes, wall planes, and trajectory
        val roomNames = LinkedHashSet<String>()
        assignedObjects.forEach { roomNames.add(it.roomName) }
        floorPlanes.forEach { roomNames.add(it.roomName) }
        mergedWalls.forEach { roomNames.add(it.roomName) }
        wifiPoints.forEach { roomNames.add(it.roomName) }
        if (roomNames.isEmpty()) roomNames.add("Ambiente 1")

        // Cross-reference floorY and ceiling height from real vertical walls
        val realFloorY = floorPlanes.map { it.centerY }.average().takeIf { !it.isNaN() }?.toFloat()
            ?: (pointCloudSamples.minOfOrNull { it.y } ?: 0f)

        val estimatedCeiling = mergedWalls
            .map { (it.centerY + it.heightMeters / 2f) - realFloorY }
            .filter { it in 1.8f..4.2f }
            .maxOrNull()
            ?: 2.55f

        val rooms = roomNames.map { roomName ->
            val rFloors = floorPlanes.filter { it.roomName == roomName }
            val rWalls = mergedWalls.filter { it.roomName == roomName }
            val rObjs = assignedObjects.filter { it.roomName == roomName }
            val rWifi = wifiPoints.filter { it.roomName == roomName }

            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE

            fun include(x: Float, z: Float) {
                minX = min(minX, x); maxX = max(maxX, x)
                minZ = min(minZ, z); maxZ = max(maxZ, z)
            }

            rFloors.forEach { fl ->
                if (fl.polygonXZ.isNotEmpty()) {
                    fl.polygonXZ.forEach { include(it.x, it.z) }
                } else {
                    include(fl.centerX - fl.widthMeters / 2f, fl.centerZ - fl.heightMeters / 2f)
                    include(fl.centerX + fl.widthMeters / 2f, fl.centerZ + fl.heightMeters / 2f)
                }
            }
            rWalls.forEach { w ->
                include(w.centerX, w.centerZ)
                w.polygonXZ.forEach { include(it.x, it.z) }
            }
            rObjs.forEach { obj ->
                include(obj.x - obj.widthMeters / 2f, obj.z - obj.depthMeters / 2f)
                include(obj.x + obj.widthMeters / 2f, obj.z + obj.depthMeters / 2f)
            }
            rWifi.forEach { include(it.x, it.z) }

            // If this room alone had sparse bounds, fold in trajectory + point cloud
            if (minX == Float.MAX_VALUE || (maxX - minX) < 0.8f || (maxZ - minZ) < 0.8f) {
                trajectory.forEach { include(it.x, it.z) }
                pointCloudSamples.forEach { include(it.x, it.z) }
            }

            if (minX == Float.MAX_VALUE) {
                minX = -1f; maxX = 1f; minZ = -1f; maxZ = 1f
            }

            val margin = if (rWalls.isNotEmpty()) 0.06f else WALL_MARGIN_METERS
            val originX = snap(minX - margin)
            val originZ = snap(minZ - margin)
            val width = max(snap((maxX + margin) - originX), MIN_ROOM_SIDE)
            val length = max(snap((maxZ + margin) - originZ), MIN_ROOM_SIDE)

            // Real average RSSI ONLY when real Wi-Fi points exist for this room
            val avgRssi: Int? = if (rWifi.isNotEmpty()) rWifi.map { it.rssiDbm }.average().roundToInt() else null

            // Real captured floor / wall color & texture from closest planes
            val bestFloor = rFloors.firstOrNull { it.texturePath != null } ?: rFloors.firstOrNull()
            val bestWall = rWalls.firstOrNull { it.texturePath != null } ?: rWalls.firstOrNull()

            // Preserve TRUE non-convex L/T/U shapes! Only use a convex hull for a single ARCore plane;
            // multi-tile video maps keep their exact floor tile union so corridor bends are never filled in.
            val useMultiTileFloor = rFloors.size >= 3 && rFloors.all { it.id.startsWith("vfl_") || it.id.startsWith("fl_") }
            val polygon = if (!useMultiTileFloor && rFloors.isNotEmpty()) {
                val hullPoints = mutableListOf<Point2D>()
                rFloors.forEach { hullPoints.addAll(it.polygonXZ) }
                if (hullPoints.size >= 3) computeConvexHullXZ(hullPoints) else emptyList()
            } else emptyList()

            val computedArea = if (useMultiTileFloor) {
                rFloors.sumOf { (it.widthMeters * it.heightMeters).toDouble() }.toFloat()
                    .coerceAtLeast(1.0f)
            } else if (polygon.size >= 3) {
                polygonArea(polygon).coerceAtLeast(width * length * 0.45f)
            } else {
                width * length
            }

            RoomStructure(
                name = roomName,
                originX = originX,
                originZ = originZ,
                widthMeters = width,
                lengthMeters = length,
                areaSqMeters = round2(computedArea),
                avgRssiDbm = avgRssi,
                ceilingHeightMeters = round2(estimatedCeiling),
                floorY = round2(realFloorY),
                floorColorHex = bestFloor?.dominantColorHex,
                wallColorHex = bestWall?.dominantColorHex,
                floorTexturePath = bestFloor?.texturePath,
                wallTexturePath = bestWall?.texturePath,
                polygonXZ = polygon,
            )
        }

        val roomMap = rooms.associateBy { it.name }

        // Detect doorways across real room transitions AND recognized DOOR objects
        val doors = mutableListOf<DoorWay>()
        val seenPairs = mutableSetOf<Set<String>>()
        for (i in 1 until wifiPoints.size) {
            val prev = wifiPoints[i - 1]
            val curr = wifiPoints[i]
            if (prev.roomName != curr.roomName) {
                val key = setOf(prev.roomName, curr.roomName)
                if (key !in seenPairs) {
                    seenPairs.add(key)
                    doors.add(computeDoorWay(prev, curr, roomMap[prev.roomName], roomMap[curr.roomName]))
                }
            }
        }

        // Convert confirmed/recognized DOOR objects into architectural 2D DoorWay openings
        assignedObjects.filter { it.category == ObjectCategory.DOOR }.forEach { doorObj ->
            val normRot = ((doorObj.rotationYDegrees % 180f) + 180f) % 180f
            val isHoriz = normRot < 45f || normRot > 135f
            val dup = doors.any { hypot((it.x - doorObj.x).toDouble(), (it.z - doorObj.z).toDouble()) < 0.7 }
            if (!dup) {
                doors.add(
                    DoorWay(
                        x = snap(doorObj.x),
                        z = snap(doorObj.z),
                        isHorizontal = isHoriz,
                        betweenRooms = doorObj.roomName to doorObj.roomName,
                    ),
                )
            }
        }

        // Cross-reference each object's height & position against real room bounds (preserving captured orientation!)
        val alignedObjects = assignedObjects.map { obj ->
            val room = roomMap[obj.roomName] ?: nearestRoom(obj.x, obj.z, rooms)
            if (room == null) {
                obj
            } else {
                val rotY = if (abs(obj.rotationYDegrees) > 1f) {
                    obj.rotationYDegrees
                } else {
                    computeWallAlignedRotation(obj, room, mergedWalls)
                }
                obj.copy(
                    y = round2(if (obj.category == ObjectCategory.WINDOW) realFloorY + 0.95f else realFloorY),
                    rotationYDegrees = round2(rotY),
                    roomName = room.name,
                )
            }
        }

        val totalArea = round2(rooms.sumOf { it.areaSqMeters.toDouble() }.toFloat())
        val timestamp = System.currentTimeMillis()
        val labelDate = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(timestamp))
        val name = if (rooms.size == 1) "${rooms.first().name} · $labelDate" else "Mapeamento · $labelDate"

        return FullScanProject(
            id = scanId,
            name = name,
            createdAtMillis = timestamp,
            rooms = rooms,
            walls = mergedWalls,
            floorPlanes = floorPlanes,
            doors = doors,
            objects = alignedObjects,
            wifiPoints = wifiPoints,
            pointCloudSample = pointCloudSamples.takeLast(520),
            denseMesh = denseMesh?.takeIf { it.indices.isNotEmpty() },
            totalAreaSqMeters = totalArea,
            ambientIntensity = ambientIntensity,
            ambientColorHex = ambientColorHex,
            usedDepthApi = usedDepthApi,
            usedMediaPipe = usedMediaPipe,
            usedWifi = wifiPoints.isNotEmpty(),
            terrainType = terrainType,
            refinementScore = refinementScore,
        )
    }

    private fun computeWallAlignedRotation(
        obj: ScannedObject3D,
        room: RoomStructure,
        realWalls: List<CapturedPlaneSegment>,
    ): Float {
        // Prefer orientation parallel to nearest real captured vertical ARCore wall
        val nearestWall = realWalls.minByOrNull { hypot((it.centerX - obj.x).toDouble(), (it.centerZ - obj.z).toDouble()) }
        if (nearestWall != null && hypot((nearestWall.centerX - obj.x).toDouble(), (nearestWall.centerZ - obj.z).toDouble()) < 2.2) {
            return nearestWall.rotationYDegrees
        }

        val distNorth = abs(obj.z - room.originZ)
        val distSouth = abs((room.originZ + room.lengthMeters) - obj.z)
        val distWest = abs(obj.x - room.originX)
        val distEast = abs((room.originX + room.widthMeters) - obj.x)

        val minDist = minOf(distNorth, distSouth, distWest, distEast)
        return when (minDist) {
            distNorth -> 0f
            distSouth -> 180f
            distWest -> 90f
            else -> 270f
        }
    }

    private fun computeDoorWay(
        prev: WifiPoint,
        curr: WifiPoint,
        roomA: RoomStructure?,
        roomB: RoomStructure?,
    ): DoorWay {
        val midX = snap((prev.x + curr.x) / 2f)
        val midZ = snap((prev.z + curr.z) / 2f)

        val isHorizontal = if (roomA != null && roomB != null) {
            val cAZ = roomA.originZ + roomA.lengthMeters / 2f
            val cBZ = roomB.originZ + roomB.lengthMeters / 2f
            val cAX = roomA.originX + roomA.widthMeters / 2f
            val cBX = roomB.originX + roomB.widthMeters / 2f
            abs(cBZ - cAZ) >= abs(cBX - cAX)
        } else {
            abs(curr.z - prev.z) >= abs(curr.x - prev.x)
        }
        return DoorWay(x = midX, z = midZ, isHorizontal = isHorizontal, betweenRooms = prev.roomName to curr.roomName)
    }

    private fun nearestRoom(x: Float, z: Float, rooms: List<RoomStructure>): RoomStructure? {
        return rooms.minByOrNull { r ->
            val dx = x - (r.originX + r.widthMeters / 2f)
            val dz = z - (r.originZ + r.lengthMeters / 2f)
            sqrt(dx * dx + dz * dz)
        }
    }

    private fun computeConvexHullXZ(points: List<Point2D>): List<Point2D> {
        val sorted = points.distinctBy { "${it.x}_${it.z}" }.sortedWith(compareBy({ it.x }, { it.z }))
        if (sorted.size <= 3) return sorted

        fun cross(o: Point2D, a: Point2D, b: Point2D): Float =
            (a.x - o.x) * (b.z - o.z) - (a.z - o.z) * (b.x - o.x)

        val lower = mutableListOf<Point2D>()
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = mutableListOf<Point2D>()
        for (p in sorted.reversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        return lower + upper
    }

    private fun polygonArea(poly: List<Point2D>): Float {
        var sum = 0f
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[(i + 1) % poly.size]
            sum += (a.x * b.z - b.x * a.z)
        }
        return abs(sum) * 0.5f
    }

    private fun snap(v: Float): Float = (v / SNAP_STEP).roundToInt() * SNAP_STEP
    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}
