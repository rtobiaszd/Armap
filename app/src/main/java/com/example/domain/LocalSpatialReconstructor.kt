package com.example.domain

import com.example.model.DetectedFurniture
import com.example.model.DoorOpening
import com.example.model.HouseReconstruction
import com.example.model.RoomBox
import com.example.model.WifiSamplePoint
import com.example.sensor.WifiTelemetryManager
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object LocalSpatialReconstructor {

    private const val WALL_MARGIN_METERS = 0.35f
    private const val SNAP_STEP = 0.10f
    private const val MIN_ROOM_SIDE = 1.60f

    fun defaultDimensionsFor(label: String): Triple<Float, Float, Float> {
        return when (label.lowercase().trim()) {
            "bed" -> Triple(1.60f, 2.00f, 0.60f)
            "couch" -> Triple(2.10f, 0.90f, 0.85f)
            "dining table" -> Triple(1.40f, 0.80f, 0.76f)
            "chair" -> Triple(0.55f, 0.55f, 0.85f)
            "tv" -> Triple(1.20f, 0.25f, 0.75f)
            "refrigerator" -> Triple(0.75f, 0.75f, 1.80f)
            "oven" -> Triple(0.65f, 0.65f, 0.90f)
            "sink" -> Triple(0.70f, 0.55f, 0.85f)
            "toilet" -> Triple(0.45f, 0.65f, 0.78f)
            "potted plant" -> Triple(0.45f, 0.45f, 1.10f)
            else -> Triple(0.80f, 0.80f, 0.80f)
        }
    }

    fun reconstruct(
        samples: List<WifiSamplePoint>,
        furniture: List<DetectedFurniture>,
    ): HouseReconstruction {
        if (samples.isEmpty()) {
            return HouseReconstruction(
                rooms = emptyList(),
                doors = emptyList(),
                furniture = emptyList(),
                wifiSamples = emptyList(),
                totalAreaSqMeters = 0f,
                meshPlacementAdvice = "Nenhum ponto Wi-Fi capturado ainda. Caminhe pelos cômodos ou ative o Modo Simulação Offline.",
            )
        }

        // 1. Group samples by room preserving capture order
        val groupedByRoom = LinkedHashMap<String, MutableList<WifiSamplePoint>>()
        for (sample in samples) {
            groupedByRoom.getOrPut(sample.roomName) { mutableListOf() }.add(sample)
        }

        // 2. Compute orthogonal 0.10m-snapped bounding boxes with 0.35m wall margin
        val rooms = groupedByRoom.map { (roomName, roomSamples) ->
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE

            for (pt in roomSamples) {
                if (pt.x < minX) minX = pt.x
                if (pt.x > maxX) maxX = pt.x
                if (pt.z < minZ) minZ = pt.z
                if (pt.z > maxZ) maxZ = pt.z
            }

            // Include furniture bounds belonging to this room so room walls enclose them
            furniture.filter { it.roomName == roomName }.forEach { item ->
                val (w, d, _) = defaultDimensionsFor(item.label)
                minX = min(minX, item.x - w / 2f)
                maxX = max(maxX, item.x + w / 2f)
                minZ = min(minZ, item.z - d / 2f)
                maxZ = max(maxZ, item.z + d / 2f)
            }

            val rawOriginX = snapToGrid(minX - WALL_MARGIN_METERS)
            val rawOriginZ = snapToGrid(minZ - WALL_MARGIN_METERS)
            val rawWidth = snapToGrid((maxX + WALL_MARGIN_METERS) - rawOriginX)
            val rawLength = snapToGrid((maxZ + WALL_MARGIN_METERS) - rawOriginZ)

            val width = max(rawWidth, MIN_ROOM_SIDE)
            val length = max(rawLength, MIN_ROOM_SIDE)
            val area = roundToTwoDecimals(width * length)

            val avgRssi = roomSamples.map { it.rssiDbm }.average().roundToInt()
            val minRssi = roomSamples.minOf { it.rssiDbm }

            RoomBox(
                name = roomName,
                originX = rawOriginX,
                originZ = rawOriginZ,
                widthMeters = width,
                lengthMeters = length,
                areaSqMeters = area,
                avgRssiDbm = avgRssi,
                minRssiDbm = minRssi,
            )
        }

        val roomMap = rooms.associateBy { it.name }

        // 3. Automatically detect doors at exact transitions between rooms along the walking sequence
        val doors = mutableListOf<DoorOpening>()
        val seenPairs = mutableSetOf<Set<String>>()
        val wallDropEvents = mutableListOf<String>()

        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val curr = samples[i]
            if (prev.roomName != curr.roomName) {
                val rssiDrop = abs(prev.rssiDbm - curr.rssiDbm)
                if (rssiDrop >= WifiTelemetryManager.SIGNIFICANT_DROP_DBM) {
                    wallDropEvents.add("${prev.roomName} → ${curr.roomName} (-${rssiDrop} dBm)")
                }

                val pairKey = setOf(prev.roomName, curr.roomName)
                if (pairKey !in seenPairs) {
                    seenPairs.add(pairKey)
                    val roomA = roomMap[prev.roomName]
                    val roomB = roomMap[curr.roomName]
                    val doorPos = computeDoorGeometry(prev, curr, roomA, roomB)
                    doors.add(doorPos)
                }
            }
        }

        // 4. Normalize furniture dimensions and associate to matching RoomBox
        val normalizedFurniture = furniture.map { item ->
            val (defaultW, defaultD, defaultH) = defaultDimensionsFor(item.label)
            val assignedRoom = roomMap[item.roomName] ?: findNearestRoom(item.x, item.z, rooms)
            val clampedX = if (assignedRoom != null) {
                val halfW = defaultW / 2f + 0.08f
                val minAllowed = assignedRoom.originX + halfW
                val maxAllowed = assignedRoom.originX + assignedRoom.widthMeters - halfW
                if (minAllowed <= maxAllowed) item.x.coerceIn(minAllowed, maxAllowed) else assignedRoom.originX + assignedRoom.widthMeters / 2f
            } else {
                item.x
            }
            val clampedZ = if (assignedRoom != null) {
                val halfD = defaultD / 2f + 0.08f
                val minAllowed = assignedRoom.originZ + halfD
                val maxAllowed = assignedRoom.originZ + assignedRoom.lengthMeters - halfD
                if (minAllowed <= maxAllowed) item.z.coerceIn(minAllowed, maxAllowed) else assignedRoom.originZ + assignedRoom.lengthMeters / 2f
            } else {
                item.z
            }

            item.copy(
                x = roundToTwoDecimals(clampedX),
                z = roundToTwoDecimals(clampedZ),
                widthMeters = defaultW,
                depthMeters = defaultD,
                heightMeters = defaultH,
                roomName = assignedRoom?.name ?: item.roomName,
            )
        }

        val totalArea = roundToTwoDecimals(rooms.sumOf { it.areaSqMeters.toDouble() }.toFloat())

        // 5. Generate local technical mesh placement advice
        val advice = buildMeshAdvice(rooms, doors, wallDropEvents)

        return HouseReconstruction(
            rooms = rooms,
            doors = doors,
            furniture = normalizedFurniture,
            wifiSamples = samples,
            totalAreaSqMeters = totalArea,
            meshPlacementAdvice = advice,
        )
    }

    private fun computeDoorGeometry(
        prev: WifiSamplePoint,
        curr: WifiSamplePoint,
        roomA: RoomBox?,
        roomB: RoomBox?,
    ): DoorOpening {
        val midX = snapToGrid((prev.x + curr.x) / 2f)
        val midZ = snapToGrid((prev.z + curr.z) / 2f)

        val isHorizontalWall = if (roomA != null && roomB != null) {
            val centerAX = roomA.originX + roomA.widthMeters / 2f
            val centerAZ = roomA.originZ + roomA.lengthMeters / 2f
            val centerBX = roomB.originX + roomB.widthMeters / 2f
            val centerBZ = roomB.originZ + roomB.lengthMeters / 2f
            // If rooms are stacked primarily along Z axis, shared wall runs horizontally along X
            abs(centerBZ - centerAZ) >= abs(centerBX - centerAX)
        } else {
            abs(curr.z - prev.z) >= abs(curr.x - prev.x)
        }

        // Snap door onto the shared wall boundary when possible
        val snappedX: Float
        val snappedZ: Float
        if (roomA != null && roomB != null) {
            if (isHorizontalWall) {
                val boundaryZ = if ((roomB.originZ + roomB.lengthMeters / 2f) >= (roomA.originZ + roomA.lengthMeters / 2f)) {
                    (roomA.originZ + roomA.lengthMeters + roomB.originZ) / 2f
                } else {
                    (roomB.originZ + roomB.lengthMeters + roomA.originZ) / 2f
                }
                val overlapMinX = max(roomA.originX + 0.55f, roomB.originX + 0.55f)
                val overlapMaxX = min(roomA.originX + roomA.widthMeters - 0.55f, roomB.originX + roomB.widthMeters - 0.55f)
                snappedX = if (overlapMinX <= overlapMaxX) midX.coerceIn(overlapMinX, overlapMaxX) else midX
                snappedZ = roundToTwoDecimals(boundaryZ)
            } else {
                val boundaryX = if ((roomB.originX + roomB.widthMeters / 2f) >= (roomA.originX + roomA.widthMeters / 2f)) {
                    (roomA.originX + roomA.widthMeters + roomB.originX) / 2f
                } else {
                    (roomB.originX + roomB.widthMeters + roomA.originX) / 2f
                }
                val overlapMinZ = max(roomA.originZ + 0.55f, roomB.originZ + 0.55f)
                val overlapMaxZ = min(roomA.originZ + roomA.lengthMeters - 0.55f, roomB.originZ + roomB.lengthMeters - 0.55f)
                snappedX = roundToTwoDecimals(boundaryX)
                snappedZ = if (overlapMinZ <= overlapMaxZ) midZ.coerceIn(overlapMinZ, overlapMaxZ) else midZ
            }
        } else {
            snappedX = midX
            snappedZ = midZ
        }

        return DoorOpening(
            x = snappedX,
            z = snappedZ,
            isHorizontalWall = isHorizontalWall,
            connectsRooms = prev.roomName to curr.roomName,
        )
    }

    private fun findNearestRoom(x: Float, z: Float, rooms: List<RoomBox>): RoomBox? {
        return rooms.minByOrNull { room ->
            val cx = room.originX + room.widthMeters / 2f
            val cz = room.originZ + room.lengthMeters / 2f
            val dx = x - cx
            val dz = z - cz
            sqrt(dx * dx + dz * dz)
        }
    }

    private fun buildMeshAdvice(
        rooms: List<RoomBox>,
        doors: List<DoorOpening>,
        wallDropEvents: List<String>,
    ): String {
        val weakest = rooms.minByOrNull { it.avgRssiDbm } ?: return "Sem dados suficientes para análise Mesh."
        val strongest = rooms.maxByOrNull { it.avgRssiDbm } ?: weakest

        if (rooms.size == 1) {
            return if (weakest.avgRssiDbm >= -55) {
                "Cobertura excelente em ${weakest.name} (${weakest.avgRssiDbm} dBm). Mantenha o roteador principal neste cômodo."
            } else {
                "Sinal moderado/baixo em ${weakest.name} (${weakest.avgRssiDbm} dBm). Posicione um nó Mesh próximo ao centro do ambiente."
            }
        }

        val corridorRoom = rooms.firstOrNull { it.name.contains("Corredor", ignoreCase = true) }
        val connectedDoor = doors.firstOrNull {
            it.connectsRooms.first == weakest.name || it.connectsRooms.second == weakest.name
        }

        val targetSpot = when {
            corridorRoom != null ->
                "no ${corridorRoom.name} (ponto (${formatMeter(corridorRoom.originX + corridorRoom.widthMeters / 2f)}m, ${formatMeter(corridorRoom.originZ + corridorRoom.lengthMeters / 2f)}m))"
            connectedDoor != null ->
                "próximo à passagem ${connectedDoor.connectsRooms.first} ↔ ${connectedDoor.connectsRooms.second} (${formatMeter(connectedDoor.x)}m, ${formatMeter(connectedDoor.z)}m)"
            else ->
                "na entrada de ${weakest.name}"
        }

        val dropNote = if (wallDropEvents.isNotEmpty()) {
            " Atenuação severa detectada em ${wallDropEvents.first()} (indício de parede de alvenaria)."
        } else {
            ""
        }

        return when {
            weakest.avgRssiDbm < -70 ->
                "Zona crítica: ${weakest.name} (${weakest.avgRssiDbm} dBm médio, mín. ${weakest.minRssiDbm} dBm) vs ${strongest.name} (${strongest.avgRssiDbm} dBm). Instale um nó Mesh satélite $targetSpot para eliminar zona de sombra.$dropNote"
            weakest.avgRssiDbm < -60 ->
                "Sinal intermediário em ${weakest.name} (${weakest.avgRssiDbm} dBm). Para máxima taxa em 5 GHz, considere um nó Mesh $targetSpot.$dropNote"
            else ->
                "Cobertura homogênea em todos os cômodos (menor média: ${weakest.name} com ${weakest.avgRssiDbm} dBm). Um único roteador principal bem posicionado em ${strongest.name} atende a planta."
        }
    }

    fun buildSimulatedApartment(): Pair<List<WifiSamplePoint>, List<DetectedFurniture>> {
        val samples = mutableListOf(
            // Sala (router near top-left) — strong signal
            WifiSamplePoint(0.4f, 1.2f, 0.4f, -41, 5180, 866, "Sala"),
            WifiSamplePoint(1.5f, 1.2f, 0.5f, -44, 5180, 866, "Sala"),
            WifiSamplePoint(2.7f, 1.2f, 0.6f, -48, 5180, 780, "Sala"),
            WifiSamplePoint(3.4f, 1.2f, 1.6f, -49, 5180, 780, "Sala"),
            WifiSamplePoint(2.2f, 1.2f, 2.5f, -46, 5180, 866, "Sala"),
            WifiSamplePoint(0.8f, 1.2f, 2.6f, -43, 5180, 866, "Sala"),
            WifiSamplePoint(3.4f, 1.2f, 2.8f, -51, 5180, 650, "Sala"),

            // Cozinha (right of Sala, separated by partial masonry wall)
            WifiSamplePoint(4.8f, 1.2f, 2.6f, -57, 5180, 520, "Cozinha"),
            WifiSamplePoint(5.9f, 1.2f, 2.4f, -62, 5180, 433, "Cozinha"),
            WifiSamplePoint(6.6f, 1.2f, 1.4f, -64, 5180, 390, "Cozinha"),
            WifiSamplePoint(6.4f, 1.2f, 0.5f, -66, 2437, 144, "Cozinha"),
            WifiSamplePoint(5.0f, 1.2f, 0.7f, -59, 5180, 480, "Cozinha"),
            WifiSamplePoint(4.8f, 1.2f, 1.8f, -58, 5180, 520, "Cozinha"),

            // Return briefly through Sala to enter Corredor
            WifiSamplePoint(3.3f, 1.2f, 3.0f, -52, 5180, 650, "Sala"),

            // Corredor (central hallway below Sala)
            WifiSamplePoint(3.0f, 1.2f, 4.0f, -58, 5180, 520, "Corredor"),
            WifiSamplePoint(2.0f, 1.2f, 4.1f, -60, 5180, 480, "Corredor"),
            WifiSamplePoint(1.2f, 1.2f, 4.2f, -63, 2437, 144, "Corredor"),
            WifiSamplePoint(3.8f, 1.2f, 4.2f, -65, 2437, 130, "Corredor"),

            // Quarto 1 (below Corredor, left)
            WifiSamplePoint(1.4f, 1.2f, 5.4f, -67, 2437, 115, "Quarto 1"),
            WifiSamplePoint(0.5f, 1.2f, 6.2f, -69, 2437, 96, "Quarto 1"),
            WifiSamplePoint(0.6f, 1.2f, 7.6f, -72, 2437, 72, "Quarto 1"),
            WifiSamplePoint(2.2f, 1.2f, 7.5f, -68, 2437, 108, "Quarto 1"),
            WifiSamplePoint(2.3f, 1.2f, 5.7f, -66, 2437, 120, "Quarto 1"),

            // Back through Corredor to Banheiro
            WifiSamplePoint(2.8f, 1.2f, 4.3f, -64, 2437, 130, "Corredor"),

            // Banheiro (below Corredor, center-right, ceramic tiles drop signal)
            WifiSamplePoint(3.8f, 1.2f, 5.5f, -71, 2437, 65, "Banheiro"),
            WifiSamplePoint(4.3f, 1.2f, 6.8f, -75, 2437, 43, "Banheiro"),
            WifiSamplePoint(3.5f, 1.2f, 6.9f, -74, 2437, 48, "Banheiro"),

            // Back to Corredor -> Quarto 2 (far right, weak zone with >12 dBm drop across masonry)
            WifiSamplePoint(4.0f, 1.2f, 4.2f, -63, 2437, 130, "Corredor"),
            WifiSamplePoint(5.5f, 1.2f, 5.3f, -76, 2437, 36, "Quarto 2"),
            WifiSamplePoint(6.7f, 1.2f, 6.0f, -79, 2437, 26, "Quarto 2"),
            WifiSamplePoint(6.8f, 1.2f, 7.6f, -82, 2437, 19, "Quarto 2"),
            WifiSamplePoint(5.4f, 1.2f, 7.5f, -77, 2437, 34, "Quarto 2"),
        )

        val furniture = listOf(
            // Sala
            DetectedFurniture("sim-1", "couch", 0.91f, 1.4f, 0.0f, 1.8f, 2.10f, 0.90f, 0.85f, "Sala"),
            DetectedFurniture("sim-2", "tv", 0.88f, 1.4f, 0.9f, 0.35f, 1.20f, 0.25f, 0.75f, "Sala"),
            DetectedFurniture("sim-3", "dining table", 0.84f, 2.8f, 0.0f, 1.2f, 1.40f, 0.80f, 0.76f, "Sala"),
            DetectedFurniture("sim-4", "potted plant", 0.79f, 0.45f, 0.0f, 0.55f, 0.45f, 0.45f, 1.10f, "Sala"),
            // Cozinha
            DetectedFurniture("sim-5", "refrigerator", 0.93f, 6.5f, 0.0f, 0.65f, 0.75f, 0.75f, 1.80f, "Cozinha"),
            DetectedFurniture("sim-6", "oven", 0.82f, 5.4f, 0.0f, 0.60f, 0.65f, 0.65f, 0.90f, "Cozinha"),
            DetectedFurniture("sim-7", "sink", 0.77f, 6.4f, 0.0f, 1.9f, 0.70f, 0.55f, 0.85f, "Cozinha"),
            // Quarto 1
            DetectedFurniture("sim-8", "bed", 0.94f, 1.3f, 0.0f, 6.7f, 1.60f, 2.00f, 0.60f, "Quarto 1"),
            DetectedFurniture("sim-9", "chair", 0.73f, 2.3f, 0.0f, 5.6f, 0.55f, 0.55f, 0.85f, "Quarto 1"),
            // Banheiro
            DetectedFurniture("sim-10", "toilet", 0.86f, 4.1f, 0.0f, 6.7f, 0.45f, 0.65f, 0.78f, "Banheiro"),
            DetectedFurniture("sim-11", "sink", 0.80f, 3.6f, 0.0f, 5.6f, 0.70f, 0.55f, 0.85f, "Banheiro"),
            // Quarto 2
            DetectedFurniture("sim-12", "bed", 0.92f, 6.1f, 0.0f, 6.8f, 1.60f, 2.00f, 0.60f, "Quarto 2"),
            DetectedFurniture("sim-13", "chair", 0.76f, 5.4f, 0.0f, 5.5f, 0.55f, 0.55f, 0.85f, "Quarto 2"),
        )

        return samples to furniture
    }

    private fun snapToGrid(value: Float): Float {
        return (value / SNAP_STEP).roundToInt() * SNAP_STEP
    }

    private fun roundToTwoDecimals(value: Float): Float {
        return (value * 100f).roundToInt() / 100f
    }

    private fun formatMeter(value: Float): String {
        return "%.1f".format(value)
    }
}
