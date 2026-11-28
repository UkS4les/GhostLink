package dev.ghostlink.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.ConnStatus

enum class Tab(val label: String, val icon: ImageVector) {
    Device("Device", Icons.Filled.Smartphone),
    Wifi("Wi-Fi", Icons.Filled.Wifi),
    Ble("BLE", Icons.Filled.Bluetooth),
    Ir("IR", Icons.Filled.SettingsRemote),
    Nfc("NFC", Icons.Filled.Nfc),
    Module("Módulo", Icons.Filled.Usb),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GhostLinkApp(vm: MainViewModel, nfcAvailable: Boolean) {
    var tab by rememberSaveable { mutableStateOf(Tab.Device) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            vm.consumeMessage()
            snackbar.showSnackbar(it)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("GhostLink") },
                actions = { ConnectionChip(vm.status, vm::connect) },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                Tab.Device -> DeviceScreen(vm)
                Tab.Wifi -> WifiScreen(vm)
                Tab.Ble -> BleScreen(vm)
                Tab.Ir -> IrScreen(vm)
                Tab.Nfc -> NfcScreen(vm, nfcAvailable)
                Tab.Module -> ModuleScreen(vm)
            }
        }
    }
}

@Composable
private fun ConnectionChip(status: ConnStatus, onConnect: () -> Unit) {
    val (label, color) = when (status) {
        ConnStatus.Connected -> "Módulo conectado" to MaterialTheme.colorScheme.primary
        ConnStatus.Connecting -> "Conectando…" to MaterialTheme.colorScheme.secondary
        ConnStatus.Disconnected -> "Sem módulo" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    AssistChip(
        onClick = onConnect,
        label = { Text(label) },
        leadingIcon = { Icon(Icons.Filled.Usb, null, tint = color) },
        colors = AssistChipDefaults.assistChipColors(labelColor = color),
    )
}
