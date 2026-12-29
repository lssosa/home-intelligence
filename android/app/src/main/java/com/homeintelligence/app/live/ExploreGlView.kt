package com.homeintelligence.app.live

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.homeintelligence.live.ExploreStart
import com.homeintelligence.live.MeshData
import com.homeintelligence.live.Obstacle
import com.homeintelligence.live.ProjectIO
import com.homeintelligence.live.ScenePart
import com.homeintelligence.live.V3
import com.homeintelligence.live.Walker
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin

/**
 * EXPLORE: recorrer la habitación reconstruida en el teléfono, sin cámara ni conexión.
 * Joystick (izquierda) para caminar, arrastre (derecha) para mirar, pellizco para acercar en la vista orbital.
 * En primera persona no se atraviesan paredes ni muebles.
 */
@SuppressLint("ViewConstructor")
class ExploreGlView(context: Context, private val data: ProjectIO.Loaded, private val fused: MeshData?,
                    private val onPick: (ScenePart?) -> Unit) : GLSurfaceView(context), GLSurfaceView.Renderer {
    val cam = ViewCamera()
    val scene = SceneRenderer()
    private val walker = Walker(data.obstacles)
    @Volatile var moveX = 0f; @Volatile var moveY = 0f       // joystick -1..1
    private var w = 1; private var h = 1
    private var last = SystemClock.elapsedRealtime()
    @Volatile var stepsTaken = 0; @Volatile var blockedSteps = 0

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
        val b = SceneRenderer.bounds(data.parts)
        if (b != null) {
            val (lo, hi) = b
            cam.target = V3((lo.x + hi.x) / 2, data.floorY + 0.6f, (lo.z + hi.z) / 2)
            cam.dist = maxOf(4f, maxOf(hi.x - lo.x, hi.z - lo.z) * 1.25f)
            // primera persona: arranca en el punto transitable más cercano al centro
            cam.eye = V3(cam.target.x, data.floorY + 1.6f, cam.target.z)
            val (sx, sz, yaw) = if (data.walkable.vertexCount > 0) ExploreStart.choose(data.walkable, data.obstacles, cam.target.x, cam.target.z)
                else Triple(cam.target.x, cam.target.z, 0f)
            cam.eye = V3(sx, data.floorY + 1.6f, sz)
            cam.lookYaw = yaw; cam.lookPitch = -0.22f
        }
        scene.showFused = false; scene.showCeiling = false
    }

    private fun startPoint(c: V3): Pair<Float, Float> {
        val m = data.walkable
        if (m.vertexCount == 0) return c.x to c.z
        var best = c.x to c.z; var bd = Float.MAX_VALUE
        for (i in 0 until m.vertexCount) {
            val x = m.positions[i * 3]; val z = m.positions[i * 3 + 2]
            val d = (x - c.x) * (x - c.x) + (z - c.z) * (z - c.z)
            if (d < bd && !walker.collides(x, z)) { bd = d; best = x to z }
        }
        return best
    }

    /** Primera vista: hacia los muebles si los hay (se ve la habitación amueblada), si no hacia el espacio libre. */
    private fun firstLook(x: Float, z: Float): Float {
        var sx = 0f; var sz = 0f; var n = 0
        for (p in data.parts) if (p.kind == "mueble") {
            val m = p.mesh; if (m.vertexCount == 0) continue
            var cx = 0f; var cz = 0f
            for (i in 0 until m.vertexCount) { cx += m.positions[i * 3]; cz += m.positions[i * 3 + 2] }
            sx += cx / m.vertexCount; sz += cz / m.vertexCount; n++
        }
        if (n == 0) return openDirection(x, z)
        val dx = sx / n - x; val dz = sz / n - z
        if (dx * dx + dz * dz < 0.25f) return openDirection(x, z)
        return kotlin.math.atan2(dx, -dz)   // adelante = (sin a, -cos a)
    }

    /** Mira hacia donde hay más espacio libre, así la primera vista muestra la habitación y no una pared de cerca. */
    private fun openDirection(x: Float, z: Float): Float {
        var best = 0f; var bestD = -1f
        for (k in 0 until 24) {
            val a = (k * Math.PI * 2 / 24).toFloat()
            val fx = kotlin.math.sin(a); val fz = -kotlin.math.cos(a)
            var d = 0f
            while (d < 8f && !walker.collides(x + fx * d, z + fz * d)) d += 0.1f
            if (d > bestD) { bestD = d; best = a }
        }
        return best
    }

    fun setMode(m: ViewMode) { cam.mode = m; scene.showCeiling = false; scene.archAlpha = if (m == ViewMode.ARCH) 0.55f else 0.45f }
    fun showFusedMesh(on: Boolean) { scene.showFused = on }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.07f, 0.09f, 0.12f, 1f)
        scene.init()
        scene.syncParts(data.parts)
        scene.syncWalkable(data.walkable)
        fused?.let { m -> scene.syncChunks(mapOf(0L to m)) }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) { w = width; h = height; GLES30.glViewport(0, 0, w, h) }

    private var lastDraw = 0L
    /** Limita los cuadros por segundo del dibujo: deja CPU al motor y a la interfaz y gasta menos batería. */
    private fun pace(fps: Int) {
        val gap = 1000L / fps; val now = android.os.SystemClock.uptimeMillis()
        val wait = lastDraw + gap - now
        if (wait > 0) Thread.sleep(wait)
        lastDraw = android.os.SystemClock.uptimeMillis()
    }

    override fun onDrawFrame(gl: GL10?) {
        pace(30)
        val now = SystemClock.elapsedRealtime(); val dt = ((now - last) / 1000f).coerceAtMost(0.05f); last = now
        if (cam.mode == ViewMode.FIRST_PERSON && (moveX != 0f || moveY != 0f)) {
            val speed = 1.3f * dt
            val fx = sin(cam.lookYaw); val fz = -cos(cam.lookYaw)
            val dx = (fx * -moveY + cos(cam.lookYaw) * moveX) * speed
            val dz = (fz * -moveY + sin(cam.lookYaw) * moveX) * speed
            val (nx, nz) = walker.move(cam.eye.x, cam.eye.z, dx, dz)
            val moved = (nx - cam.eye.x) * (nx - cam.eye.x) + (nz - cam.eye.z) * (nz - cam.eye.z)
            stepsTaken++; if (moved < (dx * dx + dz * dz) * 0.25f) blockedSteps++
            cam.eye = V3(nx, cam.eye.y, nz)
        } else if (cam.mode != ViewMode.FIRST_PERSON && (moveX != 0f || moveY != 0f)) {
            cam.pan(-moveX * 12f, -moveY * 12f)
        }
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        cam.update(w.toFloat() / h)
        val eyeMarker = if (cam.mode != ViewMode.FIRST_PERSON) personMarker() else null
        scene.draw(cam.vp, null, eyeMarker)
    }

    private fun personMarker(): FloatArray {
        val e = cam.eye; val y0 = data.floorY; val r = 0.18f
        val out = ArrayList<Float>()
        for (k in 0 until 12) {
            val a0 = k * Math.PI.toFloat() / 6; val a1 = (k + 1) * Math.PI.toFloat() / 6
            out += listOf(e.x + r * cos(a0), y0 + 0.02f, e.z + r * sin(a0), e.x + r * cos(a1), y0 + 0.02f, e.z + r * sin(a1))
        }
        out += listOf(e.x, y0, e.z, e.x, y0 + 1.6f, e.z)
        out += listOf(e.x, y0 + 1.6f, e.z, e.x + sin(cam.lookYaw) * 0.5f, y0 + 1.6f, e.z - cos(cam.lookYaw) * 0.5f)
        return out.toFloatArray()
    }

    // ---- gestos
    private val scaleDet = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { if (cam.mode != ViewMode.FIRST_PERSON) cam.zoom(d.scaleFactor); return true }
    })
    private var lx = 0f; private var ly = 0f; private var downX = 0f; private var downY = 0f; private var downT = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDet.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; downX = e.x; downY = e.y; downT = SystemClock.elapsedRealtime() }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.getX(0) - lx; val dy = e.getY(0) - ly; lx = e.getX(0); ly = e.getY(0)
                if (e.pointerCount >= 2 && cam.mode != ViewMode.FIRST_PERSON) cam.pan(dx, dy) else cam.orbit(dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                if (SystemClock.elapsedRealtime() - downT < 250 && kotlin.math.abs(e.x - downX) < 12 && kotlin.math.abs(e.y - downY) < 12) pick(e.x, e.y)
            }
        }
        return true
    }

    /** Toque corto: inspeccionar el mueble o la pared tocada (rayo contra cajas). */
    private fun pick(x: Float, y: Float) {
        val inv = FloatArray(16); if (!Matrix.invertM(inv, 0, cam.vp, 0)) return
        fun unproj(z: Float): V3 {
            val v = floatArrayOf(2f * x / w - 1f, 1f - 2f * y / h, z, 1f); val o = FloatArray(4)
            Matrix.multiplyMV(o, 0, inv, 0, v, 0); return V3(o[0] / o[3], o[1] / o[3], o[2] / o[3])
        }
        val a = unproj(-1f); val b = unproj(1f); val d = (b - a).norm()
        var best: ScenePart? = null; var bt = Float.MAX_VALUE
        for (p in data.parts) {
            if (p.kind == "techo") continue
            val m = p.mesh; if (m.vertexCount == 0) continue
            var lo = floatArrayOf(1e9f, 1e9f, 1e9f); var hi = floatArrayOf(-1e9f, -1e9f, -1e9f)
            for (i in 0 until m.vertexCount) for (k in 0..2) { lo[k] = minOf(lo[k], m.positions[i * 3 + k]); hi[k] = maxOf(hi[k], m.positions[i * 3 + k]) }
            var t0 = 0f; var t1 = 1e9f
            val o = floatArrayOf(a.x, a.y, a.z); val dd = floatArrayOf(d.x, d.y, d.z)
            var ok = true
            for (k in 0..2) {
                if (kotlin.math.abs(dd[k]) < 1e-6f) { if (o[k] < lo[k] || o[k] > hi[k]) ok = false; continue }
                var ta = (lo[k] - o[k]) / dd[k]; var tb = (hi[k] - o[k]) / dd[k]
                if (ta > tb) { val t = ta; ta = tb; tb = t }
                t0 = maxOf(t0, ta); t1 = minOf(t1, tb)
            }
            if (!ok || t0 > t1) continue
            val pri = if (p.kind == "mueble") t0 - 0.3f else t0   // un mueble delante de una pared gana
            if (pri < bt) { bt = pri; best = p }
        }
        scene.highlight = best?.name
        onPick(best)
    }

    fun release() = queueEvent { scene.release() }
}
