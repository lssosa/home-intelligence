package com.homeintelligence.app.capture

import com.homeintelligence.app.data.Photo
import com.homeintelligence.app.data.Room
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Guía de captura pensada para fotogrametría (COLMAP necesita moverse, no sólo girar en el lugar):
 * recorrer la habitación junto a las paredes, apuntando al lado opuesto, con un paso por foto.
 *
 * Lo que se mide de verdad con los sensores del teléfono:
 * - cobertura: sectores de 30° de rumbo (yaw) que ya tienen al menos una foto;
 * - giro entre fotos seguidas: si supera ~35° el solapamiento probablemente sea bajo;
 * - inclinación: si la cámara apunta demasiado arriba o abajo.
 * Lo que NO se puede medir sin ARCore: cuánto se desplazó el usuario. Por eso se indica con texto.
 */
object CaptureGuide {
    const val SECTORS = 12
    const val SECTOR_DEG = 360.0 / SECTORS
    const val MAX_TURN_DEG = 35.0

    fun targetPhotos(room: Room): Int {
        val w = room.widthM
        val l = room.lengthM
        return if (w != null && l != null) (ceil(2 * (w + l) / 0.6).toInt() + 4).coerceIn(12, 60) else 24
    }

    fun coveredSectors(photos: List<Photo>): Set<Int> = photos.mapNotNull { p ->
        p.yawDeg?.let { ((it % 360 + 360) % 360 / SECTOR_DEG).toInt() }
    }.toSet()

    fun coverage(photos: List<Photo>): Double = coveredSectors(photos).size.toDouble() / SECTORS

    fun angleDiff(a: Double, b: Double): Double {
        val d = abs((a - b) % 360.0)
        return if (d > 180) 360 - d else d
    }

    /** Ángulo con signo de a hacia b (positivo = girar a la derecha). */
    fun signedTurn(from: Double, to: Double): Double {
        var d = (to - from) % 360.0
        if (d > 180) d -= 360
        if (d < -180) d += 360
        return d
    }

    /** El próximo sector sin fotos más cercano al rumbo actual, o null si ya está todo cubierto. */
    fun nextTarget(photos: List<Photo>, currentYaw: Double?): Double? {
        val covered = coveredSectors(photos)
        val missing = (0 until SECTORS).filterNot { it in covered }
        if (missing.isEmpty() || currentYaw == null) return null
        return missing.map { it * SECTOR_DEG + SECTOR_DEG / 2 }.minByOrNull { angleDiff(it, currentYaw) }
    }

    data class Instruction(val title: String, val detail: String)

    fun instruction(room: Room, photos: List<Photo>, yaw: Double?, pitch: Double?): Instruction {
        val n = photos.size
        val target = targetPhotos(room)
        if (n == 0) return Instruction(
            "Empezá junto a la puerta",
            "Pegate a una pared y apuntá al lado opuesto de la habitación, con el teléfono a la altura del pecho.")
        if (pitch != null && pitch > 35) return Instruction("Bajá un poco la cámara", "Estás apuntando mucho al techo.")
        if (pitch != null && pitch < -45) return Instruction("Subí un poco la cámara", "Estás apuntando mucho al piso.")
        val last = photos.last().yawDeg
        if (yaw != null && last != null && angleDiff(yaw, last) > MAX_TURN_DEG) {
            val dir = if (signedTurn(yaw, last) > 0) "derecha" else "izquierda"
            return Instruction("Giraste demasiado",
                "Volvé un poco hacia la $dir: entre fotos seguidas conviene girar menos de ${MAX_TURN_DEG.roundToInt()}°.")
        }
        if (n == target / 2) return Instruction("Sacá una foto del piso y una del techo",
            "Inclinate para mostrar dónde se juntan el piso y las paredes, y luego el techo. Sirve para la escala.")
        val next = nextTarget(photos, yaw)
        return if (next != null && yaw != null && n >= 3) {
            val turn = signedTurn(yaw, next)
            if (abs(turn) < SECTOR_DEG / 2) Instruction("Dá un paso al costado y sacá la foto",
                "Este ángulo todavía no tiene fotos. Mantené una parte de la foto anterior en cuadro.")
            else Instruction("Dá un paso y girá ${abs(turn).roundToInt()}° a la ${if (turn > 0) "derecha" else "izquierda"}",
                "Hay una zona de la habitación sin fotos en esa dirección.")
        } else if (n < target) Instruction("Dá un paso al costado (unos 50 cm)",
            "Seguí junto a la pared, apuntando al lado opuesto. Foto ${n + 1} de unas $target.")
        else Instruction("Captura completa", "Podés revisar las fotos o sumar más en zonas con muebles.")
    }
}
