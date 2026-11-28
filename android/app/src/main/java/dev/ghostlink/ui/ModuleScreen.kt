package dev.ghostlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.module.bool
import dev.ghostlink.module.int
import dev.ghostlink.module.long
import dev.ghostlink.module.str

@Composable
fun ModuleScreen(vm: MainViewModel) {
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionCard {
            Label("CONEXÃO")
            when (vm.status) {
                ConnStatus.Connected -> {
                    Text("${vm.moduleChip} conectado pelo USB", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.ping() }) { Text("Ping") }
                        FilledTonalButton(onClick = { vm.refreshInfo() }) { Text("Info") }
                        FilledTonalButton(onClick = { vm.stopAll() }) { Text("Parar tudo") }
                    }
                    OutlinedButton(onClick = vm::disconnect) { Text("Desconectar") }
                }
                else -> {
                    Text("Ligue a ESP32 ou o ESP8266 no Poco com um cabo USB-C OTG.")
                    Button(onClick = vm::connect, enabled = vm.status == ConnStatus.Disconnected) {
                        Text(if (vm.status == ConnStatus.Connecting) "Conectando…" else "Conectar")
                    }
                }
            }
        }

        FlashCard(vm)

        vm.info?.let { info ->
            SectionCard {
                Label("MÓDULO")
                KeyValue("Nome", info.str("name") ?: "?")
                KeyValue("Firmware", "${info.str("fw") ?: "?"} ${info.str("ver") ?: ""}")
                KeyValue("Chip", "${info.str("chip") ?: "?"} rev ${info.int("rev") ?: "?"}")
                KeyValue("MAC", info.str("mac") ?: "?")
                KeyValue("RAM livre", "${(info.long("heap") ?: 0) / 1024} KB")
                if (vm.moduleHas("ble")) {
                    KeyValue("BLE", if (info.bool("ble_client") == true) "cliente conectado" else "anunciando")
                } else {
                    KeyValue("BLE", "não tem (ESP8266)")
                }
                if (vm.moduleHas("oled")) KeyValue("Tela OLED", "sim — modo bolso pelo botão FLASH")
            }
        }

        SectionCard(Modifier.weight(1f)) {
            Label(if (vm.flashing || vm.flashLog.isNotEmpty()) "CONSOLE / GRAVAÇÃO" else "CONSOLE")
            val listState = rememberLazyListState()
            LaunchedEffect(vm.console.size) {
                if (vm.console.isNotEmpty()) listState.scrollToItem(vm.console.lastIndex)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(min = 80.dp), state = listState) {
                items(vm.console) { Mono(it) }
            }
        }
    }
}

@Composable
private fun FlashCard(vm: MainViewModel) {
    val highlight = vm.needsFlash && !vm.flashing
    SectionCard(
        container = if (highlight) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Label("FIRMWARE")
        if (vm.flashing) {
            Text("Gravando… ${vm.flashProgress}%", style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(
                progress = { vm.flashProgress / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
            vm.flashLog.takeLast(3).forEach { Mono(it) }
            Text(
                "Não desconecte o módulo durante a gravação.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                if (highlight) "A placa não respondeu ao protocolo. Grave o firmware GhostLink nela."
                else "Grava o firmware GhostLink direto no módulo pelo USB, sem PC. Detecta sozinho se é ESP32 ou ESP8266.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { vm.flashFirmware() }) {
                Text(if (highlight) "Gravar firmware" else "Gravar / atualizar firmware")
            }
            if (vm.flashLog.isNotEmpty()) vm.flashLog.takeLast(3).forEach { Mono(it) }
        }
    }
}
