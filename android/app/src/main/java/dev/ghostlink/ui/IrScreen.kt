package dev.ghostlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.module.IrCode

@Composable
fun IrScreen(vm: MainViewModel) {
    var saving by remember { mutableStateOf<IrCode?>(null) }
    val connected = vm.status == ConnStatus.Connected

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SectionCard(Modifier.padding(top = 12.dp)) {
                Label("APRENDER")
                Text(
                    "Aponte o controle remoto para o receptor IR do módulo e aperte o botão.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = vm::irListen, enabled = connected && !vm.irListening) { Text("Escutar 60 s") }
                    if (vm.irListening) {
                        OutlinedButton(onClick = { vm.stopAll() }) { Text("Parar") }
                        BusyIndicator()
                    }
                }
                if (!connected) Text("Conecte o módulo para aprender códigos.", style = MaterialTheme.typography.bodySmall)
                Text(
                    if (vm.phoneIr.available) "Emissor IR do celular: disponível" else "Este celular não tem emissor IR",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (vm.phoneIr.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }

        if (vm.irCaptures.isNotEmpty()) item { Label("CAPTURADOS") }
        items(vm.irCaptures) { code ->
            IrRow(code, vm, connected) {
                FilledTonalButton(onClick = { saving = code }) { Text("Salvar") }
            }
        }

        item { Label("SALVOS (${vm.irSaved.size})") }
        if (vm.irSaved.isEmpty()) {
            item { Text("Nenhum código salvo ainda.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(vm.irSaved) { code ->
            IrRow(code, vm, connected) {
                IconButton(onClick = { vm.irDelete(code) }) { Icon(Icons.Filled.Delete, "Apagar") }
            }
        }
    }

    saving?.let { code ->
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saving = null },
            title = { Text("Salvar código") },
            text = {
                OutlinedTextField(name, { name = it }, label = { Text("Nome (ex.: TV ligar)") }, singleLine = true)
            },
            confirmButton = {
                TextButton(onClick = {
                    vm.irSave(code, name)
                    saving = null
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { saving = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun IrRow(code: IrCode, vm: MainViewModel, connected: Boolean, extra: @Composable () -> Unit) {
    SectionCard {
        if (code.name.isNotEmpty()) Text(code.name, style = MaterialTheme.typography.titleSmall)
        Mono(code.summary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { vm.irSendPhone(code) }, enabled = vm.phoneIr.available) { Text("Poco") }
            OutlinedButton(onClick = { vm.irSendModule(code) }, enabled = connected) { Text("Módulo") }
            extra()
        }
    }
}
