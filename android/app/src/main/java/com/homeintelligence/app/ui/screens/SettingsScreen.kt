package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.ConnectionState
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.InfoRow
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SectionTitle
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors

@Composable
fun SettingsScreen(vm: AppViewModel, onBack: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val conn by vm.connection.collectAsState()
    var url by remember { mutableStateOf(settings.serverUrl.removePrefix("http://")) }

    Scaffold(topBar = { HiTopBar("Conexión con la PC", onBack) }, containerColor = HiColors.Background) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Abrí el motor en tu PC (Iniciar motor.bat). En la ventana aparece la dirección para escribir acá. " +
                "El teléfono y la PC tienen que estar en la misma red Wi-Fi.",
                style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted)
            OutlinedTextField(
                value = url, onValueChange = { url = it.trim() },
                label = { Text("Dirección de la PC") },
                placeholder = { Text("192.168.0.10:8765") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("server_url"),
            )
            PrimaryButton("Guardar y probar conexión", {
                vm.setServerUrl(url); vm.checkConnection()
            }, Modifier.fillMaxWidth().testTag("test_connection"), icon = Icons.Filled.NetworkCheck,
                enabled = url.isNotBlank(), loading = conn is ConnectionState.Checking)

            when (val c = conn) {
                is ConnectionState.Connected -> HiCard(Modifier.testTag("connection_ok")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CheckCircle, null, tint = HiColors.Ok)
                        Spacer(Modifier.width(8.dp))
                        Text("Conectado con ${c.health.hostname}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        StatusChip(if (c.health.ready) "Listo" else "Faltan modelos", if (c.health.ready) Tone.Ok else Tone.Warn)
                    }
                    Spacer(Modifier.height(8.dp))
                    InfoRow("Versión del motor", c.health.version)
                    InfoRow("Detector", c.health.detector)
                    c.health.models.forEach { (k, v) -> InfoRow(k, if (v) "instalado" else "falta", valueColor = if (v) HiColors.Ok else HiColors.Warn) }
                    if (c.health.lanAddresses.isNotEmpty()) InfoRow("IP de la PC", c.health.lanAddresses.joinToString())
                }
                is ConnectionState.Failed -> HiCard(Modifier.testTag("connection_failed")) {
                    Text("No se pudo conectar", style = MaterialTheme.typography.titleMedium, color = HiColors.Error)
                    Spacer(Modifier.height(4.dp))
                    Text(c.message, style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted)
                    Spacer(Modifier.height(8.dp))
                    Text("• Que el motor esté abierto en la PC.\n• Que ambos estén en la misma Wi-Fi.\n" +
                        "• Que el Firewall de Windows permita Python en redes privadas.",
                        style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                }
                else -> {}
            }
            SectionTitle("Privacidad")
            HiCard {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Lock, null, tint = HiColors.Accent)
                    Spacer(Modifier.width(10.dp))
                    Text("Las fotos quedan en este teléfono y sólo se envían a la PC que configures acá. " +
                        "No se usan servicios en la nube ni se comparten con terceros. Podés borrar cada vivienda " +
                        "desde su pantalla, en el teléfono y en la PC.",
                        style = MaterialTheme.typography.bodyMedium, color = HiColors.TextMuted)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
