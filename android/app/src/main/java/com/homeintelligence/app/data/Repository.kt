package com.homeintelligence.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Almacenamiento local en el teléfono (archivos JSON y fotos en la memoria privada de la app).
 * Nada se sube a ningún lado salvo cuando el usuario envía fotos al motor de su propia PC.
 */
class Repository(context: Context) {
    private val root = File(context.filesDir, "houses").apply { mkdirs() }
    private val settingsFile = File(context.filesDir, "settings.json")
    val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    private val _houses = MutableStateFlow(loadAll())
    val houses: StateFlow<List<House>> = _houses.asStateFlow()

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun houseFile(id: String) = File(File(root, id), "house.json")

    private fun loadAll(): List<House> = root.listFiles()?.mapNotNull { dir ->
        val f = File(dir, "house.json")
        if (f.exists()) runCatching { json.decodeFromString<House>(f.readText()) }.getOrNull() else null
    }?.sortedByDescending { it.createdAt } ?: emptyList()

    private fun loadSettings(): AppSettings =
        if (settingsFile.exists()) runCatching { json.decodeFromString<AppSettings>(settingsFile.readText()) }
            .getOrDefault(AppSettings()) else AppSettings()

    fun saveSettings(s: AppSettings) {
        settingsFile.writeText(json.encodeToString(s))
        _settings.value = s
    }

    fun house(id: String): House? = _houses.value.firstOrNull { it.id == id }

    fun room(houseId: String, roomId: String): Room? = house(houseId)?.rooms?.firstOrNull { it.id == roomId }

    @Synchronized
    fun save(house: House) {
        val f = houseFile(house.id)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, "house.json.tmp")
        tmp.writeText(json.encodeToString(house))
        tmp.renameTo(f)
        _houses.value = (_houses.value.filterNot { it.id == house.id } + house).sortedByDescending { it.createdAt }
    }

    fun createHouse(name: String): House {
        val h = House(id = newId("house"), name = name.trim(), createdAt = System.currentTimeMillis())
        save(h)
        return h
    }

    fun deleteHouse(id: String) {
        File(root, id).deleteRecursively()
        _houses.value = _houses.value.filterNot { it.id == id }
    }

    fun updateRoom(houseId: String, roomId: String, change: (Room) -> Room) {
        val h = house(houseId) ?: return
        save(h.copy(rooms = h.rooms.map { if (it.id == roomId) change(it) else it }))
    }

    fun upsertRoom(houseId: String, room: Room) {
        val h = house(houseId) ?: return
        val exists = h.rooms.any { it.id == room.id }
        save(h.copy(rooms = if (exists) h.rooms.map { if (it.id == room.id) room else it } else h.rooms + room))
    }

    fun deleteRoom(houseId: String, roomId: String) {
        val h = house(houseId) ?: return
        File(root, "$houseId/rooms/$roomId").deleteRecursively()
        save(h.copy(rooms = h.rooms.filterNot { it.id == roomId }
            .map { r -> r.copy(connections = r.connections.filterNot { it.toRoomId == roomId }) }))
    }

    fun photosDir(houseId: String, roomId: String): File =
        File(root, "$houseId/rooms/$roomId/photos").apply { mkdirs() }

    fun photoFile(houseId: String, roomId: String, photo: Photo): File = File(photosDir(houseId, roomId), photo.file)

    fun resultsFile(houseId: String, roomId: String): File = File(root, "$houseId/rooms/$roomId/results.json")

    fun deletePhoto(houseId: String, roomId: String, photoId: String) {
        updateRoom(houseId, roomId) { r ->
            r.photos.firstOrNull { it.id == photoId }?.let { File(photosDir(houseId, roomId), it.file).delete() }
            r.copy(photos = r.photos.filterNot { it.id == photoId }, confirmed = false)
        }
    }

    companion object {
        fun newId(prefix: String) = prefix + "_" + UUID.randomUUID().toString().replace("-", "").take(12)
    }
}
