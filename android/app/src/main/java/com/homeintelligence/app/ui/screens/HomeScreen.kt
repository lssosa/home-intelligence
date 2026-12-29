package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.ConnectionState
import com.homeintelligence.app.data.House
import com.homeintelligence.app.ui.components.EmptyState
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.IconBadge
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors
import java.text.DateFormat
import java.util.Date

@Composable
fun HomeScreen(vm: AppViewModel, onOpenHouse: (String) -> Unit, onSettings: () -> Unit,
               onLiveNew: () -> Unit = {}, onLiveList: () -> Unit = {}, onLiveContinue: (String) -> Unit = {}) {
    val houses by vm.houses.collectAsState()
    val conn by vm.connection.collectAsState()
    var newHouse by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Filled.ViewInAr, size = 40)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Home Intelligence", style = MaterialTheme.typography.titleLarge)
                    Text("Escaneo de viviendas con IA local", style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                }
                IconButton(onClick = onSettings, modifier = Modifier.testTag("open_settings")) {
                    Icon(Icons.Filled.Settings, "Configuración")
                }
            }
        }
        item { com.homeintelligence.app.live.LiveHomeCard(onLiveNew, onLiveList, onLiveContinue) }
        item { SectionTitle("Fotos + procesamiento en la PC (0.2)") }
        item { ConnectionCard(conn, onSettings) }
        item {
            com.homeintelligence.app.ui.components.SecondaryButton("Crear nueva vivienda", { newHouse = true }, Modifier.fillMaxWidth().testTag("new_house"), icon = Icons.Filled.Add)
        }
        item { SectionTitle("Continuar proyecto") }
        if (houses.isEmpty()) item {
            EmptyState(Icons.Filled.Home, "Todavía no hay viviendas",
                "Creá una vivienda, sumá sus habitaciones y fotografiá cada una con la guía de captura.")
        }
        items(houses, key = { it.id }) { h -> HouseCard(h) { onOpenHouse(h.id) } }
        item { Spacer(Modifier.height(24.dp)) }
    }

    if (newHouse) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newHouse = false },
            title = { Text("Nueva vivienda") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Nombre") }, singleLine = true,
                    placeholder = { Text("Ej.: Departamento Palermo") }, modifier = Modifier.testTag("house_name"))
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val h = vm.createHouse(name); newHouse = false; onOpenHouse(h.id)
                }, modifier = Modifier.testTag("house_create")) { Text("Crear") }
            },
            dismissButton = { TextButton(onClick = { newHouse = false }) { Text("Cancelar") } },
            // un toque fuera del cuadro no borra lo escrito
            properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        )
    }
}

@Composable
fun ConnectionCard(conn: ConnectionState, onSettings: () -> Unit) {
    HiCard(onClick = onSettings) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.Lan, tint = when (conn) {
                is ConnectionState.Connected -> HiColors.Ok
                is ConnectionState.Failed -> HiColors.Error
                else -> HiColors.TextMuted
            })
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Motor de procesamiento", style = MaterialTheme.typography.titleMedium)
                Text(when (conn) {
                    is ConnectionState.Connected -> "${conn.health.hostname} · v${conn.health.version}"
                    is ConnectionState.Failed -> conn.message
                    ConnectionState.Checking -> "Comprobando conexión…"
                    ConnectionState.Unknown -> "Configurá la dirección de tu PC"
                }, style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted, maxLines = 2)
            }
            when (conn) {
                is ConnectionState.Connected -> StatusChip(if (conn.health.ready) "Conectado" else "Faltan modelos",
                    if (conn.health.ready) Tone.Ok else Tone.Warn)
                is ConnectionState.Failed -> StatusChip("Sin conexión", Tone.Error)
                ConnectionState.Checking -> StatusChip("…", Tone.Neutral)
                ConnectionState.Unknown -> Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = HiColors.TextMuted)
            }
        }
    }
}

@Composable
private fun HouseCard(h: House, onClick: () -> Unit) {
    val photos = h.rooms.sumOf { it.photos.size }
    val processed = h.rooms.count { it.processedAt != null }
    HiCard(onClick = onClick, modifier = Modifier.testTag("house_${h.name}")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Filled.Home)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(h.name, style = MaterialTheme.typography.titleMedium)
                Text("${h.rooms.size} habitaciones · $photos fotos · ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(h.createdAt))}",
                    style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
            }
            if (processed > 0) StatusChip("$processed procesadas", Tone.Ok)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = HiColors.TextMuted)
        }
    }
}
