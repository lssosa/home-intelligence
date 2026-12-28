package com.homeintelligence.app.net

import com.homeintelligence.app.data.Photo
import com.homeintelligence.app.data.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.addJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
data class Health(
    val status: String,
    val version: String,
    val hostname: String = "",
    @SerialName("lan_addresses") val lanAddresses: List<String> = emptyList(),
    val models: Map<String, Boolean> = emptyMap(),
    val detector: String = "",
    val ready: Boolean = false,
)

@Serializable
data class ServerProject(val id: String, val name: String)

@Serializable
data class ServerRoom(val id: String, val name: String)

@Serializable
data class ServerImage(val id: String, val quality: JsonObject = JsonObject(emptyMap()))

@Serializable
data class JobStage(val key: String, val title: String, val status: String, val detail: String = "")

@Serializable
data class Job(
    val id: String,
    @SerialName("room_id") val roomId: String,
    val status: String,
    val progress: Double = 0.0,
    val stages: List<JobStage> = emptyList(),
    val error: String? = null,
)

@Serializable
data class Bearing(
    @SerialName("horizontal_deg") val horizontalDeg: Double = 0.0,
    @SerialName("vertical_deg") val verticalDeg: Double = 0.0,
    @SerialName("compass_deg") val compassDeg: Double? = null,
)

@Serializable
data class Observation(
    @SerialName("image_id") val imageId: String,
    val bbox: List<Double>,
    val confidence: Double,
    @SerialName("relative_depth") val relativeDepth: Double? = null,
    val bearing: Bearing? = null,
)

@Serializable
data class Position(val space: String, val units: String, val xyz: List<Double>)

@Serializable
data class DetectedObject(
    val id: String,
    @SerialName("class") val cls: String,
    val label: String,
    val category: String,
    val confidence: Double,
    @SerialName("color_rgb") val colorRgb: List<Int>? = null,
    val views: Int = 1,
    val association: String = "",
    val observations: List<Observation> = emptyList(),
    val position: Position? = null,
    @SerialName("size_m") val sizeM: List<Double>? = null,
    @SerialName("size_confidence") val sizeConfidence: String = "no disponible",
)

@Serializable
data class ImageFiles(
    val annotated: String? = null,
    @SerialName("depth_preview") val depthPreview: String? = null,
    @SerialName("depth_map") val depthMap: String? = null,
    val mask: String? = null,
)

@Serializable
data class ImageQuality(
    val sharpness: Double = 0.0,
    val brightness: Double = 0.0,
    val issues: List<String> = emptyList(),
    val ok: Boolean = true,
)

@Serializable
data class ResultImage(
    val id: String,
    val quality: ImageQuality = ImageQuality(),
    val detections: Int = 0,
    @SerialName("in_reconstruction") val inReconstruction: Boolean = false,
    val files: ImageFiles = ImageFiles(),
)

@Serializable
data class Summary(
    val images: Int = 0,
    @SerialName("images_ok") val imagesOk: Int = 0,
    val detections: Int = 0,
    val objects: Int = 0,
    val categories: Map<String, Int> = emptyMap(),
    val reconstruction: String = "no",
    @SerialName("registered_images") val registeredImages: Int = 0,
    @SerialName("metric_scale") val metricScale: Boolean = false,
    val glb: Boolean = false,
    @SerialName("processing_seconds") val processingSeconds: Double = 0.0,
)

@Serializable
data class PointCloudFile(val file: String, val points: Int, val source: String = "")

@Serializable
data class PointCloud(
    val sparse: PointCloudFile? = null,
    val dense: PointCloudFile? = null,
    val preview: String? = null,
    val units: String? = null,
)

@Serializable
data class Recommendation(@SerialName("image_index") val imageIndex: Int, val action: String, val reason: String)

@Serializable
data class CaptureReport(
    val recommendations: List<Recommendation> = emptyList(),
    val coverage: JsonElement? = null,
)

@Serializable
data class Reconstruction(
    val ok: Boolean = false,
    val reason: String? = null,
    val registered: Int = 0,
    val total: Int = 0,
    val scale: JsonElement? = null,
    val glb: JsonElement? = null,
)

@Serializable
data class RoomResults(
    @SerialName("room_id") val roomId: String,
    @SerialName("engine_version") val engineVersion: String = "",
    @SerialName("generated_at") val generatedAt: String = "",
    val summary: Summary = Summary(),
    val images: List<ResultImage> = emptyList(),
    val objects: List<DetectedObject> = emptyList(),
    val capture: CaptureReport = CaptureReport(),
    @SerialName("point_cloud") val pointCloud: PointCloud = PointCloud(),
    val reconstruction: Reconstruction = Reconstruction(),
    val notes: List<String> = emptyList(),
    @SerialName("files_base") val filesBase: String = "",
)

class EngineException(message: String) : IOException(message)

/** Cliente REST del motor que corre en la PC de la misma red Wi-Fi. */
class EngineApi(baseUrl: String) {
    val base = normalize(baseUrl)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val detail = runCatching {
                    json.parseToJsonElement(body).let { (it as JsonObject)["detail"].toString().trim('"') }
                }.getOrNull() ?: body.take(200)
                throw EngineException("Error ${r.code}: $detail")
            }
            body
        }
    }

    private fun url(path: String) = base + path

    suspend fun health(): Health = json.decodeFromString(call(Request.Builder().url(url("/health")).build()))

    suspend fun createProject(name: String, clientId: String): ServerProject {
        val body = buildJsonObject { put("name", name); put("client_id", clientId) }
        return json.decodeFromString(call(Request.Builder().url(url("/projects"))
            .post(body.toString().toRequestBody(jsonType)).build()))
    }

    private fun roomBody(projectId: String, room: Room, allRooms: List<Room>) = buildJsonObject {
        put("project_id", projectId)
        put("name", room.name)
        put("type", room.type.name)
        put("client_id", room.id)
        room.widthM?.let { put("width_m", it) }
        room.lengthM?.let { put("length_m", it) }
        room.heightM?.let { put("height_m", it) }
        putJsonArray("openings") {
            room.openings.forEach { o ->
                addJsonObject {
                    put("kind", o.kind); put("wall", o.wall); put("note", o.note)
                    o.widthM?.let { put("width_m", it) }; o.heightM?.let { put("height_m", it) }
                }
            }
        }
        putJsonArray("connections") {
            room.connections.forEach { c ->
                val other = allRooms.firstOrNull { it.id == c.toRoomId }
                addJsonObject {
                    other?.serverRoomId?.let { put("to_room_id", it) }
                    put("to_room_name", other?.name ?: "")
                    put("via", c.via)
                }
            }
        }
    }

    suspend fun createRoom(projectId: String, room: Room, allRooms: List<Room>): ServerRoom =
        json.decodeFromString(call(Request.Builder().url(url("/rooms"))
            .post(roomBody(projectId, room, allRooms).toString().toRequestBody(jsonType)).build()))

    suspend fun updateRoom(serverRoomId: String, projectId: String, room: Room, allRooms: List<Room>): ServerRoom =
        json.decodeFromString(call(Request.Builder().url(url("/rooms/$serverRoomId"))
            .put(roomBody(projectId, room, allRooms).toString().toRequestBody(jsonType)).build()))

    suspend fun uploadImage(serverRoomId: String, file: File, photo: Photo): ServerImage {
        val meta = buildJsonObject {
            put("sequence", photo.sequence)
            put("captured_at", java.time.Instant.ofEpochMilli(photo.capturedAt).toString())
            photo.focalLengthPx?.let { put("focal_length_px", it) }
            photo.focalLengthMm?.let { put("focal_length_mm", it) }
            photo.sensorWidthMm?.let { put("sensor_width_mm", it) }
            photo.yawDeg?.let { put("yaw_deg", it) }
            photo.pitchDeg?.let { put("pitch_deg", it) }
            photo.rollDeg?.let { put("roll_deg", it) }
            photo.quality?.let { put("device_sharpness", it.sharpness); put("device_brightness", it.brightness) }
            photo.guidance?.let { put("guidance_step", it.take(80)) }
            put("device_model", android.os.Build.MODEL.take(80))
        }
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("meta", meta.toString())
            .build()
        return json.decodeFromString(call(Request.Builder().url(url("/rooms/$serverRoomId/images")).post(body).build()))
    }

    suspend fun deleteImage(serverRoomId: String, imageId: String) {
        call(Request.Builder().url(url("/rooms/$serverRoomId/images/$imageId")).delete().build())
    }

    suspend fun process(serverRoomId: String): Job = json.decodeFromString(call(
        Request.Builder().url(url("/rooms/$serverRoomId/process")).post("{}".toRequestBody(jsonType)).build()))

    suspend fun job(jobId: String): Job = json.decodeFromString(call(Request.Builder().url(url("/jobs/$jobId")).build()))

    suspend fun retry(jobId: String): Job = json.decodeFromString(call(
        Request.Builder().url(url("/jobs/$jobId/retry")).post("{}".toRequestBody(jsonType)).build()))

    suspend fun resultsRaw(serverRoomId: String): String =
        call(Request.Builder().url(url("/rooms/$serverRoomId/results")).build())

    fun parseResults(raw: String): RoomResults = json.decodeFromString(raw)

    fun fileUrl(serverRoomId: String, path: String) = url("/rooms/$serverRoomId/files/$path")

    suspend fun downloadExport(projectId: String, dest: File) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url("/projects/$projectId/export")).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw EngineException("Error ${r.code} al exportar")
            dest.parentFile?.mkdirs()
            dest.outputStream().use { out -> r.body!!.byteStream().copyTo(out) }
        }
        dest
    }

    suspend fun deleteProject(projectId: String) {
        call(Request.Builder().url(url("/projects/$projectId")).delete().build())
    }

    companion object {
        fun normalize(input: String): String {
            var s = input.trim().trimEnd('/')
            if (s.isEmpty()) return s
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
            val hostPart = s.substringAfter("://")
            if (!hostPart.contains(":")) s = "$s:8765"
            return s
        }
    }
}
