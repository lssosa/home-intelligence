package com.homeintelligence.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.capture.CaptureGuide
import com.homeintelligence.app.capture.LiveQualityAnalyzer
import com.homeintelligence.app.capture.OrientationTracker
import com.homeintelligence.app.capture.QualityMath
import com.homeintelligence.app.data.Photo
import com.homeintelligence.app.data.PhotoQuality
import com.homeintelligence.app.data.Repository
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.theme.HiColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private data class CameraParams(val focalMm: Double?, val sensorWidthMm: Double?)

@Composable
fun CaptureScreen(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onReview: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (!granted) {
        Column(Modifier.fillMaxSize().statusBarsPadding().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("La captura necesita permiso de cámara.", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("Las fotos se guardan sólo en este teléfono hasta que las envíes a tu PC.",
                style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Dar permiso", { launcher.launch(Manifest.permission.CAMERA) })
            TextButton(onClick = onBack) { Text("Volver") }
        }
        return
    }
    CameraCapture(vm, houseId, roomId, onBack, onReview)
}

@OptIn(ExperimentalCamera2Interop::class)
@Composable
private fun CameraCapture(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onReview: () -> Unit) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val houses by vm.houses.collectAsState()
    val room = houses.firstOrNull { it.id == houseId }?.rooms?.firstOrNull { it.id == roomId } ?: return
    val tracker = remember { OrientationTracker(ctx) }
    val orientation by tracker.state.collectAsState()
    var live by remember { mutableStateOf<PhotoQuality?>(null) }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var camParams by remember { mutableStateOf(CameraParams(null, null)) }
    var busy by remember { mutableStateOf(false) }
    var lastBad by remember { mutableStateOf<Photo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }

    DisposableEffect(Unit) {
        tracker.start()
        onDispose { tracker.stop(); analysisExecutor.shutdown() }
    }
    LaunchedEffect(Unit) {
        val provider = withContext(Dispatchers.IO) { ProcessCameraProvider.getInstance(ctx).get() }
        // CameraX exige el hilo principal para la vista previa y el enlace con el ciclo de vida.
        withContext(Dispatchers.Main.immediate) {
            val selector = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            val preview = Preview.Builder().setResolutionSelector(selector).build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(selector).build()
            val analysis = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(analysisExecutor, LiveQualityAnalyzer { live = it })
            try {
                provider.unbindAll()
                val cam: Camera = provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
                imageCapture = capture
                val info = Camera2CameraInfo.from(cam.cameraInfo)
                val f = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble()
                val s = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width?.toDouble()
                camParams = CameraParams(f, s)
            } catch (e: Exception) {
                error = "No se pudo abrir la cámara: ${e.message}"
            }
        }
    }

    fun take() {
        val cap = imageCapture ?: return
        if (busy) return
        busy = true
        val o = orientation
        val dir = vm.repo.photosDir(houseId, roomId)
        val id = Repository.newId("photo")
        val file = File(dir, "$id.jpg")
        cap.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    scope.launch {
                        val (q, size) = withContext(Dispatchers.Default) { QualityMath.evaluateFile(file) to readSize(file) }
                        val current = vm.repo.room(houseId, roomId)
                        val photo = Photo(
                            id = id, file = file.name, capturedAt = System.currentTimeMillis(),
                            sequence = (current?.photos?.maxOfOrNull { it.sequence } ?: -1) + 1,
                            width = size.width, height = size.height,
                            yawDeg = o?.yawDeg, pitchDeg = o?.pitchDeg, rollDeg = o?.rollDeg,
                            focalLengthMm = camParams.focalMm, sensorWidthMm = camParams.sensorWidthMm,
                            quality = q, guidance = current?.let { CaptureGuide.instruction(it, it.photos, o?.yawDeg, o?.pitchDeg).title },
                        )
                        vm.addPhoto(houseId, roomId, photo)
                        if (q != null && !q.ok) lastBad = photo
                        busy = false
                    }
                }

                override fun onError(exc: ImageCaptureException) {
                    error = "No se pudo sacar la foto: ${exc.message}"
                    busy = false
                }
            })
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize())

        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.clip(CircleShape).background(Color(0x99000000))) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", tint = Color.White)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(room.name, style = MaterialTheme.typography.titleMedium, color = Color.White)
                    val target = CaptureGuide.targetPhotos(room)
                    Text("${room.photos.size} de ~$target fotos · cobertura ${(CaptureGuide.coverage(room.photos) * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xCCFFFFFF), modifier = Modifier.testTag("capture_progress"))
                }
                CoverageRing(room.photos, orientation?.yawDeg, Modifier.size(64.dp))
            }
            Spacer(Modifier.height(10.dp))
            val ins = CaptureGuide.instruction(room, room.photos, orientation?.yawDeg, orientation?.pitchDeg)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xB30B0F14)).padding(14.dp)) {
                Text(ins.title, style = MaterialTheme.typography.titleMedium, color = HiColors.Accent, modifier = Modifier.testTag("guide_title"))
                Spacer(Modifier.height(2.dp))
                Text(ins.detail, style = MaterialTheme.typography.bodyMedium, color = Color.White)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiveChip("Nitidez", live?.let { if ("borrosa" in it.issues) "baja" else "bien" }, live?.issues?.contains("borrosa") == false)
                    LiveChip("Luz", live?.let { when { "oscura" in it.issues -> "poca"; "sobreexpuesta" in it.issues -> "excesiva"; else -> "bien" } },
                        live?.let { "oscura" !in it.issues && "sobreexpuesta" !in it.issues } ?: false)
                    if (!tracker.available) LiveChip("Orientación", "sin sensor", false)
                }
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, color = HiColors.Error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000)).padding(10.dp))
            }
        }

        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x66000000))
                .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(12.dp)).clickable(enabled = room.photos.isNotEmpty(), onClick = onReview)) {
                room.photos.lastOrNull()?.let { p ->
                    AsyncImage(model = vm.repo.photoFile(houseId, roomId, p), contentDescription = "Última foto",
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(78.dp).clip(CircleShape).border(4.dp, Color.White, CircleShape).padding(7.dp).clip(CircleShape)
                .background(if (busy || imageCapture == null) Color(0x88FFFFFF) else Color.White)
                .clickable(enabled = !busy && imageCapture != null) { take() }.testTag("shutter"),
                contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(Modifier.size(28.dp), color = HiColors.Background, strokeWidth = 3.dp)
                else Icon(Icons.Filled.CameraAlt, "Sacar foto", tint = HiColors.Background)
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(56.dp).clip(CircleShape).background(if (room.photos.isEmpty()) Color(0x66000000) else HiColors.Accent)
                .clickable(enabled = room.photos.isNotEmpty(), onClick = onReview).testTag("capture_done"), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Check, "Revisar fotos", tint = if (room.photos.isEmpty()) Color.White else HiColors.Background)
            }
        }
    }

    lastBad?.let { p ->
        AlertDialog(onDismissRequest = { lastBad = null },
            title = { Text("La foto salió ${p.quality?.issues?.joinToString(" y ")}") },
            text = { Text("Las fotos ${p.quality?.issues?.joinToString(" o ")}s empeoran el reconocimiento y la reconstrucción. Te recomendamos repetirla.") },
            confirmButton = { TextButton(onClick = { vm.deletePhoto(houseId, roomId, p.id); lastBad = null },
                modifier = Modifier.testTag("retake")) { Text("Repetir") } },
            dismissButton = { TextButton(onClick = { lastBad = null }, modifier = Modifier.testTag("keep_photo")) { Text("Conservar") } })
    }
}

private fun readSize(file: File): Size {
    val exif = androidx.exifinterface.media.ExifInterface(file.absolutePath)
    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.absolutePath, o)
    val w = o.outWidth
    val h = o.outHeight
    val rot = exif.rotationDegrees
    return if (rot == 90 || rot == 270) Size(h, w) else Size(w, h)
}

@Composable
private fun LiveChip(label: String, value: String?, good: Boolean) {
    val c = when { value == null -> Color(0x99FFFFFF); good -> HiColors.Ok; else -> HiColors.Warn }
    Row(Modifier.clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.18f)).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(6.dp))
        Text("$label: ${value ?: "…"}", style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

/** Anillo de cobertura: 12 sectores de 30° coloreados si ya tienen foto, y una aguja con el rumbo actual. */
@Composable
fun CoverageRing(photos: List<Photo>, yaw: Double?, modifier: Modifier = Modifier) {
    val covered = CaptureGuide.coveredSectors(photos)
    val next = CaptureGuide.nextTarget(photos, yaw)
    Canvas(modifier.clip(CircleShape).background(Color(0x99000000)).padding(6.dp)) {
        val stroke = size.minDimension * 0.14f
        val inset = stroke / 2
        val arcSize = GSize(size.width - stroke, size.height - stroke)
        for (s in 0 until CaptureGuide.SECTORS) {
            val start = (s * CaptureGuide.SECTOR_DEG - 90).toFloat() + 2f
            drawArc(if (s in covered) HiColors.Accent else Color(0x44FFFFFF), start, (CaptureGuide.SECTOR_DEG - 4).toFloat(),
                useCenter = false, topLeft = Offset(inset, inset), size = arcSize, style = Stroke(stroke))
        }
        val c = Offset(size.width / 2, size.height / 2)
        val r = size.minDimension / 2 - stroke * 1.4f
        next?.let {
            val a = Math.toRadians(it - 90)
            drawCircle(HiColors.Warn, radius = stroke * 0.45f, center = Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()))
        }
        yaw?.let {
            val a = Math.toRadians(it - 90)
            drawLine(Color.White, c, Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()), strokeWidth = stroke * 0.4f)
        }
        drawCircle(Color.White, radius = stroke * 0.3f, center = c)
    }
}
