package com.example.domain

import com.example.model.DoorWay
import com.example.model.FullScanProject
import com.example.model.ObjectCategory
import com.example.model.RoomStructure
import com.example.model.ScannedObject3D
import com.example.model.WifiPoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object LocalRoomBuilder {

    private const val WALL_MARGIN_METERS = 0.35f
    private const val SNAP_STEP = 0.10f
    private const val MIN_ROOM_SIDE = 1.80f

    fun buildProject(
        wifiPoints: List<WifiPoint>,
        objects: List<ScannedObject3D>,
    ): FullScanProject {
        if (wifiPoints.isEmpty() && objects.isEmpty()) {
            return FullScanProject(
                rooms = emptyList(),
                doors = emptyList(),
                objects = emptyList(),
                wifiPoints = emptyList(),
                totalAreaSqMeters = 0f,
            )
        }

        // 1. Group Wi-Fi trajectory points by room preserving capture sequence
        val groupedPoints = LinkedHashMap<String, MutableList<WifiPoint>>()
        for (pt in wifiPoints) {
            groupedPoints.getOrPut(pt.roomName) { mutableListOf() }.add(pt)
        }
        for (obj in objects) {
            groupedPoints.getOrPut(obj.roomName) { mutableListOf() }
        }

        // 2. Build orthogonal 90° rooms snapped to 0.10m grid
        val rooms = groupedPoints.map { (roomName, pts) ->
            val roomObjs = objects.filter { it.roomName == roomName }
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE

            pts.forEach {
                minX = min(minX, it.x)
                maxX = max(maxX, it.x)
                minZ = min(minZ, it.z)
                maxZ = max(maxZ, it.z)
            }
            roomObjs.forEach { obj ->
                minX = min(minX, obj.x - obj.widthMeters / 2f)
                maxX = max(maxX, obj.x + obj.widthMeters / 2f)
                minZ = min(minZ, obj.z - obj.depthMeters / 2f)
                maxZ = max(maxZ, obj.z + obj.depthMeters / 2f)
            }

            if (minX == Float.MAX_VALUE) {
                minX = 0f; maxX = 2f; minZ = 0f; maxZ = 2f
            }

            val originX = snap(minX - WALL_MARGIN_METERS)
            val originZ = snap(minZ - WALL_MARGIN_METERS)
            val width = max(snap((maxX + WALL_MARGIN_METERS) - originX), MIN_ROOM_SIDE)
            val length = max(snap((maxZ + WALL_MARGIN_METERS) - originZ), MIN_ROOM_SIDE)
            val avgRssi = if (pts.isNotEmpty()) pts.map { it.rssiDbm }.average().roundToInt() else -60

            RoomStructure(
                name = roomName,
                originX = originX,
                originZ = originZ,
                widthMeters = width,
                lengthMeters = length,
                areaSqMeters = round2(width * length),
                avgRssiDbm = avgRssi,
            )
        }

        val roomMap = rooms.associateBy { it.name }

        // 3. Detect doorways automatically at room transitions
        val doors = mutableListOf<DoorWay>()
        val seenPairs = mutableSetOf<Set<String>>()
        for (i in 1 until wifiPoints.size) {
            val prev = wifiPoints[i - 1]
            val curr = wifiPoints[i]
            if (prev.roomName != curr.roomName) {
                val key = setOf(prev.roomName, curr.roomName)
                if (key !in seenPairs) {
                    seenPairs.add(key)
                    doors.add(
                        computeDoorWay(prev, curr, roomMap[prev.roomName], roomMap[curr.roomName])
                    )
                }
            }
        }

        // 4. Clamp & orient every ScannedObject3D parallel to its nearest wall
        val alignedObjects = objects.map { obj ->
            val room = roomMap[obj.roomName] ?: nearestRoom(obj.x, obj.z, rooms)
            if (room == null) {
                obj
            } else {
                val rotY = if (obj.rotationYDegrees != 0f) {
                    obj.rotationYDegrees
                } else {
                    computeWallAlignedRotation(obj, room)
                }
                val isRotated90 = (abs(rotY) % 180f) in 45f..135f
                val effHalfX = (if (isRotated90) obj.depthMeters else obj.widthMeters) / 2f + 0.08f
                val effHalfZ = (if (isRotated90) obj.widthMeters else obj.depthMeters) / 2f + 0.08f

                val minX = room.originX + effHalfX
                val maxX = room.originX + room.widthMeters - effHalfX
                val minZ = room.originZ + effHalfZ
                val maxZ = room.originZ + room.lengthMeters - effHalfZ

                val clampedX = if (minX <= maxX) obj.x.coerceIn(minX, maxX) else room.originX + room.widthMeters / 2f
                val clampedZ = if (minZ <= maxZ) obj.z.coerceIn(minZ, maxZ) else room.originZ + room.lengthMeters / 2f

                obj.copy(
                    x = round2(clampedX),
                    z = round2(clampedZ),
                    rotationYDegrees = rotY,
                    roomName = room.name,
                )
            }
        }

        val totalArea = round2(rooms.sumOf { it.areaSqMeters.toDouble() }.toFloat())

        return FullScanProject(
            rooms = rooms,
            doors = doors,
            objects = alignedObjects,
            wifiPoints = wifiPoints,
            totalAreaSqMeters = totalArea,
        )
    }

    private fun computeWallAlignedRotation(obj: ScannedObject3D, room: RoomStructure): Float {
        val distNorth = abs(obj.z - room.originZ)
        val distSouth = abs((room.originZ + room.lengthMeters) - obj.z)
        val distWest = abs(obj.x - room.originX)
        val distEast = abs((room.originX + room.widthMeters) - obj.x)

        val minDist = minOf(distNorth, distSouth, distWest, distEast)
        return when (minDist) {
            distNorth -> 0f     // Back against north wall, facing south (+Z)
            distSouth -> 180f   // Back against south wall, facing north (-Z)
            distWest -> 90f     // Back against west wall, facing east (+X)
            else -> 270f        // Back against east wall, facing west (-X)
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

        val x: Float
        val z: Float
        if (roomA != null && roomB != null) {
            if (isHorizontal) {
                val boundaryZ = if (roomB.originZ + roomB.lengthMeters / 2f >= roomA.originZ + roomA.lengthMeters / 2f) {
                    (roomA.originZ + roomA.lengthMeters + roomB.originZ) / 2f
                } else {
                    (roomB.originZ + roomB.lengthMeters + roomA.originZ) / 2f
                }
                val lo = max(roomA.originX + 0.55f, roomB.originX + 0.55f)
                val hi = min(roomA.originX + roomA.widthMeters - 0.55f, roomB.originX + roomB.widthMeters - 0.55f)
                x = if (lo <= hi) midX.coerceIn(lo, hi) else midX
                z = round2(boundaryZ)
            } else {
                val boundaryX = if (roomB.originX + roomB.widthMeters / 2f >= roomA.originX + roomA.widthMeters / 2f) {
                    (roomA.originX + roomA.widthMeters + roomB.originX) / 2f
                } else {
                    (roomB.originX + roomB.widthMeters + roomA.originX) / 2f
                }
                val lo = max(roomA.originZ + 0.55f, roomB.originZ + 0.55f)
                val hi = min(roomA.originZ + roomA.lengthMeters - 0.55f, roomB.originZ + roomB.lengthMeters - 0.55f)
                x = round2(boundaryX)
                z = if (lo <= hi) midZ.coerceIn(lo, hi) else midZ
            }
        } else {
            x = midX
            z = midZ
        }

        return DoorWay(x = x, z = z, isHorizontal = isHorizontal, betweenRooms = prev.roomName to curr.roomName)
    }

    private fun nearestRoom(x: Float, z: Float, rooms: List<RoomStructure>): RoomStructure? {
        return rooms.minByOrNull { r ->
            val dx = x - (r.originX + r.widthMeters / 2f)
            val dz = z - (r.originZ + r.lengthMeters / 2f)
            sqrt(dx * dx + dz * dz)
        }
    }

    /**
     * Generates a complete realistic demo house (Sala, Cozinha, Quarto, Banheiro)
     * with composite furniture items and Wi-Fi attenuation across rooms.
     */
    fun buildDemoHouseProject(): FullScanProject {
        val rooms = listOf(
            RoomStructure("Sala", 0.0f, 0.0f, 4.4f, 3.8f, 16.72f, -45),
            RoomStructure("Cozinha", 4.4f, 0.0f, 3.2f, 3.8f, 12.16f, -59),
            RoomStructure("Quarto", 0.0f, 3.8f, 4.4f, 3.6f, 15.84f, -68),
            RoomStructure("Banheiro", 4.4f, 3.8f, 3.2f, 3.6f, 11.52f, -75),
        )

        val doors = listOf(
            DoorWay(4.4f, 1.9f, isHorizontal = false, betweenRooms = "Sala" to "Cozinha"),
            DoorWay(2.2f, 3.8f, isHorizontal = true, betweenRooms = "Sala" to "Quarto"),
            DoorWay(4.4f, 5.4f, isHorizontal = false, betweenRooms = "Quarto" to "Banheiro"),
        )

        val objects = listOf(
            // Sala
            ScannedObject3D("demo-sofa", ObjectCategory.SOFA, "Sofá 3 Lugares", 0.94f, 2.0f, 0f, 2.85f, 180f, 2.15f, 0.92f, 0.86f, "Sala", 14),
            ScannedObject3D("demo-tv", ObjectCategory.TV, "Smart TV 55\"", 0.91f, 2.0f, 0.85f, 0.35f, 0f, 1.28f, 0.22f, 0.76f, "Sala", 11),
            ScannedObject3D("demo-plant", ObjectCategory.PLANT, "Planta Ornamental", 0.83f, 0.55f, 0f, 0.55f, 0f, 0.48f, 0.48f, 1.18f, "Sala", 6),
            // Cozinha
            ScannedObject3D("demo-table", ObjectCategory.DINING_TABLE, "Mesa de Jantar", 0.89f, 5.9f, 0f, 2.25f, 0f, 1.50f, 0.85f, 0.76f, "Cozinha", 9),
            ScannedObject3D("demo-chair1", ObjectCategory.CHAIR, "Cadeira A", 0.84f, 5.4f, 0f, 1.55f, 0f, 0.52f, 0.52f, 0.86f, "Cozinha", 7),
            ScannedObject3D("demo-chair2", ObjectCategory.CHAIR, "Cadeira B", 0.82f, 6.4f, 0f, 2.95f, 180f, 0.52f, 0.52f, 0.86f, "Cozinha", 6),
            ScannedObject3D("demo-fridge", ObjectCategory.REFRIGERATOR, "Geladeira Duplex", 0.95f, 7.05f, 0f, 0.65f, 270f, 0.76f, 0.72f, 1.84f, "Cozinha", 12),
            // Quarto
            ScannedObject3D("demo-bed", ObjectCategory.BED, "Cama Casal", 0.96f, 1.45f, 0f, 5.65f, 90f, 1.60f, 2.00f, 0.64f, "Quarto", 15),
            ScannedObject3D("demo-wardrobe", ObjectCategory.WARDROBE, "Guarda-Roupa", 0.88f, 3.30f, 0f, 4.30f, 0f, 1.60f, 0.58f, 2.10f, "Quarto", 10),
            ScannedObject3D("demo-desk", ObjectCategory.DESK, "Escrivaninha", 0.87f, 3.15f, 0f, 6.75f, 180f, 1.25f, 0.62f, 0.75f, "Quarto", 8),
            // Banheiro
            ScannedObject3D("demo-plant2", ObjectCategory.PLANT, "Planta Banheiro", 0.78f, 6.95f, 0f, 4.45f, 0f, 0.42f, 0.42f, 0.92f, "Banheiro", 5),
        )

        val wifiPoints = listOf(
            WifiPoint(0.7f, 1.2f, 0.8f, -41, "5 GHz", "Sala"),
            WifiPoint(2.0f, 1.2f, 1.5f, -44, "5 GHz", "Sala"),
            WifiPoint(3.4f, 1.2f, 1.6f, -47, "5 GHz", "Sala"),
            WifiPoint(2.2f, 1.2f, 3.1f, -49, "5 GHz", "Sala"),
            WifiPoint(5.0f, 1.2f, 1.7f, -56, "5 GHz", "Cozinha"),
            WifiPoint(6.3f, 1.2f, 1.2f, -61, "5 GHz", "Cozinha"),
            WifiPoint(6.5f, 1.2f, 3.0f, -60, "5 GHz", "Cozinha"),
            WifiPoint(1.9f, 1.2f, 4.5f, -64, "2.4 GHz", "Quarto"),
            WifiPoint(0.9f, 1.2f, 6.4f, -71, "2.4 GHz", "Quarto"),
            WifiPoint(3.2f, 1.2f, 6.1f, -68, "2.4 GHz", "Quarto"),
            WifiPoint(5.2f, 1.2f, 4.6f, -72, "2.4 GHz", "Banheiro"),
            WifiPoint(6.6f, 1.2f, 6.2f, -79, "2.4 GHz", "Banheiro"),
        )

        val totalArea = round2(rooms.sumOf { it.areaSqMeters.toDouble() }.toFloat())

        return FullScanProject(
            rooms = rooms,
            doors = doors,
            objects = objects,
            wifiPoints = wifiPoints,
            totalAreaSqMeters = totalArea,
        )
    }

    private fun snap(v: Float): Float = (v / SNAP_STEP).roundToInt() * SNAP_STEP
    private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
}
