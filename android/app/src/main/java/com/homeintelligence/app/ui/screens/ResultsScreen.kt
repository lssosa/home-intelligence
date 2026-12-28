package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.net.DetectedObject
import com.homeintelligence.app.net.EngineApi
import com.homeintelligence.app.net.RoomResults
import com.homeintelligence.app.ui.components.EmptyState
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.InfoRow
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultsScreen(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onReprocess: () -> Unit) {
    val houses by vm.houses.collectAsState()
    val export by vm.export.collectAsState()
    val room = houses.firstOrNull { it.id == houseId }?.rooms?.firstOrNull { it.id == roomId } ?: return
    val res = remember(room.processedAt) { vm.results(houseId, roomId) }
    var tab by remember { mutableIntStateOf(0) }
    val api = remember(room.serverUrl) { room.serverUrl?.let { EngineApi(it) } }
    val url: (String?) -> String? = { p -> if (p == null || api == null || room.serverRoomId == null) null else api.fileUrl(room.serverRoomId, p) }

    Scaffold(topBar = {
        HiTopBar("Resultados · ${room.name}", onBack) {
            IconButton(onClick = onReprocess) { Icon(Icons.Filled.Refresh, "Procesar de nuevo") }
        }
    }, containerColor = HiColors.Background) { pad ->
        if (res == null) {
            Box(Modifier.padding(pad)) {
                EmptyState(Icons.Filled.ViewInAr, "Sin resultados", "Procesá la habitación para ver los objetos detectados.")
            }
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(pad)) {
            val tabs = listOf("Objetos", "Fotos", "Profundidad", "3D", "Informe")
            PrimaryTabRow(selectedTabIndex = tab, containerColor = HiColors.Background) {
                tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t, maxLines = 1) }, modifier = Modifier.testTag("tab_$i")) }
            }
            when (tab) {
                0 -> ObjectsTab(res, url)
                1 -> PhotosTab(res, url)
                2 -> DepthTab(res, url)
                3 -> CloudTab(res, url)
                else -> ReportTab(res, exportRunning = export.running, exportMsg = export.message ?: export.error) { vm.exportHouse(houseId) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ObjectsTab(res: RoomResults, url: (String?) -> String?) {
    var open by remember { mutableStateOf<DetectedObject?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Spacer(Modifier.height(12.dp))
            HiCard(Modifier.testTag("results_summary")) {
                Row {
                    Metric("${res.summary.objects}", "objetos", Modifier.weight(1f))
                    Metric("${res.summary.detections}", "detecciones", Modifier.weight(1f))
                    Metric("${res.summary.registeredImages}/${res.summary.images}", "fotos en 3D", Modifier.weight(1f))
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    res.summary.categories.forEach { (k, v) -> StatusChip("$k · $v", Tone.Info) }
                    StatusChip(if (res.summary.metricScale) "Escala métrica estimada" else "Sin escala métrica",
                        if (res.summary.metricScale) Tone.Ok else Tone.Warn)
                }
            }
        }
        if (res.objects.isEmpty()) item {
            EmptyState(Icons.Filled.ViewInAr, "No se reconocieron objetos",
                "El detector no encontró muebles ni objetos conocidos en estas fotos.")
        }
        items(res.objects, key = { it.id }) { o ->
            HiCard(onClick = { open = o }, modifier = Modifier.testTag("object_${o.id}")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val c = o.colorRgb?.let { Color(it[0], it[1], it[2]) } ?: HiColors.Outline
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(c))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${o.label}", style = MaterialTheme.typography.titleMedium)
                        Text("${o.category} · ${(o.confidence * 100).roundToInt()}% · ${o.views} ${if (o.views == 1) "foto" else "fotos"}",
                            style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                    }
                    Text(o.id.removePrefix("obj_"), style = MaterialTheme.typography.labelSmall, color = HiColors.TextMuted)
                }
                o.sizeM?.let { s ->
                    Spacer(Modifier.height(6.dp))
                    Text("≈ ${fmt2(s[0])} × ${fmt2(s[1])} × ${fmt2(s[2])} m (ancho × alto × prof.) · confianza ${o.sizeConfidence}",
                        style = MaterialTheme.typography.bodySmall, color = HiColors.Text)
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    open?.let { o ->
        val best = o.observations.maxByOrNull { it.confidence }
        val img = res.images.firstOrNull { it.id == best?.imageId }
        AlertDialog(onDismissRequest = { open = null }, title = { Text(o.label) }, text = {
            Column {
                RemoteImage(url(img?.files?.annotated), Modifier.fillMaxWidth().aspectRatio(0.75f))
                Spacer(Modifier.height(8.dp))
                InfoRow("Clase del modelo", o.cls)
                InfoRow("Confianza", "${(o.confidence * 100).roundToInt()}%")
                InfoRow("Asociación", "${o.association} (${o.views})")
                best?.relativeDepth?.let { InfoRow("Cercanía relativa en la foto", "${(it * 100).roundToInt()}% (100 = lo más cerca)") }
                best?.bearing?.let { InfoRow("Dirección respecto del centro", "${it.horizontalDeg.roundToInt()}° horiz. / ${it.verticalDeg.roundToInt()}° vert.") }
                o.position?.let { p -> InfoRow("Posición (${p.units})", p.xyz.joinToString(" / ") { fmt2(it) }) }
                InfoRow("Medidas", o.sizeM?.let { s -> "${fmt2(s[0])} × ${fmt2(s[1])} × ${fmt2(s[2])} m" } ?: "no disponibles")
            }
        }, confirmButton = { TextButton(onClick = { open = null }) { Text("Cerrar") } })
    }
}

@Composable
private fun Metric(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.headlineSmall, color = HiColors.Accent)
        Text(label, style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
    }
}

@Composable
private fun PhotosTab(res: RoomResults, url: (String?) -> String?) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Spacer(Modifier.height(4.dp)) }
        items(res.images, key = { it.id }) { im ->
            HiCard {
                RemoteImage(url(im.files.annotated), Modifier.fillMaxWidth().aspectRatio(0.75f))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusChip("${im.detections} detecciones", Tone.Info)
                    StatusChip(if (im.inReconstruction) "En la reconstrucción" else "No ubicada en 3D", if (im.inReconstruction) Tone.Ok else Tone.Warn)
                    if (!im.quality.ok) StatusChip(im.quality.issues.joinToString(), Tone.Warn)
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun DepthTab(res: RoomResults, url: (String?) -> String?) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Profundidad estimada con Depth Anything V2 Small. Es relativa: claro = cerca, oscuro = lejos. No es una medición.",
                style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted, modifier = Modifier.padding(top = 12.dp))
        }
        val withDepth = res.images.filter { it.files.depthPreview != null }
        if (withDepth.isEmpty()) item { EmptyState(Icons.Filled.ViewInAr, "Sin mapas de profundidad", "El módulo de profundidad no estaba disponible.") }
        items(withDepth, key = { it.id }) { im ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RemoteImage(url(im.files.annotated), Modifier.weight(1f).aspectRatio(0.75f))
                RemoteImage(url(im.files.depthPreview), Modifier.weight(1f).aspectRatio(0.75f))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun CloudTab(res: RoomResults, url: (String?) -> String?) {
    val pc = res.pointCloud
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Spacer(Modifier.height(4.dp)) }
        if (!res.reconstruction.ok) item {
            HiCard {
                Text("No hubo reconstrucción 3D", style = MaterialTheme.typography.titleMedium, color = HiColors.Warn)
                Spacer(Modifier.height(4.dp))
                Text(res.reconstruction.reason ?: "", style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted)
                Spacer(Modifier.height(4.dp))
                Text("Sugerencia: sacá más fotos moviéndote de costado y manteniendo parte de la foto anterior en cuadro.",
                    style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            }
        }
        pc.preview?.let { p ->
            item { RemoteImage(url(p), Modifier.fillMaxWidth().aspectRatio(1f).testTag("cloud_preview"), ContentScale.Fit) }
        }
        item {
            HiCard {
                Text("Reconstrucción", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                InfoRow("Fotos ubicadas por COLMAP", "${res.reconstruction.registered} de ${res.reconstruction.total}")
                pc.sparse?.let { InfoRow("Nube dispersa (COLMAP)", "${it.points} puntos") }
                pc.dense?.let { InfoRow("Nube densificada (aprox.)", "${it.points} puntos") }
                pc.units?.let { InfoRow("Unidades", it) }
                val scale = res.reconstruction.scale as? JsonObject
                InfoRow("Escala", scale?.get("confidence")?.jsonPrimitive?.content?.let { "estimada, confianza $it" } ?: "no disponible")
                val glb = res.reconstruction.glb as? JsonObject
                val placed = glb?.get("objects_placed")?.jsonPrimitive?.content ?: "0"
                InfoRow("Modelo GLB para Godot", if (glb?.get("ok")?.jsonPrimitive?.content == "true")
                    "habitación + $placed muebles (en la exportación)" else "no generado")
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ReportTab(res: RoomResults, exportRunning: Boolean, exportMsg: String?, onExport: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            PrimaryButton("Exportar resultados (ZIP)", onExport, Modifier.fillMaxWidth().testTag("export_results"),
                icon = Icons.Filled.FileDownload, loading = exportRunning)
            exportMsg?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted,
                    modifier = Modifier.padding(top = 6.dp).testTag("export_message"))
            }
        }
        item { SectionTitle("Recomendaciones de captura") }
        if (res.capture.recommendations.isEmpty()) item {
            Text("Sin observaciones: todas las fotos pasaron el control.", style = MaterialTheme.typography.bodyMedium, color = HiColors.Ok)
        }
        items(res.capture.recommendations.take(20)) { r ->
            Text("Foto ${r.imageIndex + 1}: ${r.action}. ${r.reason.replaceFirstChar { it.uppercase() }}.",
                style = MaterialTheme.typography.bodyMedium)
        }
        item { SectionTitle("Notas del motor") }
        items(res.notes) { n -> Text("• $n", style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted) }
        item {
            SectionTitle("Procesamiento")
            InfoRow("Tiempo en la PC", "${res.summary.processingSeconds.roundToInt()} s")
            InfoRow("Versión del motor", res.engineVersion)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RemoteImage(model: String?, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(HiColors.SurfaceHigh), contentAlignment = Alignment.Center) {
        if (model == null) Text("Sin imagen", color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall)
        else SubcomposeAsyncImage(model = model, contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize(),
            error = { Text("Conectate a la PC para ver la imagen", color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)) },
            loading = { Text("Cargando…", color = HiColors.TextMuted, style = MaterialTheme.typography.bodySmall) })
    }
}

private fun fmt2(v: Double) = String.format(java.util.Locale.US, "%.2f", v)
