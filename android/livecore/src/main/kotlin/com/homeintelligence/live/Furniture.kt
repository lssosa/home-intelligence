package com.homeintelligence.live

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Biblioteca de muebles procedurales (la misma del motor 0.2, pasada a Kotlin). Cada modelo recibe ancho (X),
 * alto (Y) y profundidad (Z) y arma sus partes. Marco local: origen en el centro de la base, +Z = frente.
 * Código propio del proyecto: no hay modelos de terceros.
 */
object Furniture {
    private fun rgb(r: Int, g: Int, b: Int) = floatArrayOf(r / 255f, g / 255f, b / 255f)
    private val WOOD = rgb(120, 84, 52); private val WOOD_L = rgb(196, 160, 116); private val METAL = rgb(170, 172, 176)
    private val METAL_D = rgb(60, 62, 66); private val SCREEN = rgb(12, 12, 14); private val PLASTIC = rgb(25, 25, 28)
    private val MATTRESS = rgb(236, 234, 228); private val PILLOW = rgb(245, 245, 242); private val LEAVES = rgb(62, 122, 58)
    private val POT = rgb(176, 98, 62); private val SHADE = rgb(246, 236, 214); private val WHITE = rgb(236, 236, 232)

    /** Clase -> (nombre en español, categoría). */
    val NAMES = mapOf(
        "couch" to "sofá", "bench" to "banco", "chair" to "silla", "dining table" to "mesa", "coffee table" to "mesa baja",
        "desk" to "escritorio", "bed" to "cama", "wardrobe" to "armario", "cabinet" to "aparador", "nightstand" to "mesa de luz",
        "tv" to "televisor", "laptop" to "notebook", "lamp" to "lámpara", "potted plant" to "planta", "refrigerator" to "heladera",
        "oven" to "horno", "microwave" to "microondas",
    )

    fun has(cls: String) = cls in NAMES

    fun build(cls: String, w: Float, h: Float, d: Float, main: FloatArray): MeshData {
        val b = MeshBuilder()
        when (cls) {
            "couch" -> sofa(b, w, h, d, main)
            "chair" -> chair(b, w, h, d, main)
            "dining table", "coffee table" -> table(b, w, h, d, WOOD)
            "bench" -> table(b, w, h, d, WOOD)
            "desk" -> desk(b, w, h, d)
            "bed" -> bed(b, w, h, d)
            "wardrobe" -> wardrobe(b, w, h, d, WOOD_L)
            "cabinet", "nightstand" -> wardrobe(b, w, h, d, WOOD)
            "tv" -> tv(b, w, h, d)
            "lamp" -> lamp(b, w, h, d)
            "potted plant" -> plant(b, w, h, d)
            "refrigerator" -> fridge(b, w, h, d)
            else -> b.box(w, h, d, 0f, h / 2, 0f, main)
        }
        return b.build()
    }

    private fun sofa(b: MeshBuilder, w: Float, h: Float, d: Float, c: FloatArray) {
        val seatH = min(0.45f, h * 0.5f); val armW = min(0.18f, w * 0.1f); val backT = min(0.2f, d * 0.22f)
        val baseH = seatH * 0.55f; val leg = 0.06f
        b.box(w, baseH, d, 0f, leg + baseH / 2, 0f, c)
        val n = if (w > 1.8f) 3 else 2; val cw = (w - 2 * armW) / n
        for (i in 0 until n) b.box(cw * 0.97f, seatH - baseH - leg, d - backT, -w / 2 + armW + cw * (i + 0.5f), leg + baseH + (seatH - baseH - leg) / 2, backT / 2, c)
        b.box(w, h - leg, backT, 0f, leg + (h - leg) / 2, -d / 2 + backT / 2, c)
        val armH = min(h, seatH + 0.2f)
        for (s in intArrayOf(-1, 1)) {
            b.box(armW, armH - leg, d, s * (w / 2 - armW / 2), leg + (armH - leg) / 2, 0f, c)
            for (z in intArrayOf(-1, 1)) b.frustum(0.025f, 0.025f, leg, s * (w / 2 - 0.06f), 0f, z * (d / 2 - 0.06f), METAL_D, 8)
        }
    }

    private fun chair(b: MeshBuilder, w: Float, h: Float, d: Float, c: FloatArray) {
        val seatH = min(0.47f, h * 0.5f); val t = 0.05f; val leg = min(0.04f, w * 0.08f)
        b.box(w, t, d, 0f, seatH, 0f, c)
        b.box(w, h - seatH, t, 0f, seatH + (h - seatH) / 2, -d / 2 + t / 2, c)
        for (sx in intArrayOf(-1, 1)) for (sz in intArrayOf(-1, 1)) b.box(leg, seatH, leg, sx * (w / 2 - leg), seatH / 2, sz * (d / 2 - leg), METAL)
    }

    private fun table(b: MeshBuilder, w: Float, h: Float, d: Float, m: FloatArray) {
        val top = min(0.05f, h * 0.1f); val leg = minOf(0.07f, w * 0.08f, d * 0.12f)
        b.box(w, top, d, 0f, h - top / 2, 0f, m)
        for (sx in intArrayOf(-1, 1)) for (sz in intArrayOf(-1, 1)) b.box(leg, h - top, leg, sx * (w / 2 - leg), (h - top) / 2, sz * (d / 2 - leg), m)
    }

    private fun desk(b: MeshBuilder, w: Float, h: Float, d: Float) {
        val top = 0.035f; val dw = min(0.45f, w * 0.35f)
        b.box(w, top, d, 0f, h - top / 2, 0f, WOOD_L)
        b.box(0.03f, h - top, d, -w / 2 + 0.015f, (h - top) / 2, 0f, WOOD_L)
        b.box(dw, h - top, d * 0.95f, w / 2 - dw / 2, (h - top) / 2, 0f, WOOD_L)
        for (k in 0 until 3) b.box(dw * 0.6f, 0.02f, 0.012f, w / 2 - dw / 2, (h - top) * (k + 0.5f) / 3, d / 2 * 0.95f + 0.006f, METAL)
    }

    private fun bed(b: MeshBuilder, w: Float, h: Float, d: Float) {
        val base = min(0.35f, h * 0.4f); val mat = min(0.22f, h * 0.3f); val head = max(h, base + mat + 0.4f)
        b.box(w, base, d, 0f, base / 2, 0f, WOOD)
        b.box(w * 0.97f, mat, d * 0.97f, 0f, base + mat / 2, 0f, MATTRESS)
        b.box(w, head, 0.06f, 0f, head / 2, -d / 2 + 0.03f, WOOD)
        for (s in intArrayOf(-1, 1)) b.box(w * 0.4f, 0.12f, 0.35f, s * w * 0.22f, base + mat + 0.06f, -d / 2 + 0.3f, PILLOW)
    }

    private fun wardrobe(b: MeshBuilder, w: Float, h: Float, d: Float, m: FloatArray) {
        b.box(w, h, d, 0f, h / 2, 0f, m)
        val n = max(2, (w / 0.5f).roundToInt())
        for (i in 0 until n) {
            val x = -w / 2 + w * (i + 0.5f) / n
            b.box(0.015f, 0.18f, 0.02f, x + 0.06f, h * 0.5f, d / 2 + 0.01f, METAL)
            if (i > 0) b.box(0.004f, h * 0.96f, 0.004f, -w / 2 + w * i / n, h / 2, d / 2 + 0.002f, METAL_D)
        }
    }

    private fun tv(b: MeshBuilder, w: Float, h: Float, d: Float) {
        val pt = min(0.06f, max(0.02f, d * 0.5f))
        if (d > 0.15f) {
            val foot = 0.05f
            b.box(w, h - foot, pt, 0f, foot + (h - foot) / 2, 0f, PLASTIC)
            b.box(w * 0.97f, (h - foot) * 0.94f, 0.004f, 0f, foot + (h - foot) / 2, pt / 2 + 0.002f, SCREEN)
            b.box(w * 0.3f, foot, min(d, 0.25f), 0f, foot / 2, 0f, PLASTIC)
        } else {
            b.box(w, h, pt, 0f, h / 2, 0f, PLASTIC)
            b.box(w * 0.97f, h * 0.94f, 0.004f, 0f, h / 2, pt / 2 + 0.002f, SCREEN)
        }
    }

    private fun lamp(b: MeshBuilder, w: Float, h: Float, d: Float) {
        val r = min(w, d) / 2; val sh = min(0.35f, h * 0.25f)
        if (h > 1.0f) {
            b.frustum(r * 0.6f, r * 0.6f, 0.03f, 0f, 0f, 0f, METAL)
            b.frustum(0.012f, 0.012f, h - sh, 0f, 0f, 0f, METAL, 8)
            b.frustum(r, r * 0.8f, sh, 0f, h - sh, 0f, SHADE)
        } else {
            b.frustum(r * 0.5f, r * 0.35f, h - sh, 0f, 0f, 0f, WHITE)
            b.frustum(r, r * 0.75f, sh, 0f, h - sh, 0f, SHADE)
        }
    }

    private fun plant(b: MeshBuilder, w: Float, h: Float, d: Float) {
        val r = min(w, d) / 2; val pot = min(0.35f, h * 0.3f)
        b.frustum(r * 0.45f, r * 0.6f, pot, 0f, 0f, 0f, POT)
        val rng = Random((w * 1000 + h * 100).toInt())
        repeat(7) {
            val a = rng.nextFloat() * 2 * PI.toFloat(); val rr = rng.nextFloat() * r * 0.5f
            val y = pot + (h - pot) * 0.3f + rng.nextFloat() * max(0.01f, (h - r * 0.3f) - (pot + (h - pot) * 0.3f))
            b.sphere(r * (0.3f + 0.2f * rng.nextFloat()), rr * cos(a), y, rr * sin(a), LEAVES, 6)
        }
    }

    private fun fridge(b: MeshBuilder, w: Float, h: Float, d: Float) {
        b.box(w, h, d, 0f, h / 2, 0f, WHITE)
        b.box(0.02f, 0.3f, 0.03f, w / 2 - 0.08f, h * 0.7f, d / 2 + 0.015f, METAL)
        b.box(w, 0.005f, 0.005f, 0f, h * 0.62f, d / 2 + 0.003f, METAL_D)
    }
}
