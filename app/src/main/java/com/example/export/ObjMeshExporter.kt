package com.example.export

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.model.FullScanProject
import com.example.model.ScannedObject3D
import com.example.render3d.FurnitureMeshFactory
import com.example.render3d.PartBox
import java.io.File
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin Wavefront .OBJ exporter (no external dependencies).
 * Produces real-scale (meters) triangulated geometry compatible with Blender, SketchUp, and CAD viewers.
 */
object ObjMeshExporter {

    fun generateObjectObj(obj: ScannedObject3D): String {
        val sb = StringBuilder()
        sb.appendLine("# RoomScan 3D Objects — Exportação Wavefront .OBJ")
        sb.appendLine("# Objeto: ${obj.displayName} (${obj.category.name})")
        sb.appendLine("# Cômodo: ${obj.roomName}")
        sb.appendLine(
            String.format(
                Locale.US,
                "# Dimensões (m): L=%.2f x P=%.2f x A=%.2f",
                obj.widthMeters,
                obj.depthMeters,
                obj.heightMeters,
            )
        )
        sb.appendLine("o ${sanitizeName(obj.displayName)}_${obj.id.take(6)}")

        val writer = ObjWriter(sb)
        val parts = FurnitureMeshFactory.buildPartLayout(obj)
        parts.forEach { part ->
            writer.appendBoxPart(part, offsetX = 0f, offsetY = 0f, offsetZ = 0f, rotYDegrees = 0f)
        }
        return sb.toString()
    }

    fun generateFullProjectObj(project: FullScanProject): String {
        val sb = StringBuilder()
        sb.appendLine("# RoomScan 3D Objects — Maquete Completa da Casa (.OBJ)")
        sb.appendLine(String.format(Locale.US, "# Área Total: %.2f m²", project.totalAreaSqMeters))
        sb.appendLine("# Cômodos: ${project.rooms.size} | Objetos 3D: ${project.objects.size}")

        val writer = ObjWriter(sb)
        val wallH = 2.4f
        val wallT = 0.12f

        // Floors and walls
        project.rooms.forEach { room ->
            val safeRoom = sanitizeName(room.name)
            sb.appendLine("o Room_${safeRoom}")
            val cx = room.originX + room.widthMeters / 2f
            val cz = room.originZ + room.lengthMeters / 2f

            // Floor slab
            writer.appendBoxPart(
                PartBox("floor_$safeRoom", cx, -0.04f, cz, room.widthMeters, 0.08f, room.lengthMeters, androidx.compose.ui.graphics.Color.Gray)
            )
            // 4 perimeter walls
            writer.appendBoxPart(PartBox("wall_n", cx, wallH / 2f, room.originZ, room.widthMeters, wallH, wallT, androidx.compose.ui.graphics.Color.White))
            writer.appendBoxPart(PartBox("wall_s", cx, wallH / 2f, room.originZ + room.lengthMeters, room.widthMeters, wallH, wallT, androidx.compose.ui.graphics.Color.White))
            writer.appendBoxPart(PartBox("wall_w", room.originX, wallH / 2f, cz, wallT, wallH, room.lengthMeters, androidx.compose.ui.graphics.Color.White))
            writer.appendBoxPart(PartBox("wall_e", room.originX + room.widthMeters, wallH / 2f, cz, wallT, wallH, room.lengthMeters, androidx.compose.ui.graphics.Color.White))
        }

        // Positioned furniture composite meshes
        project.objects.forEach { obj ->
            sb.appendLine("o Object_${sanitizeName(obj.displayName)}_${obj.id.take(6)}")
            FurnitureMeshFactory.buildPartLayout(obj).forEach { part ->
                writer.appendBoxPart(
                    part = part,
                    offsetX = obj.x,
                    offsetY = 0f,
                    offsetZ = obj.z,
                    rotYDegrees = obj.rotationYDegrees,
                )
            }
        }
        return sb.toString()
    }

    fun exportAndShareObject(context: Context, obj: ScannedObject3D): Result<File> {
        return saveAndShare(
            context = context,
            fileName = "roomscan_${sanitizeName(obj.displayName)}_${obj.id.take(6)}.obj",
            content = generateObjectObj(obj),
            shareTitle = "Exportar ${obj.displayName} (.OBJ)",
        )
    }

    fun exportAndShareFullProject(context: Context, project: FullScanProject): Result<File> {
        return saveAndShare(
            context = context,
            fileName = "roomscan_casa_completa.obj",
            content = generateFullProjectObj(project),
            shareTitle = "Exportar Casa Completa (.OBJ)",
        )
    }

    private fun saveAndShare(
        context: Context,
        fileName: String,
        content: String,
        shareTitle: String,
    ): Result<File> = runCatching {
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeText(content)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, shareTitle)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, shareTitle).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        file
    }

    private fun sanitizeName(name: String): String {
        return name.lowercase(Locale.ROOT)
            .replace("á", "a").replace("à", "a").replace("ã", "a").replace("â", "a")
            .replace("é", "e").replace("ê", "e")
            .replace("í", "i")
            .replace("ó", "o").replace("ô", "o").replace("õ", "o")
            .replace("ú", "u")
            .replace("ç", "c")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .ifEmpty { "objeto" }
    }

    private class ObjWriter(private val sb: StringBuilder) {
        private var vertexOffset = 1
        private var normalOffset = 1

        fun appendBoxPart(
            part: PartBox,
            offsetX: Float = 0f,
            offsetY: Float = 0f,
            offsetZ: Float = 0f,
            rotYDegrees: Float = 0f,
        ) {
            sb.appendLine("g ${part.name}")
            val hx = part.width / 2f
            val hy = part.height / 2f
            val hz = part.depth / 2f

            val rad = Math.toRadians(rotYDegrees.toDouble())
            val cosR = cos(rad).toFloat()
            val sinR = sin(rad).toFloat()

            // Local corners around part center
            val localCorners = arrayOf(
                floatArrayOf(-hx, -hy, hz),  // 0 front-bottom-left
                floatArrayOf(hx, -hy, hz),   // 1 front-bottom-right
                floatArrayOf(hx, hy, hz),    // 2 front-top-right
                floatArrayOf(-hx, hy, hz),   // 3 front-top-left
                floatArrayOf(-hx, -hy, -hz), // 4 back-bottom-left
                floatArrayOf(hx, -hy, -hz),  // 5 back-bottom-right
                floatArrayOf(hx, hy, -hz),   // 6 back-top-right
                floatArrayOf(-hx, hy, -hz),  // 7 back-top-left
            )

            localCorners.forEach { c ->
                val lx = c[0] + part.centerX
                val ly = c[1] + part.centerY
                val lz = c[2] + part.centerZ

                val wx = lx * cosR - lz * sinR + offsetX
                val wy = ly + offsetY
                val wz = lx * sinR + lz * cosR + offsetZ

                sb.appendLine(String.format(Locale.US, "v %.4f %.4f %.4f", wx, wy, wz))
            }

            // 6 axis-aligned face normals rotated around Y
            val normals = arrayOf(
                floatArrayOf(0f, 0f, 1f),   // front
                floatArrayOf(0f, 0f, -1f),  // back
                floatArrayOf(1f, 0f, 0f),   // right
                floatArrayOf(-1f, 0f, 0f),  // left
                floatArrayOf(0f, 1f, 0f),   // top
                floatArrayOf(0f, -1f, 0f),  // bottom
            )
            normals.forEach { n ->
                val nx = n[0] * cosR - n[2] * sinR
                val ny = n[1]
                val nz = n[0] * sinR + n[2] * cosR
                sb.appendLine(String.format(Locale.US, "vn %.4f %.4f %.4f", nx, ny, nz))
            }

            val v = vertexOffset
            val vn = normalOffset

            // 12 triangles (2 per face)
            val faces = arrayOf(
                intArrayOf(0, 1, 2, 0), intArrayOf(0, 2, 3, 0), // front
                intArrayOf(5, 4, 7, 1), intArrayOf(5, 7, 6, 1), // back
                intArrayOf(1, 5, 6, 2), intArrayOf(1, 6, 2, 2), // right
                intArrayOf(4, 0, 3, 3), intArrayOf(4, 3, 7, 3), // left
                intArrayOf(3, 2, 6, 4), intArrayOf(3, 6, 7, 4), // top
                intArrayOf(4, 5, 1, 5), intArrayOf(4, 1, 0, 5), // bottom
            )
            faces.forEach { f ->
                val a = v + f[0]
                val b = v + f[1]
                val c = v + f[2]
                val n = vn + f[3]
                sb.appendLine("f $a//$n $b//$n $c//$n")
            }

            vertexOffset += 8
            normalOffset += 6
        }
    }
}
