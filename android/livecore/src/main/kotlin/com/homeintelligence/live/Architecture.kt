package com.homeintelligence.live

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Muestras de superficie (posición + normal) en el marco del mundo. */
class Samples(val p: FloatArray, val n: FloatArray) {
    val size get() = p.size / 3
}

enum class Status(val label: String) { MEASURED("medida"), ESTIMATED("estimada") }

data class Wall(
    val id: String, val axis: Char, val pos: Float, val u0: Float, val u1: Float,
    /** normal hacia el interior de la habitación, en el marco de la habitación */
    val nx: Float, val nz: Float, val status: Status, val coverage: Float,
) { val length get() = u1 - u0 }

data class Opening(
    val id: String, val wallId: String, val kind: String, val u0: Float, val u1: Float, val y0: Float, val y1: Float,
    val confidence: String,
) { val width get() = u1 - u0; val height get() = y1 - y0 }

/** Arquitectura en el marco de la habitación (girado [yaw] respecto del mundo, Y arriba, piso en floorY). */
data class ArchModel(
    val yaw: Float, val floorY: Float, val floorStatus: Status, val ceilingY: Float?, val ceilingStatus: Status?,
    /** planta: vértices (x, z) en el marco de la habitación, sentido antihorario */
    val polygon: List<Pair<Float, Float>>, val walls: List<Wall>, val openings: List<Opening>,
    val notes: List<String>,
) {
    val frame get() = YawFrame(yaw)
    val height get() = ceilingY?.let { it - floorY }
    fun area(): Float {
        var a = 0f
        for (i in polygon.indices) { val (x0, z0) = polygon[i]; val (x1, z1) = polygon[(i + 1) % polygon.size]; a += x0 * z1 - x1 * z0 }
        return abs(a) / 2f
    }
    fun contains(x: Float, z: Float): Boolean {
        var c = false
        for (i in polygon.indices) {
            val (xi, zi) = polygon[i]; val (xj, zj) = polygon[(i + polygon.size - 1) % polygon.size]
            if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) c = !c
        }
        return c
    }
}

/** Rayos cámara -> superficie que se guardan para saber qué espacio está libre y dónde hay aberturas. */
class RayStore(private val capacity: Int = 80_000) {
    private val c = FloatArray(capacity * 3); private val e = FloatArray(capacity * 3)
    private var head = 0; var count = 0; private set

    @Synchronized fun add(cam: V3, end: V3) {
        val i = head * 3
        c[i] = cam.x; c[i + 1] = cam.y; c[i + 2] = cam.z; e[i] = end.x; e[i + 1] = end.y; e[i + 2] = end.z
        head = (head + 1) % capacity; if (count < capacity) count++
    }

    /** Agrega una muestra de rayos de un cuadro (cada [step] píxeles). */
    fun addFrame(f: DepthFrame, step: Int = 8) {
        val o = f.pose.position
        var v = step / 2
        while (v < f.height) { var u = step / 2; while (u < f.width) { f.worldPoint(u, v)?.let { add(o, it) }; u += step }; v += step }
    }

    @Synchronized fun snapshot(): Pair<FloatArray, FloatArray> = c.copyOf(count * 3) to e.copyOf(count * 3)
}

/**
 * Reconstrucción arquitectónica (versión en vivo del motor 0.2): piso y techo por picos de altura, dirección
 * de las paredes por las normales (mundo de Manhattan), paredes candidatas por picos de posición, planta por
 * celdas recorridas desde las cámaras usando el espacio libre observado, y aberturas por rayos que cruzan una
 * pared. Lo que no se vio queda como "estimada".
 */
object Architecture {
    const val BEYOND_M = 0.45f

    /**
     * Dirección de las paredes (mundo de Manhattan): moda del ángulo de las normales horizontales módulo 90°.
     * La moda aguanta el ruido de la profundidad del teléfono mucho mejor que el promedio.
     */
    fun estimateYaw(s: Samples): Float? {
        val nb = 90
        val h = FloatArray(nb); var n = 0
        val ang = ArrayList<Float>(); val wts = ArrayList<Float>()
        for (i in 0 until s.size) {
            val nx = s.n[i * 3]; val ny = s.n[i * 3 + 1]; val nz = s.n[i * 3 + 2]
            if (abs(ny) > 0.35f) continue
            val w = nx * nx + nz * nz
            var a = atan2(nz, nx) % (PI.toFloat() / 2); if (a < 0) a += PI.toFloat() / 2
            val bi = ((a / (PI.toFloat() / 2)) * nb).toInt().coerceIn(0, nb - 1)
            h[bi] += w; n++; ang += a; wts += w
        }
        if (n < 150) return null
        val sm = FloatArray(nb) { i -> var t = 0f; for (d in -3..3) t += h[((i + d) % nb + nb) % nb]; t }
        val mean = sm.average().toFloat()
        val bi = sm.indices.maxBy { sm[it] }
        if (sm[bi] < 1.6f * mean) return null
        // refinado: media circular (4θ) de las normales cerca de la moda
        val mode = (bi + 0.5f) / nb * (PI.toFloat() / 2)
        var sx = 0.0; var sy = 0.0
        for (k in ang.indices) {
            var d = ang[k] - mode
            if (d > PI / 4) d -= (PI / 2).toFloat(); if (d < -PI / 4) d += (PI / 2).toFloat()
            if (abs(d) > 6f * PI.toFloat() / 180f) continue
            val a4 = 4.0 * ang[k]; sx += cos(a4) * wts[k]; sy += sin(a4) * wts[k]
        }
        return (atan2(sy, sx) / 4.0).toFloat()
    }

    /** Picos de un histograma 1D (posición, apoyo). */
    fun peaks(v: FloatArray, lo: Float, hi: Float, bin: Float, minCount: Float): List<Pair<Float, Float>> {
        if (v.isEmpty() || hi <= lo) return emptyList()
        val nb = max(3, ceil((hi - lo) / bin).toInt())
        val h0 = FloatArray(nb)
        for (x in v) { val i = ((x - lo) / bin).toInt(); if (i in 0 until nb) h0[i] += 1f }
        val h = FloatArray(nb) { i -> (h0[max(0, i - 1)] + h0[i] + h0[min(nb - 1, i + 1)]) / 3f }
        val out = ArrayList<Pair<Float, Float>>()
        for (i in 0 until nb) {
            if (h[i] < minCount) continue
            var isMax = true
            for (j in max(0, i - 3)..min(nb - 1, i + 3)) if (h[j] > h[i]) isMax = false
            if (isMax && (out.isEmpty() || (lo + (i + 0.5f) * bin) - out.last().first >= 2.5f * bin)) out.add(lo + (i + 0.5f) * bin to h[i])
        }
        return out
    }

    class Cand(val axis: Char, val sign: Int, val pos: Float, val support: Int)

    fun build(
        world: Samples, cams: List<V3>, rays: Pair<FloatArray, FloatArray>, declared: DeclaredDims?,
        prevYaw: Float? = null, finalPass: Boolean = false,
    ): ArchModel? {
        if (world.size < 300 || cams.isEmpty()) return null
        val est = estimateYaw(world)
        // giro estable: cambios chicos se suavizan, así las paredes no "bailan" entre una actualización y otra
        val yaw = when {
            est == null -> prevYaw ?: return null
            prevYaw == null -> est
            else -> {
                var d = est - prevYaw
                val q = (PI / 2).toFloat()
                while (d > q / 2) d -= q; while (d < -q / 2) d += q
                if (abs(d) < 5f * PI.toFloat() / 180f) prevYaw + 0.3f * d else est
            }
        }
        val fr = YawFrame(yaw)
        // a marco de la habitación
        val n = world.size
        val P = FloatArray(n * 3); val N = FloatArray(n * 3)
        for (i in 0 until n) {
            val p = fr.toRoom(V3(world.p[i * 3], world.p[i * 3 + 1], world.p[i * 3 + 2]))
            val q = fr.toRoom(V3(world.n[i * 3], world.n[i * 3 + 1], world.n[i * 3 + 2]))
            P[i * 3] = p.x; P[i * 3 + 1] = p.y; P[i * 3 + 2] = p.z; N[i * 3] = q.x; N[i * 3 + 1] = q.y; N[i * 3 + 2] = q.z
        }
        val camR = cams.map { fr.toRoom(it) }
        val notes = ArrayList<String>()
        // ---- piso y techo
        val ys = FloatArray(n) { P[it * 3 + 1] }
        val lo = ys.minOrNull()!! - 0.2f; val hi = ys.maxOrNull()!! + 0.2f
        val cminY = camR.minOf { it.y }; val cmaxY = camR.maxOf { it.y }
        val upY = (0 until n).filter { N[it * 3 + 1] > 0.9f }.map { P[it * 3 + 1] }.toFloatArray()
        val dnY = (0 until n).filter { N[it * 3 + 1] < -0.8f }.map { P[it * 3 + 1] }.toFloatArray()
        val fpk = peaks(upY, lo, hi, 0.02f, max(40f, 0.02f * upY.size)).filter { it.first < cminY - 0.3f }
        var floorY: Float; val floorStatus: Status
        if (fpk.isNotEmpty()) {
            var best = fpk.maxBy { it.second }
            val lower = fpk.filter { it.first >= best.first - 0.06f && it.first < best.first - 0.005f && it.second > 0.3f * best.second }
            if (lower.isNotEmpty()) best = lower.minBy { it.first }
            floorY = best.first; floorStatus = Status.MEASURED
        } else return null  // sin piso todavía no se arma la habitación
        val cpk = peaks(dnY, lo, hi, 0.02f, max(20f, 0.01f * max(1, dnY.size))).filter { it.first > cmaxY + 0.1f && it.first > floorY + 1.9f }
        var ceilY: Float? = null; var ceilStatus: Status? = null
        if (cpk.isNotEmpty()) { ceilY = cpk.maxBy { it.second }.first; ceilStatus = Status.MEASURED }
        else if (finalPass && declared?.height != null) {
            ceilY = floorY + declared.height; ceilStatus = Status.ESTIMATED
            notes += "techo no observado: se usa la altura cargada (${"%.2f".format(declared.height)} m)"
        }
        val H = (ceilY ?: (floorY + (declared?.height ?: 2.5f))) - floorY
        // ---- paredes candidatas
        val cands = ArrayList<Cand>()
        for (axis in charArrayOf('x', 'z')) {
            val ax = if (axis == 'x') 0 else 2; val other = 2 - ax
            for (sign in intArrayOf(1, -1)) {
                val sel = (0 until n).filter {
                    N[it * 3 + ax] * sign > 0.85f && P[it * 3 + 1] > floorY + 0.05f && P[it * 3 + 1] < floorY + H - 0.05f
                }
                if (sel.size < 40) continue
                val v = FloatArray(sel.size) { P[sel[it] * 3 + ax] }
                for ((pos, _) in peaks(v, v.min() - 0.05f, v.max() + 0.05f, 0.02f, max(25f, 0.01f * sel.size))) {
                    val near = sel.filter { abs(P[it * 3 + ax] - pos) < 0.06f }
                    if (near.size < 25) continue
                    val yv = near.map { P[it * 3 + 1] - floorY }.sorted()
                    val y0 = yv[(yv.size * 0.03).toInt()]; val y1 = yv[min(yv.size - 1, (yv.size * 0.97).toInt())]
                    if (y1 - y0 < 0.55f * H && y1 < H - 0.35f) continue  // frente de un mueble
                    val med = near.map { P[it * 3 + ax] }.sorted()[near.size / 2]
                    cands += Cand(axis, sign, med, near.size)
                }
            }
        }
        val poly = layout(P, N, camR, rays, fr, floorY, H, cands, declared, finalPass, notes) ?: return null
        val walls = wallsFromPolygon(poly.first, P, N, floorY, H, poly.second)
        val openings = findOpenings(walls, P, N, rays, fr, floorY, H)
        return ArchModel(yaw, floorY, floorStatus, ceilY, ceilStatus, poly.first, walls, openings, notes)
    }

    private fun mergeLines(v: List<Pair<Float, Int>>, tol: Float): MutableList<Float> {
        val s = v.sortedBy { it.first }
        val out = ArrayList<Pair<Double, Double>>()
        for ((p, w) in s) {
            if (out.isNotEmpty() && p - out.last().first / out.last().second < tol)
                out[out.size - 1] = (out.last().first + p * w) to (out.last().second + w)
            else out += (p.toDouble() * w) to w.toDouble()
        }
        return out.map { (it.first / it.second).toFloat() }.toMutableList()
    }

    /** Devuelve la planta y las líneas que quedaron estimadas (eje -> posiciones). */
    private fun layout(
        P: FloatArray, N: FloatArray, cams: List<V3>, rays: Pair<FloatArray, FloatArray>, fr: YawFrame,
        floorY: Float, H: Float, cands: List<Cand>, declared: DeclaredDims?, finalPass: Boolean, notes: MutableList<String>,
    ): Pair<List<Pair<Float, Float>>, Map<Char, List<Float>>>? {
        val n = P.size / 3
        val xs = mergeLines(cands.filter { it.axis == 'x' }.map { it.pos to it.support }, 0.10f)
        val zs = mergeLines(cands.filter { it.axis == 'z' }.map { it.pos to it.support }, 0.10f)
        val est = hashMapOf('x' to ArrayList<Float>(), 'z' to ArrayList<Float>())
        for ((axis, arr) in listOf('x' to xs, 'z' to zs)) {
            val ax = if (axis == 'x') 0 else 2
            val v = FloatArray(n) { P[it * 3 + ax] }.sorted()
            val lo = v[(n * 0.005).toInt()]; val hi = v[min(n - 1, (n * 0.995).toInt())]
            if (arr.isEmpty() || arr.first() > lo + 0.15f) { arr.add(0, lo); est[axis]!!.add(lo) }
            if (arr.last() < hi - 0.15f) { arr.add(hi); est[axis]!!.add(hi) }
        }
        val force = HashMap<Char, Pair<Float, Float>>()
        // medidas cargadas: una pared que no se vio se ubica con el ancho/largo (sólo al finalizar)
        if (finalPass && declared?.width != null && declared.length != null) {
            val extX = xs.last() - xs.first(); val extZ = zs.last() - zs.first()
            val opts = listOf(declared.width to declared.length, declared.length to declared.width)
            fun cost(a: Pair<Float, Float>) = abs(kotlin.math.ln(a.first / max(1e-3f, extX))) + abs(kotlin.math.ln(a.second / max(1e-3f, extZ))) +
                (if (a.first < extX - 0.25f) 5f else 0f) + (if (a.second < extZ - 0.25f) 5f else 0f)
            val (dx, dz) = opts.minBy { cost(it) }
            for ((axis, d) in listOf('x' to dx, 'z' to dz)) {
                val arr = if (axis == 'x') xs else zs
                val e = est[axis]!!
                val loOk = e.none { abs(it - arr.first()) < 0.02f }; val hiOk = e.none { abs(it - arr.last()) < 0.02f }
                val ext = arr.last() - arr.first()
                if (loOk && !hiOk && d >= ext - 0.25f && abs(d - ext) > 0.03f) {
                    val old = arr.last(); arr.removeAt(arr.size - 1); e.remove(old); val nv = arr.first() + d; arr.add(nv); e.add(nv)
                    force[axis] = min(old, nv) to max(old, nv)
                    notes += "pared en $axis = ${"%.2f".format(nv)}: no se vio; ubicada con la medida cargada (${"%.2f".format(d)} m)"
                } else if (hiOk && !loOk && d >= ext - 0.25f && abs(d - ext) > 0.03f) {
                    val old = arr.first(); arr.removeAt(0); e.remove(old); val nv = arr.last() - d; arr.add(0, nv); e.add(nv)
                    force[axis] = min(old, nv) to max(old, nv)
                    notes += "pared en $axis = ${"%.2f".format(nv)}: no se vio; ubicada con la medida cargada (${"%.2f".format(d)} m)"
                }
            }
            xs.sort(); zs.sort()
        }
        if (xs.size < 2 || zs.size < 2) return null
        val res = 0.05f
        val x0 = xs.first() - 0.3f; val z0 = zs.first() - 0.3f
        val nx = ((xs.last() + 0.3f - x0) / res).toInt() + 1; val nz = ((zs.last() + 0.3f - z0) / res).toInt() + 1
        if (nx * nz > 4_000_000) return null
        val ev = BooleanArray(nx * nz)
        // piso visto
        for (i in 0 until n) if (N[i * 3 + 1] > 0.8f && abs(P[i * 3 + 1] - floorY) < 0.06f) {
            val ix = ((P[i * 3] - x0) / res).toInt(); val iz = ((P[i * 3 + 2] - z0) / res).toInt()
            if (ix in 0 until nx && iz in 0 until nz) ev[iz * nx + ix] = true
        }
        // espacio libre: rayos de cámara, hasta 15 cm antes de la superficie
        val free = IntArray(nx * nz)
        val (rc, re) = rays
        for (r in 0 until rc.size / 3) {
            val c = fr.toRoom(V3(rc[r * 3], rc[r * 3 + 1], rc[r * 3 + 2])); val e = fr.toRoom(V3(re[r * 3], re[r * 3 + 1], re[r * 3 + 2]))
            if (e.y < floorY + 0.05f || e.y > floorY + H - 0.05f) continue
            val dx = e.x - c.x; val dz = e.z - c.z; val L = sqrt(dx * dx + dz * dz)
            if (L < 0.2f) continue
            val stop = max(0f, 1f - 0.15f / L); val m = max(1, (L / res).toInt())
            var last = -1
            for (k in 0..m) {
                val t = k.toFloat() / m * stop
                val ix = ((c.x + dx * t - x0) / res).toInt(); val iz = ((c.z + dz * t - z0) / res).toInt()
                if (ix !in 0 until nx || iz !in 0 until nz) continue
                val id = iz * nx + ix
                if (id != last) { free[id]++; last = id }
            }
        }
        for (i in free.indices) if (free[i] > 2) ev[i] = true
        // muestras de pared para medir cuánto de un borde está cubierto
        val vert = (0 until n).filter { abs(N[it * 3 + 1]) < 0.3f && P[it * 3 + 1] > floorY + 0.1f && P[it * 3 + 1] < floorY + H - 0.1f }
        val vx = FloatArray(vert.size) { P[vert[it] * 3] }; val vy = FloatArray(vert.size) { P[vert[it] * 3 + 1] }; val vz = FloatArray(vert.size) { P[vert[it] * 3 + 2] }
        fun edgeWall(axis: Char, pos: Float, a: Float, b: Float): Float {
            val nu = max(1, ((b - a) / 0.1f).toInt()); val nh = max(1, (H / 0.1f).toInt())
            val g = BooleanArray(nu * nh); var any = false
            for (i in vx.indices) {
                val p = if (axis == 'x') vx[i] else vz[i]; val u = if (axis == 'x') vz[i] else vx[i]
                if (abs(p - pos) >= 0.08f || u < a || u > b) continue
                val iu = ((u - a) / 0.1f).toInt().coerceIn(0, nu - 1); val iy = ((vy[i] - floorY) / 0.1f).toInt().coerceIn(0, nh - 1)
                g[iy * nu + iu] = true; any = true
            }
            return if (!any) 0f else g.count { it }.toFloat() / g.size
        }
        val ni = xs.size - 1; val nj = zs.size - 1
        fun forced(i: Int, j: Int): Boolean = force.any { (axis, band) ->
            val l = if (axis == 'x') xs[i] else zs[j]; val h = if (axis == 'x') xs[i + 1] else zs[j + 1]
            l >= band.first - 1e-4f && h <= band.second + 1e-4f
        }
        val cellEv = Array(ni) { i -> FloatArray(nj) { j ->
            if (forced(i, j)) 1f else {
                val a0 = ((xs[i] - x0) / res).toInt(); val a1 = ((xs[i + 1] - x0) / res).toInt()
                val c0 = ((zs[j] - z0) / res).toInt(); val c1 = ((zs[j + 1] - z0) / res).toInt()
                var cnt = 0; var tot = 0
                for (iz in c0 until c1) for (ix in a0 until a1) { tot++; if (ev[iz * nx + ix]) cnt++ }
                if (tot == 0) 0f else cnt.toFloat() / tot
            }
        } }
        // techo visto por celda (por una ventana no se ve el techo de la habitación)
        val ceilPts = (0 until n).filter { N[it * 3 + 1] < -0.85f && abs(P[it * 3 + 1] - (floorY + H)) < 0.08f }
        val cc = Array(ni) { i -> FloatArray(nj) { j ->
            val nu = max(1, ((xs[i + 1] - xs[i]) / 0.1f).toInt()); val nv = max(1, ((zs[j + 1] - zs[j]) / 0.1f).toInt())
            val g = BooleanArray(nu * nv)
            for (k in ceilPts) {
                val x = P[k * 3]; val z = P[k * 3 + 2]
                if (x < xs[i] || x >= xs[i + 1] || z < zs[j] || z >= zs[j + 1]) continue
                g[((z - zs[j]) / 0.1f).toInt().coerceIn(0, nv - 1) * nu + ((x - xs[i]) / 0.1f).toInt().coerceIn(0, nu - 1)] = true
            }
            g.count { it }.toFloat() / g.size
        } }
        val inside = Array(ni) { BooleanArray(nj) }
        val seeds = HashSet<Pair<Int, Int>>()
        for (c in cams) {
            val i = xs.indexOfLast { it <= c.x }; val j = zs.indexOfLast { it <= c.z }
            if (i in 0 until ni && j in 0 until nj) seeds += i to j
        }
        if (seeds.isEmpty()) return null
        val stack = ArrayDeque(seeds.toList())
        for ((i, j) in seeds) inside[i][j] = true
        val seedC = seeds.map { cc[it.first][it.second] }.sorted()[seeds.size / 2]
        val minC = if (seedC > 0.08f) max(0.04f, 0.3f * seedC) else 0f
        while (stack.isNotEmpty()) {
            val (i, j) = stack.removeLast()
            for ((di, dj) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val a = i + di; val b = j + dj
                if (a !in 0 until ni || b !in 0 until nj || inside[a][b]) continue
                val wall = if (di != 0) edgeWall('x', xs[max(i, a)], zs[j], zs[j + 1]) else edgeWall('z', zs[max(j, b)], xs[i], xs[i + 1])
                if (wall < 0.25f && cellEv[a][b] > 0.35f && (wall < 0.08f || cc[a][b] >= minC || forced(a, b))) {
                    inside[a][b] = true; stack.addLast(a to b)
                }
            }
        }
        // franjas de menos de 45 cm pegadas al borde y sin techo visto: hueco de ventana o exterior
        var changed = true
        while (changed) {
            changed = false
            for (i in 0 until ni) for (j in 0 until nj) {
                if (!inside[i][j] || (i to j) in seeds || forced(i, j)) continue
                for ((di, dj, thick) in listOf(Triple(1, 0, xs[i + 1] - xs[i]), Triple(0, 1, zs[j + 1] - zs[j]))) {
                    if (thick >= 0.45f) continue
                    val n1 = i + di in 0 until ni && j + dj in 0 until nj && inside[i + di][j + dj]
                    val n2 = i - di in 0 until ni && j - dj in 0 until nj && inside[i - di][j - dj]
                    if (n1 != n2 && cc[i][j] < 0.5f * seedC) {
                        inside[i][j] = false; changed = true
                        notes += "se quitó una franja de ${"%.2f".format(thick)} m sin techo visto (hueco de ventana o exterior)"
                        break
                    }
                }
            }
        }
        // salientes de menos de 60 cm de ancho: no son parte de la habitación
        for (i in 0 until ni) for (j in 0 until nj) {
            if (!inside[i][j] || (i to j) in seeds) continue
            val w = xs[i + 1] - xs[i]; val d = zs[j + 1] - zs[j]
            val nbX = (i > 0 && inside[i - 1][j]) || (i < ni - 1 && inside[i + 1][j])
            val nbZ = (j > 0 && inside[i][j - 1]) || (j < nj - 1 && inside[i][j + 1])
            if ((w < 0.6f && !nbX && nbZ) || (d < 0.6f && !nbZ && nbX)) inside[i][j] = false
        }
        val poly = Rectilinear.outline(xs, zs, inside) ?: return null
        return poly to est
    }

    private fun wallsFromPolygon(poly: List<Pair<Float, Float>>, P: FloatArray, N: FloatArray, floorY: Float, H: Float,
                                 est: Map<Char, List<Float>>): List<Wall> {
        val out = ArrayList<Wall>()
        val n = P.size / 3
        for (k in poly.indices) {
            val (ax0, az0) = poly[k]; val (ax1, az1) = poly[(k + 1) % poly.size]
            val axis = if (abs(ax0 - ax1) < 1e-4f) 'x' else 'z'
            val pos = if (axis == 'x') ax0 else az0
            val u0 = if (axis == 'x') min(az0, az1) else min(ax0, ax1); val u1 = if (axis == 'x') max(az0, az1) else max(ax0, ax1)
            if (u1 - u0 < 0.05f) continue
            // polígono antihorario en (x, z): el interior queda a la izquierda del avance
            val dx = ax1 - ax0; val dz = az1 - az0; val L = sqrt(dx * dx + dz * dz)
            val inx = -dz / L; val inz = dx / L
            val ax = if (axis == 'x') 0 else 2; val other = 2 - ax
            val nu = max(1, ((u1 - u0) / 0.05f).toInt()); val nh = max(1, (H / 0.05f).toInt())
            val g = BooleanArray(nu * nh); var cnt = 0
            for (i in 0 until n) {
                if (abs(P[i * 3 + ax] - pos) > 0.08f || abs(N[i * 3 + ax]) < 0.7f) continue
                val u = P[i * 3 + other]; if (u < u0 || u > u1) continue
                val y = P[i * 3 + 1] - floorY; if (y < 0f || y > H) continue
                g[((y / 0.05f).toInt().coerceIn(0, nh - 1)) * nu + ((u - u0) / 0.05f).toInt().coerceIn(0, nu - 1)] = true; cnt++
            }
            val cov = g.count { it }.toFloat() / g.size
            val onEst = est[axis]?.any { abs(it - pos) < 0.02f } == true
            val st = if (cov >= 0.12f && cnt >= 40 && !onEst) Status.MEASURED else Status.ESTIMATED
            out += Wall("pared_%02d".format(out.size + 1), axis, pos, u0, u1, inx, inz, st, cov)
        }
        return out
    }

    private fun findOpenings(walls: List<Wall>, P: FloatArray, N: FloatArray, rays: Pair<FloatArray, FloatArray>, fr: YawFrame,
                             floorY: Float, H: Float): List<Opening> {
        val out = ArrayList<Opening>()
        val (rc, re) = rays
        val n = P.size / 3
        val res = 0.1f
        for (w in walls) {
            if (w.status != Status.MEASURED || w.length < 0.6f) continue
            val ax = if (w.axis == 'x') 0 else 2; val other = 2 - ax
            val inward = if (w.axis == 'x') w.nx else w.nz
            val nu = ((w.length) / res).toInt().coerceAtLeast(1); val nh = (H / res).toInt().coerceAtLeast(1)
            val cross = IntArray(nu * nh); val beyond = IntArray(nu * nh); val solid = BooleanArray(nu * nh)
            for (i in 0 until n) {
                if (abs(P[i * 3 + ax] - w.pos) > 0.08f) continue
                val u = P[i * 3 + other]; if (u < w.u0 || u > w.u1) continue
                val y = P[i * 3 + 1] - floorY; if (y < 0 || y > H) continue
                solid[((y / res).toInt().coerceIn(0, nh - 1)) * nu + ((u - w.u0) / res).toInt().coerceIn(0, nu - 1)] = true
            }
            for (r in 0 until rc.size / 3) {
                val c = fr.toRoom(V3(rc[r * 3], rc[r * 3 + 1], rc[r * 3 + 2])); val e = fr.toRoom(V3(re[r * 3], re[r * 3 + 1], re[r * 3 + 2]))
                val ca = if (ax == 0) c.x else c.z; val ea = if (ax == 0) e.x else e.z
                val din = (ca - w.pos) * inward; val dout = (ea - w.pos) * inward
                if (din <= 0.05f || dout >= 0f) continue
                val t = (w.pos - ca) / (ea - ca)
                val q = c + (e - c) * t
                val u = if (ax == 0) q.z else q.x; val y = q.y - floorY
                if (u < w.u0 || u > w.u1 || y < 0 || y > H) continue
                val id = ((y / res).toInt().coerceIn(0, nh - 1)) * nu + ((u - w.u0) / res).toInt().coerceIn(0, nu - 1)
                cross[id]++
                if (-dout >= BEYOND_M) beyond[id]++
            }
            val hole = BooleanArray(nu * nh) { cross[it] >= 3 && beyond[it] >= 0.6f * cross[it] && !solid[it] }
            // componentes conexas
            val seen = BooleanArray(nu * nh)
            for (s in hole.indices) {
                if (!hole[s] || seen[s]) continue
                val q = ArrayDeque<Int>(); q.add(s); seen[s] = true
                var iu0 = nu; var iu1 = 0; var iy0 = nh; var iy1 = 0; var cnt = 0
                while (q.isNotEmpty()) {
                    val c = q.removeFirst(); val cu = c % nu; val cy = c / nu; cnt++
                    iu0 = min(iu0, cu); iu1 = max(iu1, cu); iy0 = min(iy0, cy); iy1 = max(iy1, cy)
                    for ((du, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                        val a = cu + du; val b = cy + dy
                        if (a in 0 until nu && b in 0 until nh) { val id = b * nu + a; if (hole[id] && !seen[id]) { seen[id] = true; q.add(id) } }
                    }
                }
                val wdt = (iu1 - iu0 + 1) * res; val hgt = (iy1 - iy0 + 1) * res
                val fill = cnt.toFloat() / ((iu1 - iu0 + 1) * (iy1 - iy0 + 1))
                if (wdt < 0.4f || hgt < 0.6f || fill < 0.45f) continue
                val y0 = iy0 * res; val y1 = (iy1 + 1) * res
                if (y1 > H - 0.05f && y0 > H * 0.5f) continue   // franja pegada al techo: no es abertura
                val kind = when {
                    y0 <= 0.3f && hgt in 1.7f..2.6f && wdt <= 2.2f -> "puerta"
                    y0 <= 0.3f -> "abertura"
                    else -> "ventana"
                }
                val conf = if (fill > 0.7f && cnt >= 20) "media" else "baja"
                out += Opening("abertura_%02d".format(out.size + 1), w.id, kind, w.u0 + iu0 * res, w.u0 + (iu1 + 1) * res, y0, y1, conf)
            }
        }
        return out
    }
}

/** Medidas cargadas por el usuario (opcionales). */
data class DeclaredDims(val width: Float?, val length: Float?, val height: Float?)

/** Contorno de un conjunto de celdas de una grilla rectilínea (la componente que contiene más celdas). */
object Rectilinear {
    fun outline(xs: List<Float>, zs: List<Float>, inside: Array<BooleanArray>): List<Pair<Float, Float>>? {
        val ni = xs.size - 1; val nj = zs.size - 1
        // componente conexa más grande
        val lab = Array(ni) { IntArray(nj) { -1 } }
        var best = -1; var bestN = 0; var nl = 0
        for (i in 0 until ni) for (j in 0 until nj) {
            if (!inside[i][j] || lab[i][j] >= 0) continue
            val q = ArrayDeque<Pair<Int, Int>>(); q.add(i to j); lab[i][j] = nl; var cnt = 0
            while (q.isNotEmpty()) {
                val (a, b) = q.removeFirst(); cnt++
                for ((da, db) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val x = a + da; val y = b + db
                    if (x in 0 until ni && y in 0 until nj && inside[x][y] && lab[x][y] < 0) { lab[x][y] = nl; q.add(x to y) }
                }
            }
            if (cnt > bestN) { bestN = cnt; best = nl }
            nl++
        }
        if (best < 0) return null
        fun cell(i: Int, j: Int) = i in 0 until ni && j in 0 until nj && lab[i][j] == best
        // aristas de borde dirigidas (interior a la izquierda, en (x, z) con orientación antihoraria)
        val next = HashMap<Pair<Int, Int>, Pair<Int, Int>>()
        for (i in 0 until ni) for (j in 0 until nj) {
            if (!cell(i, j)) continue
            if (!cell(i, j - 1)) next[i to j] = (i + 1) to j                  // abajo: +x
            if (!cell(i + 1, j)) next[(i + 1) to j] = (i + 1) to (j + 1)      // derecha: +z
            if (!cell(i, j + 1)) next[(i + 1) to (j + 1)] = i to (j + 1)      // arriba: -x
            if (!cell(i - 1, j)) next[i to (j + 1)] = i to j                  // izquierda: -z
        }
        if (next.isEmpty()) return null
        // empezar en el vértice más bajo-izquierdo
        val start = next.keys.minWith(compareBy({ it.second }, { it.first }))
        val pts = ArrayList<Pair<Int, Int>>()
        var cur = start; var guard = 0
        do { pts += cur; cur = next[cur] ?: break; guard++ } while (cur != start && guard < 100_000)
        // quitar vértices colineales
        val simp = ArrayList<Pair<Int, Int>>()
        for (k in pts.indices) {
            val a = pts[(k + pts.size - 1) % pts.size]; val b = pts[k]; val c = pts[(k + 1) % pts.size]
            val col = (a.first == b.first && b.first == c.first) || (a.second == b.second && b.second == c.second)
            if (!col) simp += b
        }
        return simp.map { xs[it.first] to zs[it.second] }
    }
}
