package dev.ghostlink.ui

import android.Manifest
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.phone.WarSpot

@Composable
fun WardrivingView(vm: MainViewModel) {
    val context = LocalContext.current
    val spots = vm.warSpots

    val startWar = rememberPermissionAction(
        perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
        onDenied = { vm.notify("O wardriving precisa da localização") },
    ) { vm.warToggle(onNeedPerms = {}) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { it.write(vm.warCsv().toByteArray()) }
            }.onSuccess { vm.notify("Exportado (${spots.size} redes)") }
                .onFailure { vm.notify("Falha ao exportar: ${it.message}") }
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(
                    "Wardriving: cruza o scan de Wi-Fi do celular com o GPS e monta um mapa de onde cada " +
                        "rede foi vista. 100% passivo (só escuta beacons). Exporta no formato WiGLE.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { if (vm.warRunning) vm.warStop() else startWar() }) {
                    Text(if (vm.warRunning) "Parar" else "Iniciar")
                }
                if (vm.warRunning) BusyIndicator()
                if (!vm.warRunning && spots.isNotEmpty()) {
                    OutlinedButton(onClick = {
                        export.launch("wardriving-${System.currentTimeMillis() / 1000}.csv")
                    }) { Text("Exportar") }
                }
            }
        }
        vm.warStatus?.let { item { Mono(it, Modifier.fillMaxWidth()) } }

        if (spots.isNotEmpty()) {
            item { MiniMap(spots) }
            item { Label("REDES · ${spots.size}") }
            items(spots, key = { it.bssid }) { s -> SpotRow(s) }
        } else if (!vm.warRunning) {
            item {
                Text(
                    "Nenhuma rede mapeada ainda. Toque em Iniciar e ande/dirija pela área.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Mapa simples em canvas: cada rede é um ponto por lat/lon, colorido pela banda. */
@Composable
private fun MiniMap(spots: List<WarSpot>) {
    val lats = spots.map { it.lat }
    val lons = spots.map { it.lon }
    val minLat = lats.min(); val maxLat = lats.max()
    val minLon = lons.min(); val maxLon = lons.max()
    val spanLat = (maxLat - minLat).takeIf { it > 1e-6 } ?: 1e-4
    val spanLon = (maxLon - minLon).takeIf { it > 1e-6 } ?: 1e-4
    val grid = MaterialTheme.colorScheme.outlineVariant
    val c24 = MaterialTheme.colorScheme.primary
    val c5 = Color(0xFFE59500)
    val c6 = Color(0xFF00A676)

    SectionCard {
        Label("MAPA")
        Box(Modifier.fillMaxWidth().aspectRatio(1.4f)) {
            Canvas(Modifier.fillMaxWidth().aspectRatio(1.4f)) {
                val pad = 12f
                val w = size.width - pad * 2
                val h = size.height - pad * 2
                for (i in 0..4) {
                    val y = pad + h * i / 4
                    drawLine(grid, Offset(pad, y), Offset(pad + w, y), 1f)
                    val x = pad + w * i / 4
                    drawLine(grid, Offset(x, pad), Offset(x, pad + h), 1f)
                }
                for (s in spots) {
                    val x = pad + (((s.lon - minLon) / spanLon).toFloat()) * w
                    val y = pad + ((1 - (s.lat - minLat) / spanLat).toFloat()) * h
                    val color = when (s.band) {
                        "5 GHz" -> c5
                        "6 GHz" -> c6
                        else -> c24
                    }
                    drawCircle(color, radius = 4f, center = Offset(x, y))
                }
            }
        }
        Text(
            "● 2.4 GHz   ● 5 GHz   ● 6 GHz — posição relativa (não é mapa de rua)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SpotRow(s: WarSpot) {
    val context = LocalContext.current
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.ssid.ifBlank { "(oculta)" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SignalText(s.bestRssi)
        }
        Mono("${s.bssid} · ${s.security} · ch ${s.channel} · ${s.band}")
        Mono("%.5f, %.5f  ·  %s".format(s.lat, s.lon, DateFormat.format("HH:mm:ss", s.firstSeen)))
    }
}
