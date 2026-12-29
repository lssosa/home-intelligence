package com.homeintelligence.live

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Mueble u objeto reconstruido, con identificador persistente entre cuadros. */
data class PlacedObject(
    val id: String, val cls: String, val label: String, val confidence: Float, val observations: Int,
    /** centro de la base en el mundo */
    val position: V3, val width: Float, val height: Float, val depth: Float,
    /** giro del modelo alrededor de Y (el +Z local apunta al frente) en el mundo */
    val yaw: Float, val located: Boolean, val notes: List<String>, val color: FloatArray,
)

/**
 * Asocia detecciones de distintos cuadros con el mismo objeto físico (por familia de clase y superposición de
 * su huella en planta), junta sus puntos 3D y estima medidas, giro y apoyo. Los identificadores no cambian
 * cuando llegan observaciones nuevas: sólo se corrigen posición y medidas.
 */
class ObjectTracker {
    class Track(val id: String) {
        val votes = HashMap<String, Float>()
        val pts = HashMap<Long, FloatArray>()   // vóxel de 4 cm -> punto + color
        var observations = 0
        var lastFrame = 0
        fun cls() = votes.maxByOrNull { it.value }!!.key
    }

    private val tracks = ArrayList<Track>()
    private var next = 1
    private var frameNo = 0

    fun trackCount() = synchronized(this) { tracks.size }

    /** Agrega las detecciones de un cuadro. Las cajas vienen en coordenadas de [f].color (o de la profundidad). */
    fun add(f: DepthFrame, dets: List<Detection2D>, floorY: Float?) = synchronized(this) {
        frameNo++
        for (d in dets) {
            val pts = pointsOf(f, d, floorY) ?: continue
            val fam = FAMILY[d.cls] ?: d.cls
            val box = bounds(pts)
            var best: Track? = null; var bestScore = 0f
            for (t in tracks) {
                val tf = FAMILY[t.cls()] ?: t.cls()
                if (tf != fam && !(setOf(tf, fam) == setOf("asiento", "cama_asiento"))) continue
                val tb = bounds(t.pts.values.toList())
                val s = overlap(box, tb)
                if (s > bestScore) { bestScore = s; best = t }
            }
            if (best == null || bestScore < 0.3f) {
                // objetos finos (un televisor) casi no se superponen: se usa también la cercanía del centro
                best = tracks.filter { val tf = FAMILY[it.cls()] ?: it.cls(); tf == fam }.firstOrNull { closeCenters(box, bounds(it.pts.values.toList())) }
                if (best != null) bestScore = 1f
            }
            val t = if (best != null && bestScore >= 0.3f) best else Track("obj_%03d".format(next++)).also { tracks += it }
            t.votes[d.cls] = (t.votes[d.cls] ?: 0f) + d.score
            t.observations++; t.lastFrame = frameNo
            for (p in pts) {
                val k = Tsdf.key((p[0] / 0.04f).toInt(), (p[1] / 0.04f).toInt(), (p[2] / 0.04f).toInt())
                t.pts.putIfAbsent(k, p)
            }
            if (t.pts.size > 6000) { val keep = t.pts.entries.shuffled().take(4000); t.pts.clear(); keep.forEach { t.pts[it.key] = it.value } }
        }
        mergeTracks()
    }

    /** Une pistas que terminaron describiendo el mismo objeto (por ejemplo un sofá visto de dos lados). */
    private fun mergeTracks() {
        var changed = true
        while (changed) {
            changed = false
            loop@ for (i in tracks.indices) for (j in i + 1 until tracks.size) {
                val a = tracks[i]; val b = tracks[j]
                val fa = FAMILY[a.cls()] ?: a.cls(); val fb = FAMILY[b.cls()] ?: b.cls()
                if (fa != fb && setOf(fa, fb) != setOf("asiento", "cama_asiento")) continue
                val ba = bounds(a.pts.values.toList()); val bb = bounds(b.pts.values.toList())
                if (overlap(ba, bb) < 0.5f && !closeCenters(ba, bb)) continue
                val (keep, drop) = if (a.observations >= b.observations) a to b else b to a
                drop.votes.forEach { (k, v) -> keep.votes[k] = (keep.votes[k] ?: 0f) + v }
                keep.pts.putAll(drop.pts); keep.observations += drop.observations
                tracks.remove(drop); changed = true; break@loop
            }
        }
    }

    private fun pointsOf(f: DepthFrame, d: Detection2D, floorY: Float?): List<FloatArray>? {
        // caja en coordenadas de la profundidad, achicada al 60 % central para no tomar el fondo
        val col = f.color
        fun toDepthU(u: Float) = if (col == null) u else (u - col.cx) / col.fx * f.fx + f.cx
        fun toDepthV(v: Float) = if (col == null) v else (v - col.cy) / col.fy * f.fy + f.cy
        val u0 = toDepthU(d.x0); val u1 = toDepthU(d.x1); val v0 = toDepthV(d.y0); val v1 = toDepthV(d.y1)
        val cu = (u0 + u1) / 2; val cv = (v0 + v1) / 2; val hw = (u1 - u0) * 0.3f; val hh = (v1 - v0) * 0.3f
        val a0 = max(0, (cu - hw).toInt()); val a1 = min(f.width - 1, (cu + hw).toInt())
        val b0 = max(0, (cv - hh).toInt()); val b1 = min(f.height - 1, (cv + hh).toInt())
        val zs = ArrayList<Float>()
        for (v in b0..b1) for (u in a0..a1) { val z = f.depth[v * f.width + u]; if (z > 0.1f) zs += z }
        if (zs.size < 6) return null
        zs.sort(); val med = zs[zs.size / 2]
        val out = ArrayList<FloatArray>()
        for (v in b0..b1) for (u in a0..a1) {
            val z = f.depth[v * f.width + u]
            if (z <= 0.1f || abs(z - med) > max(0.25f, 0.15f * med)) continue
            val c = f.camPoint(u + 0.5f, v + 0.5f, z); val p = f.pose.transform(c.x, c.y, c.z)
            if (floorY != null && p.y < floorY + 0.03f) continue
            var r = 0.6f; var g = 0.6f; var b = 0.6f
            if (col != null) {
                val iu = (d.x0 + (d.x1 - d.x0) * (u - u0) / max(1e-3f, u1 - u0)).toInt(); val iv = (d.y0 + (d.y1 - d.y0) * (v - v0) / max(1e-3f, v1 - v0)).toInt()
                if (iu in 0 until col.width && iv in 0 until col.height) {
                    val i = (iv * col.width + iu) * 3
                    r = (col.rgb[i].toInt() and 0xff) / 255f; g = (col.rgb[i + 1].toInt() and 0xff) / 255f; b = (col.rgb[i + 2].toInt() and 0xff) / 255f
                }
            }
            out += floatArrayOf(p.x, p.y, p.z, r, g, b)
        }
        return if (out.size >= 6) out else null
    }

    private fun bounds(p: Collection<FloatArray>): FloatArray {
        val b = floatArrayOf(1e9f, 1e9f, 1e9f, -1e9f, -1e9f, -1e9f)
        for (q in p) for (k in 0..2) { b[k] = min(b[k], q[k]); b[k + 3] = max(b[k + 3], q[k]) }
        return b
    }

    private fun closeCenters(a: FloatArray, b: FloatArray): Boolean {
        val dx = (a[0] + a[3] - b[0] - b[3]) / 2; val dy = (a[1] + a[4] - b[1] - b[4]) / 2; val dz = (a[2] + a[5] - b[2] - b[5]) / 2
        val size = max(max(a[3] - a[0], a[5] - a[2]), max(b[3] - b[0], b[5] - b[2]))
        return sqrt(dx * dx + dz * dz) < max(0.3f, 0.5f * size) && abs(dy) < 0.4f
    }

    /** Superposición de huellas en planta (sobre la menor) si también se superponen en altura. */
    private fun overlap(a: FloatArray, b: FloatArray): Float {
        val gapY = max(a[1], b[1]) - min(a[4], b[4])
        if (gapY > 0.15f) return 0f
        val ix = min(a[3], b[3]) - max(a[0], b[0]); val iz = min(a[5], b[5]) - max(a[2], b[2])
        if (ix <= 0 || iz <= 0) return 0f
        val inter = ix * iz
        val aa = max(1e-4f, (a[3] - a[0]) * (a[5] - a[2])); val ab = max(1e-4f, (b[3] - b[0]) * (b[5] - b[2]))
        return max(inter / min(aa, ab) * 0.7f, inter / max(aa, ab) * 1.6f).coerceAtMost(1f)
    }

    /** Medidas, giro, frente y apoyo de cada objeto con la arquitectura actual. */
    fun placed(arch: ArchModel?, minObs: Int = 2): List<PlacedObject> = synchronized(this) {
        val out = ArrayList<PlacedObject>()
        val fr = arch?.frame ?: YawFrame(0f)
        for (t in tracks) {
            val pts = t.pts.values.toList()
            val cls = decideClass(t, pts)
            val score = t.votes.values.sum() / t.observations
            // un objeto visto una sola vez entra sólo si la detección fue muy segura
            if (pts.size < 15 || (t.observations < minObs && score < 0.6f)) continue
            // a marco de la habitación (paredes alineadas con X/Z)
            val R = pts.map { fr.toRoom(V3(it[0], it[1], it[2])) }
            val ys = R.map { it.y }.sorted()
            val yLo = ys[(ys.size * 0.03).toInt()]; val yHi = ys[min(ys.size - 1, (ys.size * 0.97).toInt())]
            // huella de área mínima (búsqueda de ángulo), ajustada a las paredes si está a menos de 12°
            var bestA = 0f; var bestArea = Float.MAX_VALUE
            var ang = 0f
            while (ang < 90f) {
                val a = ang * PI.toFloat() / 180f; val c = cos(a); val s = sin(a)
                val xs = R.map { c * it.x + s * it.z }.sorted(); val zs = R.map { -s * it.x + c * it.z }.sorted()
                val w = xs[(xs.size * 0.97).toInt().coerceAtMost(xs.size - 1)] - xs[(xs.size * 0.03).toInt()]
                val d = zs[(zs.size * 0.97).toInt().coerceAtMost(zs.size - 1)] - zs[(zs.size * 0.03).toInt()]
                if (w * d < bestArea) { bestArea = w * d; bestA = a }
                ang += 3f
            }
            val notes = ArrayList<String>()
            if (bestA < 12f * PI.toFloat() / 180f || bestA > 78f * PI.toFloat() / 180f) { bestA = 0f; notes += "alineado con las paredes" }
            val c = cos(bestA); val s = sin(bestA)
            val xs = R.map { c * it.x + s * it.z }.sorted(); val zs = R.map { -s * it.x + c * it.z }.sorted()
            val qx0 = xs[(xs.size * 0.03).toInt()]; val qx1 = xs[min(xs.size - 1, (xs.size * 0.97).toInt())]
            val qz0 = zs[(zs.size * 0.03).toInt()]; val qz1 = zs[min(zs.size - 1, (zs.size * 0.97).toInt())]
            var w = qx1 - qx0; var d = qz1 - qz0
            var lx = c; var lz = s   // eje largo en la habitación
            val mx = (qx0 + qx1) / 2; val mz = (qz0 + qz1) / 2
            var cx = c * mx - s * mz; var cz = s * mx + c * mz
            if (d > w) { val tmp = w; w = d; d = tmp; lx = -s; lz = c }
            var h = max(0.02f, yHi - yLo)
            // frente (+Z del modelo); sin frente, el lado largo queda sobre el X del modelo
            val n1x = -lz; val n1z = lx
            var fx = n1x; var fz = n1z
            if (cls in FRONT) {
                val wall = arch?.walls?.minByOrNull { distToWall(cx, cz, it) }
                if (wall != null && distToWall(cx, cz, wall) < max(0.9f, d)) {
                    if (fx * wall.nx + fz * wall.nz < 0) { fx = -fx; fz = -fz }
                    notes += "frente opuesto a ${wall.id}"
                } else if (arch != null) {
                    val ctr = arch.polygon.fold(0f to 0f) { a, p -> (a.first + p.first / arch.polygon.size) to (a.second + p.second / arch.polygon.size) }
                    if (fx * (ctr.first - cx) + fz * (ctr.second - cz) < 0) { fx = -fx; fz = -fz }
                    notes += "frente hacia el centro (inferido)"
                }
            }
            val fw = fr.toWorld(V3(fx, 0f, fz))
            val yawWorld = atan2(fw.x, fw.z)
            // medidas razonables
            val rng = SIZE[cls]
            if (rng != null) {
                val w2 = w.coerceIn(rng[0], rng[1]); val h2 = h.coerceIn(rng[2], rng[3]); val d2 = d.coerceIn(rng[4], rng[5])
                if (abs(w2 - w) > 0.05f || abs(h2 - h) > 0.05f || abs(d2 - d) > 0.05f) notes += "medidas ajustadas al rango típico"
                w = w2; h = h2; d = d2
            }
            var bottom = yLo
            val floorY = arch?.floorY
            if (cls in FLOOR && floorY != null && yLo - floorY < 0.35f) {
                if (cls != "tv") h += yLo - floorY
                bottom = floorY; notes += "apoyado en el piso"
                if (rng != null) h = h.coerceIn(rng[2], rng[3])
            }
            // no atravesar paredes
            if (arch != null && !arch.contains(cx, cz)) {
                val ctr = arch.polygon.fold(0f to 0f) { a, p -> (a.first + p.first / arch.polygon.size) to (a.second + p.second / arch.polygon.size) }
                var k = 0
                while (!arch.contains(cx, cz) && k < 12) { cx += (ctr.first - cx) * 0.1f; cz += (ctr.second - cz) * 0.1f; k++ }
                notes += "corrido para no atravesar la pared"
            }
            val col = FloatArray(3); for (p in pts) for (k in 0..2) col[k] += p[3 + k] / pts.size
            val pos = fr.toWorld(V3(cx, bottom, cz))
            out += PlacedObject(t.id, cls, Furniture.NAMES[cls] ?: cls, t.votes.values.sum() / t.observations, t.observations,
                pos, w, h, d, yawWorld, true, notes, col)
        }
        out
    }

    private fun decideClass(t: Track, pts: List<FloatArray>): String {
        var cls = t.cls()
        if (cls == "chair" || cls == "bed") {
            val h = pts.maxOf { it[1] } - pts.minOf { it[1] }
            val ext = max(pts.maxOf { it[0] } - pts.minOf { it[0] }, pts.maxOf { it[2] } - pts.minOf { it[2] })
            if (cls == "chair" && ext > 1.3f && t.votes.containsKey("couch")) cls = "couch"
            if (cls == "bed" && h > 0.75f && t.votes.containsKey("couch")) cls = "couch"
        }
        return cls
    }

    private fun distToWall(x: Float, z: Float, w: Wall): Float {
        val u = if (w.axis == 'x') z else x; val p = if (w.axis == 'x') x else z
        val du = if (u < w.u0) w.u0 - u else if (u > w.u1) u - w.u1 else 0f
        return sqrt(du * du + (p - w.pos) * (p - w.pos))
    }

    companion object {
        val FAMILY = mapOf(
            "couch" to "asiento", "chair" to "asiento", "bench" to "asiento", "bed" to "cama_asiento",
            "dining table" to "mesa", "desk" to "mesa", "coffee table" to "mesa", "tv" to "pantalla", "laptop" to "pantalla",
            "potted plant" to "planta", "vase" to "recipiente", "bowl" to "recipiente", "cup" to "recipiente",
            "refrigerator" to "electro", "oven" to "electro", "microwave" to "electro",
            "cabinet" to "guardado", "wardrobe" to "guardado", "nightstand" to "guardado", "lamp" to "lampara",
        )
        /** ancho (min, max), alto (min, max), profundidad (min, max) en metros */
        val SIZE = mapOf(
            "couch" to floatArrayOf(1.2f, 3.4f, 0.6f, 1.1f, 0.7f, 1.2f), "chair" to floatArrayOf(0.38f, 0.9f, 0.7f, 1.2f, 0.38f, 0.95f),
            "bench" to floatArrayOf(0.8f, 2.2f, 0.35f, 0.9f, 0.3f, 0.6f), "bed" to floatArrayOf(1.4f, 2.3f, 0.35f, 1.2f, 0.8f, 2.2f),
            "dining table" to floatArrayOf(0.6f, 2.6f, 0.35f, 0.85f, 0.5f, 1.4f), "desk" to floatArrayOf(0.8f, 2.0f, 0.65f, 0.85f, 0.45f, 0.9f),
            "tv" to floatArrayOf(0.5f, 2.2f, 0.3f, 1.3f, 0.03f, 0.4f), "potted plant" to floatArrayOf(0.15f, 1.2f, 0.2f, 2.2f, 0.15f, 1.2f),
            "refrigerator" to floatArrayOf(0.5f, 1.0f, 1.2f, 2.1f, 0.55f, 0.85f), "lamp" to floatArrayOf(0.2f, 0.6f, 0.3f, 2.0f, 0.2f, 0.6f),
            "cabinet" to floatArrayOf(0.4f, 2.6f, 0.4f, 2.4f, 0.3f, 0.7f), "wardrobe" to floatArrayOf(0.6f, 3.0f, 1.6f, 2.6f, 0.45f, 0.75f),
        )
        val FLOOR = setOf("couch", "chair", "bench", "bed", "dining table", "desk", "potted plant", "refrigerator", "oven",
            "toilet", "cabinet", "wardrobe", "lamp", "sink")
        val FRONT = setOf("couch", "chair", "bench", "bed", "tv", "cabinet", "wardrobe", "desk", "refrigerator", "oven")
    }
}
