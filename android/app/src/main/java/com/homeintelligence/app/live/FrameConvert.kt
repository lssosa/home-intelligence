package com.homeintelligence.app.live

import android.media.Image
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import com.homeintelligence.live.ColorImage
import com.homeintelligence.live.DepthFrame
import com.homeintelligence.live.Pose
import java.nio.ByteOrder
import kotlin.math.abs

/** Conversión de lo que entrega ARCore (imágenes de Android) a los cuadros del motor en vivo. */
object FrameConvert {
    /** Pose de la cámara física (convención OpenGL) en el orden columna que usa el motor. */
    fun pose(camera: Camera): Pose { val m = FloatArray(16); camera.pose.toMatrix(m, 0); return Pose(m) }

    /** Imagen YUV_420_888 de la cámara a RGB reducido (cada [step] píxeles). */
    fun rgb(img: Image, step: Int): Triple<ByteArray, Int, Int> {
        val w = img.width / step; val h = img.height / step
        val y = img.planes[0]; val u = img.planes[1]; val v = img.planes[2]
        val yb = y.buffer; val ub = u.buffer; val vb = v.buffer
        val out = ByteArray(w * h * 3)
        for (j in 0 until h) {
            val sy = j * step
            for (i in 0 until w) {
                val sx = i * step
                val yy = (yb.get(sy * y.rowStride + sx * y.pixelStride).toInt() and 0xff) - 16
                val ci = (sy / 2) * u.rowStride + (sx / 2) * u.pixelStride
                val uu = (ub.get(ci).toInt() and 0xff) - 128
                val vv = (vb.get((sy / 2) * v.rowStride + (sx / 2) * v.pixelStride).toInt() and 0xff) - 128
                val c = 1.164f * yy
                val o = (j * w + i) * 3
                out[o] = (c + 1.596f * vv).toInt().coerceIn(0, 255).toByte()
                out[o + 1] = (c - 0.392f * uu - 0.813f * vv).toInt().coerceIn(0, 255).toByte()
                out[o + 2] = (c + 2.017f * uu).toInt().coerceIn(0, 255).toByte()
            }
        }
        return Triple(out, w, h)
    }

    /** Profundidad DEPTH16 de ARCore (milímetros) a metros. */
    fun depth(img: Image): Triple<FloatArray, Int, Int> {
        val p = img.planes[0]
        val buf = p.buffer.order(ByteOrder.nativeOrder())
        val w = img.width; val h = img.height
        val out = FloatArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val mm = buf.getShort(j * p.rowStride + i * p.pixelStride).toInt() and 0xffff
            out[j * w + i] = mm / 1000f
        }
        return Triple(out, w, h)
    }

    /** Cuadro del motor a partir de profundidad + color, con los intrínsecos de la imagen de la cámara escalados. */
    fun frame(camera: Camera, depth: Triple<FloatArray, Int, Int>, color: Triple<ByteArray, Int, Int>?, ts: Long): DepthFrame {
        val k = camera.imageIntrinsics
        val iw = k.imageDimensions[0].toFloat(); val ih = k.imageDimensions[1].toFloat()
        val (d, dw, dh) = depth
        val sx = dw / iw; val sy = dh / ih
        val col = color?.let { (rgb, cw, ch) ->
            val cx = cw / iw; val cy = ch / ih
            ColorImage(cw, ch, rgb, k.focalLength[0] * cx, k.focalLength[1] * cy, k.principalPoint[0] * cx, k.principalPoint[1] * cy)
        }
        return DepthFrame(dw, dh, d, null, k.focalLength[0] * sx, k.focalLength[1] * sy, k.principalPoint[0] * sx, k.principalPoint[1] * sy,
            pose(camera), col, ts)
    }

    /**
     * Sin Depth API: profundidad a partir de los planos que ARCore detecta (paredes, piso, techo). Para cada píxel
     * de una grilla chica se busca el plano más cercano que el rayo cruza dentro de su contorno. Son superficies
     * medidas por ARCore, no inventadas; lo que no es plano (muebles) queda sin dato.
     */
    fun planeDepth(frame: Frame, camera: Camera, planes: Collection<Plane>, w: Int = 96, h: Int = 72): Triple<FloatArray, Int, Int> {
        val k = camera.imageIntrinsics
        val iw = k.imageDimensions[0].toFloat(); val ih = k.imageDimensions[1].toFloat()
        val fx = k.focalLength[0] * w / iw; val fy = k.focalLength[1] * h / ih; val cx = k.principalPoint[0] * w / iw; val cy = k.principalPoint[1] * h / ih
        val m = FloatArray(16); camera.pose.toMatrix(m, 0)
        val o = floatArrayOf(m[12], m[13], m[14])
        val ps = planes.filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }.map { pl ->
            val pm = FloatArray(16); pl.centerPose.toMatrix(pm, 0)
            val poly = pl.polygon.let { b -> b.rewind(); FloatArray(b.remaining()).also { b.get(it) } }
            Triple(pm, poly, pl)
        }
        val out = FloatArray(w * h)
        for (j in 0 until h) for (i in 0 until w) {
            val dxc = (i + 0.5f - cx) / fx; val dyc = -(j + 0.5f - cy) / fy
            val dir = floatArrayOf(m[0] * dxc + m[4] * dyc - m[8], m[1] * dxc + m[5] * dyc - m[9], m[2] * dxc + m[6] * dyc - m[10])
            var best = Float.MAX_VALUE
            for ((pm, poly, _) in ps) {
                val nx = pm[4]; val ny = pm[5]; val nz = pm[6]     // eje Y local = normal del plano
                val den = nx * dir[0] + ny * dir[1] + nz * dir[2]
                if (abs(den) < 1e-4f) continue
                val t = (nx * (pm[12] - o[0]) + ny * (pm[13] - o[1]) + nz * (pm[14] - o[2])) / den
                if (t <= 0.1f || t >= best) continue
                val px = o[0] + dir[0] * t - pm[12]; val py = o[1] + dir[1] * t - pm[13]; val pz = o[2] + dir[2] * t - pm[14]
                val lx = pm[0] * px + pm[1] * py + pm[2] * pz; val lz = pm[8] * px + pm[9] * py + pm[10] * pz
                if (inside(poly, lx, lz)) best = t
            }
            if (best < 8f) out[j * w + i] = best   // el rayo tiene componente -1 en Z de cámara: t es la profundidad
        }
        return Triple(out, w, h)
    }

    /**
     * Planos que ARCore sigue (paredes, piso, techo, mesas) como muestras de superficie cada [cell] metros, con su
     * normal. Son medidas del propio ARCore y ayudan donde la profundidad es pobre (paredes lisas, techos blancos).
     */
    fun planeSamples(planes: Collection<Plane>, cell: Float = 0.06f, maxPoints: Int = 40_000): com.homeintelligence.live.Samples {
        val p = ArrayList<Float>(); val n = ArrayList<Float>()
        for (pl in planes) {
            if (pl.trackingState != TrackingState.TRACKING || pl.subsumedBy != null) continue
            if (pl.extentX * pl.extentZ < 0.15f) continue
            val pm = FloatArray(16); pl.centerPose.toMatrix(pm, 0)
            val poly = pl.polygon.let { b -> b.rewind(); FloatArray(b.remaining()).also { b.get(it) } }
            if (poly.size < 6) continue
            var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var z0 = Float.MAX_VALUE; var z1 = -Float.MAX_VALUE
            for (i in 0 until poly.size / 2) { x0 = minOf(x0, poly[i * 2]); x1 = maxOf(x1, poly[i * 2]); z0 = minOf(z0, poly[i * 2 + 1]); z1 = maxOf(z1, poly[i * 2 + 1]) }
            var lx = x0
            while (lx <= x1) {
                var lz = z0
                while (lz <= z1) {
                    if (inside(poly, lx, lz)) {
                        p += pm[0] * lx + pm[8] * lz + pm[12]; p += pm[1] * lx + pm[9] * lz + pm[13]; p += pm[2] * lx + pm[10] * lz + pm[14]
                        n += pm[4]; n += pm[5]; n += pm[6]
                    }
                    lz += cell
                }
                lx += cell
            }
            if (p.size / 3 > maxPoints) break
        }
        return com.homeintelligence.live.Samples(p.toFloatArray(), n.toFloatArray())
    }

    private fun inside(poly: FloatArray, x: Float, z: Float): Boolean {
        var c = false; val n = poly.size / 2
        var jj = n - 1
        for (ii in 0 until n) {
            val xi = poly[ii * 2]; val zi = poly[ii * 2 + 1]; val xj = poly[jj * 2]; val zj = poly[jj * 2 + 1]
            if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) c = !c
            jj = ii
        }
        return c
    }

    /** Gira una imagen RGB 90° en sentido horario [times] veces (para que el detector vea los muebles derechos). */
    fun rotate(rgb: ByteArray, w: Int, h: Int, times: Int): Triple<ByteArray, Int, Int> {
        var src = rgb; var sw = w; var sh = h
        repeat(((times % 4) + 4) % 4) {
            val dst = ByteArray(src.size)
            for (y in 0 until sh) for (x in 0 until sw) {
                val nx = sh - 1 - y; val ny = x
                val si = (y * sw + x) * 3; val di = (ny * sh + nx) * 3
                dst[di] = src[si]; dst[di + 1] = src[si + 1]; dst[di + 2] = src[si + 2]
            }
            src = dst; val t = sw; sw = sh; sh = t
        }
        return Triple(src, sw, sh)
    }
}
