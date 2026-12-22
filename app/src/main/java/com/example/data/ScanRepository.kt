package com.example.data

import android.content.Context
import com.example.model.FullScanProject
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persists real captured scans locally under filesDir/scans/<scanId>/
 * along with their extracted camera texture JPEG files (100% offline).
 */
class ScanRepository(context: Context) {

    private val scansRoot = File(context.applicationContext.filesDir, "scans").apply { mkdirs() }
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun scanDir(scanId: String): File = File(scansRoot, scanId).apply { mkdirs() }

    fun texturesDir(scanId: String): File = File(scanDir(scanId), "textures").apply { mkdirs() }

    fun saveProject(project: FullScanProject): Result<File> = runCatching {
        val dir = scanDir(project.id)
        val file = File(dir, PROJECT_FILE_NAME)
        file.writeText(json.encodeToString(FullScanProject.serializer(), project))
        file
    }

    fun loadAllProjects(): List<FullScanProject> {
        val dirs = scansRoot.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            val file = File(dir, PROJECT_FILE_NAME)
            if (!file.exists()) return@mapNotNull null
            runCatching {
                json.decodeFromString(FullScanProject.serializer(), file.readText())
            }.getOrNull()
        }.sortedByDescending { it.createdAtMillis }
    }

    fun loadProject(scanId: String): FullScanProject? {
        val file = File(File(scansRoot, scanId), PROJECT_FILE_NAME)
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString(FullScanProject.serializer(), file.readText())
        }.getOrNull()
    }

    fun deleteProject(scanId: String): Boolean {
        val dir = File(scansRoot, scanId)
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    companion object {
        private const val PROJECT_FILE_NAME = "project.json"
    }
}
