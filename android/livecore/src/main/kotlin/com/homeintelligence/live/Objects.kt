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
 * Asocia detecciones de distintos cuadros con el mismo objeto físico y estima medidas, giro y apoyo.
 *
 * Para cada detección se toman sólo los puntos del objeto: dentro de la caja se busca la capa de profundidad más
 * cercana con suficiente masa (así una silla no se confunde con la pared que se ve a través de ella) y se descartan
 * los puntos que están sobre el piso, el techo o una pared ya medida. Cada objeto guarda la historia de sus centros
 * y un mapa de vóxeles con cuántas veces se vio cada uno: la posición es la mediana de los centros y las medidas
 * salen de los vóxeles vistos más de una vez, así el ruido de un cuadro no agranda ni mueve el mueble.
 * Los identificadores no cambian cuando llegan observaciones nuevas.
 */
class ObjectTracker {
    class Vox(val x: Float, val y: Float, val z: Float, val r: Float, val g: Float, val b: Float) { var hits = 1 }

    class Track(val id: String) {
        val votes = HashMap<String, Float>()
        val vox = HashMap<Long, Vox>()
        val centers = ArrayList<FloatArray>()     // (x, z, peso)
        val frames = HashSet<Int>()
        var observations = 0
        var lastFrame = 0
        var full = 0                              // observaciones con el objeto entero en cuadro
        fun cls() = votes.maxByOrNull { it.value }!!.key
        fun fam() = FAMILY[cls()] ?: cls()
        fun score() = votes.values.sum() / max(1, observations)
        fun evidence() = votes.values.sum()
        fun center(): Pair<Float, Float> = wmedian(centers, 0) to wmedian(centers, 1)
        /** Semitamaño en planta (x, z) de los vóxeles confiables. */
        fun half(): Pair<Float, Float> {
            val pts = reliable()
            if (pts.size < 4) return 0.2f to 0.2f
            val xs = pts.map { it.x }.sorted(); val zs = pts.map { it.z }.sorted()
            fun q(v: List<Float>, f: Double) = v[(v.size * f).toInt().coerceIn(0, v.size - 1)]
            return max(0.1f, (q(xs, 0.95) - q(xs, 0.05)) / 2) to max(0.1f, (q(zs, 0.95) - q(zs, 0.05)) / 2)
        }
        fun reliable(): List<Vox> {
            val need = if (frames.size >= 3) 2 else 1
            val (cx, cz) = center()
            val lim = (SIZE[cls()]?.let { max(it[1], it[5]) } ?: 1.5f) * 0.75f + 0.2f
            return vox.values.filter { it.hits >= need && abs(it.x - cx) < lim && abs(it.z - cz) < lim }
        }
    }

    private val tracks = ArrayList<Track>()
    private var next = 1
    private var frameNo = 0
    private val last = HashMap<String, PlacedObject>()

    fun trackCount() = synchronized(this) { tracks.size }

    /** Agrega las detecciones de un cuadro. Las cajas vienen en coordenadas de [f].color (o de la profundidad). */
    fun add(f: DepthFrame, dets: List<Detection2D>, arch: ArchModel?) = synchronized(this) {
        frameNo++
        // de mayor a menor confianza: la mejor detección elige primero su objeto
        for (d in dets.sortedByDescending { it.score }) {
            val o = observe(f, d, arch) ?: continue
            val fam = FAMILY[d.cls] ?: d.cls
            var best: Track? = null; var bestD = Float.MAX_VALUE
            for (t in tracks) {
                if (!compatible(t.fam(), fam)) continue
                val (tx, tz) = t.center(); val (hx, hz) = t.half()
                val dist = sqrt((tx - o.cx) * (tx - o.cx) + (tz - o.cz) * (tz - o.cz))
                val inside = abs(o.cx - tx) < hx + 0.15f && abs(o.cz - tz) < hz + 0.15f
                val gate = max(0.5f, 0.6f * max(sqrt(hx * hx + hz * hz), o.halfDiag))
                if ((dist < gate || inside) && dist < bestD) { bestD = dist; best = t }
            }
            val t = best ?: Track("obj_%03d".format(next++)).also { tracks += it }
            t.votes[d.cls] = (t.votes[d.cls] ?: 0f) + d.score
            t.observations++; t.lastFrame = frameNo; t.frames += frameNo
            if (!o.partial) t.full++
            // un objeto cortado por el borde de la imagen corre su centro: pesa menos
            t.centers += floatArrayOf(o.cx, o.cz, d.score * (if (o.partial) 0.3f else 1f))
            if (t.centers.size > 40) t.centers.removeAt(0)
            for (p in o.pts) {
                val k = Tsdf.key((p[0] / 0.04f).toInt(), (p[1] / 0.04f).toInt(), (p[2] / 0.04f).toInt())
                val v = t.vox[k]
                if (v == null) t.vox[k] = Vox(p[0], p[1], p[2], p[3], p[4], p[5]) else v.hits++
            }
            if (t.vox.size > 5000) {
                val keep = t.vox.entries.sortedByDescending { it.value.hits }.take(3500)
                t.vox.clear(); keep.forEach { t.vox[it.key] = it.value }
            }
        }
        mergeTracks()
    }

    private class Obs(val cx: Float, val cz: Float, val halfDiag: Float, val partial: Boolean, val pts: List<FloatArray>)

    private fun compatible(a: String, b: String) = a == b || setOf(a, b) == setOf("asiento", "cama_asiento")

    /** Une pistas que terminaron describiendo el mismo objeto (por ejemplo un sofá visto de dos lados). */
    private fun mergeTracks() {
        var changed = true
        while (changed) {
            changed = false
            loop@ for (i in tracks.indices) for (j in i + 1 until tracks.size) {
                val a = tracks[i]; val b = tracks[j]
                if (!compatible(a.fam(), b.fam())) continue
                val (ax, az) = a.center(); val (bx, bz) = b.center()
                val (ahx, ahz) = a.half(); val (bhx, bhz) = b.half()
                val dist = sqrt((ax - bx) * (ax - bx) + (az - bz) * (az - bz))
                val inA = abs(bx - ax) < ahx && abs(bz - az) < ahz
                val inB = abs(ax - bx) < bhx && abs(az - bz) < bhz
                val size = max(sqrt(ahx * ahx + ahz * ahz), sqrt(bhx * bhx + bhz * bhz))
                if (dist > max(0.4f, 0.5f * size) && !inA && !inB) continue
                val (keep, drop) = if (a.evidence() >= b.evidence()) a to b else b to a
                drop.votes.forEach { (k, v) -> keep.votes[k] = (keep.votes[k] ?: 0f) + v }
                for ((k, v) in drop.vox) { val e = keep.vox[k]; if (e == null) keep.vox[k] = v else e.hits += v.hits }
                keep.centers += drop.centers; while (keep.centers.size > 60) keep.centers.removeAt(0)
                keep.observations += drop.observations; keep.frames += drop.frames; keep.full += drop.full
                tracks.remove(drop); last.remove(drop.id); changed = true; break@loop
            }
        }
    }

    /** Puntos 3D del objeto dentro de la caja, o null si no hay suficientes. */
    private fun observe(f: DepthFrame, d: Detection2D, arch: ArchModel?): Obs? {
        val col = f.color
        fun toDepthU(u: Float) = if (col == null) u else (u - col.cx) / col.fx * f.fx + f.cx
        fun toDepthV(v: Float) = if (col == null) v else (v - col.cy) / col.fy * f.fy + f.cy
        val u0 = toDepthU(d.x0); val u1 = toDepthU(d.x1); val v0 = toDepthV(d.y0); val v1 = toDepthV(d.y1)
        // cortado por el borde de la imagen: el centro y las medidas no son confiables
        val iw = col?.width ?: f.width; val ih = col?.height ?: f.height
        val m = 0.02f * max(iw, ih)
        val partial = d.x0 < m || d.y0 < m || d.x1 > iw - m || d.y1 > ih - m
        if ((d.x1 - d.x0) * (d.y1 - d.y0) > 0.85f * iw * ih) return null   // demasiado cerca: no se ve entero
        val cu = (u0 + u1) / 2; val cv = (v0 + v1) / 2; val hw = (u1 - u0) * 0.36f; val hh = (v1 - v0) * 0.42f
        val a0 = max(0, (cu - hw).toInt()); val a1 = min(f.width - 1, (cu + hw).toInt())
        val b0 = max(0, (cv - hh).toInt()); val b1 = min(f.height - 1, (cv + hh).toInt())
        val zs = ArrayList<Float>()
        for (v in b0..b1) for (u in a0..a1) { val z = f.depth[v * f.width + u]; if (z > 0.15f && z < 6f) zs += z }
        if (zs.size < 10) return null
        // capa más cercana con masa suficiente (histograma de 5 cm)
        val bin = 0.05f; val nb = 120
        val h = IntArray(nb); for (z in zs) h[min(nb - 1, (z / bin).toInt())]++
        val sm = FloatArray(nb) { i -> (h[max(0, i - 1)] + h[i] + h[min(nb - 1, i + 1)]) / 3f }
        val need = max(3f, 0.12f * zs.size / 3f)
        var pk = -1
        for (i in 0 until nb) if (sm[i] >= need && (i == 0 || sm[i] >= sm[i - 1]) && (i == nb - 1 || sm[i] >= sm[i + 1])) { pk = i; break }
        if (pk < 0) return null
        var lo = pk; var hi = pk
        while (lo > 0 && sm[lo - 1] > 0.15f * sm[pk]) lo--
        while (hi < nb - 1 && sm[hi + 1] > 0.15f * sm[pk]) hi++
        val zLo = lo * bin - 0.05f; val zHi = min((hi + 1) * bin + 0.05f, (pk + 0.5f) * bin + 1.6f)
        if ((pk + 0.5f) * bin > 4.5f) return null    // lejos: la profundidad del teléfono ya es muy ruidosa
        val fr = arch?.frame
        val wallGap = if ((FAMILY[d.cls] ?: d.cls) == "pantalla") 0.02f else 0.05f   // un televisor está pegado a la pared
        val out = ArrayList<FloatArray>()
        for (v in b0..b1) for (u in a0..a1) {
            val z = f.depth[v * f.width + u]
            if (z < zLo || z > zHi) continue
            val c = f.camPoint(u + 0.5f, v + 0.5f, z); val p = f.pose.transform(c.x, c.y, c.z)
            if (arch != null && fr != null) {
                val r = fr.toRoom(p)
                if (r.y < arch.floorY + 0.04f) continue
                if (arch.ceilingY != null && r.y > arch.ceilingY - 0.06f) continue
                if (arch.walls.any { w -> w.status == Status.MEASURED && abs((if (w.axis == 'x') r.x else r.z) - w.pos) < wallGap &&
                        (if (w.axis == 'x') r.z else r.x).let { it > w.u0 - 0.1f && it < w.u1 + 0.1f } }) continue
            }
            var rr = 0.6f; var gg = 0.6f; var bb = 0.6f
            if (col != null) {
                val iu = (d.x0 + (d.x1 - d.x0) * (u - u0) / max(1e-3f, u1 - u0)).toInt(); val iv = (d.y0 + (d.y1 - d.y0) * (v - v0) / max(1e-3f, v1 - v0)).toInt()
                if (iu in 0 until col.width && iv in 0 until col.height) {
                    val i = (iv * col.width + iu) * 3
                    rr = (col.rgb[i].toInt() and 0xff) / 255f; gg = (col.rgb[i + 1].toInt() and 0xff) / 255f; bb = (col.rgb[i + 2].toInt() and 0xff) / 255f
                }
            }
            out += floatArrayOf(p.x, p.y, p.z, rr, gg, bb)
        }
        if (out.size < 10) return null
        val xs = out.map { it[0] }.sorted(); val zz = out.map { it[2] }.sorted()
        fun q(v: List<Float>, f2: Double) = v[(v.size * f2).toInt().coerceIn(0, v.size - 1)]
        val hx = (q(xs, 0.9) - q(xs, 0.1)) / 2; val hz = (q(zz, 0.9) - q(zz, 0.1)) / 2
        return Obs(q(xs, 0.5), q(zz, 0.5), sqrt(hx * hx + hz * hz), partial, out)
    }

    /** Medidas, giro, frente y apoyo de cada objeto con la arquitectura actual. */
    fun placed(arch: ArchModel?, minObs: Int = 2): List<PlacedObject> = synchronized(this) {
        val out = ArrayList<PlacedObject>()
        val fr = arch?.frame ?: YawFrame(0f)
        for (t in tracks) {
            val pts = t.reliable().map { floatArrayOf(it.x, it.y, it.z, it.r, it.g, it.b) }
            val cls = decideClass(t, pts)
            // un objeto visto en un solo cuadro entra sólo si la detección fue muy segura
            if (pts.size < 15 || (t.frames.size < minObs && t.score() < 0.7f)) continue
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
            if (bestA < 20f * PI.toFloat() / 180f || bestA > 70f * PI.toFloat() / 180f) { bestA = 0f; notes += "alineado con las paredes" }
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
            var po = PlacedObject(t.id, cls, Furniture.NAMES[cls] ?: cls, t.score(), t.frames.size,
                pos, w, h, d, yawWorld, true, notes, col)
            // estabilidad en pantalla: cambios chicos no mueven el mueble
            last[t.id]?.let { prev ->
                val moved = sqrt((prev.position.x - pos.x) * (prev.position.x - pos.x) + (prev.position.z - pos.z) * (prev.position.z - pos.z))
                if (prev.cls == cls && moved < 0.08f && abs(prev.width - w) < 0.08f && abs(prev.depth - d) < 0.08f && abs(prev.height - h) < 0.08f)
                    po = prev.copy(confidence = po.confidence, observations = po.observations)
            }
            last[t.id] = po
            out += po
        }
        suppress(out, fr)
    }

    /**
     * Dos muebles grandes no ocupan el mismo lugar: si un objeto queda casi entero dentro de otro de distinta
     * clase (una silla dentro de un sofá, una cama dentro de un sofá), queda el que tiene más evidencia.
     * Se permiten los que suelen superponerse: sillas bajo una mesa y objetos chicos sobre muebles.
     */
    private fun suppress(objs: List<PlacedObject>, fr: YawFrame): List<PlacedObject> {
        val big = setOf("asiento", "cama_asiento", "guardado", "electro", "mesa")
        val ev = tracks.associate { it.id to it.evidence() }
        fun rect(o: PlacedObject): FloatArray {
            val c = fr.toRoom(o.position); val fw = fr.toRoom(V3(sin(o.yaw), 0f, cos(o.yaw)))
            val alongX = abs(fw.x) > abs(fw.z)   // frente sobre X: el ancho va sobre Z
            val hx = (if (alongX) o.depth else o.width) / 2; val hz = (if (alongX) o.width else o.depth) / 2
            return floatArrayOf(c.x - hx, c.z - hz, c.x + hx, c.z + hz)
        }
        val drop = HashSet<String>()
        for (i in objs.indices) for (j in i + 1 until objs.size) {
            val a = objs[i]; val b = objs[j]
            val fa = FAMILY[a.cls] ?: a.cls; val fb = FAMILY[b.cls] ?: b.cls
            if (setOf(fa, fb) == setOf("asiento", "mesa")) continue
            // mismo volumen: huellas superpuestas y alturas que se pisan (un objeto sobre una mesa no cuenta)
            val ya0 = a.position.y; val ya1 = a.position.y + a.height; val yb0 = b.position.y; val yb1 = b.position.y + b.height
            val iy = min(ya1, yb1) - max(ya0, yb0)
            if (iy < 0.5f * min(a.height, b.height)) continue
            val bothBig = fa in big && fb in big
            val ra = rect(a); val rb = rect(b)
            val ix = min(ra[2], rb[2]) - max(ra[0], rb[0]); val iz = min(ra[3], rb[3]) - max(ra[1], rb[1])
            if (ix <= 0 || iz <= 0) continue
            val small = min((ra[2] - ra[0]) * (ra[3] - ra[1]), (rb[2] - rb[0]) * (rb[3] - rb[1]))
            if (ix * iz < (if (bothBig) 0.5f else 0.6f) * small) continue
            drop += if ((ev[a.id] ?: 0f) >= (ev[b.id] ?: 0f)) b.id else a.id
        }
        return objs.filter { it.id !in drop }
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

/** Mediana ponderada de la componente [k] (el peso está en la posición 2). */
internal fun wmedian(v: List<FloatArray>, k: Int): Float {
    if (v.isEmpty()) return 0f
    val s = v.sortedBy { it[k] }
    val tot = s.sumOf { it[2].toDouble() }
    var acc = 0.0
    for (e in s) { acc += e[2]; if (acc >= tot / 2) return e[k] }
    return s.last()[k]
}
