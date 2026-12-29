package com.homeintelligence.live

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * YOLOX (Apache-2.0, código y pesos de Megvii) con ONNX Runtime (MIT), en el teléfono o en la PC.
 * Entrada cuadrada (416 para YOLOX-Tiny, 640 para S/M), BGR sin normalizar, relleno gris 114 abajo a la derecha.
 */
class YoloxDetector(model: ByteArray, val inputSize: Int, val scoreThreshold: Float = 0.35f, val iou: Float = 0.5f,
                    threads: Int = 2) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(model, OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) })
    private val inputName = session.inputNames.first()
    private val grid: FloatArray; private val stride: FloatArray
    init {
        val g = ArrayList<Float>(); val s = ArrayList<Float>()
        for (st in intArrayOf(8, 16, 32)) { val n = inputSize / st; for (y in 0 until n) for (x in 0 until n) { g += x.toFloat(); g += y.toFloat(); s += st.toFloat() } }
        grid = g.toFloatArray(); stride = s.toFloatArray()
    }

    /** rgb: 3 bytes por píxel (R, G, B). Devuelve cajas en píxeles de esa imagen, sólo clases de una vivienda. */
    fun detect(rgb: ByteArray, w: Int, h: Int): List<Detection2D> {
        val s = inputSize
        val r = min(s.toFloat() / h, s.toFloat() / w)
        val nw = (w * r).toInt(); val nh = (h * r).toInt()
        val blob = FloatArray(3 * s * s) { 114f }
        for (y in 0 until nh) {
            val sy = min(h - 1, (y / r).toInt())
            for (x in 0 until nw) {
                val sx = min(w - 1, (x / r).toInt()); val i = (sy * w + sx) * 3
                blob[0 * s * s + y * s + x] = (rgb[i + 2].toInt() and 0xff).toFloat()   // B
                blob[1 * s * s + y * s + x] = (rgb[i + 1].toInt() and 0xff).toFloat()   // G
                blob[2 * s * s + y * s + x] = (rgb[i].toInt() and 0xff).toFloat()       // R
            }
        }
        val out: Array<Array<FloatArray>>
        OnnxTensor.createTensor(env, FloatBuffer.wrap(blob), longArrayOf(1, 3, s.toLong(), s.toLong())).use { t ->
            session.run(mapOf(inputName to t)).use { res ->
                @Suppress("UNCHECKED_CAST")
                out = res[0].value as Array<Array<FloatArray>>
            }
        }
        val rows = out[0]
        val cand = ArrayList<Detection2D>()
        for (k in rows.indices) {
            val row = rows[k]
            val obj = row[4]
            if (obj < scoreThreshold * 0.5f) continue
            var best = 0; var bs = 0f
            for (c in 5 until row.size) if (row[c] > bs) { bs = row[c]; best = c - 5 }
            val sc = bs * obj
            if (sc < scoreThreshold) continue
            val name = COCO[best]
            if (name !in HOME) continue
            val cx = (row[0] + grid[k * 2]) * stride[k]; val cy = (row[1] + grid[k * 2 + 1]) * stride[k]
            val bw = exp(row[2]) * stride[k]; val bh = exp(row[3]) * stride[k]
            cand += Detection2D(name, sc,
                max(0f, (cx - bw / 2) / r), max(0f, (cy - bh / 2) / r), min(w - 1f, (cx + bw / 2) / r), min(h - 1f, (cy + bh / 2) / r))
        }
        // NMS por clase
        val out2 = ArrayList<Detection2D>()
        for ((_, group) in cand.groupBy { it.cls }) {
            val sorted = group.sortedByDescending { it.score }.toMutableList()
            while (sorted.isNotEmpty()) {
                val a = sorted.removeAt(0); out2 += a
                sorted.removeAll { iou(a, it) > iou }
            }
        }
        return out2.sortedByDescending { it.score }
    }

    private fun iou(a: Detection2D, b: Detection2D): Float {
        val ix = max(0f, min(a.x1, b.x1) - max(a.x0, b.x0)); val iy = max(0f, min(a.y1, b.y1) - max(a.y0, b.y0))
        val inter = ix * iy
        val u = (a.x1 - a.x0) * (a.y1 - a.y0) + (b.x1 - b.x0) * (b.y1 - b.y0) - inter
        return if (u <= 0f) 0f else inter / u
    }

    override fun close() { session.close() }

    companion object {
        val COCO = listOf(
            "person", "bicycle", "car", "motorcycle", "airplane", "bus", "train", "truck", "boat", "traffic light",
            "fire hydrant", "stop sign", "parking meter", "bench", "bird", "cat", "dog", "horse", "sheep", "cow",
            "elephant", "bear", "zebra", "giraffe", "backpack", "umbrella", "handbag", "tie", "suitcase", "frisbee",
            "skis", "snowboard", "sports ball", "kite", "baseball bat", "baseball glove", "skateboard", "surfboard",
            "tennis racket", "bottle", "wine glass", "cup", "fork", "knife", "spoon", "bowl", "banana", "apple",
            "sandwich", "orange", "broccoli", "carrot", "hot dog", "pizza", "donut", "cake", "chair", "couch",
            "potted plant", "bed", "dining table", "toilet", "tv", "laptop", "mouse", "remote", "keyboard",
            "cell phone", "microwave", "oven", "toaster", "sink", "refrigerator", "book", "clock", "vase",
            "scissors", "teddy bear", "hair drier", "toothbrush")
        /** Clases que se reconstruyen como objetos de la vivienda. */
        val HOME = setOf("chair", "couch", "bed", "dining table", "bench", "tv", "laptop", "microwave", "oven", "refrigerator",
            "sink", "toilet", "potted plant", "vase", "bowl", "clock", "book", "bottle", "cup", "teddy bear", "suitcase")
    }
}
