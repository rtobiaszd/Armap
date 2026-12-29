package com.example.export

import android.content.Context
import android.content.Intent
import androidx.compose.ui.graphics.Color
import androidx.core.content.FileProvider
import com.example.model.DenseMeshData
import com.example.model.FullScanProject
import com.example.model.ScannedObject3D
import com.example.model.SpatialCatalog
import com.example.render3d.FurnitureMeshFactory
import com.example.render3d.PartBox
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin UV-mapped Wavefront .OBJ + .MTL + real camera texture (.ZIP) exporter.
 * Bundles real captured RGB materials and JPEG textures so Blender/SketchUp/CAD display
 * the actual scanned appearance without missing references.
 */
object ObjMeshExporter {

    private data class MaterialEntry(
        val name: String,
        val color: Color,
        val roughness: Float,
        val textureFile: File? = null,
        val textureZipName: String? = null,
    )

    fun exportAndShareObject(context: Context, obj: ScannedObject3D): Result<File> = runCatching {
        val baseName = "roomscan_${sanitizeName(obj.displayName)}_${obj.id.take(6)}"
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val zipFile = File(dir, "$baseName.zip")

        val materials = LinkedHashMap<String, MaterialEntry>()
        val objSb = StringBuilder()
        objSb.appendLine("# RoomScan 3D — Modelo Real UV + Material (.OBJ + .MTL + Textura)")
        objSb.appendLine("# Objeto: ${obj.displayName} (${obj.category.name}) | Fonte: ${obj.captureSource}")
        objSb.appendLine(String.format(Locale.US, "# Dimensões (m): L=%.2f x P=%.2f x A=%.2f", obj.widthMeters, obj.depthMeters, obj.heightMeters))
        objSb.appendLine("mtllib $baseName.mtl")
        objSb.appendLine("o ${sanitizeName(obj.displayName)}_${obj.id.take(6)}")

        val writer = ObjWriter(objSb)
        val objTexFile = obj.texturePath?.let { File(it) }?.takeIf { it.exists() }

        FurnitureMeshFactory.buildPartLayout(obj).forEach { part ->
            val useTex = part.usePrimaryTexture && objTexFile != null
            val matName = if (useTex) "mat_obj_tex" else "mat_${sanitizeName(part.name)}"
            if (matName !in materials) {
                materials[matName] = MaterialEntry(
                    name = matName,
                    color = part.color,
                    roughness = part.roughness,
                    textureFile = if (useTex) objTexFile else null,
                    textureZipName = if (useTex) "textures/${baseName}.jpg" else null,
                )
            }
            writer.appendBoxPart(part, materialName = matName)
        }

        writeZipBundle(zipFile, "$baseName.obj", objSb.toString(), "$baseName.mtl", buildMtl(materials.values), materials.values)
        shareZip(context, zipFile, "Exportar ${obj.displayName} (.OBJ + Textura)")
        zipFile
    }

    fun exportAndShareFullProject(context: Context, project: FullScanProject): Result<File> = runCatching {
        val baseName = "roomscan_${sanitizeName(project.name.take(24))}_${project.id.take(6)}"
        val dir = File(context.filesDir, "exports").apply { mkdirs() }
        val zipFile = File(dir, "$baseName.zip")

        val materials = LinkedHashMap<String, MaterialEntry>()
        val objSb = StringBuilder()
        objSb.appendLine("# RoomScan 3D — Ambiente Real Completo (.OBJ + .MTL + Texturas)")
        objSb.appendLine(String.format(Locale.US, "# Área Total: %.2f m²", project.totalAreaSqMeters))
        objSb.appendLine("# Cômodos: ${project.rooms.size} | Paredes Reais: ${project.walls.size} | Objetos: ${project.objects.size}")
        objSb.appendLine("mtllib $baseName.mtl")

        val writer = ObjWriter(objSb)

        // 0. Export continuous fused triangulated dense mesh (RANSAC walls + voxel floor)
        val denseMesh = project.denseMesh
        if (denseMesh != null && denseMesh.indices.size >= 3 && denseMesh.positions.size >= 9) {
            val denseTex = denseMesh.texturePath?.let { File(it) }?.takeIf { it.exists() }
            val denseMatName = "mat_dense_mesh"
            materials[denseMatName] = MaterialEntry(
                name = denseMatName,
                color = Color(0xFFE5E9EE),
                roughness = 0.80f,
                textureFile = denseTex,
                textureZipName = denseTex?.let { "textures/dense_mesh.jpg" },
            )
            objSb.appendLine("o DenseReconstructedMesh")
            writer.appendIndexedTriangulatedMesh(denseMesh, denseMatName)
        }

        // 1. Export real room floors & textured planes
        project.rooms.forEachIndexed { idx, room ->
            val safeRoom = sanitizeName(room.name)
            objSb.appendLine("o RoomFloor_$safeRoom")
            val cx = room.originX + room.widthMeters / 2f
            val cz = room.originZ + room.lengthMeters / 2f
            val floorTex = room.floorTexturePath?.let { File(it) }?.takeIf { it.exists() }
            val matName = "mat_floor_$idx"
            materials[matName] = MaterialEntry(
                name = matName,
                color = SpatialCatalog.parseColorHex(room.floorColorHex, Color(0xFFDDE2E8)),
                roughness = 0.78f,
                textureFile = floorTex,
                textureZipName = floorTex?.let { "textures/floor_${idx}.jpg" },
            )
            writer.appendBoxPart(
                PartBox("floor_$safeRoom", cx, room.floorY - 0.04f, cz, room.widthMeters, 0.08f, room.lengthMeters, materials[matName]!!.color),
                materialName = matName,
            )
        }

        // 2. Export real captured vertical ARCore wall segments with their real colors/textures
        if (project.walls.isNotEmpty()) {
            project.walls.forEachIndexed { idx, wall ->
                val wallTex = wall.texturePath?.let { File(it) }?.takeIf { it.exists() }
                val matName = "mat_wall_$idx"
                materials[matName] = MaterialEntry(
                    name = matName,
                    color = SpatialCatalog.parseColorHex(wall.dominantColorHex, Color(0xFFE5E9EE)),
                    roughness = wall.roughness,
                    textureFile = wallTex,
                    textureZipName = wallTex?.let { "textures/wall_${idx}.jpg" },
                )
                objSb.appendLine("o Wall_$idx")
                writer.appendBoxPart(
                    PartBox("wall_$idx", wall.centerX, wall.centerY, wall.centerZ, wall.widthMeters, wall.heightMeters, 0.10f, materials[matName]!!.color),
                    materialName = matName,
                    rotYDegrees = wall.rotationYDegrees,
                )
            }
        } else {
            // Fallback only to perimeter bounds derived from real trajectory/floor planes
            project.rooms.forEachIndexed { idx, room ->
                val wallH = room.ceilingHeightMeters
                val wallT = 0.12f
                val cx = room.originX + room.widthMeters / 2f
                val cz = room.originZ + room.lengthMeters / 2f
                val matName = "mat_wall_room_$idx"
                materials[matName] = MaterialEntry(
                    name = matName,
                    color = SpatialCatalog.parseColorHex(room.wallColorHex, Color(0xFFE2E8F0)),
                    roughness = 0.80f,
                )
                objSb.appendLine("o RoomWalls_${sanitizeName(room.name)}")
                writer.appendBoxPart(PartBox("wn_$idx", cx, room.floorY + wallH / 2f, room.originZ, room.widthMeters, wallH, wallT, materials[matName]!!.color), materialName = matName)
                writer.appendBoxPart(PartBox("ws_$idx", cx, room.floorY + wallH / 2f, room.originZ + room.lengthMeters, room.widthMeters, wallH, wallT, materials[matName]!!.color), materialName = matName)
                writer.appendBoxPart(PartBox("ww_$idx", room.originX, room.floorY + wallH / 2f, cz, wallT, wallH, room.lengthMeters, materials[matName]!!.color), materialName = matName)
                writer.appendBoxPart(PartBox("we_$idx", room.originX + room.widthMeters, room.floorY + wallH / 2f, cz, wallT, wallH, room.lengthMeters, materials[matName]!!.color), materialName = matName)
            }
        }

        // 3. Export real captured objects with their real colors & textures
        project.objects.forEachIndexed { oIdx, obj ->
            val objKey = "${sanitizeName(obj.displayName)}_${obj.id.take(6)}"
            objSb.appendLine("o Object_$objKey")
            val texFile = obj.texturePath?.let { File(it) }?.takeIf { it.exists() }

            FurnitureMeshFactory.buildPartLayout(obj).forEach { part ->
                val useTex = part.usePrimaryTexture && texFile != null
                val matName = if (useTex) "mat_obj_${oIdx}_tex" else "mat_obj_${oIdx}_${sanitizeName(part.name)}"
                if (matName !in materials) {
                    materials[matName] = MaterialEntry(
                        name = matName,
                        color = part.color,
                        roughness = part.roughness,
                        textureFile = if (useTex) texFile else null,
                        textureZipName = if (useTex) "textures/obj_${oIdx}.jpg" else null,
                    )
                }
                writer.appendBoxPart(
                    part = part,
                    materialName = matName,
                    offsetX = obj.x,
                    offsetY = obj.y,
                    offsetZ = obj.z,
                    rotYDegrees = obj.rotationYDegrees,
                )
            }
        }

        writeZipBundle(zipFile, "$baseName.obj", objSb.toString(), "$baseName.mtl", buildMtl(materials.values), materials.values)
        shareZip(context, zipFile, "Exportar Ambiente Completo (.OBJ + Texturas)")
        zipFile
    }

    private fun buildMtl(materials: Collection<MaterialEntry>): String {
        val sb = StringBuilder()
        sb.appendLine("# RoomScan 3D — Materiais PBR extraídos da câmera real")
        materials.forEach { m ->
            sb.appendLine()
            sb.appendLine("newmtl ${m.name}")
            sb.appendLine("Ka 0.200 0.200 0.200")
            sb.appendLine(String.format(Locale.US, "Kd %.4f %.4f %.4f", m.color.red, m.color.green, m.color.blue))
            sb.appendLine("Ks 0.150 0.150 0.150")
            val shininess = ((1f - m.roughness.coerceIn(0.1f, 0.98f)) * 120f).coerceIn(5f, 120f)
            sb.appendLine(String.format(Locale.US, "Ns %.1f", shininess))
            sb.appendLine("illum 2")
            if (m.textureZipName != null) {
                sb.appendLine("map_Kd ${m.textureZipName}")
            }
        }
        return sb.toString()
    }

    private fun writeZipBundle(
        zipFile: File,
        objName: String,
        objContent: String,
        mtlName: String,
        mtlContent: String,
        materials: Collection<MaterialEntry>,
    ) {
        val writtenTextures = mutableSetOf<String>()
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.putNextEntry(ZipEntry(objName))
            zos.write(objContent.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry(mtlName))
            zos.write(mtlContent.toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            materials.forEach { m ->
                val f = m.textureFile
                val entryName = m.textureZipName
                if (f != null && entryName != null && f.exists() && entryName !in writtenTextures) {
                    writtenTextures.add(entryName)
                    zos.putNextEntry(ZipEntry(entryName))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
    }

    private fun shareZip(context: Context, zipFile: File, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zipFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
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
        private var uvOffset = 1
        private var normalOffset = 1

        fun appendBoxPart(
            part: PartBox,
            materialName: String,
            offsetX: Float = 0f,
            offsetY: Float = 0f,
            offsetZ: Float = 0f,
            rotYDegrees: Float = 0f,
        ) {
            sb.appendLine("g ${part.name}")
            sb.appendLine("usemtl $materialName")

            val hx = part.width / 2f
            val hy = part.height / 2f
            val hz = part.depth / 2f

            val rad = Math.toRadians(rotYDegrees.toDouble())
            val cosR = cos(rad).toFloat()
            val sinR = sin(rad).toFloat()

            val localCorners = arrayOf(
                floatArrayOf(-hx, -hy, hz),
                floatArrayOf(hx, -hy, hz),
                floatArrayOf(hx, hy, hz),
                floatArrayOf(-hx, hy, hz),
                floatArrayOf(-hx, -hy, -hz),
                floatArrayOf(hx, -hy, -hz),
                floatArrayOf(hx, hy, -hz),
                floatArrayOf(-hx, hy, -hz),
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

            // 4 UV corners mapped cleanly across every face
            sb.appendLine("vt 0.0000 0.0000")
            sb.appendLine("vt 1.0000 0.0000")
            sb.appendLine("vt 1.0000 1.0000")
            sb.appendLine("vt 0.0000 1.0000")

            val normals = arrayOf(
                floatArrayOf(0f, 0f, 1f),
                floatArrayOf(0f, 0f, -1f),
                floatArrayOf(1f, 0f, 0f),
                floatArrayOf(-1f, 0f, 0f),
                floatArrayOf(0f, 1f, 0f),
                floatArrayOf(0f, -1f, 0f),
            )
            normals.forEach { n ->
                val nx = n[0] * cosR - n[2] * sinR
                val ny = n[1]
                val nz = n[0] * sinR + n[2] * cosR
                sb.appendLine(String.format(Locale.US, "vn %.4f %.4f %.4f", nx, ny, nz))
            }

            val v = vertexOffset
            val vt = uvOffset
            val vn = normalOffset

            // 6 faces * 2 triangles (vertex/uv/normal)
            val faces = arrayOf(
                intArrayOf(0, 1, 2, 0, 1, 2, 0), intArrayOf(0, 2, 3, 0, 2, 3, 0),
                intArrayOf(5, 4, 7, 0, 1, 2, 1), intArrayOf(5, 7, 6, 0, 2, 3, 1),
                intArrayOf(1, 5, 6, 0, 1, 2, 2), intArrayOf(1, 6, 2, 0, 2, 3, 2),
                intArrayOf(4, 0, 3, 0, 1, 2, 3), intArrayOf(4, 3, 7, 0, 2, 3, 3),
                intArrayOf(3, 2, 6, 0, 1, 2, 4), intArrayOf(3, 6, 7, 0, 2, 3, 4),
                intArrayOf(4, 5, 1, 0, 1, 2, 5), intArrayOf(4, 1, 0, 0, 2, 3, 5),
            )
            faces.forEach { f ->
                val a = v + f[0]; val b = v + f[1]; val c = v + f[2]
                val ta = vt + f[3]; val tb = vt + f[4]; val tc = vt + f[5]
                val n = vn + f[6]
                sb.appendLine("f $a/$ta/$n $b/$tb/$n $c/$tc/$n")
            }

            vertexOffset += 8
            uvOffset += 4
            normalOffset += 6
        }

        fun appendIndexedTriangulatedMesh(
            mesh: DenseMeshData,
            materialName: String,
        ) {
            val vCount = minOf(
                mesh.positions.size / 3,
                mesh.normals.size / 3,
                mesh.uvs.size / 2,
            )
            if (vCount < 3 || mesh.indices.size < 3) return

            sb.appendLine("g dense_surface_mesh")
            sb.appendLine("usemtl $materialName")

            for (i in 0 until vCount) {
                val x = mesh.positions[i * 3]
                val y = mesh.positions[i * 3 + 1]
                val z = mesh.positions[i * 3 + 2]
                if (x.isFinite() && y.isFinite() && z.isFinite()) {
                    sb.appendLine(String.format(Locale.US, "v %.4f %.4f %.4f", x, y, z))
                } else {
                    sb.appendLine("v 0.0000 0.0000 0.0000")
                }
            }
            for (i in 0 until vCount) {
                val u = mesh.uvs[i * 2].coerceIn(0f, 1f)
                val v = mesh.uvs[i * 2 + 1].coerceIn(0f, 1f)
                sb.appendLine(String.format(Locale.US, "vt %.4f %.4f", u, v))
            }
            for (i in 0 until vCount) {
                val nx = mesh.normals[i * 3]
                val ny = mesh.normals[i * 3 + 1]
                val nz = mesh.normals[i * 3 + 2]
                if (nx.isFinite() && ny.isFinite() && nz.isFinite()) {
                    sb.appendLine(String.format(Locale.US, "vn %.4f %.4f %.4f", nx, ny, nz))
                } else {
                    sb.appendLine("vn 0.0000 1.0000 0.0000")
                }
            }

            var t = 0
            while (t + 2 < mesh.indices.size) {
                val i0 = mesh.indices[t]
                val i1 = mesh.indices[t + 1]
                val i2 = mesh.indices[t + 2]
                t += 3
                if (i0 in 0 until vCount && i1 in 0 until vCount && i2 in 0 until vCount &&
                    i0 != i1 && i1 != i2 && i0 != i2
                ) {
                    val v0 = vertexOffset + i0
                    val v1 = vertexOffset + i1
                    val v2 = vertexOffset + i2
                    val t0 = uvOffset + i0
                    val t1 = uvOffset + i1
                    val t2 = uvOffset + i2
                    val n0 = normalOffset + i0
                    val n1 = normalOffset + i1
                    val n2 = normalOffset + i2
                    sb.appendLine("f $v0/$t0/$n0 $v1/$t1/$n1 $v2/$t2/$n2")
                }
            }

            vertexOffset += vCount
            uvOffset += vCount
            normalOffset += vCount
        }
    }
}
