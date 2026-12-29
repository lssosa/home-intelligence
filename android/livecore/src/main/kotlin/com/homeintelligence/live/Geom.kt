package com.homeintelligence.live

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Vector 3D inmutable y liviano. Mundo: metros, Y hacia arriba (como ARCore y Godot). */
data class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = V3(x * s, y * s, z * s)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun len() = sqrt(x * x + y * y + z * z)
    fun norm(): V3 { val l = len(); return if (l > 1e-9f) V3(x / l, y / l, z / l) else this }
    companion object { val ZERO = V3(0f, 0f, 0f); val UP = V3(0f, 1f, 0f) }
}

/**
 * Pose rígida mundo <- cámara, matriz 4x4 en orden columna (como ARCore Pose.toMatrix y OpenGL).
 * Convención de cámara OpenGL: X derecha, Y arriba, la cámara mira hacia -Z.
 */
class Pose(val m: FloatArray) {
    init { require(m.size == 16) }
    val position get() = V3(m[12], m[13], m[14])
    /** Dirección hacia donde mira la cámara (-Z de la cámara) en el mundo. */
    val forward get() = V3(-m[8], -m[9], -m[10])

    fun transform(x: Float, y: Float, z: Float): V3 = V3(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14])

    /** Inversa (cámara <- mundo), válida para rotación + traslación. */
    fun inverse(): Pose {
        val r = FloatArray(16)
        for (i in 0..2) for (j in 0..2) r[j * 4 + i] = m[i * 4 + j]
        val t = position
        r[12] = -(r[0] * t.x + r[4] * t.y + r[8] * t.z)
        r[13] = -(r[1] * t.x + r[5] * t.y + r[9] * t.z)
        r[14] = -(r[2] * t.x + r[6] * t.y + r[10] * t.z)
        r[15] = 1f
        return Pose(r)
    }

    companion object {
        fun identity() = Pose(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f))
        /** Desde una matriz 4x4 en filas (por ejemplo una trayectoria de un dataset). */
        fun fromRowMajor(r: DoubleArray): Pose {
            val m = FloatArray(16)
            for (i in 0..3) for (j in 0..3) m[j * 4 + i] = r[i * 4 + j].toFloat()
            return Pose(m)
        }
    }
}

/** Giro alrededor del eje Y (vertical): marco de la habitación alineado con sus paredes. */
data class YawFrame(val yaw: Float) {
    private val c = cos(yaw); private val s = sin(yaw)
    /** mundo -> habitación (sólo gira en el plano horizontal). */
    fun toRoom(p: V3) = V3(c * p.x + s * p.z, p.y, -s * p.x + c * p.z)
    fun toWorld(p: V3) = V3(c * p.x - s * p.z, p.y, s * p.x + c * p.z)
    fun dirToRoom(d: V3) = toRoom(d)
}

fun clamp(v: Float, lo: Float, hi: Float) = if (v < lo) lo else if (v > hi) hi else v
fun near(a: Float, b: Float, tol: Float) = abs(a - b) <= tol
