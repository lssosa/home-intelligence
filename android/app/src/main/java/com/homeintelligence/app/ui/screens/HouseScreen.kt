package com.homeintelligence.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MeetingRoom
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.capture.CaptureGuide
import com.homeintelligence.app.data.Room
import com.homeintelligence.app.ui.components.EmptyState
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.IconBadge
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SecondaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors

@Composable
fun HouseScreen(
    vm: AppViewModel, houseId: String, onBack: () -> Unit, onAddRoom: () -> Unit, onEditRoom: (String) -> Unit,
    onCapture: (String) -> Unit, onReview: (String) -> Unit, onProcess: (String) -> Unit,
    onResults: (String) -> Unit, onSettings: () -> Unit,
) {
    val houses by vm.houses.collectAsState()
    val export by vm.export.collectAsState()
    val house = houses.firstOrNull { it.id == houseId } ?: return
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Scaffold(topBar = {
        HiTopBar(house.name, onBack) {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("house_menu")) { Icon(Icons.Filled.MoreVert, "Más") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Exportar resultados (ZIP)") }, leadingIcon = { Icon(Icons.Filled.FileDownload, null) },
                    onClick = { menu = false; vm.exportHouse(houseId) }, modifier = Modifier.testTag("export_zip"))
                DropdownMenuItem(text = { Text("Borrar vivienda") }, leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = { menu = false; confirmDelete = true })
            }
        }
    }, containerColor = HiColors.Background) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (export.running || export.message != null || export.error != null) item {
                HiCard(Modifier.testTag("export_status")) {
                    Text(when {
                        export.running -> "Exportando desde la PC…"
                        export.error != null -> export.error!!
                        else -> export.message!!
                    }, style = MaterialTheme.typography.bodyMedium, color = if (export.error != null) HiColors.Error else HiColors.Text)
                    export.file?.let { f ->
                        Spacer(Modifier.height(8.dp))
                        SecondaryButton("Compartir ZIP", {
                            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "application/zip"; putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }, "Compartir exportación"))
                        }, Modifier.fillMaxWidth(), icon = Icons.Filled.Share)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${house.rooms.size} habitaciones · ${house.rooms.sumOf { it.photos.size }} fotos",
                        style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted, modifier = Modifier.weight(1f))
                }
            }
            if (house.rooms.isEmpty()) item {
                EmptyState(Icons.Filled.MeetingRoom, "Sumá la primera habitación",
                    "Cargá su nombre, tipo y medidas aproximadas. Las medidas permiten estimar tamaños reales.",
                    action = { PrimaryButton("Agregar habitación", onAddRoom, Modifier.testTag("add_room"), icon = Icons.Filled.Add) })
            }
            items(house.rooms, key = { it.id }) { r ->
                RoomCard(r, house.rooms, onEdit = { onEditRoom(r.id) }, onCapture = { onCapture(r.id) },
                    onReview = { onReview(r.id) }, onProcess = { onProcess(r.id) }, onResults = { onResults(r.id) })
            }
            if (house.rooms.isNotEmpty()) item {
                SecondaryButton("Agregar habitación", onAddRoom, Modifier.fillMaxWidth().testTag("add_room"), icon = Icons.Filled.Add)
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (confirmDelete) {
        var alsoPc by remember { mutableStateOf(true) }
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("¿Borrar ${house.name}?") },
            text = {
                Column {
                    Text("Se borran las habitaciones, las fotos y los resultados guardados en este teléfono.")
                    if (house.serverProjectId != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(alsoPc, { alsoPc = it })
                        Text("Borrar también los datos en la PC")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteHouse(houseId, alsoPc); onBack() }) { Text("Borrar", color = HiColors.Error) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoomCard(r: Room, all: List<Room>, onEdit: () -> Unit, onCapture: () -> Unit, onReview: () -> Unit,
                     onProcess: () -> Unit, onResults: () -> Unit) {
    val target = CaptureGuide.targetPhotos(r)
    HiCard(Modifier.testTag("room_${r.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.MeetingRoom)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.titleMedium)
                val dims = listOfNotNull(r.widthM, r.lengthM, r.heightM)
                Text(r.type.label + (if (dims.size == 3) " · ${fmt(r.widthM!!)} × ${fmt(r.lengthM!!)} × ${fmt(r.heightM!!)} m" else ""),
                    style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            }
            IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, "Editar", tint = HiColors.TextMuted) }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusChip("${r.photos.size}/$target fotos", if (r.photos.size >= target) Tone.Ok else if (r.photos.isEmpty()) Tone.Neutral else Tone.Info)
            if (r.confirmed) StatusChip("Confirmada", Tone.Ok)
            if (r.processedAt != null) StatusChip("Procesada", Tone.Ok)
        }
        val doors = r.openings.count { it.kind == "door" }
        val windows = r.openings.count { it.kind == "window" }
        val conns = r.connections.mapNotNull { c -> all.firstOrNull { it.id == c.toRoomId }?.name }
        if (doors + windows > 0 || conns.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DoorFront, null, tint = HiColors.TextMuted, modifier = Modifier.padding(end = 6.dp))
                Text(buildString {
                    append("$doors puertas · $windows ventanas")
                    if (conns.isNotEmpty()) append(" · conecta con ${conns.joinToString()}")
                }, style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            }
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionChip("Capturar", Icons.Filled.CameraAlt, onCapture, "capture_${r.name}")
            if (r.photos.isNotEmpty()) ActionChip("Revisar", Icons.Filled.PhotoLibrary, onReview, "review_${r.name}")
            if (r.photos.isNotEmpty()) ActionChip("Procesar", Icons.Filled.Analytics, onProcess, "process_${r.name}")
            if (r.processedAt != null) ActionChip("Resultados", Icons.Filled.Analytics, onResults, "results_${r.name}")
        }
    }
}

@Composable
private fun ActionChip(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit, tag: String) {
    AssistChip(onClick = onClick, label = { Text(text) }, leadingIcon = { Icon(icon, null, Modifier.padding(0.dp)) },
        modifier = Modifier.testTag(tag),
        colors = AssistChipDefaults.assistChipColors(labelColor = HiColors.Text, leadingIconContentColor = HiColors.Accent))
}

fun fmt(v: Double): String = if (v == Math.floor(v)) v.toInt().toString() else String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
