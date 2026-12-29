package com.homeintelligence.live

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Arma mallas simples (cajas, cilindros, conos, esferas) con un color por parte. */
class MeshBuilder {
    private val p = ArrayList<Float>(); private val n = ArrayList<Float>(); private val c = ArrayList<Float>(); private val idx = ArrayList<Int>()
    val vertexCount get() = p.size / 3

    fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, col: FloatArray): Int {
        p += x; p += y; p += z; n += nx; n += ny; n += nz; c += col[0]; c += col[1]; c += col[2]
        return vertexCount - 1
    }
    fun tri(a: Int, b: Int, cc: Int) { idx += a; idx += b; idx += cc }

    fun quad(a: V3, b: V3, cc: V3, d: V3, col: FloatArray) {
        val nn = (b - a).cross(cc - a).norm()
        val i0 = vertex(a.x, a.y, a.z, nn.x, nn.y, nn.z, col); val i1 = vertex(b.x, b.y, b.z, nn.x, nn.y, nn.z, col)
        val i2 = vertex(cc.x, cc.y, cc.z, nn.x, nn.y, nn.z, col); val i3 = vertex(d.x, d.y, d.z, nn.x, nn.y, nn.z, col)
        tri(i0, i1, i2); tri(i0, i2, i3)
    }

    /** Caja alineada a los ejes con medidas (ex, ey, ez) y centro (cx, cy, cz). */
    fun box(ex: Float, ey: Float, ez: Float, cx: Float, cy: Float, cz: Float, col: FloatArray) {
        val x0 = cx - ex / 2; val x1 = cx + ex / 2; val y0 = cy - ey / 2; val y1 = cy + ey / 2; val z0 = cz - ez / 2; val z1 = cz + ez / 2
        quad(V3(x0, y0, z1), V3(x1, y0, z1), V3(x1, y1, z1), V3(x0, y1, z1), col) // +z
        quad(V3(x1, y0, z0), V3(x0, y0, z0), V3(x0, y1, z0), V3(x1, y1, z0), col) // -z
        quad(V3(x1, y0, z1), V3(x1, y0, z0), V3(x1, y1, z0), V3(x1, y1, z1), col) // +x
        quad(V3(x0, y0, z0), V3(x0, y0, z1), V3(x0, y1, z1), V3(x0, y1, z0), col) // -x
        quad(V3(x0, y1, z1), V3(x1, y1, z1), V3(x1, y1, z0), V3(x0, y1, z0), col) // +y
        quad(V3(x0, y0, z0), V3(x1, y0, z0), V3(x1, y0, z1), V3(x0, y0, z1), col) // -y
    }

    /** Tronco de cono vertical (r0 abajo, r1 arriba) con base en y0. r0 == r1: cilindro. */
    fun frustum(r0: Float, r1: Float, h: Float, cx: Float, y0: Float, cz: Float, col: FloatArray, seg: Int = 16) {
        val base = vertexCount
        for (k in 0..seg) {
            val a = 2 * PI.toFloat() * k / seg; val ca = cos(a); val sa = sin(a)
            vertex(cx + r0 * ca, y0, cz + r0 * sa, ca, 0f, sa, col)
            vertex(cx + r1 * ca, y0 + h, cz + r1 * sa, ca, 0f, sa, col)
        }
        for (k in 0 until seg) { val a = base + k * 2; tri(a, a + 1, a + 3); tri(a, a + 3, a + 2) }
        val top = vertex(cx, y0 + h, cz, 0f, 1f, 0f, col); val bot = vertex(cx, y0, cz, 0f, -1f, 0f, col)
        val t0 = vertexCount
        for (k in 0..seg) {
            val a = 2 * PI.toFloat() * k / seg
            vertex(cx + r1 * cos(a), y0 + h, cz + r1 * sin(a), 0f, 1f, 0f, col)
            vertex(cx + r0 * cos(a), y0, cz + r0 * sin(a), 0f, -1f, 0f, col)
        }
        for (k in 0 until seg) { val a = t0 + k * 2; tri(top, a + 2, a); tri(bot, a + 1, a + 3) }
    }

    fun sphere(r: Float, cx: Float, cy: Float, cz: Float, col: FloatArray, seg: Int = 10) {
        val base = vertexCount
        for (i in 0..seg) {
            val th = PI.toFloat() * i / seg
            for (j in 0..seg * 2) {
                val ph = PI.toFloat() * j / seg
                val nx = sin(th) * cos(ph); val ny = cos(th); val nz = sin(th) * sin(ph)
                vertex(cx + r * nx, cy + r * ny, cz + r * nz, nx, ny, nz, col)
            }
        }
        val row = seg * 2 + 1
        for (i in 0 until seg) for (j in 0 until seg * 2) {
            val a = base + i * row + j; tri(a, a + row + 1, a + row); tri(a, a + 1, a + row + 1)
        }
    }

    fun append(m: MeshData) {
        val off = vertexCount
        for (v in m.positions) p += v; for (v in m.normals) n += v; for (v in m.colors) c += v
        for (i in m.indices) idx += off + i
    }

    fun build() = MeshData(p.toFloatArray(), n.toFloatArray(), c.toFloatArray(), idx.toIntArray())
}

/** Gira (alrededor de Y) y traslada una malla. */
fun MeshData.transformed(yaw: Float, tx: Float, ty: Float, tz: Float): MeshData {
    val c = cos(yaw); val s = sin(yaw)
    val p = positions.copyOf(); val nn = normals.copyOf()
    for (i in 0 until vertexCount) {
        val x = positions[i * 3]; val z = positions[i * 3 + 2]
        p[i * 3] = c * x + s * z + tx; p[i * 3 + 1] = positions[i * 3 + 1] + ty; p[i * 3 + 2] = -s * x + c * z + tz
        val nx = normals[i * 3]; val nz = normals[i * 3 + 2]
        nn[i * 3] = c * nx + s * nz; nn[i * 3 + 2] = -s * nx + c * nz
    }
    return MeshData(p, nn, colors, indices)
}
