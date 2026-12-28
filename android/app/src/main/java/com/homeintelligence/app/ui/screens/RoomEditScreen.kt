package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoorFront
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Window
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.data.Connection
import com.homeintelligence.app.data.Opening
import com.homeintelligence.app.data.Repository
import com.homeintelligence.app.data.Room
import com.homeintelligence.app.data.RoomType
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SecondaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.theme.HiColors

private fun parseM(s: String): Double? = s.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it < 100 }
private fun showM(v: Double?) = v?.let { fmt(it) } ?: ""

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoomEditScreen(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onSavedNew: (String) -> Unit) {
    val house = vm.repo.house(houseId) ?: return
    val existing = house.rooms.firstOrNull { it.id == roomId }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var type by remember { mutableStateOf(existing?.type ?: RoomType.living) }
    var w by remember { mutableStateOf(showM(existing?.widthM)) }
    var l by remember { mutableStateOf(showM(existing?.lengthM)) }
    var h by remember { mutableStateOf(showM(existing?.heightM ?: 2.6)) }
    val openings = remember { mutableStateListOf<Opening>().apply { addAll(existing?.openings ?: emptyList()) } }
    val connections = remember { mutableStateListOf<Connection>().apply { addAll(existing?.connections ?: emptyList()) } }
    var addOpening by remember { mutableStateOf<String?>(null) }
    val others = house.rooms.filter { it.id != roomId }
    val dimsError = listOf(w, l, h).any { it.isNotBlank() && parseM(it) == null }

    Scaffold(topBar = { HiTopBar(if (existing == null) "Nueva habitación" else "Editar habitación", onBack) },
        containerColor = HiColors.Background) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding().padding(horizontal = 20.dp).verticalScroll(rememberScrollState())) {
            OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true,
                placeholder = { Text("Ej.: Living") }, modifier = Modifier.fillMaxWidth().testTag("room_name"))
            SectionTitle("Tipo")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RoomType.entries.forEach { t ->
                    FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.label) },
                        modifier = Modifier.testTag("type_${t.name}"))
                }
            }
            SectionTitle("Medidas aproximadas (metros)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DimField("Ancho", w, { w = it }, Modifier.weight(1f).testTag("dim_w"))
                DimField("Largo", l, { l = it }, Modifier.weight(1f).testTag("dim_l"))
                DimField("Alto", h, { h = it }, Modifier.weight(1f).testTag("dim_h"))
            }
            Text(if (dimsError) "Usá números entre 0 y 100, por ejemplo 3,5." else
                "Se usan para pasar la reconstrucción a metros. Sin medidas, los tamaños de los objetos no se informan.",
                style = MaterialTheme.typography.bodySmall, color = if (dimsError) HiColors.Error else HiColors.TextMuted,
                modifier = Modifier.padding(top = 6.dp))

            SectionTitle("Puertas y ventanas") {
                Row {
                    TextButton(onClick = { addOpening = "door" }, modifier = Modifier.testTag("add_door")) {
                        Icon(Icons.Filled.DoorFront, null); Spacer(Modifier.width(4.dp)); Text("Puerta")
                    }
                    TextButton(onClick = { addOpening = "window" }) {
                        Icon(Icons.Filled.Window, null); Spacer(Modifier.width(4.dp)); Text("Ventana")
                    }
                }
            }
            if (openings.isEmpty()) Text("Sin puertas ni ventanas cargadas.", style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            openings.forEachIndexed { i, o ->
                HiCard(Modifier.padding(bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (o.kind == "door") Icons.Filled.DoorFront else Icons.Filled.Window, null, tint = HiColors.Accent)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text((if (o.kind == "door") "Puerta" else "Ventana") + if (o.wall.isNotBlank()) " · ${o.wall}" else "",
                                style = MaterialTheme.typography.titleMedium)
                            val d = listOfNotNull(o.widthM?.let { "${fmt(it)} m de ancho" }, o.heightM?.let { "${fmt(it)} m de alto" })
                            if (d.isNotEmpty()) Text(d.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                        }
                        IconButton(onClick = { openings.removeAt(i) }) { Icon(Icons.Filled.Close, "Quitar") }
                    }
                }
            }

            SectionTitle("Conexiones con otras habitaciones")
            if (others.isEmpty()) Text("Cuando agregues más habitaciones vas a poder indicar cuáles se conectan con esta.",
                style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            others.forEach { o ->
                val c = connections.firstOrNull { it.toRoomId == o.id }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(c != null, { on ->
                        if (on) connections.add(Connection(o.id, "door")) else connections.removeAll { it.toRoomId == o.id }
                    })
                    Text(o.name, Modifier.weight(1f))
                    if (c != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("door" to "Puerta", "opening" to "Abertura").forEach { (k, lbl) ->
                            FilterChip(selected = c.via == k, onClick = {
                                connections.replaceAll { if (it.toRoomId == o.id) it.copy(via = k) else it }
                            }, label = { Text(lbl) })
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            PrimaryButton("Guardar habitación", {
                val id = existing?.id ?: Repository.newId("room")
                val room = (existing ?: Room(id = id, name = name)).copy(
                    name = name.trim(), type = type, widthM = parseM(w), lengthM = parseM(l), heightM = parseM(h),
                    openings = openings.toList(), connections = connections.toList())
                vm.saveRoom(houseId, room)
                // conexión recíproca en la otra habitación
                others.forEach { o ->
                    val mine = room.connections.firstOrNull { it.toRoomId == o.id }
                    val theirs = o.connections.firstOrNull { it.toRoomId == id }
                    if (mine != null && theirs?.via != mine.via) vm.saveRoom(houseId, o.copy(connections = o.connections.filterNot { it.toRoomId == id } + Connection(id, mine.via)))
                    if (mine == null && theirs != null) vm.saveRoom(houseId, o.copy(connections = o.connections.filterNot { it.toRoomId == id }))
                }
                if (existing == null) onSavedNew(id) else onBack()
            }, Modifier.fillMaxWidth().testTag("save_room"), icon = Icons.Filled.Save, enabled = name.isNotBlank() && !dimsError)
            if (existing != null) {
                Spacer(Modifier.height(8.dp))
                SecondaryButton("Borrar habitación", { vm.repo.deleteRoom(houseId, existing.id); onBack() }, Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    addOpening?.let { kind ->
        var wall by remember { mutableStateOf("") }
        var ow by remember { mutableStateOf("") }
        var oh by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { addOpening = null },
            title = { Text(if (kind == "door") "Agregar puerta" else "Agregar ventana") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(wall, { wall = it }, label = { Text("Pared o ubicación") },
                        placeholder = { Text("Ej.: frente a la entrada") }, singleLine = true, modifier = Modifier.testTag("opening_wall"))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DimField("Ancho", ow, { ow = it }, Modifier.weight(1f))
                        DimField("Alto", oh, { oh = it }, Modifier.weight(1f))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    openings.add(Opening(kind, wall.trim(), parseM(ow), parseM(oh))); addOpening = null
                }, modifier = Modifier.testTag("opening_add")) { Icon(Icons.Filled.Add, null); Text("Agregar") }
            },
            dismissButton = { TextButton(onClick = { addOpening = null }) { Text("Cancelar") } })
    }
}

@Composable
private fun DimField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(value, { v -> onChange(v.filter { it.isDigit() || it == ',' || it == '.' }.take(6)) },
        label = { Text(label) }, singleLine = true, suffix = { Text("m") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = modifier)
}
