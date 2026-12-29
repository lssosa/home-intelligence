package com.homeintelligence.live

/** Imagen en color RGB (3 bytes por píxel), con sus intrínsecos (píxeles, v hacia abajo). */
class ColorImage(
    val width: Int, val height: Int, val rgb: ByteArray,
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
)

/**
 * Un cuadro de profundidad con su pose, tal como llega de ARCore (Depth API) o de otra fuente.
 * depth: metros a lo largo del eje de la cámara (positivo), 0 = sin dato.
 * confidence: 0..255 por píxel (ARCore raw depth) o null.
 */
class DepthFrame(
    val width: Int, val height: Int, val depth: FloatArray, val confidence: ByteArray?,
    val fx: Float, val fy: Float, val cx: Float, val cy: Float,
    val pose: Pose, val color: ColorImage? = null, val timestampNs: Long = 0L,
) {
    /** Punto en coordenadas de cámara (OpenGL: -Z adelante) para el píxel (u, v) con profundidad z. */
    fun camPoint(u: Float, v: Float, z: Float) = V3((u - cx) / fx * z, -(v - cy) / fy * z, -z)

    fun worldPoint(u: Int, v: Int): V3? {
        val z = depth[v * width + u]
        if (z <= 0f) return null
        val c = camPoint(u + 0.5f, v + 0.5f, z)
        return pose.transform(c.x, c.y, c.z)
    }
}

/** Detección 2D de un objeto en una imagen de color (coordenadas de esa imagen). */
data class Detection2D(
    val cls: String, val score: Float,
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
)
