package com.homeintelligence.app.live

import android.content.Context
import com.homeintelligence.live.DeclaredDims
import com.homeintelligence.live.Json
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Una reconstrucción guardada en el teléfono. */
data class SavedScan(
    val id: String, val dir: File, val name: String, val roomType: String, val createdAt: Long, val finished: Boolean,
    val walls: Int, val wallsMeasured: Int, val objects: Int, val areaM2: Double, val ceiling: Boolean, val pending: List<String>,
    val declared: DeclaredDims?,
)

/**
 * Reconstrucciones en la memoria privada de la app (filesDir/scans/<id>). No se guardan fotos: sólo geometría,
 * colores por vértice, muebles, trayectoria de la cámara y los archivos de exportación.
 */
object ScanStore {
    fun root(ctx: Context) = File(ctx.filesDir, "scans").also { it.mkdirs() }

    fun newScan(ctx: Context, name: String, type: String, d: DeclaredDims?): File {
        val dir = File(root(ctx), "scan_" + UUID.randomUUID().toString().take(12)).also { it.mkdirs() }
        File(dir, "scan.json").writeText(Json.write(meta(name, type, d, finished = false)))
        return dir
    }

    fun meta(name: String, type: String, d: DeclaredDims?, finished: Boolean): Map<String, Any?> = mapOf(
        "name" to name, "room_type" to type, "created_at" to System.currentTimeMillis(), "finished" to finished,
        "declared" to mapOf("width_m" to d?.width, "length_m" to d?.length, "height_m" to d?.height),
        "app_version" to "0.3.0", "engine" to "en el teléfono (ARCore + motor en vivo)",
    )

    @Suppress("UNCHECKED_CAST")
    fun list(ctx: Context): List<SavedScan> = root(ctx).listFiles { f -> f.isDirectory }?.mapNotNull { dir ->
        val f = File(dir, "scan.json"); if (!f.exists()) return@mapNotNull null
        val m = runCatching { Json.parse(f.readText()) as Map<String, Any?> }.getOrNull() ?: return@mapNotNull null
        val dec = m["declared"] as? Map<String, Any?>
        fun num(k: String) = (dec?.get(k) as? Double)?.toFloat()
        SavedScan(dir.name, dir, m["name"] as? String ?: dir.name, m["room_type"] as? String ?: "", (m["created_at"] as? Double)?.toLong() ?: dir.lastModified(),
            m["finished"] == true && File(dir, "scene.bin").exists(), (m["walls"] as? Double)?.toInt() ?: 0, (m["walls_measured"] as? Double)?.toInt() ?: 0,
            (m["objects"] as? Double)?.toInt() ?: 0, m["area_m2"] as? Double ?: 0.0, m["ceiling"] == true,
            (m["pending"] as? List<String>) ?: emptyList(), DeclaredDims(num("width_m"), num("length_m"), num("height_m")))
    }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun get(ctx: Context, id: String) = list(ctx).firstOrNull { it.id == id }

    fun delete(ctx: Context, id: String) = File(root(ctx), id).deleteRecursively()

    /** ZIP con GLB, JSON y geometría (formato compatible con la exportación 0.2 donde aplica), para compartir. */
    fun exportZip(ctx: Context, s: SavedScan): File {
        val out = File(ctx.cacheDir, "exports").also { it.mkdirs() }.let { File(it, "${s.name.replace(Regex("[^A-Za-z0-9_-]"), "_")}_${s.id}.zip") }
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            for (f in s.dir.listFiles()!!.filter { it.isFile && it.name != "scene.bin" }) {
                val path = when {
                    f.name.endsWith(".glb") || f.name == "architecture.json" -> "reconstruction/${f.name}"
                    else -> f.name
                }
                z.putNextEntry(ZipEntry(path)); f.inputStream().use { it.copyTo(z) }; z.closeEntry()
            }
        }
        return out
    }
}
