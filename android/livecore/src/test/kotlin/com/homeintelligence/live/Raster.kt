package com.homeintelligence.live

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Rasterizador por software (sólo para las pruebas): dibuja mallas con z-buffer y luz simple a un PNG. */
class Raster(val w: Int = 900, val h: Int = 640) {
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    private val zb = FloatArray(w * h) { Float.MAX_VALUE }
    private var view = FloatArray(16); private var f = 1f

    init { val g = img.createGraphics(); g.color = Color(16, 20, 26); g.fillRect(0, 0, w, h); g.dispose() }

    fun lookAt(eye: V3, target: V3, fovDeg: Float = 55f) {
        val fw = (target - eye).norm(); val r = fw.cross(V3.UP).norm(); val u = r.cross(fw)
        view = floatArrayOf(r.x, r.y, r.z, -r.dot(eye), u.x, u.y, u.z, -u.dot(eye), -fw.x, -fw.y, -fw.z, fw.dot(eye))
        f = 1f / tan(Math.toRadians(fovDeg / 2.0).toFloat())
    }

    private fun project(x: Float, y: Float, z: Float): FloatArray? {
        val cx = view[0] * x + view[1] * y + view[2] * z + view[3]
        val cy = view[4] * x + view[5] * y + view[6] * z + view[7]
        val cz = view[8] * x + view[9] * y + view[10] * z + view[11]
        if (cz > -0.05f) return null
        val s = f * h / 2 / -cz
        return floatArrayOf(w / 2 + cx * s, h / 2 - cy * s, -cz)
    }

    fun draw(m: MeshData, tint: FloatArray? = null, alpha: Float = 1f) {
        val light = V3(0.4f, 0.8f, 0.3f).norm()
        for (t in 0 until m.triangleCount) {
            val ia = m.indices[t * 3]; val ib = m.indices[t * 3 + 1]; val ic = m.indices[t * 3 + 2]
            val a = project(m.positions[ia * 3], m.positions[ia * 3 + 1], m.positions[ia * 3 + 2]) ?: continue
            val b = project(m.positions[ib * 3], m.positions[ib * 3 + 1], m.positions[ib * 3 + 2]) ?: continue
            val c = project(m.positions[ic * 3], m.positions[ic * 3 + 1], m.positions[ic * 3 + 2]) ?: continue
            val n = V3(m.normals[ia * 3], m.normals[ia * 3 + 1], m.normals[ia * 3 + 2])
            val sh = 0.45f + 0.55f * abs(n.dot(light))
            val col = tint ?: floatArrayOf(m.colors[ia * 3], m.colors[ia * 3 + 1], m.colors[ia * 3 + 2])
            val rgb = Color(min(1f, col[0] * sh), min(1f, col[1] * sh), min(1f, col[2] * sh)).rgb
            tri(a, b, c, rgb, alpha)
        }
    }

    private fun tri(a: FloatArray, b: FloatArray, c: FloatArray, rgb: Int, alpha: Float) {
        val x0 = max(0, min(a[0], min(b[0], c[0])).toInt()); val x1 = min(w - 1, max(a[0], max(b[0], c[0])).toInt() + 1)
        val y0 = max(0, min(a[1], min(b[1], c[1])).toInt()); val y1 = min(h - 1, max(a[1], max(b[1], c[1])).toInt() + 1)
        val area = (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
        if (abs(area) < 1e-6f || x1 - x0 > w || y1 - y0 > h) return
        for (y in y0..y1) for (x in x0..x1) {
            val px = x + 0.5f; val py = y + 0.5f
            val w0 = ((b[0] - px) * (c[1] - py) - (b[1] - py) * (c[0] - px)) / area
            val w1 = ((c[0] - px) * (a[1] - py) - (c[1] - py) * (a[0] - px)) / area
            val w2 = 1 - w0 - w1
            if (w0 < 0 || w1 < 0 || w2 < 0) continue
            val z = w0 * a[2] + w1 * b[2] + w2 * c[2]
            val i = y * w + x
            if (z >= zb[i]) continue
            if (alpha >= 1f) { zb[i] = z; img.setRGB(x, y, rgb) }
            else {
                val o = img.getRGB(x, y)
                fun mix(s: Int) = (((rgb shr s) and 0xff) * alpha + ((o shr s) and 0xff) * (1 - alpha)).toInt()
                img.setRGB(x, y, (mix(16) shl 16) or (mix(8) shl 8) or mix(0))
            }
        }
    }

    fun text(lines: List<String>) {
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 16); g.color = Color(230, 236, 240)
        lines.forEachIndexed { i, s -> g.drawString(s, 14, 26 + i * 21) }
        g.dispose()
    }

    fun save(f: File) { f.parentFile?.mkdirs(); ImageIO.write(img, "png", f) }
}
