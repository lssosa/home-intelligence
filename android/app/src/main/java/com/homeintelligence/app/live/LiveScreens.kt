package com.homeintelligence.app.live

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.ar.core.Session
import com.homeintelligence.app.ui.components.EmptyState
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.IconBadge
import com.homeintelligence.app.ui.components.InfoRow
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SecondaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors
import com.homeintelligence.live.DeclaredDims
import com.homeintelligence.live.Json
import com.homeintelligence.live.MeshData
import com.homeintelligence.live.ProjectIO
import com.homeintelligence.live.ScenePart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val TYPES = listOf("Living", "Dormitorio", "Cocina", "Baño", "Oficina", "Comedor", "Otro")

/** ROOM SETUP: nombre, tipo y medidas aproximadas (opcionales) de la habitación nueva. */
@Composable
fun LiveSetupScreen(onBack: () -> Unit, onStart: (String) -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("Living") }
    var w by remember { mutableStateOf("") }; var l by remember { mutableStateOf("") }; var h by remember { mutableStateOf("") }
    val caps = remember { ArSupport.basic(ctx) }
    fun num(s: String) = s.replace(',', '.').toFloatOrNull()?.takeIf { it in 0.5f..30f }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HiTopBar("Nueva habitación", onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("live_name"))
            Text("Tipo", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TYPES.forEach { t -> FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t) }) }
            }
            Text("Medidas aproximadas (opcional)", style = MaterialTheme.typography.labelLarge)
            Text("Sólo se usan para ubicar paredes que la cámara no llegue a ver; quedan marcadas como estimadas.",
                style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, v, set) in listOf(Triple("Ancho (m)", w) { s: String -> w = s }, Triple("Largo (m)", l) { s: String -> l = s }, Triple("Alto (m)", h) { s: String -> h = s })) {
                    OutlinedTextField(v, set, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            }
            CapabilitiesCard(caps)
            Spacer(Modifier.height(8.dp))
        }
        PrimaryButton("Abrir el escáner", {
            ActiveScan.clear()
            val dir = ScanStore.newScan(ctx, name.ifBlank { type }, type, DeclaredDims(num(w), num(l), num(h)))
            onStart(dir.name)
        }, Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding().testTag("live_open_scanner"), icon = Icons.Filled.CameraAlt,
            enabled = caps.arcoreOk || LiveSources.testSource != null)
    }
}

@Composable
fun CapabilitiesCard(c: Capabilities) {
    HiCard {
        Text("Capacidades de este teléfono", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        c.lines().forEach { (k, v) -> InfoRow(k, v) }
        c.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = HiColors.Warn) }
        if (!c.arcoreOk) Text("Sin ARCore no se puede escanear en vivo. El modo de fotos con la PC sigue disponible.",
            style = MaterialTheme.typography.bodySmall, color = HiColors.Warn)
    }
}

/** LIVE SCAN: cámara + reconstrucción 3D en vivo, estado del seguimiento, cobertura y objetos. */
@Composable
fun LiveScanScreen(scanId: String, onBack: () -> Unit, onFinished: (String) -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    val saved = remember { ScanStore.get(ctx, scanId) }
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    var error by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    val testSource = LiveSources.testSource

    // sesión de ARCore y controlador (se reusan si volvés a un escaneo en curso)
    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        try {
            if (ActiveScan.scanId != scanId) {
                ActiveScan.clear()
                if (testSource == null) {
                    if (!ArSupport.ensureInstalled(activity, true)) return@LaunchedEffect   // se vuelve después de instalar
                    val s = Session(ctx)
                    val (depth, raw) = ArSupport.configure(s)
                    ActiveScan.session = s; ActiveScan.depthSupported = depth; ActiveScan.rawDepth = raw
                }
                ActiveScan.controller = LiveScanController(ctx.applicationContext, File(ScanStore.root(ctx), scanId), saved?.name ?: "Habitación",
                    saved?.roomType ?: "", saved?.declared)
                ActiveScan.scanId = scanId
            }
            ready = true
        } catch (e: Throwable) { error = "No se pudo iniciar ARCore: ${e.message ?: e.javaClass.simpleName}" }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val controller = ActiveScan.controller
        if (!granted) {
            Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                Text("El escáner necesita la cámara.", color = HiColors.Text)
                PrimaryButton("Dar permiso", { launcher.launch(Manifest.permission.CAMERA) })
            }
        } else if (error != null) {
            Column(Modifier.align(Alignment.Center).padding(24.dp)) { Text(error!!, color = HiColors.Error); SecondaryButton("Volver", onBack) }
        } else if (ready && controller != null) {
            val ui by controller.state.collectAsState()
            val sensorRot = remember { if (testSource != null) 0 else ArSupport.sensorRotation(ctx, runCatching { ActiveScan.session?.cameraConfig?.cameraId }.getOrNull()) }
            var view by remember { mutableStateOf<LiveGlView?>(null) }
            var big3d by remember { mutableStateOf(false) }
            var mode by remember { mutableStateOf(ViewMode.ORBIT) }
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            AndroidView(factory = { c ->
                LiveGlView(c, controller, ActiveScan.session, testSource, ActiveScan.depthSupported || testSource != null, sensorRot).also { v ->
                    view = v
                    runCatching { ActiveScan.session?.resume() }
                    v.startSource()
                }
            }, modifier = Modifier.fillMaxSize().testTag("live_gl"))
            DisposableEffect(lifecycle) {
                val obs = LifecycleEventObserver { _, ev ->
                    when (ev) {
                        Lifecycle.Event.ON_RESUME -> { runCatching { ActiveScan.session?.resume() }; view?.onResume() }
                        Lifecycle.Event.ON_PAUSE -> { view?.onPause(); runCatching { ActiveScan.session?.pause() } }
                        else -> {}
                    }
                }
                lifecycle.addObserver(obs)
                onDispose { lifecycle.removeObserver(obs); view?.onPause(); runCatching { ActiveScan.session?.pause() }; testSource?.stop() }
            }
            // estado arriba
            Column(Modifier.statusBarsPadding().padding(12.dp).fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusChip(ui.tracking, if (ui.trackingOk) Tone.Ok else Tone.Warn, Modifier.testTag("live_tracking"))
                    Spacer(Modifier.width(8.dp))
                    ui.stats?.let { s -> StatusChip("Paredes ${s.wallsMeasured}/${s.walls}", if (s.walls >= 3) Tone.Ok else Tone.Info) }
                }
                Spacer(Modifier.height(6.dp))
                val s = ui.stats
                Panel {
                    Text(if (s == null) "Apuntá a una pared y al piso y mové el teléfono despacio" else
                        "Piso ${if (s.floor) "sí" else "no"} · Techo ${if (s.ceiling) "sí" else "no"} · Aberturas ${s.openings} · Objetos ${s.objects}",
                        color = HiColors.Text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("live_summary"))
                    if (s != null) {
                        Text("Cobertura del piso ${(s.floorCoverage * 100).roundToInt()} % · ${"%.1f".format(s.areaM2)} m² · ${s.triangles / 1000} mil triángulos",
                            color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                        // espacio fijo para dos consejos: el panel no cambia de alto cuando aparecen o se van
                        Column(Modifier.heightIn(min = 36.dp)) {
                            s.pending.take(2).forEach { Text("• $it", color = HiColors.Warn, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
                        }
                    }
                    if (ui.objects.isNotEmpty()) Text("Muebles: " + ui.objects.take(5).joinToString(", "), color = HiColors.Accent, style = MaterialTheme.typography.bodySmall)
                    Text("Profundidad: ${ui.depthSource} · ${ui.integrateMs} ms por cuadro · detector ${controller.detectorStatus}",
                        color = HiColors.TextMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
            // controles abajo
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp).fillMaxWidth()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(big3d, { big3d = !big3d; view?.big3d = big3d }, label = { Text(if (big3d) "Ver cámara" else "Ver 3D grande") },
                        modifier = Modifier.testTag("live_toggle_3d"))
                    for (m in listOf(ViewMode.ORBIT, ViewMode.TOP, ViewMode.ARCH)) FilterChip(mode == m, { mode = m; view?.cam?.mode = m }, label = { Text(m.label) })
                }
                Spacer(Modifier.height(8.dp))
                PrimaryButton("Finalizar escaneo", { controller.finish { dir -> if (dir != null) activity.runOnUiThread { onFinished(scanId) } } },
                    Modifier.fillMaxWidth().testTag("live_finish"), icon = Icons.Filled.CheckCircle, enabled = ui.finishing == null && ui.stats != null)
            }
            ui.finishing?.let { step ->
                Box(Modifier.fillMaxSize().background(Color(0xCC0B0F14)), contentAlignment = Alignment.Center) {
                    HiCard(Modifier.padding(24.dp)) {
                        Text("Finalizando el escaneo", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        Text(step, color = HiColors.TextMuted, modifier = Modifier.testTag("live_finish_step"))
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { ui.finishProgress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            ui.error?.let { Text(it, color = HiColors.Error, modifier = Modifier.align(Alignment.Center).padding(24.dp)) }
        } else {
            Text("Iniciando ARCore…", color = HiColors.Text, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xB30B0F14)).padding(10.dp)) { content() }
}

/** SCAN COMPLETE: resumen honesto de lo que se reconstruyó y lo que quedó incompleto. */
@Suppress("UNCHECKED_CAST")
@Composable
fun ScanCompleteScreen(scanId: String, onBack: () -> Unit, onExplore: () -> Unit, onHome: () -> Unit) {
    val ctx = LocalContext.current
    val s = remember { ScanStore.get(ctx, scanId) }
    val arch = remember { runCatching { Json.parse(File(ScanStore.root(ctx), "$scanId/architecture.json").readText()) as Map<String, Any?> }.getOrNull() }
    val objs = remember { runCatching { Json.parse(File(ScanStore.root(ctx), "$scanId/objects.json").readText()) as List<Map<String, Any?>> }.getOrNull() ?: emptyList() }
    LaunchedEffect(Unit) { if (ActiveScan.scanId == scanId) ActiveScan.clear() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HiTopBar("Escaneo terminado", onBack)
        LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                HiCard(Modifier.testTag("complete_summary")) {
                    Text(s?.name ?: scanId, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    val walls = (arch?.get("walls") as? List<Map<String, Any?>>) ?: emptyList()
                    InfoRow("Paredes", "${walls.count { it["status"] == "medida" }} medidas de ${walls.size}")
                    InfoRow("Piso", ((arch?.get("floor") as? Map<String, Any?>)?.get("status") as? String) ?: "no")
                    InfoRow("Techo", ((arch?.get("ceiling") as? Map<String, Any?>)?.get("status") as? String) ?: "no visto")
                    InfoRow("Superficie", "%.1f m²".format((arch?.get("area_m2") as? Double) ?: 0.0))
                    InfoRow("Alto", (arch?.get("height_m") as? Double)?.let { "%.2f m".format(it) } ?: "—")
                    InfoRow("Aberturas", "${(arch?.get("openings") as? List<*>)?.size ?: 0}")
                    InfoRow("Objetos", "${objs.size}")
                }
            }
            if (s?.pending?.isNotEmpty() == true) item {
                HiCard { Text("Zonas incompletas", style = MaterialTheme.typography.titleMedium); s.pending.forEach { Text("• $it", color = HiColors.Warn) } }
            }
            (arch?.get("notes") as? List<String>)?.takeIf { it.isNotEmpty() }?.let { n -> item {
                HiCard { Text("Notas", style = MaterialTheme.typography.titleMedium); n.forEach { Text("• $it", color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall) } }
            } }
            if (objs.isNotEmpty()) item { SectionTitle("Muebles y objetos") }
            items(objs) { o ->
                val size = (o["size_m"] as? List<Double>)?.joinToString(" × ") { "%.2f".format(it) } ?: "—"
                InfoRow("${o["label"]}", "$size m · ${(o["observations"] as? Double)?.toInt() ?: 0} vistas")
            }
        }
        Column(Modifier.padding(20.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton("Recorrer (EXPLORE)", onExplore, Modifier.fillMaxWidth().testTag("complete_explore"), icon = Icons.Filled.Explore)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("Exportar", { s?.let { share(ctx, it) } }, Modifier.weight(1f), icon = Icons.Filled.Share)
                SecondaryButton("Inicio", onHome, Modifier.weight(1f))
            }
        }
    }
}

private fun share(ctx: android.content.Context, s: SavedScan) {
    val f = ScanStore.exportZip(ctx, s)
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, "Exportar reconstrucción"))
}

/** EXPLORE: recorrer la habitación en el teléfono, sin cámara, sin PC y sin internet. */
@Composable
fun ExploreScreen(scanId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var data by remember { mutableStateOf<Pair<ProjectIO.Loaded, MeshData?>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(scanId) {
        data = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(ScanStore.root(ctx), scanId)
                ProjectIO.readScene(File(dir, "scene.bin")) to ProjectIO.readFused(File(dir, "fused.bin"))
            }.onFailure { err = it.message }.getOrNull()
        }
    }
    var picked by remember { mutableStateOf<ScenePart?>(null) }
    var view by remember { mutableStateOf<ExploreGlView?>(null) }
    var mode by remember { mutableStateOf(ViewMode.FIRST_PERSON) }
    var fused by remember { mutableStateOf(false) }
    var walk by remember { mutableStateOf(false) }
    val d = data
    if (d == null) {
        Box(Modifier.fillMaxSize().background(HiColors.Background)) {
            Text(err ?: "Abriendo la reconstrucción…", color = HiColors.Text, modifier = Modifier.align(Alignment.Center))
        }
        return
    }
    Box(Modifier.fillMaxSize().background(HiColors.Background)) {
        AndroidView(factory = { c -> ExploreGlView(c, d.first, d.second) { p -> picked = p }.also { view = it; it.setMode(ViewMode.FIRST_PERSON) } },
            modifier = Modifier.fillMaxSize().testTag("explore_gl"))
        DisposableEffect(Unit) { onDispose { view?.release() } }
        Column(Modifier.statusBarsPadding().padding(12.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in ViewMode.values()) FilterChip(mode == m, { mode = m; view?.setMode(m) }, label = { Text(m.label) }, modifier = Modifier.testTag("explore_mode_${m.name}"))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(fused, { fused = !fused; view?.showFusedMesh(fused) }, label = { Text("Malla de la cámara") })
                FilterChip(walk, { walk = !walk; view?.scene?.showWalkable = walk }, label = { Text("Transitable") })
                FilterChip(false, onBack, label = { Text("Salir") }, modifier = Modifier.testTag("explore_exit"))
            }
            picked?.let { p ->
                Spacer(Modifier.height(8.dp))
                Panel {
                    Text(p.name.replace('_', ' '), color = HiColors.Text, style = MaterialTheme.typography.titleSmall)
                    p.extras.forEach { (k, v) -> Text("$k: ${if (v is List<*>) v.joinToString(" × ") { x -> if (x is Double) "%.2f".format(x) else "$x" } else if (v is Double) "%.2f".format(v) else v}",
                        color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Joystick(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(28.dp).testTag("explore_joystick")) { x, y -> view?.moveX = x; view?.moveY = y }
        Text(if (mode == ViewMode.FIRST_PERSON) "Joystick: caminar · arrastrá a la derecha para mirar · tocá un mueble para ver sus datos"
            else "Arrastrá para girar · pellizcá para acercar · dos dedos para mover",
            color = HiColors.TextMuted, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp).width(170.dp))
    }
}

/** Joystick virtual: devuelve (x, y) entre -1 y 1 (y negativo = adelante). */
@Composable
fun Joystick(modifier: Modifier = Modifier, onMove: (Float, Float) -> Unit) {
    val radius = 64.dp
    val rpx = with(LocalDensity.current) { radius.toPx() }
    var knob by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(modifier.size(radius * 2).clip(CircleShape).background(Color(0x553D4A5A))
        .pointerInput(Unit) {
            detectDragGestures(onDragEnd = { knob = androidx.compose.ui.geometry.Offset.Zero; onMove(0f, 0f) },
                onDragCancel = { knob = androidx.compose.ui.geometry.Offset.Zero; onMove(0f, 0f) }) { change, drag ->
                change.consume()
                var k = knob + drag
                val len = sqrt(k.x * k.x + k.y * k.y)
                if (len > rpx) k = k * (rpx / len)
                knob = k
                onMove(k.x / rpx, k.y / rpx)
            }
        }, contentAlignment = Alignment.Center) {
        Box(Modifier.offset { IntOffset(knob.x.roundToInt(), knob.y.roundToInt()) }.size(48.dp).clip(CircleShape).background(HiColors.Accent.copy(alpha = 0.85f)))
    }
}

/** MIS RECONSTRUCCIONES: abrir, recorrer, exportar o borrar. */
@Composable
fun ReconstructionsScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onExplore: (String) -> Unit) {
    val ctx = LocalContext.current
    var list by remember { mutableStateOf(ScanStore.list(ctx)) }
    var toDelete by remember { mutableStateOf<SavedScan?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        HiTopBar("Mis reconstrucciones", onBack)
        LazyColumn(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (list.isEmpty()) item { EmptyState(Icons.Filled.ViewInAr, "Todavía no hay reconstrucciones", "Creá una habitación y escaneala con la cámara.") }
            items(list, key = { it.id }) { s ->
                HiCard(onClick = { if (s.finished) onOpen(s.id) }, modifier = Modifier.testTag("scan_${s.name}")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(Icons.Filled.ViewInAr)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.titleMedium)
                            Text(if (s.finished) "${s.wallsMeasured}/${s.walls} paredes · ${s.objects} objetos · ${"%.1f".format(s.areaM2)} m² · ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(s.createdAt))}"
                                else "Sin finalizar", style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                        }
                        if (s.finished) StatusChip("Lista", Tone.Ok) else StatusChip("Incompleta", Tone.Warn)
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (s.finished) {
                            TextButton(onClick = { onExplore(s.id) }) { Text("Recorrer") }
                            TextButton(onClick = { share(ctx, s) }) { Text("Exportar") }
                        }
                        TextButton(onClick = { toDelete = s }) { Text("Borrar", color = HiColors.Error) }
                    }
                }
            }
        }
    }
    toDelete?.let { s ->
        AlertDialog(onDismissRequest = { toDelete = null }, title = { Text("¿Borrar \"${s.name}\"?") },
            text = { Text("Se borra del teléfono la geometría, los muebles y los archivos exportables de esta habitación.") },
            confirmButton = { TextButton(onClick = { ScanStore.delete(ctx, s.id); list = ScanStore.list(ctx); toDelete = null
                Toast.makeText(ctx, "Borrada", Toast.LENGTH_SHORT).show() }) { Text("Borrar", color = HiColors.Error) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } })
    }
}

/** Tarjeta de la pantalla de inicio para el escaneo en vivo. */
@Composable
fun LiveHomeCard(onNew: () -> Unit, onList: () -> Unit, onContinue: (String) -> Unit) {
    val ctx = LocalContext.current
    val count = remember { ScanStore.list(ctx).size }
    val active = ActiveScan.scanId
    HiCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.ViewInAr)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Escaneo en vivo", style = MaterialTheme.typography.titleMedium)
                Text("Mirá cómo se arma tu habitación en 3D mientras movés el teléfono y después recorrela.",
                    style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            }
        }
        Spacer(Modifier.height(10.dp))
        PrimaryButton("Nueva habitación", onNew, Modifier.fillMaxWidth().testTag("live_new"), icon = Icons.Filled.CameraAlt)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("Mis reconstrucciones ($count)", onList, Modifier.weight(1f).testTag("live_list"))
            if (active != null) SecondaryButton("Continuar escaneo", { onContinue(active) }, Modifier.weight(1f).testTag("live_continue"))
        }
    }
}
