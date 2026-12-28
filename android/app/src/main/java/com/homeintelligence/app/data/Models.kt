package com.homeintelligence.app.data

import kotlinx.serialization.Serializable

@Serializable
enum class RoomType(val label: String) {
    living("Living"), bedroom("Dormitorio"), kitchen("Cocina"), bathroom("Baño"),
    dining("Comedor"), office("Oficina"), hallway("Pasillo"), laundry("Lavadero"),
    garage("Garaje"), balcony("Balcón"), other("Otro")
}

@Serializable
data class Opening(
    val kind: String, // "door" | "window"
    val wall: String = "",
    val widthM: Double? = null,
    val heightM: Double? = null,
    val note: String = "",
)

@Serializable
data class Connection(
    val toRoomId: String,
    val via: String = "door", // door | opening | stairs | other
)

@Serializable
data class PhotoQuality(
    val sharpness: Double,
    val brightness: Double,
    val darkFraction: Double,
    val brightFraction: Double,
    val issues: List<String>,
) {
    val ok: Boolean get() = issues.isEmpty()
}

@Serializable
data class Photo(
    val id: String,
    val file: String,
    val capturedAt: Long,
    val sequence: Int,
    val width: Int,
    val height: Int,
    val yawDeg: Double? = null,
    val pitchDeg: Double? = null,
    val rollDeg: Double? = null,
    val focalLengthPx: Double? = null,
    val focalLengthMm: Double? = null,
    val sensorWidthMm: Double? = null,
    val quality: PhotoQuality? = null,
    val guidance: String? = null,
    val serverImageId: String? = null,
)

@Serializable
data class Room(
    val id: String,
    val name: String,
    val type: RoomType = RoomType.other,
    val widthM: Double? = null,
    val lengthM: Double? = null,
    val heightM: Double? = null,
    val openings: List<Opening> = emptyList(),
    val connections: List<Connection> = emptyList(),
    val photos: List<Photo> = emptyList(),
    val confirmed: Boolean = false,
    val serverRoomId: String? = null,
    val serverUrl: String? = null,
    val lastJobId: String? = null,
    val processedAt: Long? = null,
)

@Serializable
data class House(
    val id: String,
    val name: String,
    val createdAt: Long,
    val rooms: List<Room> = emptyList(),
    val serverProjectId: String? = null,
    val serverUrl: String? = null,
)

@Serializable
data class AppSettings(
    val serverUrl: String = "",
    val lastCheckOk: Boolean = false,
)
