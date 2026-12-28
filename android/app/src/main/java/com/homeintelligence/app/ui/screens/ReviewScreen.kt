package com.homeintelligence.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.homeintelligence.app.AppViewModel
import com.homeintelligence.app.capture.CaptureGuide
import com.homeintelligence.app.data.Photo
import com.homeintelligence.app.ui.components.HiCard
import com.homeintelligence.app.ui.components.HiTopBar
import com.homeintelligence.app.ui.components.InfoRow
import com.homeintelligence.app.ui.components.PrimaryButton
import com.homeintelligence.app.ui.components.SecondaryButton
import com.homeintelligence.app.ui.components.StatusChip
import com.homeintelligence.app.ui.components.Tone
import com.homeintelligence.app.ui.theme.HiColors
import kotlin.math.roundToInt

@Composable
fun ReviewScreen(vm: AppViewModel, houseId: String, roomId: String, onBack: () -> Unit, onCapture: () -> Unit, onProcess: () -> Unit) {
    val houses by vm.houses.collectAsState()
    val room = houses.firstOrNull { it.id == houseId }?.rooms?.firstOrNull { it.id == roomId } ?: return
    var open by remember { mutableStateOf<Photo?>(null) }
    val bad = room.photos.filter { it.quality?.ok == false }
    val bigTurns = room.photos.zipWithNext().count { (a, b) ->
        a.yawDeg != null && b.yawDeg != null && CaptureGuide.angleDiff(a.yawDeg, b.yawDeg) > CaptureGuide.MAX_TURN_DEG
    }
    val coverage = CaptureGuide.coverage(room.photos)

    Scaffold(topBar = { HiTopBar("Revisar · ${room.name}", onBack) }, containerColor = HiColors.Background,
        bottomBar = {
            Column(Modifier.background(HiColors.Background).navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton("Más fotos", onCapture, Modifier.weight(1f).testTag("more_photos"), icon = Icons.Filled.AddAPhoto)
                    PrimaryButton("Confirmar", {
                        vm.repo.updateRoom(houseId, roomId) { it.copy(confirmed = true) }; onProcess()
                    }, Modifier.weight(1f).testTag("confirm_room"), icon = Icons.Filled.CheckCircle, enabled = room.photos.isNotEmpty())
                }
            }
        }) { pad ->
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(span = { GridItemSpan(3) }) {
                HiCard(Modifier.padding(bottom = 8.dp)) {
                    Text("Control de captura", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    InfoRow("Fotos", "${room.photos.size} de ~${CaptureGuide.targetPhotos(room)} sugeridas")
                    InfoRow("Cobertura de ángulos (sensores)", "${(coverage * 100).roundToInt()}%",
                        valueColor = if (coverage >= 0.75) HiColors.Ok else HiColors.Warn)
                    InfoRow("Fotos borrosas, oscuras o quemadas", "${bad.size}", valueColor = if (bad.isEmpty()) HiColors.Ok else HiColors.Warn)
                    InfoRow("Giros grandes entre fotos seguidas", "$bigTurns", valueColor = if (bigTurns == 0) HiColors.Ok else HiColors.Warn)
                    Spacer(Modifier.height(6.dp))
                    Text("El solapamiento real entre fotos lo mide el motor en la PC al procesar.",
                        style = MaterialTheme.typography.bodySmall, color = HiColors.TextMuted)
                }
            }
            items(room.photos, key = { it.id }) { p ->
                Box(Modifier.aspectRatio(0.75f).clip(RoundedCornerShape(10.dp)).clickable { open = p }.testTag("photo_${p.sequence}")) {
                    AsyncImage(model = vm.repo.photoFile(houseId, roomId, p), contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (p.quality?.ok == false) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(22.dp).clip(CircleShape)
                        .background(HiColors.Warn), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Warning, "Problema de calidad", tint = Color.Black, modifier = Modifier.size(14.dp))
                    }
                    Text("${p.sequence + 1}", color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomStart).padding(5.dp).clip(RoundedCornerShape(6.dp))
                            .background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
            item(span = { GridItemSpan(3) }) { Spacer(Modifier.height(16.dp)) }
        }
    }

    open?.let { p ->
        AlertDialog(onDismissRequest = { open = null },
            title = { Text("Foto ${p.sequence + 1}") },
            text = {
                Column {
                    AsyncImage(model = vm.repo.photoFile(houseId, roomId, p), contentDescription = null,
                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(10.dp)))
                    Spacer(Modifier.height(8.dp))
                    p.quality?.let { q ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (q.ok) StatusChip("Calidad correcta", Tone.Ok) else q.issues.forEach { StatusChip(it, Tone.Warn) }
                        }
                        InfoRow("Nitidez (varianza del laplaciano)", q.sharpness.roundToInt().toString())
                        InfoRow("Brillo medio (0-255)", q.brightness.roundToInt().toString())
                    }
                    p.yawDeg?.let { InfoRow("Rumbo / inclinación", "${it.roundToInt()}° / ${p.pitchDeg?.roundToInt() ?: "-"}°") }
                    InfoRow("Resolución", "${p.width} × ${p.height}")
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { vm.deletePhoto(houseId, roomId, p.id); open = null; onCapture() }) {
                        Icon(Icons.Filled.Replay, null); Spacer(Modifier.width(4.dp)); Text("Repetir")
                    }
                    TextButton(onClick = { vm.deletePhoto(houseId, roomId, p.id); open = null }) {
                        Icon(Icons.Filled.Delete, null); Spacer(Modifier.width(4.dp)); Text("Eliminar")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { open = null }) { Text("Cerrar") } })
    }
}
