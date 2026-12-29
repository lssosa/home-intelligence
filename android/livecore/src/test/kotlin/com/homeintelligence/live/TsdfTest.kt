package com.homeintelligence.live

import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.test.assertTrue

class TsdfTest {
    /** Plano sintético a 2 m frente a la cámara: la malla debe quedar a 2 m con normal hacia la cámara. */
    @Test fun planeIsMeshedWhereItIs() {
        val t = Tsdf(0.04f)
        val W = 80; val H = 60
        for (k in 0 until 5) {
            val depth = FloatArray(W * H) { 2f }
            val m = Pose.identity().m.copyOf(); m[12] = k * 0.05f
            t.integrate(DepthFrame(W, H, depth, null, 60f, 60f, W / 2f, H / 2f, Pose(m)), step = 1)
        }
        var verts = 0; var zs = 0.0; var nz = 0.0
        for (k in t.takeDirty()) {
            val md = SurfaceNets.meshBlock(t, k)
            for (i in 0 until md.vertexCount) { zs += md.positions[i * 3 + 2]; nz += md.normals[i * 3 + 2]; verts++ }
            // orientación de los triángulos: igual que la normal del vértice
            for (tr in 0 until md.triangleCount) {
                val a = md.indices[tr * 3]; val b = md.indices[tr * 3 + 1]; val c = md.indices[tr * 3 + 2]
                fun p(i: Int) = V3(md.positions[i * 3], md.positions[i * 3 + 1], md.positions[i * 3 + 2])
                val fn = (p(b) - p(a)).cross(p(c) - p(a))
                assertTrue(fn.z >= -1e-6f, "triángulo al revés")
            }
        }
        assertTrue(verts > 100)
        val meanZ = zs / verts
        println("plano: $verts vértices, z medio ${"%.3f".format(meanZ)}, normal z media ${"%.2f".format(nz / verts)}")
        assertTrue(kotlin.math.abs(meanZ + 2.0) < 0.03)
        assertTrue(nz / verts > 0.9)
    }

    @Test fun livingRoomFusionSpeedAndExtent() {
        val dir = IclDataset.locate(); assumeTrue("sin datos de referencia", dir != null)
        val ds = IclDataset(dir!!)
        val t = Tsdf(0.04f)
        var ms = 0L; var n = 0
        for (i in 1300..2850 step 25) {
            if (!ds.has(i)) continue
            val f = ds.frame(i)
            val t0 = System.nanoTime(); t.integrate(f); ms += (System.nanoTime() - t0) / 1_000_000; n++
        }
        val t0 = System.nanoTime()
        var tris = 0
        for (k in t.takeDirty()) tris += SurfaceNets.meshBlock(t, k).triangleCount
        val meshMs = (System.nanoTime() - t0) / 1_000_000
        println("fusión: $n cuadros, ${ms / n} ms por cuadro, ${t.blockCount()} bloques, malla $tris triángulos en $meshMs ms")
        assertTrue(tris > 10000)
    }
}
