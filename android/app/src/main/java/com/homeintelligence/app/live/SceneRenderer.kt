package com.homeintelligence.app.live

import android.opengl.GLES30
import android.opengl.Matrix
import com.homeintelligence.live.MeshData
import com.homeintelligence.live.ScenePart
import com.homeintelligence.live.Status
import com.homeintelligence.live.V3
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Cómo se mira la reconstrucción. La cámara virtual es independiente de la cámara del teléfono. */
enum class ViewMode(val label: String) { ORBIT("Orbital"), TOP("Superior"), FIRST_PERSON("Primera persona"), ARCH("Arquitectónica") }

/** Cámara virtual: órbita alrededor de un punto, vista superior o primera persona. */
class ViewCamera {
    @Volatile var mode = ViewMode.ORBIT
    @Volatile var yaw = 0.8f; @Volatile var pitch = 0.75f; @Volatile var dist = 6f
    @Volatile var target = V3(0f, 1f, 0f)
    // primera persona
    @Volatile var eye = V3(0f, 1.6f, 0f); @Volatile var lookYaw = 0f; @Volatile var lookPitch = 0f
    val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16)

    fun update(aspect: Float) {
        when (mode) {
            ViewMode.FIRST_PERSON -> {
                val fx = sin(lookYaw) * cos(lookPitch); val fy = sin(lookPitch); val fz = -cos(lookYaw) * cos(lookPitch)
                Matrix.setLookAtM(view, 0, eye.x, eye.y, eye.z, eye.x + fx, eye.y + fy, eye.z + fz, 0f, 1f, 0f)
                Matrix.perspectiveM(proj, 0, 68f, aspect, 0.05f, 60f)
            }
            ViewMode.TOP -> {
                val h = max(4f, dist * 1.3f)
                Matrix.setLookAtM(view, 0, target.x, target.y + h, target.z + 0.001f, target.x, target.y, target.z, 0f, 0f, -1f)
                Matrix.perspectiveM(proj, 0, 50f, aspect, 0.1f, 100f)
            }
            else -> {
                val p = if (mode == ViewMode.ARCH) 0.95f else pitch
                val ex = target.x + dist * cos(p) * sin(yaw); val ey = target.y + dist * sin(p); val ez = target.z + dist * cos(p) * cos(yaw)
                Matrix.setLookAtM(view, 0, ex, ey, ez, target.x, target.y, target.z, 0f, 1f, 0f)
                Matrix.perspectiveM(proj, 0, 55f, aspect, 0.05f, 100f)
            }
        }
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
    }

    fun orbit(dx: Float, dy: Float) {
        if (mode == ViewMode.FIRST_PERSON) { lookYaw += dx * 0.006f; lookPitch = (lookPitch - dy * 0.006f).coerceIn(-1.2f, 1.2f); return }
        yaw -= dx * 0.008f; pitch = (pitch + dy * 0.008f).coerceIn(0.05f, 1.5f)
    }
    fun zoom(f: Float) { dist = (dist / f).coerceIn(0.8f, 40f) }
    fun pan(dx: Float, dy: Float) {
        val s = dist * 0.0015f
        val rx = cos(yaw); val rz = -sin(yaw)
        target = V3(target.x - (dx * rx) * s, target.y, target.z - (dx * rz) * s) + V3(-sin(yaw) * dy * s, 0f, -cos(yaw) * dy * s)
    }
}

/**
 * Dibuja la reconstrucción: malla de la fusión (por bloques, se actualiza sola), arquitectura sólida, muebles,
 * superficie transitable, trayectoria y la posición del teléfono. Corre en el hilo de OpenGL.
 */
class SceneRenderer {
    private var mesh: MeshProgram? = null; private var lines: LineProgram? = null
    private val chunkGpu = HashMap<Long, Pair<GpuMesh, MeshData>>()
    private val partGpu = HashMap<String, Pair<GpuMesh, ScenePart>>()
    private var walkGpu: Pair<GpuMesh, MeshData>? = null

    // capas visibles
    @Volatile var showFused = true; @Volatile var showArch = true; @Volatile var showFurniture = true
    @Volatile var showCeiling = false; @Volatile var showWalkable = false; @Volatile var showTrajectory = true
    @Volatile var archAlpha = 0.45f
    @Volatile var highlight: String? = null

    fun init() {
        mesh = MeshProgram(); lines = LineProgram()
        chunkGpu.clear(); partGpu.clear(); walkGpu = null
    }

    /** Sincroniza la malla de la fusión con lo que hay en [chunks] (sube sólo lo que cambió). */
    fun syncChunks(chunks: Map<Long, MeshData>) {
        val it = chunkGpu.entries.iterator()
        while (it.hasNext()) { val e = it.next(); val cur = chunks[e.key]; if (cur == null || cur !== e.value.second) { e.value.first.release(); it.remove() } }
        var uploads = 0
        for ((k, m) in chunks) {
            if (chunkGpu.containsKey(k)) continue
            if (uploads++ > 60) break     // no trabar un cuadro: el resto se sube en los siguientes
            chunkGpu[k] = GpuMesh(m) to m
        }
    }

    fun syncParts(parts: List<ScenePart>) {
        val names = parts.associateBy { it.name }
        val it = partGpu.entries.iterator()
        while (it.hasNext()) { val e = it.next(); val cur = names[e.key]; if (cur == null || cur.mesh !== e.value.second.mesh) { e.value.first.release(); it.remove() } }
        for (p in parts) if (!partGpu.containsKey(p.name) && p.mesh.indices.isNotEmpty()) partGpu[p.name] = GpuMesh(p.mesh) to p
    }

    fun syncWalkable(m: MeshData?) {
        if (walkGpu?.second === m) return
        walkGpu?.first?.release(); walkGpu = if (m == null || m.indices.isEmpty()) null else GpuMesh(m) to m
    }

    fun draw(vp: FloatArray, trajectory: FloatArray?, phone: FloatArray?) {
        val mp = mesh ?: return; val lp = lines ?: return
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        mp.use(vp)
        if (showFused) for ((g, _) in chunkGpu.values) g.draw(mp)
        if (showFurniture) for ((g, p) in partGpu.values) if (p.kind == "mueble") {
            if (p.name == highlight) mp.tint(0.31f, 0.82f, 0.77f, 1f, 0.45f) else mp.tint(1f, 1f, 1f, 1f, 0f)
            g.draw(mp)
        }
        mp.tint(1f, 1f, 1f, 1f, 0f)
        if (showArch) {
            val opaque = !showFused
            if (!opaque) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA); GLES30.glDepthMask(false) }
            for ((g, p) in partGpu.values) {
                if (p.kind == "mueble" || (p.kind == "techo" && !showCeiling)) continue
                val a = if (opaque) 1f else archAlpha
                if (p.status == Status.ESTIMATED) mp.tint(1f, 0.70f, 0.28f, a, 0.55f)
                else if (p.name == highlight) mp.tint(0.31f, 0.82f, 0.77f, a, 0.4f)
                else mp.tint(1f, 1f, 1f, a, 0f)
                g.draw(mp)
            }
            GLES30.glDepthMask(true); GLES30.glDisable(GLES30.GL_BLEND)
        }
        if (showWalkable) walkGpu?.let { (g, _) ->
            GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            mp.tint(0.24f, 0.78f, 0.47f, 0.45f, 1f); g.draw(mp); GLES30.glDisable(GLES30.GL_BLEND)
        }
        if (showTrajectory && trajectory != null) lp.draw(vp, trajectory, GLES30.GL_LINE_STRIP, 0.98f, 0.82f, 0.27f)
        if (phone != null) lp.draw(vp, phone, GLES30.GL_LINES, 0.31f, 0.82f, 0.77f)
    }

    fun release() {
        chunkGpu.values.forEach { it.first.release() }; chunkGpu.clear()
        partGpu.values.forEach { it.first.release() }; partGpu.clear()
        walkGpu?.first?.release(); walkGpu = null
    }

    companion object {
        /** Pirámide que marca dónde está el teléfono y hacia dónde mira (pose mundo <- cámara, orden columna). */
        fun phoneFrustum(m: FloatArray, s: Float = 0.18f): FloatArray {
            fun t(x: Float, y: Float, z: Float) = floatArrayOf(m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13], m[2] * x + m[6] * y + m[10] * z + m[14])
            val o = t(0f, 0f, 0f)
            val c = listOf(t(-s, -s * 0.75f, -s * 1.4f), t(s, -s * 0.75f, -s * 1.4f), t(s, s * 0.75f, -s * 1.4f), t(-s, s * 0.75f, -s * 1.4f))
            val out = ArrayList<Float>()
            for (k in 0..3) { out += o.toList(); out += c[k].toList(); out += c[k].toList(); out += c[(k + 1) % 4].toList() }
            return out.toFloatArray()
        }
        fun bounds(parts: List<ScenePart>): Pair<V3, V3>? {
            var lo = V3(1e9f, 1e9f, 1e9f); var hi = V3(-1e9f, -1e9f, -1e9f); var any = false
            for (p in parts) for (i in 0 until p.mesh.vertexCount) {
                val x = p.mesh.positions[i * 3]; val y = p.mesh.positions[i * 3 + 1]; val z = p.mesh.positions[i * 3 + 2]
                lo = V3(min(lo.x, x), min(lo.y, y), min(lo.z, z)); hi = V3(max(hi.x, x), max(hi.y, y), max(hi.z, z)); any = true
            }
            return if (any) lo to hi else null
        }
    }
}
