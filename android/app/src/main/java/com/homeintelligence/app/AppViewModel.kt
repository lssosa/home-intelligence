package com.homeintelligence.app

import android.app.Application
import android.content.ContentValues
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.homeintelligence.app.data.AppSettings
import com.homeintelligence.app.data.House
import com.homeintelligence.app.data.Photo
import com.homeintelligence.app.data.Repository
import com.homeintelligence.app.data.Room
import com.homeintelligence.app.net.EngineApi
import com.homeintelligence.app.net.Health
import com.homeintelligence.app.net.Job
import com.homeintelligence.app.net.RoomResults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as CoJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface ConnectionState {
    data object Unknown : ConnectionState
    data object Checking : ConnectionState
    data class Connected(val health: Health) : ConnectionState
    data class Failed(val message: String) : ConnectionState
}

enum class Phase { Idle, Preparing, Uploading, Processing, Downloading, Done, Failed }

data class ProcessState(
    val phase: Phase = Phase.Idle,
    val message: String = "",
    val uploaded: Int = 0,
    val total: Int = 0,
    val job: Job? = null,
    val error: String? = null,
)

data class ExportState(val running: Boolean = false, val message: String? = null, val file: File? = null, val error: String? = null)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = Repository(app)
    val houses = repo.houses
    val settings: StateFlow<AppSettings> = repo.settings

    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Unknown)
    val connection = _connection.asStateFlow()

    private val _process = MutableStateFlow<Map<String, ProcessState>>(emptyMap())
    val process = _process.asStateFlow()

    private val _export = MutableStateFlow(ExportState())
    val export = _export.asStateFlow()

    private val running = mutableMapOf<String, CoJob>()

    init {
        if (repo.settings.value.serverUrl.isNotBlank()) checkConnection()
    }

    fun api(): EngineApi = EngineApi(repo.settings.value.serverUrl)

    fun setServerUrl(url: String) {
        repo.saveSettings(repo.settings.value.copy(serverUrl = EngineApi.normalize(url), lastCheckOk = false))
        _connection.value = ConnectionState.Unknown
    }

    fun checkConnection() {
        val url = repo.settings.value.serverUrl
        if (url.isBlank()) { _connection.value = ConnectionState.Failed("Configurá la dirección de la PC."); return }
        _connection.value = ConnectionState.Checking
        viewModelScope.launch {
            _connection.value = try {
                val h = api().health()
                repo.saveSettings(repo.settings.value.copy(lastCheckOk = true))
                ConnectionState.Connected(h)
            } catch (e: Exception) {
                repo.saveSettings(repo.settings.value.copy(lastCheckOk = false))
                ConnectionState.Failed(friendly(e))
            }
        }
    }

    fun createHouse(name: String): House = repo.createHouse(name)

    fun deleteHouse(houseId: String, alsoOnPc: Boolean) {
        val h = repo.house(houseId) ?: return
        viewModelScope.launch {
            if (alsoOnPc && h.serverProjectId != null && h.serverUrl != null) {
                runCatching { EngineApi(h.serverUrl).deleteProject(h.serverProjectId) }
            }
            withContext(Dispatchers.IO) { repo.deleteHouse(houseId) }
        }
    }

    fun processState(roomId: String) = _process.value[roomId] ?: ProcessState()

    private fun setState(roomId: String, s: ProcessState) {
        _process.value = _process.value + (roomId to s)
    }

    /** Envía la habitación y sus fotos al motor, lanza el procesamiento y sigue el progreso real. */
    fun sendAndProcess(houseId: String, roomId: String) {
        if (running[roomId]?.isActive == true) return
        running[roomId] = viewModelScope.launch {
            val api = api()
            try {
                setState(roomId, ProcessState(Phase.Preparing, "Conectando con la PC…"))
                api.health()
                var house = repo.house(houseId) ?: return@launch
                if (house.serverProjectId == null || house.serverUrl != api.base) {
                    val p = api.createProject(house.name, house.id)
                    house = house.copy(serverProjectId = p.id, serverUrl = api.base,
                        rooms = house.rooms.map { r -> r.copy(serverRoomId = null, photos = r.photos.map { it.copy(serverImageId = null) }) })
                    repo.save(house)
                }
                var room = house.rooms.first { it.id == roomId }
                if (room.serverRoomId == null || room.serverUrl != api.base) {
                    val sr = api.createRoom(house.serverProjectId!!, room, house.rooms)
                    room = room.copy(serverRoomId = sr.id, serverUrl = api.base, photos = room.photos.map { it.copy(serverImageId = null) })
                } else {
                    api.updateRoom(room.serverRoomId!!, house.serverProjectId!!, room, house.rooms)
                }
                repo.upsertRoom(houseId, room)
                val pending = room.photos.filter { it.serverImageId == null }
                var done = room.photos.size - pending.size
                setState(roomId, ProcessState(Phase.Uploading, "Enviando fotos…", done, room.photos.size))
                for (p in pending) {
                    val f = repo.photoFile(houseId, roomId, p)
                    val img = api.uploadImage(room.serverRoomId!!, f, p)
                    repo.updateRoom(houseId, roomId) { r -> r.copy(photos = r.photos.map { if (it.id == p.id) it.copy(serverImageId = img.id) else it }) }
                    done++
                    setState(roomId, ProcessState(Phase.Uploading, "Enviando fotos…", done, room.photos.size))
                }
                var job = api.process(room.serverRoomId!!)
                repo.updateRoom(houseId, roomId) { it.copy(lastJobId = job.id) }
                followJob(houseId, roomId, api, job)
            } catch (e: Exception) {
                setState(roomId, processState(roomId).copy(phase = Phase.Failed, error = friendly(e)))
            }
        }
    }

    private suspend fun followJob(houseId: String, roomId: String, api: EngineApi, start: Job) {
        var job = start
        while (job.status == "queued" || job.status == "running") {
            setState(roomId, ProcessState(Phase.Processing, "Procesando en la PC…", job = job))
            delay(1000)
            job = api.job(job.id)
        }
        if (job.status == "failed") {
            setState(roomId, ProcessState(Phase.Failed, job = job, error = job.error ?: "El procesamiento falló"))
            return
        }
        setState(roomId, ProcessState(Phase.Downloading, "Descargando resultados…", job = job))
        val room = repo.room(houseId, roomId) ?: return
        val raw = api.resultsRaw(room.serverRoomId!!)
        withContext(Dispatchers.IO) { repo.resultsFile(houseId, roomId).writeText(raw) }
        repo.updateRoom(houseId, roomId) { it.copy(processedAt = System.currentTimeMillis()) }
        setState(roomId, ProcessState(Phase.Done, "Procesamiento terminado", job = job))
    }

    fun retry(houseId: String, roomId: String) {
        val room = repo.room(houseId, roomId) ?: return
        val jobId = room.lastJobId
        val st = processState(roomId)
        if (jobId != null && st.job?.status == "failed") {
            running[roomId] = viewModelScope.launch {
                try {
                    val api = api()
                    followJob(houseId, roomId, api, api.retry(jobId))
                } catch (e: Exception) {
                    setState(roomId, ProcessState(Phase.Failed, error = friendly(e)))
                }
            }
        } else sendAndProcess(houseId, roomId)
    }

    /** Vuelve a leer los resultados del servidor (por ejemplo si la app se cerró durante el proceso). */
    fun refreshResults(houseId: String, roomId: String) {
        val room = repo.room(houseId, roomId) ?: return
        val jobId = room.lastJobId ?: return
        val url = room.serverUrl ?: return
        running[roomId] = viewModelScope.launch {
            try {
                val api = EngineApi(url)
                followJob(houseId, roomId, api, api.job(jobId))
            } catch (e: Exception) {
                setState(roomId, ProcessState(Phase.Failed, error = friendly(e)))
            }
        }
    }

    fun results(houseId: String, roomId: String): RoomResults? {
        val f = repo.resultsFile(houseId, roomId)
        if (!f.exists()) return null
        return runCatching { EngineApi("http://x").parseResults(f.readText()) }.getOrNull()
    }

    /** Descarga el ZIP de exportación y lo guarda en Descargas (Android 10+) o en la carpeta de la app. */
    fun exportHouse(houseId: String) {
        val h = repo.house(houseId) ?: return
        val pid = h.serverProjectId
        val url = h.serverUrl
        if (pid == null || url == null) { _export.value = ExportState(error = "Primero procesá al menos una habitación."); return }
        _export.value = ExportState(running = true)
        viewModelScope.launch {
            try {
                val name = "home-intelligence-${h.name.replace(Regex("[^A-Za-z0-9_-]+"), "_")}.zip"
                val tmp = File(getApplication<Application>().cacheDir, "exports/$name")
                EngineApi(url).downloadExport(pid, tmp)
                val where = withContext(Dispatchers.IO) { saveToDownloads(tmp, name) }
                _export.value = ExportState(message = "Exportación guardada en $where", file = tmp)
            } catch (e: Exception) {
                _export.value = ExportState(error = friendly(e))
            }
        }
    }

    fun clearExport() { _export.value = ExportState() }

    private fun saveToDownloads(src: File, name: String): String {
        val ctx = getApplication<Application>()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/HomeIntelligence")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("No se pudo crear el archivo en Descargas")
            ctx.contentResolver.openOutputStream(uri)!!.use { out -> src.inputStream().use { it.copyTo(out) } }
            "Descargas/HomeIntelligence/$name"
        } else {
            val dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!
            val dst = File(dir, name)
            src.copyTo(dst, overwrite = true)
            dst.absolutePath
        }
    }

    fun addPhoto(houseId: String, roomId: String, photo: Photo) =
        repo.updateRoom(houseId, roomId) { r -> r.copy(photos = r.photos + photo, confirmed = false) }

    fun deletePhoto(houseId: String, roomId: String, photoId: String) {
        val room = repo.room(houseId, roomId)
        val photo = room?.photos?.firstOrNull { it.id == photoId }
        if (room?.serverRoomId != null && photo?.serverImageId != null && room.serverUrl != null) {
            viewModelScope.launch { runCatching { EngineApi(room.serverUrl).deleteImage(room.serverRoomId, photo.serverImageId) } }
        }
        repo.deletePhoto(houseId, roomId, photoId)
    }

    fun saveRoom(houseId: String, room: Room) = repo.upsertRoom(houseId, room)

    companion object {
        fun friendly(e: Exception): String = when (e) {
            is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException ->
                "No se pudo conectar con la PC. Revisá que el motor esté abierto y que el teléfono esté en la misma Wi-Fi."
            is java.net.UnknownHostException -> "La dirección de la PC no es válida."
            is IllegalArgumentException -> "La dirección de la PC no es válida."
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
