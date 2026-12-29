package com.homeintelligence.live

import java.io.File
import javax.imageio.ImageIO

/**
 * Datos de referencia (Augmented ICL-NUIM livingroom1): fotos, profundidad y la trayectoria real de la cámara.
 * Se usan sólo en las pruebas para alimentar el motor en vivo como lo haría ARCore (pose + profundidad).
 * La profundidad se reduce a 160x120 y se le agrega ruido, para parecerse a la Depth API de ARCore.
 */
class IclDataset(val dir: File) {
    val traj: List<DoubleArray> = File(dir, "livingroom1-traj.txt").readLines().filter { it.isNotBlank() }.chunked(5).map { b ->
        b.drop(1).flatMap { l -> l.trim().split(Regex("\\s+")).map { it.toDouble() } }.toDoubleArray()
    }

    /** Pose mundo <- cámara en convención OpenGL (el dataset usa la de OpenCV: Y abajo, Z adelante). */
    fun pose(i: Int): Pose {
        val r = traj[i].copyOf()
        for (row in 0..2) { r[row * 4 + 1] = -r[row * 4 + 1]; r[row * 4 + 2] = -r[row * 4 + 2] }
        return Pose.fromRowMajor(r)
    }

    fun has(i: Int) = File(dir, "depth/%05d.png".format(i)).exists() || File(dir, "depth_noisy/%05d.png".format(i)).exists()

    fun frame(i: Int, outW: Int = 160, noisy: Boolean = true, withColor: Boolean = true, colorW: Int = 320): DepthFrame {
        val dimg = ImageIO.read(File(dir, (if (noisy && File(dir, "depth_noisy").exists()) "depth_noisy" else "depth") + "/%05d.png".format(i)))
        val W = dimg.width; val H = dimg.height
        val s = W / outW; val outH = H / s
        val raster = dimg.raster
        val depth = FloatArray(outW * outH)
        val px = IntArray(1)
        for (v in 0 until outH) for (u in 0 until outW) {
            raster.getPixel(u * s + s / 2, v * s + s / 2, px)
            depth[v * outW + u] = px[0] / 1000f
        }
        val f = 525f / s
        var color: ColorImage? = null
        if (withColor) {
            val cf = File(dir, "color/%05d.jpg".format(i)).takeIf { it.exists() } ?: File(dir, "color/%05d.png".format(i))
            if (cf.exists()) color = loadColor(cf, colorW)
        }
        return DepthFrame(outW, outH, depth, null, f, f, outW / 2f - 0.5f, outH / 2f - 0.5f, pose(i), color, i * 33_000_000L)
    }

    companion object {
        fun loadColor(f: File, outW: Int): ColorImage {
            val img = ImageIO.read(f)
            val s = img.width.toFloat() / outW; val outH = (img.height / s).toInt()
            val rgb = ByteArray(outW * outH * 3)
            for (v in 0 until outH) for (u in 0 until outW) {
                val p = img.getRGB((u * s).toInt(), (v * s).toInt())
                val i = (v * outW + u) * 3
                rgb[i] = (p shr 16).toByte(); rgb[i + 1] = (p shr 8).toByte(); rgb[i + 2] = p.toByte()
            }
            val fc = 525f / s
            return ColorImage(outW, outH, rgb, fc, fc, outW / 2f - 0.5f, outH / 2f - 0.5f)
        }

        fun locate(): File? {
            val p = System.getProperty("hi.dataset")?.takeIf { it.isNotBlank() } ?: System.getenv("HI_DATASET")
            return p?.let { File(it) }?.takeIf { File(it, "livingroom1-traj.txt").exists() }
        }
    }
}
