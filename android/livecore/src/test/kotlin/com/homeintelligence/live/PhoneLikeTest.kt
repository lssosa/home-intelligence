package com.homeintelligence.live

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.assertTrue

/**
 * El mismo living, pero con las imperfecciones de un teléfono real: profundidad con error de escala por cuadro y
 * ruido que crece con la distancia, huecos, pose con temblor y deriva lenta, y el detector corriendo seguido sobre
 * cuadros parecidos (que es lo que más duplica muebles). Mide duplicados, muebles fuera de la habitación, estabilidad
 * de las paredes durante el escaneo y si el techo queda visto.
 */
class PhoneLikeTest {
    private val gt = mapOf("x-" to -2.43f, "x+" to 2.51f, "z-" to -1.94f, "z+" to 3.04f)

    private fun jitter(p: Pose, rnd: Random, k: Int): Pose {
        val ax = (rnd.nextGaussian() * 0.006).toFloat(); val ay = (rnd.nextGaussian() * 0.006).toFloat() + k * 0.00004f
        val az = (rnd.nextGaussian() * 0.006).toFloat()
        // rotación chica (aprox. primer orden) aplicada del lado del mundo, más traslación con temblor y deriva
        val r = floatArrayOf(1f, az, -ay, 0f, -az, 1f, ax, 0f, ay, -ax, 1f, 0f, 0f, 0f, 0f, 1f)
        val m = FloatArray(16)
        for (c in 0..3) for (row in 0..3) { var s = 0f; for (i in 0..3) s += r[i * 4 + row] * p.m[c * 4 + i]; m[c * 4 + row] = s }
        m[12] += (rnd.nextGaussian() * 0.012).toFloat() + k * 0.0001f
        m[13] += (rnd.nextGaussian() * 0.008).toFloat()
        m[14] += (rnd.nextGaussian() * 0.012).toFloat()
        return Pose(m)
    }

    private fun degrade(f: DepthFrame, rnd: Random): DepthFrame {
        val scale = 1f + (rnd.nextGaussian() * 0.012).toFloat()
        val d = FloatArray(f.depth.size) { i ->
            val z = f.depth[i]
            if (z <= 0f || rnd.nextFloat() < 0.04f) 0f
            else (z * scale + rnd.nextGaussian().toFloat() * 0.006f * z * z).coerceAtLeast(0f)
        }
        return DepthFrame(f.width, f.height, d, null, f.fx, f.fy, f.cx, f.cy, f.pose, f.color, f.timestampNs)
    }

    private fun dbg(s: Samples): String {
        var hor = 0; var up = 0; var dn = 0
        val h = IntArray(18)
        for (i in 0 until s.size) { val ny = s.n[i * 3 + 1]
            if (abs(ny) < 0.35f) { hor++; var a = kotlin.math.atan2(s.n[i * 3 + 2], s.n[i * 3]) % (Math.PI.toFloat() / 2); if (a < 0) a += Math.PI.toFloat() / 2; h[(a / (Math.PI.toFloat() / 2) * 18).toInt().coerceIn(0, 17)]++ }
            if (ny > 0.9f) up++; if (ny < -0.9f) dn++ }
        return "hor=$hor up=$up dn=$dn hist=${h.joinToString(",")}"
    }

    @Test fun phoneLikeScan() {
        val dir = IclDataset.locate(); assumeTrue("sin datos de referencia", dir != null)
        val ds = IclDataset(dir!!)
        val out = File(System.getProperty("hi.out")?.takeIf { it.isNotBlank() } ?: "build/live-replay").also { it.mkdirs() }
        val model = listOf("yolox_tiny.onnx").map { File(System.getenv("HI_MODELS") ?: "/home/user/models", it) }.firstOrNull { it.exists() }
        assumeTrue("sin modelo", model != null)
        val det = YoloxDetector(model!!.readBytes(), 416)
        val rnd = Random(7)
        val rec = LiveReconstructor(null)
        val frames = (1300..2850 step 10).filter { ds.has(it) }
        val log = ArrayList<String>()
        var wallChanges = 0; var lastWalls = -1; var ceilSeenAt = -1; var ceilLost = 0
        for ((k, i) in frames.withIndex()) {
            val f0 = ds.frame(i)
            val f = degrade(DepthFrame(f0.width, f0.height, f0.depth, null, f0.fx, f0.fy, f0.cx, f0.cy, jitter(f0.pose, rnd, k), f0.color, f0.timestampNs), rnd)
            rec.integrate(f)
            if (k % 3 == 0) rec.updateMesh()
            if (k % 4 == 0) {
                rec.updateArchitecture(); rec.updateObjects()
                val s = rec.stats()
                if (lastWalls >= 0 && s.walls != lastWalls) wallChanges++
                lastWalls = s.walls
                if (s.ceiling && ceilSeenAt < 0) ceilSeenAt = k
                if (!s.ceiling && ceilSeenAt >= 0) ceilLost++
            }
            if (k % 2 == 0 && f.color != null) {
                val col = f.color!!
                // cajas con temblor, como entre cuadros parecidos del teléfono
                val dets = det.detect(col.rgb, col.width, col.height).map { d ->
                    val w = d.x1 - d.x0; val h = d.y1 - d.y0
                    fun j(s: Float) = (rnd.nextGaussian() * 0.06 * s).toFloat()
                    Detection2D(d.cls, d.score, d.x0 + j(w), d.y0 + j(h), d.x1 + j(w), d.y1 + j(h))
                }
                rec.addDetections(f, dets)
            }
        }
        val scene = rec.finish()
        val a = scene.arch!!
        val pw = a.polygon.map { a.frame.toWorld(V3(it.first, 0f, it.second)) }
        val err = mapOf("x-" to pw.minOf { it.x } - gt["x-"]!!, "x+" to pw.maxOf { it.x } - gt["x+"]!!,
            "z-" to pw.minOf { it.z } - gt["z-"]!!, "z+" to pw.maxOf { it.z } - gt["z+"]!!)
        val objs = scene.objects
        var dups = 0
        val big = setOf("asiento", "cama_asiento", "mesa", "pantalla", "guardado", "electro")
        for (x in objs.indices) for (y in x + 1 until objs.size) {
            val p = objs[x]; val q = objs[y]
            val fp = ObjectTracker.FAMILY[p.cls] ?: p.cls; val fq = ObjectTracker.FAMILY[q.cls] ?: q.cls
            if (fp !in big || fq !in big) continue
            val dist = sqrt((p.position.x - q.position.x) * (p.position.x - q.position.x) + (p.position.z - q.position.z) * (p.position.z - q.position.z))
            if (fp == fq && dist < 0.6f) dups++
        }
        val outside = objs.count { o -> val r = a.frame.toRoom(o.position); !a.contains(r.x, r.z) }
        log += "teléfono simulado: ${frames.size} cuadros, profundidad con error de escala y ruido, pose con temblor y deriva"
        log += "error por pared (m): " + err.entries.joinToString { "${it.key} ${"%.3f".format(it.value)}" }
        log += "cambios en la cantidad de paredes durante el escaneo: $wallChanges; techo visto desde el cuadro $ceilSeenAt, perdido después $ceilLost veces"
        log += "objetos: " + objs.joinToString { "${it.label} (${"%.2f".format(it.position.x)}, ${"%.2f".format(it.position.z)}) ${"%.2f".format(it.width)} m" }
        log += "duplicados: $dups; fuera de la habitación: $outside"
        File(out, "informe_telefono.txt").writeText(log.joinToString("\n"))
        log.forEach { println(it) }
        for ((kk, v) in err) assertTrue(abs(v) < 0.2f, "pared $kk a $v m")
        assertTrue(dups == 0, "muebles duplicados: $dups")
        assertTrue(outside == 0, "muebles fuera de la habitación: $outside")
        assertTrue(ceilLost == 0, "el techo apareció y desapareció")
    }
}
