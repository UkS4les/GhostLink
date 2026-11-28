package dev.ghostlink.ui

import android.Manifest
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.phone.NetWatch
import dev.ghostlink.phone.WatchDevice
import dev.ghostlink.phone.WatchEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WatchView(vm: MainViewModel) {
    val s by NetWatch.state.collectAsState()
    val running by NetWatch.running.collectAsState()
    val scanning by NetWatch.scanning.collectAsState()
    var renaming by remember { mutableStateOf<WatchDevice?>(null) }
    var confirmReset by remember { mutableStateOf(false) }

    val notifPerms = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray()
    val start = rememberPermissionAction(
        notifPerms,
        onDenied = { vm.notify("Sem permissão de notificação os alertas não aparecem") ; vm.watchStart() },
    ) { vm.watchStart() }

    val online = s.devices.count { it.online }
    val unknown = s.devices.filter { !it.trusted }
    val sorted = s.devices.sortedWith(compareBy<WatchDevice> { it.trusted }.thenByDescending { it.online })

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Vigia da rede", style = MaterialTheme.typography.titleMedium)
                        Text(
                            s.networkName?.let { "rede: $it" } ?: "nenhuma rede aprendida ainda",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = running, onCheckedChange = { if (it) start() else vm.watchStop() })
                }
                Text(
                    if (running) "Ligado em segundo plano: varre a cada ${s.intervalMin} min e notifica."
                    else "Desligado. Ligue para vigiar mesmo com o app fechado.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(2, 5, 15, 30).forEach { m ->
                        FilterChip(
                            selected = s.intervalMin == m,
                            onClick = { NetWatch.setInterval(m); if (running) vm.watchScanNow() },
                            label = { Text("$m min") },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = vm::watchScanNow, enabled = !scanning) { Text("Varrer agora") }
                    if (scanning) BusyIndicator()
                    Spacer(Modifier.weight(1f))
                    s.lastScan?.let { Mono("última ${fmt(it)}") }
                }
                s.note?.let {
                    val bad = it.startsWith("fora") || it.startsWith("VPN") || it.startsWith("sem")
                    Text(it, style = MaterialTheme.typography.bodySmall,
                        color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (s.note?.startsWith("fora") == true) {
                    OutlinedButton(onClick = { confirmReset = true }) { Text("Vigiar esta rede") }
                }
            }
        }

        if (s.network == null) {
            item {
                SectionCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Text(
                        "A primeira varredura aprende a rede: tudo o que estiver ligado vira “conhecido”. " +
                            "Faça isso com a rede no estado normal. Depois, qualquer IP novo gera alerta. " +
                            "Marque com ★ os aparelhos que você quer saber quando caem (câmera, servidor, Orange Pi…).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (s.devices.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("APARELHOS · $online online de ${s.devices.size}" + if (unknown.isNotEmpty()) " · ${unknown.size} desconhecido(s)" else "")
                    Spacer(Modifier.weight(1f))
                    if (unknown.isNotEmpty()) TextButton(onClick = NetWatch::trustAll) { Text("Confiar em todos") }
                }
            }
            items(sorted, key = { it.ip }) { d ->
                DeviceRow(d, onRename = { renaming = d })
            }
        }

        if (s.events.isNotEmpty()) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("EVENTOS")
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = NetWatch::clearEvents) { Text("Limpar") }
                }
            }
            items(s.events) { e ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Mono(fmt(e.time))
                    Text(
                        e.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = when (e.kind) {
                            WatchEvent.NEW, WatchEvent.DOWN -> MaterialTheme.colorScheme.error
                            WatchEvent.UP -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { confirmReset = true }) { Text("Recomeçar (esquecer tudo)") }
                Text(
                    "Aparelhos são identificados pelo IP: o Android não deixa o app ler os MACs. Se o roteador " +
                        "trocar o IP de um aparelho conhecido, ele aparece como novo — fixe os IPs no DHCP do " +
                        "roteador para evitar isso. Para alertas confiáveis com a tela apagada, tire o GhostLink " +
                        "da otimização de bateria.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    renaming?.let { d ->
        var text by remember(d.ip) { mutableStateOf(d.label ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Nome para ${d.ip}") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, placeholder = { Text(d.hostname ?: "ex.: Câmera da sala") }) },
            confirmButton = { TextButton(onClick = { NetWatch.rename(d.ip, text); renaming = null }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancelar") } },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Recomeçar o vigia?") },
            text = { Text("Apaga aparelhos, nomes e eventos. A próxima varredura aprende a rede atual como normal.") },
            confirmButton = {
                TextButton(onClick = { NetWatch.reset(); confirmReset = false; vm.watchScanNow() }) { Text("Recomeçar") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun DeviceRow(d: WatchDevice, onRename: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    SectionCard(
        container = if (!d.trusted) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(10.dp).clip(CircleShape).background(
                    if (d.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(d.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    listOfNotNull(
                        d.ip.takeIf { it != d.title },
                        d.hostname?.takeIf { it != d.title },
                        if (!d.trusted) "desconhecido" else null,
                        if (d.online) null else "visto ${fmt(d.lastSeen)}",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { NetWatch.setImportant(d.ip, !d.important) }) {
                Icon(if (d.important) Icons.Filled.Star else Icons.Outlined.StarBorder, "Importante")
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Mais") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Renomear") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(
                        text = { Text(if (d.trusted) "Marcar como desconhecido" else "Confiar") },
                        onClick = { menu = false; NetWatch.setTrusted(d.ip, !d.trusted) },
                    )
                    DropdownMenuItem(text = { Text("Esquecer") }, onClick = { menu = false; NetWatch.forget(d.ip) })
                }
            }
        }
    }
}

private fun fmt(t: Long): String {
    val today = System.currentTimeMillis() - t < 20 * 3600_000L
    return SimpleDateFormat(if (today) "HH:mm" else "dd/MM HH:mm", Locale.getDefault()).format(Date(t))
}
