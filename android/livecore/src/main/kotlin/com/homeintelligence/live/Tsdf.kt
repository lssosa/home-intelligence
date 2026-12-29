package com.homeintelligence.live

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Volumen TSDF por bloques (vóxeles de [voxel] metros, bloques de 8x8x8) que se integra cuadro a cuadro
 * y se convierte en malla sólo en los bloques que cambiaron. Kotlin puro: corre igual en el teléfono y en
 * las pruebas de la PC.
 */
class Tsdf(val voxel: Float = 0.04f, val trunc: Float = voxel * 3f, val maxWeight: Float = 48f) {
    class Block {
        val sdf = FloatArray(N3) { 1f }
        val w = FloatArray(N3)
        val rgb = ByteArray(N3 * 3)
        @Volatile var version = 0
    }

    val blocks = HashMap<Long, Block>()
    private val dirty = HashSet<Long>()
    val blockSize get() = voxel * N
    var frames = 0; private set

    fun blockCount() = synchronized(this) { blocks.size }

    /** Integra un cuadro. step = cada cuántos píxeles se toma uno para ubicar bloques. */
    fun integrate(f: DepthFrame, step: Int = 2, minConfidence: Int = 0, maxDepth: Float = 4.5f) {
        val camFromWorld = f.pose.inverse().m
        val keys = HashSet<Long>()
        val o = f.pose.position
        val bs = blockSize
        var v = 0
        while (v < f.height) {
            var u = 0
            while (u < f.width) {
                val i = v * f.width + u
                val z = f.depth[i]
                if (z > 0.1f && z < maxDepth && (f.confidence == null || (f.confidence[i].toInt() and 0xff) >= minConfidence)) {
                    val c = f.camPoint(u + 0.5f, v + 0.5f, z)
                    val p = f.pose.transform(c.x, c.y, c.z)
                    val d = (p - o).norm()
                    val tr = truncAt(z)
                    var t = -tr
                    while (t <= tr + 1e-6f) {
                        keys.add(key(floorDiv(p.x + d.x * t, bs), floorDiv(p.y + d.y * t, bs), floorDiv(p.z + d.z * t, bs)))
                        t += bs * 0.5f
                    }
                }
                u += step
            }
            v += step
        }
        synchronized(this) {
            for (k in keys) {
                val b = blocks.getOrPut(k) { Block() }
                if (integrateBlock(k, b, f, camFromWorld, minConfidence, maxDepth)) dirty.add(k)
            }
            frames++
        }
    }

    private fun integrateBlock(k: Long, b: Block, f: DepthFrame, cw: FloatArray, minConf: Int, maxDepth: Float): Boolean {
        val bx = kx(k); val by = ky(k); val bz = kz(k)
        var changed = false
        val col = f.color
        for (iz in 0 until N) for (iy in 0 until N) for (ix in 0 until N) {
            val wx = (bx * N + ix + 0.5f) * voxel
            val wy = (by * N + iy + 0.5f) * voxel
            val wz = (bz * N + iz + 0.5f) * voxel
            val cx = cw[0] * wx + cw[4] * wy + cw[8] * wz + cw[12]
            val cy = cw[1] * wx + cw[5] * wy + cw[9] * wz + cw[13]
            val cz = cw[2] * wx + cw[6] * wy + cw[10] * wz + cw[14]
            val z = -cz
            if (z < 0.05f) continue
            val u = (f.fx * cx / z + f.cx).toInt()
            val v = (-f.fy * cy / z + f.cy).toInt()
            if (u < 0 || v < 0 || u >= f.width || v >= f.height) continue
            val di = v * f.width + u
            val d = f.depth[di]
            if (d <= 0.1f || d > maxDepth) continue
            if (f.confidence != null && (f.confidence[di].toInt() and 0xff) < minConf) continue
            val sdf = d - z
            // la profundidad del teléfono empeora con la distancia: franja más ancha y menos peso para lo lejano
            val tr = truncAt(d)
            if (sdf < -tr) continue
            val tsdf = min(1f, sdf / tr)
            val i = (iz * N + iy) * N + ix
            val w0 = b.w[i]
            val wn = 1f / (1f + (d / 2f) * (d / 2f))
            b.sdf[i] = (b.sdf[i] * w0 + tsdf * wn) / (w0 + wn)
            b.w[i] = min(maxWeight, w0 + wn)
            if (col != null && abs(sdf) < tr) {
                val cu = (col.fx * cx / z + col.cx).toInt()
                val cv = (-col.fy * cy / z + col.cy).toInt()
                if (cu in 0 until col.width && cv in 0 until col.height) {
                    val ci = (cv * col.width + cu) * 3
                    val a = w0 / (w0 + wn)
                    for (c in 0..2) {
                        val old = b.rgb[i * 3 + c].toInt() and 0xff
                        val nw = col.rgb[ci + c].toInt() and 0xff
                        b.rgb[i * 3 + c] = (if (w0 == 0f) nw else (old * a + nw * (1 - a)).toInt()).toByte()
                    }
                }
            }
            changed = true
        }
        if (changed) b.version++
        return changed
    }

    /** Media franja de truncado para una medida a [z] metros (crece con el error del sensor). */
    private fun truncAt(z: Float) = max(trunc, 0.035f * z)

    /** Bloques que cambiaron desde la última llamada (para volver a mallar sólo esos). */
    fun takeDirty(): Set<Long> = synchronized(this) {
        // un cambio en un bloque también afecta el borde de los bloques vecinos de abajo
        val out = HashSet<Long>()
        for (k in dirty) {
            val x = kx(k); val y = ky(k); val z = kz(k)
            for (dz in -1..0) for (dy in -1..0) for (dx in -1..0) {
                val n = key(x + dx, y + dy, z + dz)
                if (blocks.containsKey(n)) out.add(n)
            }
        }
        dirty.clear()
        out
    }

    /** Valor TSDF y peso en el vóxel global (gx, gy, gz); peso 0 si no hay dato. */
    fun sample(gx: Int, gy: Int, gz: Int, out: FloatArray) {
        val b = blocks[key(Math.floorDiv(gx, N), Math.floorDiv(gy, N), Math.floorDiv(gz, N))]
        if (b == null) { out[0] = 1f; out[1] = 0f; return }
        val i = (Math.floorMod(gz, N) * N + Math.floorMod(gy, N)) * N + Math.floorMod(gx, N)
        out[0] = b.sdf[i]; out[1] = b.w[i]
    }

    fun color(gx: Int, gy: Int, gz: Int, out: IntArray) {
        val b = blocks[key(Math.floorDiv(gx, N), Math.floorDiv(gy, N), Math.floorDiv(gz, N))]
        if (b == null) { out.fill(160); return }
        val i = (Math.floorMod(gz, N) * N + Math.floorMod(gy, N)) * N + Math.floorMod(gx, N)
        for (c in 0..2) out[c] = b.rgb[i * 3 + c].toInt() and 0xff
    }

    private fun floorDiv(v: Float, s: Float) = floor(v / s).toInt()

    companion object {
        const val N = 8
        const val N3 = N * N * N
        private const val OFF = 1 shl 20
        fun key(x: Int, y: Int, z: Int): Long =
            ((x + OFF).toLong() shl 42) or ((y + OFF).toLong() shl 21) or (z + OFF).toLong()
        fun kx(k: Long) = ((k ushr 42) and 0x1FFFFF).toInt() - OFF
        fun ky(k: Long) = ((k ushr 21) and 0x1FFFFF).toInt() - OFF
        fun kz(k: Long) = (k and 0x1FFFFF).toInt() - OFF
    }
}

/** Malla de un bloque (o de cualquier parte): posiciones, normales y colores por vértice. */
class MeshData(
    val positions: FloatArray, val normals: FloatArray, val colors: FloatArray, val indices: IntArray,
) {
    val vertexCount get() = positions.size / 3
    val triangleCount get() = indices.size / 3
    companion object { val EMPTY = MeshData(FloatArray(0), FloatArray(0), FloatArray(0), IntArray(0)) }
}

/**
 * Superficie por "surface nets": un vértice por celda que cruza la superficie y un cuadrilátero por arista
 * cruzada. Cada bloque se malla por separado y los vértices compartidos salen idénticos, así que no quedan
 * grietas entre bloques.
 */
object SurfaceNets {
    fun meshBlock(t: Tsdf, k: Long, minWeight: Float = 1.2f): MeshData {
        val N = Tsdf.N
        val bx = Tsdf.kx(k) * N; val by = Tsdf.ky(k) * N; val bz = Tsdf.kz(k) * N
        val R = N + 1 // celdas -1..N-1 en cada eje
        val vidx = IntArray(R * R * R) { -1 }
        val pos = ArrayList<Float>(); val nor = ArrayList<Float>(); val col = ArrayList<Float>()
        val s = FloatArray(2); val vals = FloatArray(8); val c = IntArray(3)
        fun cid(x: Int, y: Int, z: Int) = ((z + 1) * R + (y + 1)) * R + (x + 1)
        // vértices de las celdas (cada celda va del vóxel g al g+1)
        for (z in -1 until N) for (y in -1 until N) for (x in -1 until N) {
            var ok = true; var mask = 0
            for (n in 0..7) {
                t.sample(bx + x + (n and 1), by + y + ((n shr 1) and 1), bz + z + ((n shr 2) and 1), s)
                if (s[1] < minWeight) { ok = false; break }
                vals[n] = s[0]
                if (s[0] < 0f) mask = mask or (1 shl n)
            }
            if (!ok || mask == 0 || mask == 255) continue
            var sx = 0f; var sy = 0f; var sz = 0f; var cnt = 0
            for ((a, b) in EDGES) {
                val va = vals[a]; val vb = vals[b]
                if ((va < 0f) == (vb < 0f)) continue
                val tt = va / (va - vb)
                sx += (a and 1) + ((b and 1) - (a and 1)) * tt
                sy += ((a shr 1) and 1) + (((b shr 1) and 1) - ((a shr 1) and 1)) * tt
                sz += ((a shr 2) and 1) + (((b shr 2) and 1) - ((a shr 2) and 1)) * tt
                cnt++
            }
            val vs = t.voxel
            pos += (bx + x + 0.5f + sx / cnt) * vs; pos += (by + y + 0.5f + sy / cnt) * vs; pos += (bz + z + 0.5f + sz / cnt) * vs
            // normal = gradiente del TSDF (hacia afuera, donde el valor es positivo)
            val gx = (vals[1] + vals[3] + vals[5] + vals[7]) - (vals[0] + vals[2] + vals[4] + vals[6])
            val gy = (vals[2] + vals[3] + vals[6] + vals[7]) - (vals[0] + vals[1] + vals[4] + vals[5])
            val gz = (vals[4] + vals[5] + vals[6] + vals[7]) - (vals[0] + vals[1] + vals[2] + vals[3])
            val nv = V3(gx, gy, gz).norm()
            nor += nv.x; nor += nv.y; nor += nv.z
            t.color(bx + x + (if (sx / cnt > 0.5f) 1 else 0), by + y + (if (sy / cnt > 0.5f) 1 else 0), bz + z + (if (sz / cnt > 0.5f) 1 else 0), c)
            col += c[0] / 255f; col += c[1] / 255f; col += c[2] / 255f
            vidx[cid(x, y, z)] = pos.size / 3 - 1
        }
        val idx = ArrayList<Int>()
        // aristas con origen en el bloque: cada una une las 4 celdas que la rodean
        for (z in 0 until N) for (y in 0 until N) for (x in 0 until N) {
            t.sample(bx + x, by + y, bz + z, s)
            if (s[1] < minWeight) continue
            val v0 = s[0]
            for (axis in 0..2) {
                val nx = x + if (axis == 0) 1 else 0; val ny = y + if (axis == 1) 1 else 0; val nz = z + if (axis == 2) 1 else 0
                t.sample(bx + nx, by + ny, bz + nz, s)
                if (s[1] < minWeight) continue
                val v1 = s[0]
                if ((v0 < 0f) == (v1 < 0f)) continue
                // las 4 celdas: desplazadas -1/0 en los dos ejes perpendiculares
                val q = when (axis) {
                    0 -> intArrayOf(cid(x, y - 1, z - 1), cid(x, y, z - 1), cid(x, y, z), cid(x, y - 1, z))
                    1 -> intArrayOf(cid(x - 1, y, z - 1), cid(x - 1, y, z), cid(x, y, z), cid(x, y, z - 1))
                    else -> intArrayOf(cid(x - 1, y - 1, z), cid(x, y - 1, z), cid(x, y, z), cid(x - 1, y, z))
                }
                val a = vidx[q[0]]; val b = vidx[q[1]]; val cc = vidx[q[2]]; val d = vidx[q[3]]
                if (a < 0 || b < 0 || cc < 0 || d < 0) continue
                if (v0 < 0f) { idx += a; idx += b; idx += cc; idx += a; idx += cc; idx += d }
                else { idx += a; idx += cc; idx += b; idx += a; idx += d; idx += cc }
            }
        }
        return MeshData(pos.toFloatArray(), nor.toFloatArray(), col.toFloatArray(), idx.toIntArray())
    }

    private val EDGES = arrayOf(
        0 to 1, 2 to 3, 4 to 5, 6 to 7, 0 to 2, 1 to 3, 4 to 6, 5 to 7, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
}
