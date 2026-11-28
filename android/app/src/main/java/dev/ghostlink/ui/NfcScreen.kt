package dev.ghostlink.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel

@Composable
fun NfcScreen(vm: MainViewModel, nfcAvailable: Boolean) {
    if (!nfcAvailable) {
        Text("Este aparelho não tem NFC.", Modifier.padding(16.dp))
        return
    }
    var showDump by rememberSaveable { mutableStateOf(false) }
    val tag = vm.nfcTag

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SectionCard(Modifier.padding(top = 12.dp), container = MaterialTheme.colorScheme.primaryContainer) {
                val pending = vm.nfcPendingWrite
                if (pending != null) {
                    Text("Aproxime a tag para GRAVAR", style = MaterialTheme.typography.titleMedium)
                    Mono(pending)
                    TextButton(onClick = vm::nfcCancelWrite) { Text("Cancelar") }
                } else {
                    Text("Aproxime uma tag ou cartão das costas do Poco", style = MaterialTheme.typography.titleMedium)
                    Text("Ative o NFC nas configurações, se estiver desligado.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (tag != null) {
            item {
                SectionCard {
                    Label("ÚLTIMA LEITURA")
                    Text(tag.type, style = MaterialTheme.typography.titleMedium)
                    KeyValue("UID", tag.uid)
                    tag.details.forEach { (k, v) -> KeyValue(k, v) }
                    KeyValue("Tecnologias", tag.techs.joinToString(", "))
                }
            }
            if (tag.ndef.isNotEmpty()) {
                item {
                    SectionCard {
                        Label("CONTEÚDO NDEF")
                        tag.ndef.forEach { Text(it) }
                    }
                }
            }
            if (tag.dump.isNotEmpty()) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("MEMÓRIA (${tag.dump.size} linhas)")
                        TextButton(onClick = { showDump = !showDump }) { Text(if (showDump) "Esconder" else "Mostrar") }
                    }
                }
                if (showDump) items(tag.dump) { Mono(it) }
            }
        }

        item { WriteCard(vm) }
    }
}

@Composable
private fun WriteCard(vm: MainViewModel) {
    var isUrl by rememberSaveable { mutableStateOf(true) }
    var value by rememberSaveable { mutableStateOf("") }

    SectionCard {
        Label("GRAVAR TAG (NDEF)")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = isUrl, onClick = { isUrl = true }, label = { Text("URL") })
            FilterChip(selected = !isUrl, onClick = { isUrl = false }, label = { Text("Texto") })
        }
        OutlinedTextField(
            value, { value = it },
            Modifier.fillMaxWidth(),
            label = { Text(if (isUrl) "https://…" else "Texto") },
            singleLine = isUrl,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.nfcPrepareWrite(isUrl, value) }, enabled = value.isNotBlank()) {
                Text("Gravar na próxima tag")
            }
            OutlinedButton(onClick = { value = "" }) { Text("Limpar") }
        }
        Text(
            "Grave só em tags suas. Cartões de banco, transporte e crachás não aceitam NDEF.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
