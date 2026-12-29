package com.homeintelligence.live

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Estado del escaneo para mostrar en pantalla. */
data class ScanStats(
    val frames: Int, val blocks: Int, val triangles: Int, val walls: Int, val wallsMeasured: Int,
    val floor: Boolean, val ceiling: Boolean, val openings: Int, val objects: Int,
    /** fracción de la planta (o del área recorrida) con piso visto */
    val floorCoverage: Float, val areaM2: Float, val pending: List<String>,
)

/**
 * Orquesta la reconstrucción en vivo. Cada método es seguro de llamar desde hilos distintos:
 * - integrate(): por cada cuadro de profundidad (frecuencia adaptativa).
 * - updateMesh(): vuelve a mallar sólo los bloques que cambiaron.
 * - updateArchitecture(): paredes, piso, techo y aberturas (alrededor de 1 vez por segundo).
 * - addDetections(): detecciones de muebles (frecuencia menor).
 * La geometría se corrige sola a medida que llegan observaciones nuevas.
 */
class LiveReconstructor(val declared: DeclaredDims? = null, voxel: Float = 0.04f) {
    val tsdf = Tsdf(voxel)
    val rays = RayStore()
    val tracker = ObjectTracker()
    val chunks = ConcurrentHashMap<Long, MeshData>()
    private val traj = ArrayList<Pose>()
    @Volatile var arch: ArchModel? = null; private set
    @Volatile var objects: List<PlacedObject> = emptyList(); private set
    @Volatile var meshVersion = 0; private set
    @Volatile var archVersion = 0; private set

    fun trajectory(): List<Pose> = synchronized(traj) { traj.toList() }

    fun integrate(f: DepthFrame) {
        tsdf.integrate(f)
        rays.addFrame(f)
        synchronized(traj) { traj += f.pose }
    }

    /** Vuelve a mallar los bloques que cambiaron. Devuelve las claves actualizadas. */
    fun updateMesh(): Set<Long> {
        val keys = tsdf.takeDirty()
        for (k in keys) {
            val m = SurfaceNets.meshBlock(tsdf, k)
            if (m.triangleCount == 0) chunks.remove(k) else chunks[k] = m
        }
        if (keys.isNotEmpty()) meshVersion++
        return keys
    }

    /** Muestras de superficie (de la malla) reducidas a una por celda de [cell] metros. */
    fun samples(cell: Float = 0.05f): Samples {
        val seen = HashSet<Long>(); val p = ArrayList<Float>(); val n = ArrayList<Float>()
        for (m in chunks.values) for (i in 0 until m.vertexCount) {
            val x = m.positions[i * 3]; val y = m.positions[i * 3 + 1]; val z = m.positions[i * 3 + 2]
            if (!seen.add(Tsdf.key((x / cell).toInt(), (y / cell).toInt(), (z / cell).toInt()))) continue
            p += x; p += y; p += z; n += m.normals[i * 3]; n += m.normals[i * 3 + 1]; n += m.normals[i * 3 + 2]
        }
        // superficies planas que ARCore ya reconoció: llenan paredes lisas donde la profundidad es pobre
        planeSamples?.let { ps ->
            for (i in 0 until ps.size) {
                val x = ps.p[i * 3]; val y = ps.p[i * 3 + 1]; val z = ps.p[i * 3 + 2]
                if (!seen.add(Tsdf.key((x / cell).toInt(), (y / cell).toInt(), (z / cell).toInt()))) continue
                p += x; p += y; p += z; n += ps.n[i * 3]; n += ps.n[i * 3 + 1]; n += ps.n[i * 3 + 2]
            }
        }
        return Samples(p.toFloatArray(), n.toFloatArray())
    }

    fun updateArchitecture(finalPass: Boolean = false): ArchModel? {
        val s = samples()
        val cams = trajectory().map { it.position }
        var a = Architecture.build(s, cams, rays.snapshot(), declared, arch?.yaw, finalPass)
        // un techo ya medido no se "pierde" porque en esta pasada no alcanzaron las muestras
        val prev = arch
        if (a != null && prev?.ceilingStatus == Status.MEASURED && a.ceilingStatus != Status.MEASURED && prev.ceilingY != null)
            a = a.copy(ceilingY = prev.ceilingY - prev.floorY + a.floorY, ceilingStatus = Status.MEASURED)
        if (a != null) { arch = a; archVersion++ }
        return a
    }

    /** Planos que detectó ARCore (paredes, piso, techo, mesas) como muestras extra de superficie. */
    @Volatile var planeSamples: Samples? = null

    fun addDetections(f: DepthFrame, dets: List<Detection2D>) {
        tracker.add(f, dets, arch)
    }

    fun updateObjects(minObs: Int = 2): List<PlacedObject> {
        objects = tracker.placed(arch, minObs)
        return objects
    }

    /** Color medio de la malla cerca de una pared (para pintarla). */
    fun wallColor(w: Wall): FloatArray? {
        val a = arch ?: return null
        val fr = a.frame
        var r = 0f; var g = 0f; var b = 0f; var n = 0
        for (m in chunks.values) for (i in 0 until m.vertexCount step 3) {
            val p = fr.toRoom(V3(m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2]))
            val pv = if (w.axis == 'x') p.x else p.z; val u = if (w.axis == 'x') p.z else p.x
            if (abs(pv - w.pos) > 0.08f || u < w.u0 || u > w.u1) continue
            r += m.colors[i * 3]; g += m.colors[i * 3 + 1]; b += m.colors[i * 3 + 2]; n++
        }
        return if (n < 30) null else floatArrayOf(r / n, g / n, b / n)
    }

    fun scene(): Scene = SceneGeometry.scene(arch, objects) { wallColor(it) }

    fun fusedMesh(maxTriangles: Int = 400_000): MeshData {
        val b = MeshBuilder(); var tris = 0
        for (m in chunks.values) { if (tris + m.triangleCount > maxTriangles) break; b.append(m); tris += m.triangleCount }
        return b.build()
    }

    fun stats(): ScanStats {
        val a = arch
        val tris = chunks.values.sumOf { it.triangleCount }
        val pending = ArrayList<String>()
        var floorCov = 0f
        if (a == null) pending += "Apuntá a una pared y al piso para empezar"
        else {
            if (a.ceilingStatus != Status.MEASURED) pending += "Apuntá al techo un momento para medirlo"
            val est = a.walls.filter { it.status == Status.ESTIMATED }
            if (est.isNotEmpty()) pending += "Faltan ${est.size} pared(es) por ver"
            floorCov = floorCoverage(a)
            if (floorCov < 0.5f) pending += "Recorré más el piso (${(floorCov * 100).toInt()} % visto)"
        }
        return ScanStats(tsdf.frames, tsdf.blockCount(), tris, a?.walls?.size ?: 0, a?.walls?.count { it.status == Status.MEASURED } ?: 0,
            a != null, a?.ceilingY != null, a?.openings?.size ?: 0, objects.size, floorCov, a?.area() ?: 0f, pending)
    }

    private fun floorCoverage(a: ArchModel): Float {
        val fr = a.frame
        val cells = HashSet<Long>()
        for (m in chunks.values) for (i in 0 until m.vertexCount) {
            if (m.normals[i * 3 + 1] < 0.8f) continue
            val p = fr.toRoom(V3(m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2]))
            if (abs(p.y - a.floorY) > 0.08f || !a.contains(p.x, p.z)) continue
            cells += Tsdf.key((p.x / 0.2f).toInt(), 0, (p.z / 0.2f).toInt())
        }
        val area = a.area()
        return if (area <= 0f) 0f else min(1f, cells.size * 0.04f / area)
    }

    /**
     * Al tocar FINALIZAR: malla de todo lo pendiente, arquitectura con las medidas cargadas para lo que no se vio,
     * muebles con todas sus observaciones y escena final. [progress] recibe (paso, fracción).
     */
    fun finish(progress: (String, Float) -> Unit = { _, _ -> }): Scene {
        progress("Fusionando la geometría pendiente", 0.1f)
        updateMesh()
        progress("Consolidando paredes, piso y techo", 0.35f)
        updateArchitecture(finalPass = true)
        progress("Resolviendo muebles duplicados y refinando", 0.6f)
        updateObjects(minObs = 2)
        progress("Generando colisiones y superficie transitable", 0.8f)
        val s = scene()
        progress("Listo", 1f)
        return s
    }
}
