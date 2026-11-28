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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.BleDevice
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.phone.Permissions

@Composable
fun BleScreen(vm: MainViewModel) {
    var src by rememberSaveable { mutableIntStateOf(0) } // 0 = celular, 1 = ESP32
    var onlyTrackers by rememberSaveable { mutableStateOf(false) }

    val fromPhone = src == 0
    val all = (if (fromPhone) vm.phoneBleDevices.values else vm.bleDevices.values).sortedByDescending { it.rssi }
    val trackers = all.count { it.trackerLabel != null }
    val shown = if (onlyTrackers) all.filter { it.trackerLabel != null } else all
    val scanning = if (fromPhone) vm.phoneBleScanning else vm.bleScanning

    val scanPhone = rememberPermissionAction(
        perms = Permissions.ble,
        onDenied = { vm.notify("Permissão de Bluetooth negada") },
    ) { vm.phoneBleScan(secs = 15) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.padding(top = 12.dp).fillMaxWidth()) {
            listOf("Celular", "Módulo").forEachIndexed { i, label ->
                SegmentedButton(
                    selected = src == i,
                    onClick = { src = i },
                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                ) { Text(label) }
            }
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
            Text("Só rastreadores", Modifier.weight(1f))
            Switch(checked = onlyTrackers, onCheckedChange = { onlyTrackers = it })
        }
        Label("${all.size} dispositivos · $trackers rastreadores")

        if (trackers > 0) {
            SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
                Text(
                    "Rastreador por perto. Se continuar aparecendo em lugares diferentes por onde você passa, pode estar te seguindo.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(shown, key = { it.addr }) { d -> BleRow(d) { vm.inspectGatt(d.addr, d.name) } }
        }
    }

    if (vm.gattTarget != null) GattDialog(vm)
}

@Composable
private fun BleRow(d: BleDevice, onInspect: () -> Unit) {
    val tracker = d.trackerLabel
    SectionCard(container = if (tracker != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tracker ?: d.name ?: "(sem nome)", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SignalText(d.rssi)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Mono(d.addr)
            if (d.random) Text("endereço aleatório", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
        }
        if (tracker != null && d.name != null) Text(d.name, style = MaterialTheme.typography.bodySmall)
        d.mfr?.let { Text("Fabricante 0x%04X".format(it), style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(onClick = onInspect) { Text("Inspecionar (GATT)") }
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
