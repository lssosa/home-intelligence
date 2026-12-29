package com.homeintelligence.live

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Una parte de la escena (una pared, el piso, un mueble...) con su malla en el mundo y sus metadatos. */
data class ScenePart(
    val name: String, val kind: String, val mesh: MeshData, val status: Status = Status.MEASURED,
    val extras: Map<String, Any> = emptyMap(),
)

/** Obstáculo para caminar en primera persona: un segmento (pared) o una caja orientada (mueble), en planta. */
sealed class Obstacle {
    data class Segment(val ax: Float, val az: Float, val bx: Float, val bz: Float) : Obstacle()
    data class Box(val cx: Float, val cz: Float, val hw: Float, val hd: Float, val yaw: Float) : Obstacle()
}

/** Escena completa: arquitectura sólida, muebles, colisiones y superficie transitable, en coordenadas del mundo. */
class Scene(
    val arch: ArchModel?, val parts: List<ScenePart>, val objects: List<PlacedObject>, val obstacles: List<Obstacle>,
    val walkable: MeshData, val interactions: List<Pair<String, V3>>,
)

object SceneGeometry {
    const val WALL_T = 0.12f
    const val SLAB_T = 0.10f
    private val WALL = floatArrayOf(0.86f, 0.85f, 0.82f)
    private val FLOOR = floatArrayOf(0.55f, 0.47f, 0.38f)
    private val CEIL = floatArrayOf(0.93f, 0.93f, 0.91f)

    data class Rect(val u0: Float, val u1: Float, val y0: Float, val y1: Float)

    private fun subtract(r: Rect, h: Rect): List<Rect> {
        if (h.u1 <= r.u0 || h.u0 >= r.u1 || h.y1 <= r.y0 || h.y0 >= r.y1) return listOf(r)
        val out = ArrayList<Rect>()
        if (h.u0 > r.u0) out += Rect(r.u0, h.u0, r.y0, r.y1)
        if (h.u1 < r.u1) out += Rect(h.u1, r.u1, r.y0, r.y1)
        val a = max(r.u0, h.u0); val b = min(r.u1, h.u1)
        if (h.y0 > r.y0) out += Rect(a, b, r.y0, h.y0)
        if (h.y1 < r.y1) out += Rect(a, b, h.y1, r.y1)
        return out.filter { it.u1 - it.u0 > 1e-3f && it.y1 - it.y0 > 1e-3f }
    }

    /** Paredes con grosor (cortadas por las aberturas), piso y techo como losas, en el mundo. */
    fun architecture(a: ArchModel, wallColor: (Wall) -> FloatArray? = { null }): List<ScenePart> {
        val fr = a.frame
        val H = a.height ?: 2.5f
        val parts = ArrayList<ScenePart>()
        val yaw = -a.yaw   // marco de la habitación -> mundo (ver YawFrame.toWorld)
        for (w in a.walls) {
            val b = MeshBuilder()
            var pieces = listOf(Rect(w.u0 - WALL_T, w.u1 + WALL_T, -SLAB_T, H + SLAB_T))
            for (o in a.openings.filter { it.wallId == w.id }) pieces = pieces.flatMap { subtract(it, Rect(o.u0, o.u1, o.y0, o.y1)) }
            val col = wallColor(w) ?: WALL
            val off = -WALL_T / 2   // la cara interior queda sobre la línea de la pared
            for (r in pieces) {
                val cu = (r.u0 + r.u1) / 2; val cy = a.floorY + (r.y0 + r.y1) / 2
                if (w.axis == 'x') b.box(WALL_T, r.y1 - r.y0, r.u1 - r.u0, w.pos + off * w.nx, cy, cu, col)
                else b.box(r.u1 - r.u0, r.y1 - r.y0, WALL_T, cu, cy, w.pos + off * w.nz, col)
            }
            parts += ScenePart("Pared_" + w.id.removePrefix("pared_"), "pared", b.build().transformed(yaw, 0f, 0f, 0f), w.status,
                mapOf("estado" to w.status.label, "largo_m" to w.length, "cobertura" to w.coverage))
        }
        parts += ScenePart("Suelo", "suelo", slab(a.polygon, a.floorY - SLAB_T, a.floorY, FLOOR).transformed(yaw, 0f, 0f, 0f), a.floorStatus,
            mapOf("estado" to a.floorStatus.label, "area_m2" to a.area()))
        if (a.ceilingY != null) parts += ScenePart("Techo", "techo", slab(a.polygon, a.ceilingY, a.ceilingY + SLAB_T, CEIL).transformed(yaw, 0f, 0f, 0f),
            a.ceilingStatus ?: Status.ESTIMATED, mapOf("estado" to (a.ceilingStatus ?: Status.ESTIMATED).label))
        return parts
    }

    /** Losa: polígono extruido entre y0 e y1. */
    fun slab(poly: List<Pair<Float, Float>>, y0: Float, y1: Float, col: FloatArray): MeshData {
        val b = MeshBuilder()
        val tris = triangulate(poly)
        for ((y, up) in listOf(y1 to true, y0 to false)) {
            val base = b.vertexCount
            for ((x, z) in poly) b.vertex(x, y, z, 0f, if (up) 1f else -1f, 0f, col)
            for (t in tris) if (up) b.tri(base + t[0], base + t[2], base + t[1]) else b.tri(base + t[0], base + t[1], base + t[2])
        }
        for (i in poly.indices) {
            val (x0, z0) = poly[i]; val (x1, z1) = poly[(i + 1) % poly.size]
            b.quad(V3(x0, y0, z0), V3(x0, y1, z0), V3(x1, y1, z1), V3(x1, y0, z1), col)
        }
        return b.build()
    }

    /** Triangulación por recorte de orejas (polígono simple, antihorario en (x, z)). */
    fun triangulate(poly: List<Pair<Float, Float>>): List<IntArray> {
        val idx = poly.indices.toMutableList()
        val out = ArrayList<IntArray>()
        fun cross(o: Int, a: Int, b: Int): Float {
            val (ox, oz) = poly[o]; val (ax, az) = poly[a]; val (bx, bz) = poly[b]
            return (ax - ox) * (bz - oz) - (az - oz) * (bx - ox)
        }
        fun inTri(p: Int, a: Int, b: Int, c: Int): Boolean {
            val d1 = cross(a, b, p); val d2 = cross(b, c, p); val d3 = cross(c, a, p)
            return !((d1 < 0 || d2 < 0 || d3 < 0) && (d1 > 0 || d2 > 0 || d3 > 0))
        }
        var guard = 0
        while (idx.size > 3 && guard++ < 10_000) {
            var cut = false
            for (k in idx.indices) {
                val a = idx[(k + idx.size - 1) % idx.size]; val b = idx[k]; val c = idx[(k + 1) % idx.size]
                if (cross(a, b, c) <= 1e-7f) continue
                if (idx.any { it != a && it != b && it != c && inTri(it, a, b, c) && poly[it] != poly[a] && poly[it] != poly[b] && poly[it] != poly[c] }) continue
                out += intArrayOf(a, b, c); idx.removeAt(k); cut = true; break
            }
            if (!cut) break
        }
        if (idx.size == 3) out += intArrayOf(idx[0], idx[1], idx[2])
        return out
    }

    /** Escena completa con muebles, colisiones, superficie transitable y puntos de interacción. */
    fun scene(a: ArchModel?, objects: List<PlacedObject>, wallColor: (Wall) -> FloatArray? = { null }): Scene {
        val parts = ArrayList<ScenePart>()
        val obstacles = ArrayList<Obstacle>()
        val inter = ArrayList<Pair<String, V3>>()
        if (a != null) {
            parts += architecture(a, wallColor)
            val fr = a.frame
            for (w in a.walls) {
                // segmentos de pared, dejando libres las puertas
                var spans = listOf(w.u0 to w.u1)
                for (o in a.openings.filter { it.wallId == w.id && it.y0 < 0.3f }) {
                    spans = spans.flatMap { (s, e) -> listOfNotNull((s to min(e, o.u0)).takeIf { it.second - it.first > 0.02f }, (max(s, o.u1) to e).takeIf { it.second - it.first > 0.02f }) }
                    val cu = (o.u0 + o.u1) / 2
                    val pc = if (w.axis == 'x') V3(w.pos, a.floorY + 1f, cu) else V3(cu, a.floorY + 1f, w.pos)
                    inter += "Puerta_${o.id}" to fr.toWorld(pc)
                }
                for ((s, e) in spans) {
                    val p0 = if (w.axis == 'x') V3(w.pos, 0f, s) else V3(s, 0f, w.pos)
                    val p1 = if (w.axis == 'x') V3(w.pos, 0f, e) else V3(e, 0f, w.pos)
                    val q0 = fr.toWorld(p0); val q1 = fr.toWorld(p1)
                    obstacles += Obstacle.Segment(q0.x, q0.z, q1.x, q1.z)
                }
            }
        }
        for (o in objects) {
            val main = o.color
            val m = Furniture.build(o.cls, o.width, o.height, o.depth, main).transformed(o.yaw, o.position.x, o.position.y, o.position.z)
            parts += ScenePart("${o.id}_${o.label.replace(' ', '_')}", "mueble", m, Status.MEASURED,
                mapOf("clase" to o.cls, "etiqueta" to o.label, "confianza" to o.confidence, "observaciones" to o.observations,
                    "medidas_m" to listOf(o.width, o.height, o.depth), "notas" to o.notes.joinToString(" · ")))
            if (o.height > 0.25f && o.cls != "tv" && o.position.y < (a?.floorY ?: 0f) + 0.4f)
                obstacles += Obstacle.Box(o.position.x, o.position.z, o.width / 2, o.depth / 2, o.yaw)
            when (o.cls) {
                "couch", "chair", "bench", "bed" -> inter += "Asiento_${o.id}" to (o.position + V3(0f, 0.45f, 0f))
                "tv" -> inter += "Mirar_${o.id}" to (o.position + V3(0f, o.height / 2, 0f))
                "dining table", "desk", "coffee table" -> inter += "Superficie_${o.id}" to (o.position + V3(0f, o.height, 0f))
                "lamp" -> inter += "Encender_${o.id}" to (o.position + V3(0f, o.height * 0.8f, 0f))
            }
        }
        val walk = if (a != null) walkable(a, obstacles) else MeshData.EMPTY
        return Scene(a, parts, objects, obstacles, walk, inter)
    }

    /** Superficie transitable: celdas de 10 cm dentro de la planta, a 25 cm de paredes y muebles. */
    fun walkable(a: ArchModel, obstacles: List<Obstacle>, res: Float = 0.1f, margin: Float = 0.25f): MeshData {
        val fr = a.frame
        val xs = a.polygon.map { it.first }; val zs = a.polygon.map { it.second }
        val b = MeshBuilder(); val col = floatArrayOf(0.24f, 0.78f, 0.47f)
        var x = xs.min() + res / 2
        while (x < xs.max()) {
            var z = zs.min() + res / 2
            while (z < zs.max()) {
                if (a.contains(x, z) && a.walls.all { distToSeg(x, z, it) >= margin }) {
                    val w = fr.toWorld(V3(x, 0f, z))
                    if (obstacles.filterIsInstance<Obstacle.Box>().none { inBox(w.x, w.z, it, margin) }) {
                        val c0 = fr.toWorld(V3(x - res / 2, a.floorY + 0.01f, z - res / 2)); val c1 = fr.toWorld(V3(x + res / 2, a.floorY + 0.01f, z - res / 2))
                        val c2 = fr.toWorld(V3(x + res / 2, a.floorY + 0.01f, z + res / 2)); val c3 = fr.toWorld(V3(x - res / 2, a.floorY + 0.01f, z + res / 2))
                        b.quad(c0, c3, c2, c1, col)
                    }
                }
                z += res
            }
            x += res
        }
        return b.build()
    }

    private fun distToSeg(x: Float, z: Float, w: Wall): Float {
        val u = if (w.axis == 'x') z else x; val p = if (w.axis == 'x') x else z
        val du = if (u < w.u0) w.u0 - u else if (u > w.u1) u - w.u1 else 0f
        return kotlin.math.sqrt(du * du + (p - w.pos) * (p - w.pos))
    }

    fun inBox(x: Float, z: Float, b: Obstacle.Box, margin: Float): Boolean {
        val c = kotlin.math.cos(b.yaw); val s = kotlin.math.sin(b.yaw)
        val dx = x - b.cx; val dz = z - b.cz
        // a coordenadas locales del mueble (inversa de MeshData.transformed)
        val lx = c * dx - s * dz; val lz = s * dx + c * dz
        return abs(lx) <= b.hw + margin && abs(lz) <= b.hd + margin
    }
}
