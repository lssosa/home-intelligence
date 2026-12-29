package com.homeintelligence.app

import android.content.Context
import android.graphics.BitmapFactory
import com.homeintelligence.app.live.FrameInput
import com.homeintelligence.app.live.FrameSource
import com.homeintelligence.live.ColorImage
import com.homeintelligence.live.DepthFrame
import com.homeintelligence.live.Pose
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Fuente de cuadros grabados con pose y profundidad reales (Augmented ICL-NUIM), sólo para la prueba en el emulador:
 * el emulador no tiene un sensor de profundidad ni un recorrido real. Alimenta exactamente el mismo motor y la misma
 * pantalla que ARCore, a unos 4 cuadros por segundo.
 */
class ReplaySource(private val ctx: Context, private val fps: Float = 4f) : FrameSource {
    override val label = "grabación de prueba"
    @Volatile private var running = false
    @Volatile var done = false; private set
    @Volatile var sent = 0; private set

    override fun start(sink: (FrameInput) -> Boolean) {
        running = true
        thread(name = "replay") {
            val lines = ctx.assets.open("replay/frames.txt").bufferedReader().readLines().filter { it.isNotBlank() }
            for (l in lines) {
                if (!running) break
                val v = l.trim().split(Regex("\\s+"))
                val idx = v[0].toInt()
                val r = v.drop(1).map { it.toDouble() }.toDoubleArray()
                // OpenCV (Y abajo, Z adelante) -> OpenGL (Y arriba, -Z adelante)
                for (row in 0..2) { r[row * 4 + 1] = -r[row * 4 + 1]; r[row * 4 + 2] = -r[row * 4 + 2] }
                val pose = Pose.fromRowMajor(r)
                val raw = ctx.assets.open("replay/%05d.d16".format(idx)).use { it.readBytes() }
                val sb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val depth = FloatArray(160 * 120) { (sb.get(it).toInt() and 0xffff) / 1000f }
                val bmp = ctx.assets.open("replay/%05d.jpg".format(idx)).use { BitmapFactory.decodeStream(it) }
                val px = IntArray(bmp.width * bmp.height); bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val rgb = ByteArray(px.size * 3)
                for (i in px.indices) { rgb[i * 3] = (px[i] shr 16).toByte(); rgb[i * 3 + 1] = (px[i] shr 8).toByte(); rgb[i * 3 + 2] = px[i].toByte() }
                val col = ColorImage(bmp.width, bmp.height, rgb, 262.5f, 262.5f, 159.5f, 119.5f)
                val f = DepthFrame(160, 120, depth, null, 131.25f, 131.25f, 79.5f, 59.5f, pose, col, idx * 33_000_000L)
                // el motor puede estar ocupado: se reintenta para no perder cuadros de la grabación
                var tries = 0
                val input = FrameInput(f, rgb, bmp.width, bmp.height, 0)
                while (running && !sink(input) && tries++ < 100) Thread.sleep(40)
                sent++
                Thread.sleep((1000 / fps).toLong())
            }
            done = true
        }
    }

    override fun stop() { running = false }
}
