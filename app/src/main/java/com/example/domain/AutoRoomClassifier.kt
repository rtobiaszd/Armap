package com.example.domain

import com.example.model.ObjectCategory
import com.example.model.ScannedObject3D
import kotlin.math.hypot

/**
 * Purely local rule-based spatial AI classifier that automatically names and segments rooms
 * based on detected 3D furniture categories and spatial distance (no manual room selection required).
 */
object AutoRoomClassifier {

    const val NEW_ROOM_CLUSTER_DISTANCE_METERS = 3.2f

    /**
     * Infers the most likely room name for a spatial cluster of detected objects.
     */
    fun inferRoomName(objectsInCluster: List<ScannedObject3D>, clusterIndex: Int): String {
        if (objectsInCluster.isEmpty()) {
            return if (clusterIndex == 0) "Sala" else "Ambiente ${clusterIndex + 1}"
        }

        val counts = objectsInCluster.groupingBy { it.category }.eachCount()

        val bedroomScore = (counts[ObjectCategory.BED] ?: 0) * 4 +
            (counts[ObjectCategory.WARDROBE] ?: 0) * 3 +
            (counts[ObjectCategory.DESK] ?: 0) * 1

        val kitchenScore = (counts[ObjectCategory.REFRIGERATOR] ?: 0) * 5 +
            (counts[ObjectCategory.DINING_TABLE] ?: 0) * 2 +
            (counts[ObjectCategory.CHAIR] ?: 0) * 1

        val livingScore = (counts[ObjectCategory.SOFA] ?: 0) * 4 +
            (counts[ObjectCategory.TV] ?: 0) * 3 +
            (counts[ObjectCategory.PLANT] ?: 0) * 1

        val officeScore = (counts[ObjectCategory.DESK] ?: 0) * 4 +
            (counts[ObjectCategory.CHAIR] ?: 0) * 1

        val best = listOf(
            "Quarto" to bedroomScore,
            "Cozinha" to kitchenScore,
            "Sala" to livingScore,
            "Escritório" to officeScore,
        ).maxByOrNull { it.second }

        return if (best != null && best.second > 0) {
            best.first
        } else {
            if (clusterIndex == 0) "Sala" else "Ambiente ${clusterIndex + 1}"
        }
    }

    /**
     * Assigns every object to a spatial zone automatically and infers unique room names
     * (e.g., "Sala", "Cozinha", "Quarto", "Quarto 2").
     */
    fun autoAssignRooms(objects: List<ScannedObject3D>): List<ScannedObject3D> {
        if (objects.isEmpty()) return emptyList()

        val clusters = mutableListOf<MutableList<ScannedObject3D>>()
        for (obj in objects) {
            val match = clusters.firstOrNull { cluster ->
                val cx = cluster.map { it.x }.average().toFloat()
                val cz = cluster.map { it.z }.average().toFloat()
                hypot((obj.x - cx).toDouble(), (obj.z - cz).toDouble()) < NEW_ROOM_CLUSTER_DISTANCE_METERS
            }
            if (match != null) {
                match.add(obj)
            } else {
                clusters.add(mutableListOf(obj))
            }
        }

        val usedNames = mutableMapOf<String, Int>()
        val result = mutableListOf<ScannedObject3D>()

        clusters.forEachIndexed { idx, cluster ->
            val baseName = inferRoomName(cluster, idx)
            val count = (usedNames[baseName] ?: 0) + 1
            usedNames[baseName] = count
            val finalName = if (count == 1) baseName else "$baseName $count"
            cluster.forEach { item ->
                result.add(item.copy(roomName = finalName))
            }
        }

        return result
    }

    /**
     * Quickly infers which room label the user is currently standing in while scanning live.
     */
    fun inferActiveRoomAt(
        x: Float,
        z: Float,
        knownObjects: List<ScannedObject3D>,
    ): String {
        val nearby = knownObjects.filter { obj ->
            hypot((obj.x - x).toDouble(), (obj.z - z).toDouble()) < NEW_ROOM_CLUSTER_DISTANCE_METERS
        }
        return inferRoomName(nearby, clusterIndex = if (nearby.isEmpty() && knownObjects.isNotEmpty()) 1 else 0)
    }
}
