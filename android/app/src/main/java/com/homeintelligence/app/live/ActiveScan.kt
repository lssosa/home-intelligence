package com.homeintelligence.app.live

import com.google.ar.core.Session

/**
 * Escaneo en curso. Vive mientras la app esté abierta: si salís de la pantalla sin finalizar, "Continuar escaneo"
 * vuelve a la misma reconstrucción y ARCore retoma su mapa. Si Android cierra la app, el escaneo sin finalizar se pierde.
 */
object ActiveScan {
    @Volatile var controller: LiveScanController? = null
    @Volatile var session: Session? = null
    @Volatile var depthSupported = false
    @Volatile var rawDepth = false
    @Volatile var scanId: String? = null

    fun clear() {
        controller?.close(); controller = null
        runCatching { session?.close() }; session = null
        scanId = null
    }
}
