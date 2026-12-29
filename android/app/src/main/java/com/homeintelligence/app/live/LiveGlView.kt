package com.homeintelligence.app.live

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES30
import android.os.SystemClock
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import com.homeintelligence.live.V3
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Fuente de cuadros que no es ARCore. Sólo la usan las pruebas automáticas (grabación con pose y profundidad). */
interface FrameSource {
    val label: String
    /** [sink] devuelve false si el motor estaba ocupado y no tomó el cuadro. */
    fun start(sink: (FrameInput) -> Boolean)
    fun stop()
}

object LiveSources {
    /** Lo fija una prueba instrumentada antes de abrir el escáner; en uso normal es null y se usa ARCore. */
    @Volatile var testSource: FrameSource? = null
}

/**
 * Una sola vista OpenGL para el escaneo: la imagen de la cámara y la reconstrucción 3D, una grande y la otra en un
 * recuadro. La cámara 3D se maneja con los dedos y es independiente del teléfono.
 */
@SuppressLint("ViewConstructor")
class LiveGlView(context: Context, private val controller: LiveScanController, private val session: Session?,
                 private val source: FrameSource?, private val depthSupported: Boolean, private val sensorRot: Int) :
    GLSurfaceView(context), GLSurfaceView.Renderer {

    val cam = ViewCamera()
    val scene = SceneRenderer()
    private val bg = ArBackground()
    private val replayTex = RgbTexture()
    @Volatile var big3d = false
    @Volatile var userMoved = false
    private var w = 1; private var h = 1
    @Volatile private var latestReplay: FrameInput? = null
    private var lastOffer = 0L

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun startSource() {
        source?.start { input -> latestReplay = input; controller.offer(input) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0.043f, 0.059f, 0.078f, 1f)
        bg.init(); scene.init(); replayTex.init()
        session?.setCameraTextureName(bg.textureId)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width; h = height
        GLES30.glViewport(0, 0, width, height)
        session?.setDisplayGeometry(android.view.Surface.ROTATION_0, width, height)
    }

    private fun insetRect(): IntArray { val iw = (w * 0.42f).toInt(); val ih = (h * 0.30f).toInt(); return intArrayOf(w - iw - 24, (h * 0.17f).toInt(), iw, ih) }  // encima de los botones de vista y de Finalizar

    private var badSince = 0L; private var badUntil = 0L; private var lastPlanes = 0L
    private var lastDraw = 0L
    /** Limita los cuadros por segundo del dibujo: deja CPU al motor y a la interfaz y gasta menos batería. */
    private fun pace(fps: Int) {
        val gap = 1000L / fps; val now = android.os.SystemClock.uptimeMillis()
        val wait = lastDraw + gap - now
        if (wait > 0) Thread.sleep(wait)
        lastDraw = android.os.SystemClock.uptimeMillis()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (source != null) pace(15)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        var frame: Frame? = null
        var phone: FloatArray? = null
        if (session != null) {
            try {
                frame = session.update()
                val c = frame.camera
                val src = if (depthSupported) "Depth API de ARCore" else "planos de ARCore"
                val now = SystemClock.uptimeMillis()
                if (c.trackingState == TrackingState.TRACKING) {
                    phone = SceneRenderer.phoneFrustum(FloatArray(16).also { c.pose.toMatrix(it, 0) })
                    badSince = 0L
                    // un aviso que ya apareció queda unos segundos, para que se pueda leer y no titile
                    if (now >= badUntil) controller.setTracking("Siguiendo la cámara", true, src)
                    maybeOffer(frame)
                    if (now - lastPlanes > 1000) { lastPlanes = now; controller.rec.planeSamples = FrameConvert.planeSamples(session.getAllTrackables(Plane::class.java)) }
                } else {
                    if (badSince == 0L) badSince = now
                    // cortes de menos de un segundo no se muestran
                    if (now - badSince > 900) { controller.setTracking(failure(c.trackingFailureReason, c.trackingState), false, src); badUntil = now + 3000 }
                }
            } catch (e: Throwable) { Log.e("HiLive", "update", e) }
        } else latestReplay?.let { phone = SceneRenderer.phoneFrustum(it.frame.pose.m); controller.setTracking("Siguiendo la cámara (${source?.label})", true, source?.label ?: "") }

        // datos nuevos para la vista 3D
        scene.syncChunks(controller.rec.chunks)
        scene.syncParts(controller.previewParts)
        if (!userMoved) SceneRenderer.bounds(controller.previewParts)?.let { (lo, hi) ->
            cam.target = V3((lo.x + hi.x) / 2, (lo.y + hi.y) / 2 * 0.7f, (lo.z + hi.z) / 2)
            cam.dist = maxOf(4f, maxOf(hi.x - lo.x, hi.z - lo.z) * 1.3f)
        }
        val r = insetRect()
        if (big3d) {
            draw3d(0, 0, w, h, phone)
            drawCamera(frame, r[0], r[1], r[2], r[3])
        } else {
            drawCamera(frame, 0, 0, w, h)
            draw3d(r[0], r[1], r[2], r[3], phone)
        }
    }

    private fun drawCamera(frame: Frame?, x: Int, y: Int, cw: Int, ch: Int) {
        GLES30.glViewport(x, y, cw, ch)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST); GLES30.glScissor(x, y, cw, ch)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        if (frame != null) bg.draw(frame) else latestReplay?.frame?.color?.let { replayTex.draw(it.rgb, it.width, it.height, rotateQuarter = sensorRot) }
    }

    private fun draw3d(x: Int, y: Int, vw: Int, vh: Int, phone: FloatArray?) {
        GLES30.glViewport(x, y, vw, vh)
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST); GLES30.glScissor(x, y, vw, vh)
        GLES30.glClearColor(0.07f, 0.09f, 0.12f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glClearColor(0.043f, 0.059f, 0.078f, 1f)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        cam.update(vw.toFloat() / vh)
        scene.draw(cam.vp, controller.trajectoryLine, phone)
    }

    private fun maybeOffer(frame: Frame) {
        val now = System.currentTimeMillis()
        if (now - lastOffer < 120) return            // hasta ~8 cuadros por segundo; el motor descarta si está ocupado
        lastOffer = now
        val c = frame.camera
        val depth: Triple<FloatArray, Int, Int>? = if (depthSupported) {
            try { frame.acquireDepthImage16Bits().use { FrameConvert.depth(it) } } catch (_: NotYetAvailableException) { null }
        } else {
            FrameConvert.planeDepth(frame, c, session!!.getAllTrackables(Plane::class.java))
        }
        if (depth == null) return
        val color = try { frame.acquireCameraImage().use { FrameConvert.rgb(it, 2) } } catch (_: NotYetAvailableException) { null }
        val df = FrameConvert.frame(c, depth, color, frame.timestamp)
        val up = color?.let { FrameConvert.rotate(it.first, it.second, it.third, sensorRot) }
        controller.offer(FrameInput(df, up?.first, up?.second ?: 0, up?.third ?: 0, sensorRot))
    }

    private fun failure(r: TrackingFailureReason, s: TrackingState): String = when (r) {
        TrackingFailureReason.INSUFFICIENT_LIGHT -> "Poca luz: prendé una luz"
        TrackingFailureReason.EXCESSIVE_MOTION -> "Te moviste muy rápido: andá más despacio"
        TrackingFailureReason.INSUFFICIENT_FEATURES -> "Apuntá a algo con más detalle (no a una pared lisa)"
        TrackingFailureReason.CAMERA_UNAVAILABLE -> "La cámara no está disponible"
        TrackingFailureReason.BAD_STATE -> "Seguimiento perdido: volvé a apuntar a una zona ya escaneada"
        else -> if (s == TrackingState.PAUSED) "Mové el teléfono despacio para empezar" else "Seguimiento detenido"
    }

    // ---- gestos en la vista 3D
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean { cam.zoom(d.scaleFactor); userMoved = true; return true }
    })
    private var lx = 0f; private var ly = 0f; private var pointers = 0

    private fun in3d(x: Float, y: Float): Boolean {
        if (big3d) return true
        val r = insetRect(); val top = h - r[1] - r[3]
        return x >= r[0] && x <= r[0] + r[2] && y >= top && y <= top + r[3]
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !in3d(e.x, e.y)) return false
        scale.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lx = e.x; ly = e.y; pointers = 1 }
            MotionEvent.ACTION_POINTER_DOWN -> { pointers = e.pointerCount; lx = e.getX(0); ly = e.getY(0) }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.getX(0) - lx; val dy = e.getY(0) - ly; lx = e.getX(0); ly = e.getY(0)
                if (e.pointerCount >= 2) cam.pan(dx, dy) else if (pointers == 1) cam.orbit(dx, dy)
                userMoved = true
            }
        }
        return true
    }
}

/** Textura RGB común (para mostrar la imagen de una fuente de prueba en lugar de la cámara de ARCore). */
class RgbTexture {
    private var tex = 0; private var prog = 0; private var aPos = 0; private var aTex = 0
    fun init() {
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0); tex = t[0]
        prog = Gl.program(
            "attribute vec2 aPos; attribute vec2 aTex; varying vec2 v; void main(){ gl_Position = vec4(aPos,0.0,1.0); v = aTex; }",
            "precision mediump float; varying vec2 v; uniform sampler2D t; void main(){ gl_FragColor = texture2D(t, v); }")
        aPos = GLES30.glGetAttribLocation(prog, "aPos"); aTex = GLES30.glGetAttribLocation(prog, "aTex")
    }
    fun draw(rgb: ByteArray, w: Int, h: Int, rotateQuarter: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGB, w, h, 0, GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgb))
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(prog)
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        // la imagen está "acostada" como la del sensor: se gira para verla derecha en el teléfono vertical
        val uv = if (rotateQuarter % 2 == 1) floatArrayOf(1f, 1f, 1f, 0f, 0f, 1f, 0f, 0f) else floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(aPos); GLES30.glEnableVertexAttribArray(aTex)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, 0, Gl.floatBuffer(quad))
        GLES30.glVertexAttribPointer(aTex, 2, GLES30.GL_FLOAT, false, 0, Gl.floatBuffer(uv))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos); GLES30.glDisableVertexAttribArray(aTex)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }
}
