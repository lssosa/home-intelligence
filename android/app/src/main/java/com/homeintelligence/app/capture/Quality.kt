package com.homeintelligence.app.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.homeintelligence.app.data.PhotoQuality
import java.io.File
import kotlin.math.max

/**
 * Medición real de nitidez e iluminación sobre una imagen en escala de grises:
 * - nitidez: varianza del laplaciano (4 vecinos) sobre la imagen reducida a ~640 px de ancho;
 * - iluminación: brillo medio y fracción de píxeles casi negros (<16) o quemados (>245).
 * Los umbrales son aproximados y se ajustaron para fotos de interiores.
 */
object QualityMath {
    const val SHARPNESS_MIN = 80.0
    const val DARK_MEAN = 55.0
    const val BRIGHT_MEAN = 205.0
    const val CLIP_FRACTION = 0.18

    fun evaluate(gray: IntArray, w: Int, h: Int): PhotoQuality {
        var sum = 0.0
        var dark = 0
        var bright = 0
        for (v in gray) {
            sum += v
            if (v < 16) dark++
            if (v > 245) bright++
        }
        val n = gray.size.coerceAtLeast(1)
        val mean = sum / n
        var lsum = 0.0
        var lsq = 0.0
        var count = 0
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val c = gray[row + x]
                val lap = (gray[row + x - 1] + gray[row + x + 1] + gray[row - w + x] + gray[row + w + x] - 4 * c).toDouble()
                lsum += lap
                lsq += lap * lap
                count++
            }
        }
        val lm = lsum / max(1, count)
        val variance = lsq / max(1, count) - lm * lm
        val darkF = dark.toDouble() / n
        val brightF = bright.toDouble() / n
        val issues = buildList {
            if (variance < SHARPNESS_MIN) add("borrosa")
            if (mean < DARK_MEAN || darkF > CLIP_FRACTION) add("oscura")
            if (mean > BRIGHT_MEAN || brightF > CLIP_FRACTION) add("sobreexpuesta")
        }
        return PhotoQuality(variance, mean, darkF, brightF, issues)
    }

    /** Analiza un JPEG ya guardado, decodificado a ~640 px de ancho. */
    fun evaluateFile(file: File): PhotoQuality? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 640) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val target = if (bmp.width > 800) Bitmap.createScaledBitmap(bmp, 640, bmp.height * 640 / bmp.width, true) else bmp
        val px = IntArray(target.width * target.height)
        target.getPixels(px, 0, target.width, 0, 0, target.width, target.height)
        val gray = IntArray(px.size) { i ->
            val c = px[i]
            (((c shr 16) and 0xff) * 299 + ((c shr 8) and 0xff) * 587 + (c and 0xff) * 114) / 1000
        }
        return evaluate(gray, target.width, target.height)
    }
}

/** Analizador de cuadros de la vista previa (plano Y de CameraX), limitado a ~4 por segundo. */
class LiveQualityAnalyzer(private val onResult: (PhotoQuality) -> Unit) : ImageAnalysis.Analyzer {
    private var last = 0L
    private var lastIssues: List<String>? = null

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - last < 250) { image.close(); return }
        last = now
        try {
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val step = max(1, image.width / 320)
            val w = image.width / step
            val h = image.height / step
            val gray = IntArray(w * h)
            for (y in 0 until h) {
                val base = y * step * rowStride
                for (x in 0 until w) {
                    gray[y * w + x] = buf.get(base + x * step).toInt() and 0xff
                }
            }
            // Indicador en vivo y aproximado (vista previa reducida a ~320 px). El veredicto que cuenta
            // es el de la foto guardada (evaluateFile) y el del motor en la PC.
            val q = QualityMath.evaluate(gray, w, h)
            // La pantalla sólo muestra si hay problemas: se avisa únicamente cuando eso cambia.
            if (q.issues != lastIssues) {
                lastIssues = q.issues
                onResult(q)
            }
        } catch (_: Throwable) {
        } finally {
            image.close()
        }
    }
}
