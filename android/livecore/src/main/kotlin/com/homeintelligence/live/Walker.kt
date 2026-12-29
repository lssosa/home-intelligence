package com.homeintelligence.live

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Movimiento en primera persona con colisiones: un círculo de [radius] metros en planta que no atraviesa paredes
 * ni muebles y se desliza a lo largo de ellos.
 */
class Walker(val obstacles: List<Obstacle>, val radius: Float = 0.22f) {
    /** Intenta moverse de (x, z) a (x+dx, z+dz). Devuelve la posición final. */
    fun move(x: Float, z: Float, dx: Float, dz: Float): Pair<Float, Float> {
        val steps = max(1, (sqrt(dx * dx + dz * dz) / (radius * 0.5f)).toInt() + 1)
        var px = x; var pz = z
        repeat(steps) {
            px += dx / steps; pz += dz / steps
            repeat(3) { val (a, b) = resolve(px, pz); px = a; pz = b }
        }
        return px to pz
    }

    /** true si el círculo se mete más de [tolerance] metros en algún obstáculo (el contacto al deslizar no cuenta). */
    fun collides(x: Float, z: Float, tolerance: Float = 0.01f): Boolean = obstacles.any { o ->
        penetration(x, z, o)?.let { (a, b) -> a * a + b * b > tolerance * tolerance } ?: false
    }

    private fun resolve(x: Float, z: Float): Pair<Float, Float> {
        var px = x; var pz = z
        for (o in obstacles) {
            val p = penetration(px, pz, o) ?: continue
            px += p.first; pz += p.second
        }
        return px to pz
    }

    /** Vector para salir del obstáculo, o null si no hay contacto. */
    private fun penetration(x: Float, z: Float, o: Obstacle): Pair<Float, Float>? = when (o) {
        is Obstacle.Segment -> {
            val ex = o.bx - o.ax; val ez = o.bz - o.az; val l2 = ex * ex + ez * ez
            val t = if (l2 < 1e-9f) 0f else ((x - o.ax) * ex + (z - o.az) * ez) / l2
            val tc = min(1f, max(0f, t))
            val qx = o.ax + ex * tc; val qz = o.az + ez * tc
            val dx = x - qx; val dz = z - qz; val d = sqrt(dx * dx + dz * dz)
            if (d >= radius) null else if (d < 1e-6f) (-ez / sqrt(l2) * radius) to (ex / sqrt(l2) * radius)
            else (dx / d * (radius - d)) to (dz / d * (radius - d))
        }
        is Obstacle.Box -> {
            val c = cos(o.yaw); val s = sin(o.yaw)
            val wx = x - o.cx; val wz = z - o.cz
            val lx = c * wx - s * wz; val lz = s * wx + c * wz
            val qx = lx.coerceIn(-o.hw, o.hw); val qz = lz.coerceIn(-o.hd, o.hd)
            val dx = lx - qx; val dz = lz - qz; val d = sqrt(dx * dx + dz * dz)
            if (d >= radius) null else {
                val (ox, oz) = if (d > 1e-6f) (dx / d * (radius - d)) to (dz / d * (radius - d)) else {
                    // adentro de la caja: salir por el lado más cercano
                    val px = o.hw - abs(lx); val pz = o.hd - abs(lz)
                    if (px < pz) ((if (lx >= 0) 1f else -1f) * (px + radius)) to 0f else 0f to ((if (lz >= 0) 1f else -1f) * (pz + radius))
                }
                // de vuelta al mundo (inversa de la rotación de arriba)
                (c * ox + s * oz) to (-s * ox + c * oz)
            }
        }
    }
}

/** Punto y dirección de la primera vista en primera persona de EXPLORE. */
object ExploreStart {
    /**
     * Vista "de fotógrafo": un punto transitable con margen desde donde, mirando hacia el centro de la habitación,
     * hay más espacio abierto por delante. Devuelve (x, z, yaw) con adelante = (sin yaw, -cos yaw).
     */
    fun choose(walkable: MeshData, obstacles: List<Obstacle>, cx: Float, cz: Float): Triple<Float, Float, Float> {
        val walker = Walker(obstacles); val roomy = Walker(obstacles, 0.45f)
        var best: Triple<Float, Float, Float>? = null; var bestScore = -1f
        val step = max(1, walkable.vertexCount / 400)
        var i = 0
        while (i < walkable.vertexCount) {
            val x = walkable.positions[i * 3]; val z = walkable.positions[i * 3 + 2]
            i += step
            if (roomy.collides(x, z, 0f)) continue
            val dx = cx - x; val dz = cz - z; val l = sqrt(dx * dx + dz * dz)
            if (l < 0.8f) continue
            val fx = dx / l; val fz = dz / l
            var d = 0f
            while (d < 9f && !walker.collides(x + fx * d, z + fz * d)) d += 0.1f
            if (d > bestScore) { bestScore = d; best = Triple(x, z, kotlin.math.atan2(fx, -fz)) }
        }
        return best ?: Triple(cx, cz, 0f)
    }
}
