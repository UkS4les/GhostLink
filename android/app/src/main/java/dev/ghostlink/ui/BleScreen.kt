package dev.ghostlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.BleDevice
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.phone.Permissions
import dev.ghostlink.phone.TrackerSighting
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class BleTab { Scan, Trackers }

@Composable
fun BleScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableStateOf(BleTab.Scan) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(tab == BleTab.Scan, { tab = BleTab.Scan }, label = { Text("Dispositivos") })
            val following = vm.trackerSightings.count { vm.isFollowing(it) }
            FilterChip(
                tab == BleTab.Trackers, { tab = BleTab.Trackers },
                label = { Text(if (following > 0) "Rastreadores ($following⚠)" else "Rastreadores") },
            )
        }
        when (tab) {
            BleTab.Scan -> ScanTab(vm)
            BleTab.Trackers -> TrackersTab(vm)
        }
    }

    if (vm.gattTarget != null) GattDialog(vm)
}

@Composable
private fun ScanTab(vm: MainViewModel) {
    var src by rememberSaveable { mutableIntStateOf(0) } // 0 = celular, 1 = módulo
    var onlyFlagged by rememberSaveable { mutableStateOf(false) }

    val fromPhone = src == 0
    val all = (if (fromPhone) vm.phoneBleDevices.values else vm.bleDevices.values).sortedByDescending { it.rssi }
    val flagged = all.count { it.tagLabel != null }
    val shown = if (onlyFlagged) all.filter { it.tagLabel != null } else all
    val scanning = if (fromPhone) vm.phoneBleScanning else vm.bleScanning

    val scanPhone = rememberPermissionAction(
        perms = Permissions.ble,
        onDenied = { vm.notify("Permissão de Bluetooth negada") },
    ) { vm.phoneBleScan(secs = 15) }

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(src == 0, { src = 0 }, label = { Text("Celular") })
        FilterChip(src == 1, { src = 1 }, label = { Text("Módulo") })
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (fromPhone) {
            Button(onClick = scanPhone, enabled = !scanning) { Text("Escanear 15 s") }
        } else {
            val hasBle = vm.moduleHas("ble")
            if (vm.status != ConnStatus.Connected) {
                Text("Precisa de uma ESP32.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (!hasBle) {
                Text("O ${vm.moduleChip} não tem Bluetooth. Use o rádio do celular.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(onClick = { vm.bleScan(secs = 20) }, enabled = vm.status == ConnStatus.Connected && hasBle && !scanning) {
                Text("Escanear 20 s")
            }
            if (scanning) OutlinedButton(onClick = { vm.stopAll() }) { Text("Parar") }
        }
        if (scanning) BusyIndicator()
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Só reconhecidos", Modifier.weight(1f))
        Switch(checked = onlyFlagged, onCheckedChange = { onlyFlagged = it })
    }
    Label("${all.size} dispositivos · $flagged reconhecido(s)")

    if (fromPhone && vm.blePairingSpam >= 4) {
        SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
            Text(
                "⚠ ${vm.blePairingSpam} anúncios de pareamento (Apple/FastPair/SwiftPair). Pode ser " +
                    "spam de BLE por perto — alguém enchendo os celulares da área de pop-ups de conexão.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(shown, key = { it.addr }) { d -> BleRow(d) { vm.inspectGatt(d.addr, d.name) } }
    }
}

@Composable
private fun BleRow(d: BleDevice, onInspect: () -> Unit) {
    val label = d.tagLabel
    val container = when {
        d.isTracker -> MaterialTheme.colorScheme.errorContainer
        label != null || d.pairing -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    SectionCard(container = container) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label ?: d.name ?: "(sem nome)", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SignalText(d.rssi)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Mono(d.addr)
            if (d.random) Text("endereço aleatório", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        if (label != null && d.name != null && d.name != label) Text(d.name, style = MaterialTheme.typography.bodySmall)
        if (d.pairing && !d.isTracker) Text("anúncio de pareamento", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        d.mfr?.let { Text("Fabricante 0x%04X".format(it), style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(onClick = onInspect) { Text("Inspecionar (GATT)") }
    }
}

@Composable
private fun TrackersTab(vm: MainViewModel) {
    val sightings = vm.trackerSightings
    val following = sightings.filter { vm.isFollowing(it) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(
                    "Guarda os rastreadores (AirTag, SmartTag, Tile) vistos em cada varredura BLE do celular. " +
                        "Um que aparece em várias varreduras ao longo do tempo pode estar te seguindo. " +
                        "Rode a varredura da aba Dispositivos algumas vezes em lugares diferentes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (following.isNotEmpty()) {
            item {
                SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
                    Text("⚠ ${following.size} rastreador(es) possivelmente te seguindo", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (sightings.isEmpty()) {
            item { Text("Nenhum rastreador registrado ainda.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("HISTÓRICO · ${sightings.size}")
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = vm::clearTrackers) { Text("Limpar") }
                    }
                }
            }
            items(sightings, key = { it.addr }) { s -> TrackerRow(s, vm.isFollowing(s)) { vm.forgetTracker(s.addr) } }
        }
        item {
            Text(
                "Limite: AirTags trocam de endereço BLE a cada ~15 min quando longe do dono, então um mesmo " +
                    "tag pode virar vários registros. Vale como pista, não prova.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TrackerRow(s: TrackerSighting, following: Boolean, onForget: () -> Unit) {
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()) }
    SectionCard(container = if (following) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = if (following) FontWeight.Bold else FontWeight.Normal)
            SignalText(s.rssiBest)
        }
        Mono(s.addr)
        Text(
            "${s.scans} varredura(s) · ${fmt.format(Date(s.firstSeen))} → ${fmt.format(Date(s.lastSeen))}" +
                if (following) " · TE SEGUINDO" else "",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = onForget) { Text("Esquecer") }
    }
}

@Composable
private fun GattDialog(vm: MainViewModel) {
    AlertDialog(
        onDismissRequest = { vm.closeGatt() },
        confirmButton = { TextButton(onClick = { vm.closeGatt() }) { Text("Fechar") } },
        title = { Text(vm.gattTarget ?: "GATT") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (vm.gattBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BusyIndicator(); Text("Conectando e lendo…")
                    }
                }
                vm.gattServices.forEach { svc ->
                    Text("Serviço ${svc.uuid}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
                    svc.chars.forEach { ch ->
                        Mono("${ch.uuid} [${ch.props}]")
                        ch.value?.takeIf { it.isNotBlank() }?.let { Mono("  = $it") }
                    }
                }
                if (!vm.gattBusy && vm.gattServices.isEmpty()) Text("Sem serviços.")
            }
        },
    )
}
