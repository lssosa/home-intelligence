package com.homeintelligence.live

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Guarda y abre una reconstrucción hecha en el teléfono. Archivos (compatibles con la exportación 0.2 donde aplica):
 * escena_juego.glb, architecture.json, objects.json, trajectory.json, scan.json y scene.bin (para abrir EXPLORE rápido).
 */
object ProjectIO {
    fun archJson(a: ArchModel): Map<String, Any?> {
        val fr = a.frame
        return mapOf(
            "version" to "0.3", "units" to "metros", "up_axis" to "Y", "room_yaw_rad" to a.yaw,
            "floor" to mapOf("y" to a.floorY, "status" to a.floorStatus.label),
            "ceiling" to a.ceilingY?.let { mapOf("y" to it, "status" to (a.ceilingStatus ?: Status.ESTIMATED).label) },
            "height_m" to a.height, "area_m2" to a.area(),
            "polygon_room" to a.polygon.map { listOf(it.first, it.second) },
            "polygon_world" to a.polygon.map { val w = fr.toWorld(V3(it.first, 0f, it.second)); listOf(w.x, w.z) },
            "walls" to a.walls.map { w ->
                val s = if (w.axis == 'x') V3(w.pos, a.floorY, w.u0) else V3(w.u0, a.floorY, w.pos)
                val e = if (w.axis == 'x') V3(w.pos, a.floorY, w.u1) else V3(w.u1, a.floorY, w.pos)
                val ws = fr.toWorld(s); val we = fr.toWorld(e); val n = fr.toWorld(V3(w.nx, 0f, w.nz))
                mapOf("id" to w.id, "status" to w.status.label, "length_m" to w.length, "coverage" to w.coverage,
                    "start" to listOf(ws.x, ws.y, ws.z), "end" to listOf(we.x, we.y, we.z), "normal" to listOf(n.x, 0f, n.z),
                    "thickness_m" to SceneGeometry.WALL_T)
            },
            "openings" to a.openings.map { mapOf("id" to it.id, "wall" to it.wallId, "kind" to it.kind, "width_m" to it.width,
                "height_m" to it.height, "sill_m" to it.y0, "u_range" to listOf(it.u0, it.u1), "confidence" to it.confidence) },
            "notes" to a.notes,
        )
    }

    fun objectsJson(objs: List<PlacedObject>) = objs.map {
        mapOf("id" to it.id, "class" to it.cls, "label" to it.label, "confidence" to it.confidence, "observations" to it.observations,
            "position_m" to listOf(it.position.x, it.position.y, it.position.z), "size_m" to listOf(it.width, it.height, it.depth),
            "yaw_deg" to Math.toDegrees(it.yaw.toDouble()), "notes" to it.notes,
            "model" to (Furniture.NAMES[it.cls] ?: "caja genérica"), "color_rgb" to it.color.map { c -> (c * 255).toInt() })
    }

    fun save(dir: File, rec: LiveReconstructor, scene: Scene, meta: Map<String, Any?>) {
        dir.mkdirs()
        File(dir, "escena_juego.glb").writeBytes(Glb.write(scene, rec.fusedMesh(150_000), mapOf("generador" to "Home Intelligence 0.3")))
        scene.arch?.let { File(dir, "architecture.json").writeText(Json.write(archJson(it))) }
        File(dir, "objects.json").writeText(Json.write(objectsJson(scene.objects)))
        File(dir, "trajectory.json").writeText(Json.write(rec.trajectory().map { it.m.toList() }))
        val st = rec.stats()
        File(dir, "scan.json").writeText(Json.write(meta + mapOf(
            "frames" to st.frames, "walls" to st.walls, "walls_measured" to st.wallsMeasured, "openings" to st.openings,
            "objects" to st.objects, "floor_coverage" to st.floorCoverage, "area_m2" to st.areaM2, "pending" to st.pending,
            "ceiling" to st.ceiling)))
        writeScene(File(dir, "scene.bin"), scene)
        // malla de la fusión (colores de la cámara) para verla en EXPLORE; no son fotos
        DataOutputStream(File(dir, "fused.bin").outputStream().buffered()).use { it.writeInt(1); it.mesh(rec.fusedMesh(250_000)) }
    }

    fun readFused(f: File): MeshData? = if (!f.exists()) null else DataInputStream(f.inputStream().buffered()).use { i ->
        if (i.readInt() != 1) null else i.mesh()
    }

    private fun DataOutputStream.mesh(m: MeshData) {
        writeInt(m.positions.size); m.positions.forEach { writeFloat(it) }
        writeInt(m.normals.size); m.normals.forEach { writeFloat(it) }
        writeInt(m.colors.size); m.colors.forEach { writeFloat(it) }
        writeInt(m.indices.size); m.indices.forEach { writeInt(it) }
    }

    private fun DataInputStream.mesh() = MeshData(
        FloatArray(readInt()) { readFloat() }, FloatArray(readInt()) { readFloat() }, FloatArray(readInt()) { readFloat() }, IntArray(readInt()) { readInt() })

    /** Escena en binario propio (partes, obstáculos, transitable, puntos de interacción) para abrir EXPLORE sin recalcular. */
    fun writeScene(f: File, s: Scene) {
        DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(3)   // versión del formato
            o.writeInt(s.parts.size)
            for (p in s.parts) { o.writeUTF(p.name); o.writeUTF(p.kind); o.writeUTF(p.status.name); o.writeUTF(Json.write(p.extras)); o.mesh(p.mesh) }
            o.writeInt(s.obstacles.size)
            for (ob in s.obstacles) when (ob) {
                is Obstacle.Segment -> { o.writeByte(0); o.writeFloat(ob.ax); o.writeFloat(ob.az); o.writeFloat(ob.bx); o.writeFloat(ob.bz) }
                is Obstacle.Box -> { o.writeByte(1); o.writeFloat(ob.cx); o.writeFloat(ob.cz); o.writeFloat(ob.hw); o.writeFloat(ob.hd); o.writeFloat(ob.yaw) }
            }
            o.mesh(s.walkable)
            o.writeInt(s.interactions.size)
            for ((n, p) in s.interactions) { o.writeUTF(n); o.writeFloat(p.x); o.writeFloat(p.y); o.writeFloat(p.z) }
            o.writeBoolean(s.arch != null)
            s.arch?.let { a -> o.writeFloat(a.floorY); o.writeFloat(a.ceilingY ?: Float.NaN); o.writeFloat(a.yaw) }
        }
    }

    /** Escena guardada. La arquitectura se devuelve resumida (piso, techo, giro) porque EXPLORE no necesita más. */
    class Loaded(val parts: List<ScenePart>, val obstacles: List<Obstacle>, val walkable: MeshData,
                 val interactions: List<Pair<String, V3>>, val floorY: Float, val ceilingY: Float?, val yaw: Float)

    fun readScene(f: File): Loaded = DataInputStream(f.inputStream().buffered()).use { i ->
        require(i.readInt() == 3) { "formato de escena desconocido" }
        val parts = List(i.readInt()) {
            val name = i.readUTF(); val kind = i.readUTF(); val st = Status.valueOf(i.readUTF())
            @Suppress("UNCHECKED_CAST") val ex = (Json.parse(i.readUTF()) as? Map<String, Any>) ?: emptyMap()
            ScenePart(name, kind, i.mesh(), st, ex)
        }
        val obs = List(i.readInt()) {
            if (i.readByte().toInt() == 0) Obstacle.Segment(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat())
            else Obstacle.Box(i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat(), i.readFloat())
        }
        val walk = i.mesh()
        val inter = List(i.readInt()) { i.readUTF() to V3(i.readFloat(), i.readFloat(), i.readFloat()) }
        var fy = 0f; var cy: Float? = null; var yaw = 0f
        if (i.readBoolean()) { fy = i.readFloat(); cy = i.readFloat().takeIf { !it.isNaN() }; yaw = i.readFloat() }
        Loaded(parts, obs, walk, inter, fy, cy, yaw)
    }
}
