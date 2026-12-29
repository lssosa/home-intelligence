package com.homeintelligence.live

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertTrue

/**
 * Escaneo en vivo con datos de referencia: se le pasan al motor, cuadro a cuadro, la pose y la profundidad (con
 * ruido de sensor, a 160x120 como la Depth API de ARCore) en el mismo orden y ritmo que en el teléfono.
 * Al final se compara con el modelo exacto del living. No hay ninguna escena armada a mano.
 */
class LiveReplayTest {
    // referencia (modelo exacto, marco del dataset): paredes, piso y techo
    private val gt = mapOf("x-" to -2.43f, "x+" to 2.51f, "z-" to -1.94f, "z+" to 3.04f)
    private val gtFloor = 0.125f; private val gtCeil = 2.63f

    @Test fun liveScanOfTheLivingRoom() {
        val dir = IclDataset.locate(); assumeTrue("sin datos de referencia", dir != null)
        val ds = IclDataset(dir!!)
        val out = File(System.getProperty("hi.out")?.takeIf { it.isNotBlank() } ?: "build/live-replay").also { it.mkdirs() }
        val model = listOf("yolox_tiny.onnx", "yolox_s.onnx").map { File(System.getenv("HI_MODELS") ?: "/home/user/models", it) }.firstOrNull { it.exists() }
        val det = model?.let { YoloxDetector(it.readBytes(), if (it.name.contains("tiny")) 416 else 640) }
        val rec = LiveReconstructor(DeclaredDims(4.94f, 4.98f, 2.5f))
        val frames = (1300..2850 step 10).filter { ds.has(it) }
        val log = ArrayList<String>()
        var tInt = 0L; var tMesh = 0L; var tArch = 0L; var tDet = 0L; var nArch = 0; var nDet = 0
        val snaps = setOf(frames.size / 6, frames.size / 3, frames.size * 2 / 3)
        for ((k, i) in frames.withIndex()) {
            val f = ds.frame(i)
            var t0 = System.nanoTime(); rec.integrate(f); tInt += System.nanoTime() - t0
            if (k % 3 == 0) { t0 = System.nanoTime(); rec.updateMesh(); tMesh += System.nanoTime() - t0 }
            if (k % 10 == 0) { t0 = System.nanoTime(); rec.updateArchitecture(); tArch += System.nanoTime() - t0; nArch++ }
            if (det != null && k % 5 == 0 && f.color != null) {
                t0 = System.nanoTime()
                val col = f.color!!
                rec.addDetections(f, det.detect(col.rgb, col.width, col.height)); rec.updateObjects()
                tDet += System.nanoTime() - t0; nDet++
            }
            if (k in snaps || k == frames.size - 1) {
                val s = rec.stats()
                log += "cuadro ${k + 1}/${frames.size}: ${s.blocks} bloques, ${s.triangles} triángulos, paredes ${s.wallsMeasured}/${s.walls}, " +
                    "piso ${s.floor}, techo ${s.ceiling}, aberturas ${s.openings}, objetos ${s.objects}, piso visto ${(s.floorCoverage * 100).toInt()} %"
                snapshot(rec, f.pose, File(out, "vivo_%03d.png".format(k + 1)), "Cuadro ${k + 1} de ${frames.size}", s)
            }
        }
        val n = frames.size
        log += "tiempos medios por llamada (PC): integrar ${tInt / n / 1_000_000} ms, mallar ${tMesh / (n / 3) / 1_000_000} ms, " +
            "arquitectura ${tArch / max(1, nArch) / 1_000_000} ms, detección+objetos ${if (nDet > 0) tDet / nDet / 1_000_000 else -1} ms"
        val scene = rec.finish { step, p -> log += "finalizar: $step (${(p * 100).toInt()} %)" }
        val a = scene.arch!!
        // planta en el mundo -> extremos
        val pw = a.polygon.map { a.frame.toWorld(V3(it.first, 0f, it.second)) }
        val err = mapOf("x-" to pw.minOf { it.x } - gt["x-"]!!, "x+" to pw.maxOf { it.x } - gt["x+"]!!,
            "z-" to pw.minOf { it.z } - gt["z-"]!!, "z+" to pw.maxOf { it.z } - gt["z+"]!!,
            "piso" to a.floorY - gtFloor, "techo" to ((a.ceilingY ?: Float.NaN) - gtCeil))
        log += "giro de la habitación: ${"%.1f".format(Math.toDegrees(a.yaw.toDouble()))}° (referencia alineada con los ejes: 0 o ±90)"
        log += "error por superficie (m): " + err.entries.joinToString { "${it.key} ${"%.3f".format(it.value)}" }
        log += "paredes: " + a.walls.joinToString { "${it.id} ${it.status.label} ${"%.2f".format(it.length)} m" }
        log += "aberturas: " + a.openings.joinToString { "${it.kind} ${"%.2f".format(it.width)}x${"%.2f".format(it.height)} (${it.confidence})" }
        log += "notas: " + a.notes.joinToString(" | ")
        log += "objetos: " + scene.objects.joinToString { "${it.id} ${it.label} ${"%.2f".format(it.width)}x${"%.2f".format(it.height)}x${"%.2f".format(it.depth)} en (${"%.2f".format(it.position.x)}, ${"%.2f".format(it.position.z)}) obs ${it.observations}" }
        // guardar como en el teléfono y volver a abrir
        val proj = File(out, "proyecto"); ProjectIO.save(proj, rec, scene, mapOf("name" to "Living de prueba"))
        val loaded = ProjectIO.readScene(File(proj, "scene.bin"))
        log += "guardado: " + proj.listFiles()!!.sortedBy { it.name }.joinToString { "${it.name} ${it.length() / 1024} KB" }
        // recorrer en primera persona sin atravesar paredes
        val walker = Walker(loaded.obstacles)
        // primera vista de EXPLORE (misma elección que la app)
        run {
            var lx = Float.MAX_VALUE; var hx = -Float.MAX_VALUE; var lz = Float.MAX_VALUE; var hz = -Float.MAX_VALUE
            for (p in loaded.parts) for (i in 0 until p.mesh.vertexCount) {
                lx = minOf(lx, p.mesh.positions[i * 3]); hx = maxOf(hx, p.mesh.positions[i * 3])
                lz = minOf(lz, p.mesh.positions[i * 3 + 2]); hz = maxOf(hz, p.mesh.positions[i * 3 + 2])
            }
            val (sx, sz, yaw) = ExploreStart.choose(loaded.walkable, loaded.obstacles, (lx + hx) / 2, (lz + hz) / 2)
            val eye = V3(sx, loaded.floorY + 1.6f, sz)
            val pitch = -0.22f
            val tgt = V3(eye.x + kotlin.math.sin(yaw) * kotlin.math.cos(pitch), eye.y + kotlin.math.sin(pitch), eye.z - kotlin.math.cos(yaw) * kotlin.math.cos(pitch))
            val r = Raster(450, 800)
            r.lookAt(eye, tgt, 68f)
            for (p in loaded.parts) if (p.kind != "techo") r.draw(p.mesh)
            r.text(listOf("EXPLORE: primera vista", "desde (%.2f, %.2f) mirando %.0f°".format(sx, sz, Math.toDegrees(yaw.toDouble()))))
            r.save(File(out, "explore_primera_vista.png"))
            log += "EXPLORE arranca en (%.2f, %.2f) mirando %.0f°".format(sx, sz, Math.toDegrees(yaw.toDouble()))
            assertTrue(!walker.collides(sx, sz), "la primera vista arranca dentro de un obstáculo")
        }
        var px = rec.trajectory().last().position.x; var pz = rec.trajectory().last().position.z
        var maxOut = 0f
        repeat(400) { s ->
            val ang = s * 0.37f
            val (nx, nz) = walker.move(px, pz, kotlin.math.cos(ang) * 0.3f, kotlin.math.sin(ang) * 0.3f)
            px = nx; pz = nz
            val r = a.frame.toRoom(V3(px, 0f, pz))
            if (!a.contains(r.x, r.z)) maxOut = max(maxOut, 1f)
        }
        log += "recorrido de 400 pasos con colisiones: ${if (maxOut == 0f) "nunca salió de la habitación" else "SALIÓ de la habitación"}"
        snapshot(rec, null, File(out, "final_escena.png"), "Escena final", rec.stats(), scene)
        File(out, "informe.txt").writeText(log.joinToString("\n"))
        File(out, "metricas.json").writeText(Json.write(mapOf("errors_m" to err, "frames" to n, "walls" to a.walls.size,
            "walls_measured" to a.walls.count { it.status == Status.MEASURED }, "openings" to a.openings.size,
            "objects" to scene.objects.map { mapOf("cls" to it.cls, "x" to it.position.x, "z" to it.position.z, "size" to listOf(it.width, it.height, it.depth)) })))
        log.forEach { println(it) }
        det?.close()
        // criterios mínimos
        assertTrue(a.walls.size >= 4, "faltan paredes")
        for ((k, v) in err) if (!v.isNaN()) assertTrue(abs(v) < 0.25f, "superficie $k a ${v} m")
        assertTrue(maxOut == 0f, "el recorrido atravesó una pared")
    }

    private fun snapshot(rec: LiveReconstructor, pose: Pose?, f: File, title: String, s: ScanStats, scene: Scene? = null) {
        val r = Raster()
        r.lookAt(V3(4.5f, 6.5f, 6.0f), V3(0f, 0.8f, 0.6f))
        if (scene == null) {
            for (m in rec.chunks.values) r.draw(m)
            rec.arch?.let { a -> for (p in SceneGeometry.architecture(a)) if (p.kind == "pared") r.draw(p.mesh, if (p.status == Status.MEASURED) floatArrayOf(0.85f, 0.85f, 0.82f) else floatArrayOf(1f, 0.7f, 0.25f), 0.35f) }
            for (o in rec.objects) r.draw(Furniture.build(o.cls, o.width, o.height, o.depth, o.color).transformed(o.yaw, o.position.x, o.position.y, o.position.z), floatArrayOf(0.35f, 0.6f, 1f), 0.8f)
        } else {
            for (p in scene.parts) if (p.kind != "techo") r.draw(p.mesh, if (p.status == Status.ESTIMATED) floatArrayOf(1f, 0.7f, 0.25f) else null)
        }
        r.text(listOf(title, "paredes ${s.wallsMeasured} medidas de ${s.walls} · piso ${if (s.floor) "sí" else "no"} · techo ${if (s.ceiling) "sí" else "no"} · objetos ${s.objects}"))
        r.save(f)
    }
}
