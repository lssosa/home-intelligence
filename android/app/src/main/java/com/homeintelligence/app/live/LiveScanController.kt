package com.homeintelligence.app.live

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.homeintelligence.live.DeclaredDims
import com.homeintelligence.live.DepthFrame
import com.homeintelligence.live.Detection2D
import com.homeintelligence.live.LiveReconstructor
import com.homeintelligence.live.ProjectIO
import com.homeintelligence.live.ScanStats
import com.homeintelligence.live.Scene
import com.homeintelligence.live.SceneGeometry
import com.homeintelligence.live.ScenePart
import com.homeintelligence.live.Status
import com.homeintelligence.live.YoloxDetector
import com.homeintelligence.live.transformed
import com.homeintelligence.live.Furniture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Lo que muestra la pantalla de escaneo. */
data class LiveUi(
    val tracking: String = "Iniciando la cámara…", val trackingOk: Boolean = false,
    val stats: ScanStats? = null, val objects: List<String> = emptyList(),
    val fps: Float = 0f, val integrateMs: Long = 0, val detectMs: Long = 0, val depthSource: String = "",
    val warnings: List<String> = emptyList(), val finishing: String? = null, val finishProgress: Float = 0f,
    val savedDir: String? = null, val error: String? = null,
)

/** Un cuadro para el motor y, si hay, la imagen para el detector (ya derecha) con su giro respecto del cuadro. */
class FrameInput(val frame: DepthFrame, val rgbUpright: ByteArray?, val uw: Int, val uh: Int, val rotation: Int)

/**
 * Coordina las tareas del escaneo en vivo sin trabar la interfaz:
 * - fusión y malla: un hilo, cada cuadro que llega mientras está libre (si está ocupado, se descarta el cuadro);
 * - arquitectura y muebles: otro hilo, alrededor de una vez por segundo;
 * - detección de muebles: un tercer hilo, alrededor de una vez cada 1,5 s.
 */
class LiveScanController(private val context: Context, val scanDir: File, val name: String, val roomType: String, val declared: DeclaredDims?) {
    val rec = LiveReconstructor(declared)
    private val ui = MutableStateFlow(LiveUi())
    val state: StateFlow<LiveUi> = ui
    private val integrateExec = Executors.newSingleThreadExecutor { Thread(it, "hi-fusion").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val archExec = Executors.newSingleThreadExecutor { Thread(it, "hi-arquitectura").apply { priority = Thread.MIN_PRIORITY + 1 } }
    private val detectExec = Executors.newSingleThreadExecutor { Thread(it, "hi-deteccion").apply { priority = Thread.MIN_PRIORITY + 1 } }
    private val integrating = AtomicBoolean(false); private val archBusy = AtomicBoolean(false); private val detecting = AtomicBoolean(false)
    private var lastArch = 0L; private var lastDetect = 0L; private var frames = 0; private var t0 = SystemClock.elapsedRealtime()
    @Volatile var previewParts: List<ScenePart> = emptyList(); private set
    @Volatile var trajectoryLine: FloatArray? = null; private set
    @Volatile var finished = false; private set
    private var detector: YoloxDetector? = null
    @Volatile var detectorStatus = "cargando"

    init {
        detectExec.execute {
            detectorStatus = try {
                val bytes = context.assets.open("models/yolox_tiny.onnx").use { it.readBytes() }
                detector = YoloxDetector(bytes, 416, 0.4f, threads = 2); "YOLOX-Tiny"
            } catch (e: Throwable) { Log.e("HiLive", "detector", e); "no disponible: ${e.message}" }
        }
    }

    fun setTracking(text: String, ok: Boolean, depthSource: String, warnings: List<String> = emptyList()) {
        val u = ui.value
        if (u.tracking == text && u.trackingOk == ok && u.depthSource == depthSource && u.warnings == warnings) return
        ui.value = u.copy(tracking = text, trackingOk = ok, depthSource = depthSource, warnings = warnings)
    }
    private var lastUi = 0L
    private var candidatePending: List<String> = emptyList(); private var shownPending: List<String> = emptyList()

    /** Se llama con cada cuadro disponible. Devuelve false si se descartó (el motor estaba ocupado). */
    fun offer(input: FrameInput): Boolean {
        if (finished || !integrating.compareAndSet(false, true)) return false
        integrateExec.execute {
            try {
                val t = SystemClock.elapsedRealtime()
                rec.integrate(input.frame)
                rec.updateMesh()
                frames++
                val now = SystemClock.elapsedRealtime()
                val fps = frames * 1000f / maxOf(1L, now - t0)
                if (now - lastUi > 1000) { lastUi = now; ui.value = ui.value.copy(integrateMs = now - t, fps = fps) }
                trajectoryLine = rec.trajectory().flatMap { listOf(it.position.x, it.position.y, it.position.z) }.toFloatArray()
                if (now - lastArch > 1000 && archBusy.compareAndSet(false, true)) { lastArch = now; archExec.execute { refreshArchitecture() } }
                if (input.rgbUpright != null && detector != null && now - lastDetect > 1500 && detecting.compareAndSet(false, true)) {
                    lastDetect = now; detectExec.execute { detect(input) }
                }
            } catch (e: Throwable) { Log.e("HiLive", "fusion", e); ui.value = ui.value.copy(error = "Error en la fusión: ${e.message}") }
            finally { integrating.set(false) }
        }
        return true
    }

    private fun refreshArchitecture() {
        try {
            rec.updateArchitecture()
            rec.updateObjects()
            val parts = ArrayList<ScenePart>()
            rec.arch?.let { parts += SceneGeometry.architecture(it) { w -> rec.wallColor(w) } }
            for (o in rec.objects) parts += ScenePart("${o.id}_${o.label}", "mueble",
                Furniture.build(o.cls, o.width, o.height, o.depth, o.color).transformed(o.yaw, o.position.x, o.position.y, o.position.z))
            previewParts = parts
            val st = rec.stats()
            // los consejos cambian sólo si el nuevo se mantiene dos actualizaciones seguidas (no titilan)
            if (st.pending == candidatePending || shownPending.isEmpty() || shownPending.any { it.startsWith("Apuntá a una pared") }) shownPending = st.pending
            candidatePending = st.pending
            ui.value = ui.value.copy(stats = st.copy(pending = shownPending), objects = rec.objects.map { "${it.label} · ${"%.1f".format(it.width)} m" })
        } catch (e: Throwable) { Log.e("HiLive", "arquitectura", e) }
        finally { archBusy.set(false) }
    }

    private fun detect(input: FrameInput) {
        try {
            val det = detector ?: return
            val t = SystemClock.elapsedRealtime()
            val dets = det.detect(input.rgbUpright!!, input.uw, input.uh)
            val col = input.frame.color
            // cajas de vuelta a la imagen sin girar (la que usa el motor)
            val mapped = if (col == null) emptyList() else dets.map { unrotate(it, input.uw, input.uh, input.rotation, col.width, col.height) }
            rec.addDetections(input.frame, mapped)
            ui.value = ui.value.copy(detectMs = SystemClock.elapsedRealtime() - t)
        } catch (e: Throwable) { Log.e("HiLive", "deteccion", e) }
        finally { detecting.set(false) }
    }

    /** La imagen derecha salió de girar [rot] veces 90° horario la original (w0 x h0). */
    private fun unrotate(d: Detection2D, uw: Int, uh: Int, rot: Int, w0: Int, h0: Int): Detection2D {
        fun back(x: Float, y: Float): Pair<Float, Float> {
            var px = x; var py = y; var w = uw; var h = uh
            repeat(((rot % 4) + 4) % 4) {
                // inversa de un giro horario: (x, y) en la girada -> (y, w - 1 - x) en la anterior
                val nx = py; val ny = w - 1 - px; px = nx; py = ny; val t = w; w = h; h = t
            }
            return px to py
        }
        val a = back(d.x0, d.y0); val b = back(d.x1, d.y1); val c = back(d.x0, d.y1); val e = back(d.x1, d.y0)
        val xs = listOf(a.first, b.first, c.first, e.first); val ys = listOf(a.second, b.second, c.second, e.second)
        return Detection2D(d.cls, d.score, xs.min().coerceIn(0f, w0 - 1f), ys.min().coerceIn(0f, h0 - 1f), xs.max().coerceIn(0f, w0 - 1f), ys.max().coerceIn(0f, h0 - 1f))
    }

    /** FINALIZAR: espera lo pendiente, consolida, guarda y deja la escena lista para EXPLORE. */
    fun finish(onDone: (File?) -> Unit) {
        if (finished) return
        finished = true
        archExec.execute {
            try {
                integrateExec.submit {}.get()
                ui.value = ui.value.copy(finishing = "Deteniendo la captura", finishProgress = 0.02f)
                val scene: Scene = rec.finish { step, p -> ui.value = ui.value.copy(finishing = step, finishProgress = 0.05f + p * 0.8f) }
                ui.value = ui.value.copy(finishing = "Guardando la reconstrucción en el teléfono", finishProgress = 0.9f)
                ProjectIO.save(scanDir, rec, scene, ScanStore.meta(name, roomType, declared, finished = true))
                ui.value = ui.value.copy(finishing = "Listo", finishProgress = 1f, savedDir = scanDir.absolutePath, stats = rec.stats())
                onDone(scanDir)
            } catch (e: Throwable) {
                Log.e("HiLive", "finalizar", e)
                ui.value = ui.value.copy(error = "No se pudo finalizar: ${e.message}", finishing = null)
                onDone(null)
            }
        }
    }

    fun close() {
        integrateExec.shutdown(); archExec.shutdown()
        detectExec.execute { detector?.close() }; detectExec.shutdown()
    }

    fun estimatedParts(): Int = previewParts.count { it.status == Status.ESTIMATED }
}
