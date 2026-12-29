package com.homeintelligence.app.live

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session

/** Qué puede hacer este teléfono (se muestra en pantalla, sin suponer nada). */
data class Capabilities(
    val arcore: String, val arcoreOk: Boolean, val depth: Boolean?, val rawDepth: Boolean?,
    val cores: Int, val ramGb: Float, val device: String, val android: Int, val notes: List<String>,
) {
    fun lines(): List<Pair<String, String>> = listOf(
        "Teléfono" to device, "Android" to "API $android", "Núcleos de CPU" to "$cores", "Memoria" to "%.1f GB".format(ramGb),
        "ARCore" to arcore,
        "Profundidad (Depth API)" to when (depth) { true -> "sí"; false -> "no: se usan los planos de ARCore"; null -> "se comprueba al abrir el escáner" },
        "Profundidad sin suavizar" to when (rawDepth) { true -> "sí"; false -> "no"; null -> "—" },
    )
}

object ArSupport {
    fun basic(ctx: Context): Capabilities {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val av = runCatching { ArCoreApk.getInstance().checkAvailability(ctx) }.getOrNull()
        val (txt, ok) = when {
            av == null -> "no se pudo comprobar" to false
            av.isSupported -> when (av) {
                ArCoreApk.Availability.SUPPORTED_INSTALLED -> "instalado y compatible" to true
                else -> "compatible: falta instalar o actualizar \"Servicios de Google Play para RA\"" to true
            }
            av.isTransient -> "comprobando…" to false
            else -> "este teléfono no es compatible con ARCore" to false
        }
        val notes = ArrayList<String>()
        if (mi.totalMem < 4L * 1024 * 1024 * 1024) notes += "Memoria baja: el escaneo usa una resolución menor."
        return Capabilities(txt, ok, null, null, Runtime.getRuntime().availableProcessors(), mi.totalMem / 1e9f,
            "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.SDK_INT, notes)
    }

    /** Pide instalar ARCore si hace falta. true = listo para crear la sesión. */
    fun ensureInstalled(activity: Activity, userRequested: Boolean): Boolean =
        ArCoreApk.getInstance().requestInstall(activity, userRequested) == ArCoreApk.InstallStatus.INSTALLED

    fun configure(session: Session): Pair<Boolean, Boolean> {
        val cfg = Config(session)
        val depth = session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        val raw = session.isDepthModeSupported(Config.DepthMode.RAW_DEPTH_ONLY)
        cfg.depthMode = if (depth) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
        cfg.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
        cfg.focusMode = Config.FocusMode.AUTO
        cfg.updateMode = Config.UpdateMode.BLOCKING
        cfg.lightEstimationMode = Config.LightEstimationMode.DISABLED
        session.configure(cfg)
        return depth to raw
    }

    /** Giro del sensor de la cámara trasera (para poner derecha la imagen que ve el detector). */
    fun sensorRotation(ctx: Context, cameraId: String?): Int = runCatching {
        val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cameraId ?: cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
        (cm.getCameraCharacteristics(id).get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90) / 90
    }.getOrDefault(1)
}
