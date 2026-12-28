package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.ConnectionState
import com.homeintelligence.app.Phase
import com.homeintelligence.app.ProcessState
import com.homeintelligence.app.ui.components.ErrorBanner
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SecondaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors
import kotlin.math.roundToInt

@Composable
fun ProcessScreen(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onResults: () -> Unit, onSettings: () -> Unit) {
    val houses by vm.houses.collectAsState()
    val conn by vm.connection.collectAsState()
    val all by vm.process.collectAsState()
    val settings by vm.settings.collectAsState()
    val room = houses.firstOrNull { it.id == houseId }?.rooms?.firstOrNull { it.id == roomId } ?: return
    val st = all[roomId] ?: ProcessState()
    LaunchedEffect(Unit) {
        if (conn !is ConnectionState.Connected) vm.checkConnection()
        // Si la app se cerró durante un procesamiento, retoma el seguimiento del trabajo.
        if (st.phase == Phase.Idle && room.lastJobId != null && room.processedAt == null) vm.refreshResults(houseId, roomId)
    }

    Scaffold(topBar = { HiTopBar("Procesamiento", onBack) }, containerColor = HiColors.Background) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HiCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(room.name, style = MaterialTheme.typography.titleMedium)
                        Text("${room.photos.size} fotos · ${room.photos.count { it.serverImageId != null }} ya enviadas",
                            style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                    }
                    when (val c = conn) {
                        is ConnectionState.Connected -> StatusChip("PC conectada", Tone.Ok)
                        is ConnectionState.Failed -> StatusChip("Sin conexión", Tone.Error)
                        ConnectionState.Checking -> StatusChip("Comprobando", Tone.Neutral)
                        ConnectionState.Unknown -> StatusChip(if (settings.serverUrl.isBlank()) "Sin configurar" else "Sin probar", Tone.Warn)
                    }
                }
                if (conn is ConnectionState.Failed || settings.serverUrl.isBlank()) {
                    Spacer(Modifier.height(10.dp))
                    SecondaryButton("Configurar conexión", onSettings, Modifier.fillMaxWidth(), icon = Icons.Filled.Settings)
                }
            }

            when (st.phase) {
                Phase.Idle -> {
                    Text("Las fotos se envían sólo a tu PC. El motor reconoce objetos, estima la profundidad, " +
                        "reconstruye la habitación con COLMAP y devuelve los resultados a este teléfono.",
                        style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted)
                    PrimaryButton("Enviar y procesar", { vm.sendAndProcess(houseId, roomId) }, Modifier.fillMaxWidth().testTag("send_process"),
                        icon = Icons.Filled.CloudUpload, enabled = room.photos.isNotEmpty() && settings.serverUrl.isNotBlank())
                    if (room.processedAt != null) SecondaryButton("Ver resultados anteriores", onResults, Modifier.fillMaxWidth())
                }
                Phase.Preparing, Phase.Uploading, Phase.Downloading -> {
                    HiCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(st.message, style = MaterialTheme.typography.titleMedium)
                        }
                        if (st.phase == Phase.Uploading && st.total > 0) {
                            Spacer(Modifier.height(10.dp))
                            LinearProgressIndicator(progress = { st.uploaded.toFloat() / st.total }, Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small))
                            Spacer(Modifier.height(4.dp))
                            Text("${st.uploaded} de ${st.total} fotos", style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                        }
                    }
                }
                Phase.Processing, Phase.Done, Phase.Failed -> {}
            }

            st.job?.let { job ->
                HiCard(Modifier.testTag("job_card")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(when (job.status) {
                            "done" -> "Procesamiento terminado"; "failed" -> "El procesamiento falló"
                            "queued" -> "En cola"; else -> "Procesando en la PC"
                        }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).testTag("job_status_${job.status}"))
                        Text("${(job.progress * 100).roundToInt()}%", style = MaterialTheme.typography.titleMedium, color = HiColors.Accent)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { job.progress.toFloat() }, Modifier.fillMaxWidth())
                    SectionTitle("Etapas")
                    job.stages.forEach { s ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                            when (s.status) {
                                "done" -> Icon(Icons.Filled.CheckCircle, null, tint = HiColors.Ok, modifier = Modifier.size(20.dp))
                                "running" -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                "failed" -> Icon(Icons.Filled.Error, null, tint = HiColors.Error, modifier = Modifier.size(20.dp))
                                "skipped" -> Icon(Icons.Filled.RemoveCircleOutline, null, tint = HiColors.TextMuted, modifier = Modifier.size(20.dp))
                                else -> Icon(Icons.Filled.RadioButtonUnchecked, null, tint = HiColors.Outline, modifier = Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text(s.title, style = MaterialTheme.typography.bodyLarge)
                                if (s.detail.isNotBlank()) Text(s.detail, style = MaterialTheme.typography.bodySmall,
                                    color = if (s.status == "failed") HiColors.Error else HiColors.TextMuted)
                            }
                        }
                    }
                }
            }
            if (st.phase == Phase.Done) {
                PrimaryButton("Ver resultados", onResults, Modifier.fillMaxWidth().testTag("see_results"), icon = Icons.Filled.Analytics)
            }
            if (st.phase == Phase.Failed) {
                ErrorBanner(st.error ?: "Error desconocido") { vm.retry(houseId, roomId) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
