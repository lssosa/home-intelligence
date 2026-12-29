package com.homeintelligence.live

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Escribe la escena como GLB (glTF 2.0 binario), con la misma jerarquía que el motor 0.2 para Godot 4:
 * Habitacion/{Arquitectura, Muebles, Colisiones, Navegacion, Interaccion}. Los sufijos -colonly y -navmesh
 * los convierte Godot en colisión y navegación al importar; los "extras" quedan como metadatos.
 */
object Glb {
    private class Builder {
        val bin = ByteArrayOutputStream()
        val views = ArrayList<Map<String, Any>>(); val accessors = ArrayList<Map<String, Any>>()
        val meshes = ArrayList<Map<String, Any>>(); val nodes = ArrayList<MutableMap<String, Any>>()

        private fun align() { while (bin.size() % 4 != 0) bin.write(0) }

        private fun view(bytes: ByteArray, target: Int): Int {
            align(); val off = bin.size(); bin.write(bytes)
            views += mapOf("buffer" to 0, "byteOffset" to off, "byteLength" to bytes.size, "target" to target)
            return views.size - 1
        }

        private fun floats(a: FloatArray): ByteArray = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> a.forEach { b.putFloat(it) } }.array()
        private fun ints(a: IntArray): ByteArray = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> a.forEach { b.putInt(it) } }.array()

        fun mesh(name: String, m: MeshData, material: Int): Int? {
            if (m.vertexCount == 0 || m.indices.isEmpty()) return null
            val mn = FloatArray(3) { Float.MAX_VALUE }; val mx = FloatArray(3) { -Float.MAX_VALUE }
            for (i in 0 until m.vertexCount) for (k in 0..2) { mn[k] = minOf(mn[k], m.positions[i * 3 + k]); mx[k] = maxOf(mx[k], m.positions[i * 3 + k]) }
            fun acc(view: Int, count: Int, type: String, comp: Int, extra: Map<String, Any> = emptyMap()): Int {
                accessors += mapOf("bufferView" to view, "componentType" to comp, "count" to count, "type" to type) + extra
                return accessors.size - 1
            }
            val p = acc(view(floats(m.positions), 34962), m.vertexCount, "VEC3", 5126, mapOf("min" to mn.toList(), "max" to mx.toList()))
            val n = acc(view(floats(m.normals), 34962), m.vertexCount, "VEC3", 5126)
            val c = acc(view(floats(m.colors), 34962), m.vertexCount, "VEC3", 5126)
            val i = acc(view(ints(m.indices), 34963), m.indices.size, "SCALAR", 5125)
            meshes += mapOf("name" to name, "primitives" to listOf(mapOf("attributes" to mapOf("POSITION" to p, "NORMAL" to n, "COLOR_0" to c), "indices" to i, "material" to material)))
            return meshes.size - 1
        }

        fun node(name: String, mesh: Int? = null, children: List<Int> = emptyList(), extras: Map<String, Any> = emptyMap(), t: V3? = null): Int {
            val n = linkedMapOf<String, Any>("name" to name)
            if (mesh != null) n["mesh"] = mesh
            if (children.isNotEmpty()) n["children"] = children
            if (extras.isNotEmpty()) n["extras"] = extras
            if (t != null) n["translation"] = listOf(t.x, t.y, t.z)
            nodes += n; return nodes.size - 1
        }
    }

    private val MATERIALS = listOf(
        mapOf("name" to "superficie", "pbrMetallicRoughness" to mapOf("baseColorFactor" to listOf(1, 1, 1, 1), "metallicFactor" to 0, "roughnessFactor" to 0.85), "doubleSided" to false),
        mapOf("name" to "estimado", "pbrMetallicRoughness" to mapOf("baseColorFactor" to listOf(1.0, 0.72, 0.28, 1), "metallicFactor" to 0, "roughnessFactor" to 0.9)),
        mapOf("name" to "mueble", "pbrMetallicRoughness" to mapOf("baseColorFactor" to listOf(1, 1, 1, 1), "metallicFactor" to 0, "roughnessFactor" to 0.8)),
        mapOf("name" to "transitable", "pbrMetallicRoughness" to mapOf("baseColorFactor" to listOf(0.24, 0.78, 0.47, 0.5), "metallicFactor" to 0, "roughnessFactor" to 1), "alphaMode" to "BLEND"),
    )

    /** GLB de la escena completa. [fused] opcional: malla de la fusión de la cámara (visual). */
    fun write(scene: Scene, fused: MeshData? = null, meta: Map<String, Any> = emptyMap()): ByteArray {
        val b = Builder()
        val arch = ArrayList<Int>(); val furn = ArrayList<Int>(); val col = ArrayList<Int>()
        for (p in scene.parts) {
            val mat = when { p.kind == "mueble" -> 2; p.status == Status.ESTIMATED -> 1; else -> 0 }
            val m = b.mesh(p.name, p.mesh, mat) ?: continue
            val n = b.node(p.name, m, extras = p.extras.mapValues { (_, v) -> v })
            if (p.kind == "mueble") furn += n else arch += n
        }
        val archParts = scene.parts.filter { it.kind != "mueble" }
        if (archParts.isNotEmpty()) {
            val mb = MeshBuilder(); archParts.forEach { mb.append(it.mesh) }
            b.mesh("Arquitectura-colonly", mb.build(), 0)?.let { col += b.node("Arquitectura-colonly", it) }
        }
        for ((k, o) in scene.obstacles.filterIsInstance<Obstacle.Box>().withIndex()) {
            val mb = MeshBuilder(); mb.box(o.hw * 2, 2f, o.hd * 2, 0f, 1f, 0f, floatArrayOf(1f, 0f, 1f))
            val floorY = scene.arch?.floorY ?: 0f
            b.mesh("mueble_${k + 1}-colonly", mb.build().transformed(o.yaw, o.cx, floorY - 0.0f, o.cz), 0)?.let { col += b.node("mueble_${k + 1}-colonly", it) }
        }
        val nav = b.mesh("Suelo_transitable-navmesh", scene.walkable, 3)?.let { listOf(b.node("Suelo_transitable-navmesh", it)) } ?: emptyList()
        val inter = scene.interactions.map { (name, p) -> b.node(name, t = p, extras = mapOf("tipo" to name.substringBefore('_'))) }
        val top = arrayListOf(
            b.node("Arquitectura", children = arch), b.node("Muebles", children = furn), b.node("Colisiones", children = col),
            b.node("Navegacion", children = nav), b.node("Interaccion", children = inter))
        if (fused != null) b.mesh("Malla_de_la_camara", fused, 0)?.let { top += b.node("Malla_de_la_camara", it, extras = mapOf("nota" to "fusión de la profundidad (visual)")) }
        val root = b.node("Habitacion", children = top, extras = meta)
        val gltf = mapOf(
            "asset" to mapOf("version" to "2.0", "generator" to "Home Intelligence 0.3 (live)"),
            "scene" to 0, "scenes" to listOf(mapOf("nodes" to listOf(root))),
            "nodes" to b.nodes, "meshes" to b.meshes, "materials" to MATERIALS, "accessors" to b.accessors, "bufferViews" to b.views,
            "buffers" to listOf(mapOf("byteLength" to b.bin.size())),
        )
        var json = Json.write(gltf).toByteArray(Charsets.UTF_8)
        if (json.size % 4 != 0) json += ByteArray(4 - json.size % 4) { ' '.code.toByte() }
        val bin = b.bin.toByteArray().let { if (it.size % 4 == 0) it else it + ByteArray(4 - it.size % 4) }
        val out = ByteBuffer.allocate(12 + 8 + json.size + 8 + bin.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67); out.putInt(2); out.putInt(12 + 8 + json.size + 8 + bin.size)
        out.putInt(json.size); out.putInt(0x4E4F534A); out.put(json)
        out.putInt(bin.size); out.putInt(0x004E4942); out.put(bin)
        return out.array()
    }
}
