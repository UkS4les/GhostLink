package dev.ghostlink.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.module.WifiAp
import dev.ghostlink.module.WifiProbe
import dev.ghostlink.module.int
import dev.ghostlink.phone.ConnectedNet
import dev.ghostlink.phone.NetHost
import dev.ghostlink.phone.NetService
import dev.ghostlink.phone.PhoneAp
import dev.ghostlink.phone.Permissions

@Composable
fun WifiScreen(vm: MainViewModel) {
    var view by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("Redes", "Sniffer", "LAN", "Pacotes", "Vigia", "Wardriving").forEachIndexed { i, label ->
                FilterChip(selected = view == i, onClick = { view = i }, label = { Text(label) })
            }
        }

        when (view) {
            0 -> NetworksView(vm)
            1 -> SnifferSection(vm)
            2 -> LanReconView(vm) { ip ->
                vm.packetTarget = ip
                view = 3
            }
            3 -> PacketView(vm)
            4 -> WatchView(vm)
            else -> WardrivingView(vm)
        }
    }
}

// ================= Redes (celular ou módulo) =================

@Composable
private fun NetworksView(vm: MainViewModel) {
    var src by rememberSaveable { mutableIntStateOf(0) } // 0 = celular, 1 = módulo

    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(src == 0, { src = 0 }, label = { Text("Celular") })
        FilterChip(src == 1, { src = 1 }, label = { Text("Módulo") })
    }

    if (src == 0) {
        val scan = rememberPermissionAction(
            perms = Permissions.wifi,
            onDenied = { vm.notify("Permissão de localização negada — o Android exige para o scan de Wi-Fi") },
        ) { vm.phoneWifiScan() }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = scan, enabled = !vm.phoneWifiScanning) { Text("Escanear (celular)") }
            if (vm.phoneWifiScanning) BusyIndicator()
        }
        vm.connectedNet?.let { ConnectedCard(it) }
        PhoneApList(vm.phoneAps)
    } else {
        val busy = vm.wifiBusy != null
        if (vm.status != ConnStatus.Connected) {
            Text("A varredura pelo módulo precisa do módulo conectado (aba Módulo).",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = vm::wifiScan, enabled = vm.status == ConnStatus.Connected && !busy) { Text("Escanear (módulo)") }
            if (busy) {
                OutlinedButton(onClick = { vm.stopAll() }) { Text("Parar") }
                BusyIndicator()
            }
        }
        EspApList(vm.wifiAps)
    }
}

@Composable
private fun ConnectedCard(n: ConnectedNet) {
    SectionCard(container = MaterialTheme.colorScheme.secondaryContainer) {
        Label("CONECTADO")
        Text(n.ssid ?: "(rede atual)", style = MaterialTheme.typography.titleSmall)
        n.ip?.let { Mono("IP $it/${n.prefix ?: "?"}   gw ${n.gateway ?: "?"}") }
        Mono(buildString {
            n.rssi?.let { append("$it dBm  ") }
            n.linkSpeedMbps?.let { append("$it Mbps  ") }
            n.freq?.let { append("${it} MHz") }
        })
    }
}

@Composable
private fun PhoneApList(aps: List<PhoneAp>) {
    if (aps.isEmpty()) {
        Text("Nenhuma rede ainda. Toque em Escanear.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Label("${aps.size} redes")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(aps, key = { it.bssid }) { ap ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ap.ssid.ifEmpty { "(rede oculta)" },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontStyle = if (ap.hidden) FontStyle.Italic else FontStyle.Normal,
                    )
                    SignalText(ap.rssi)
                }
                val insecure = ap.security == "aberta" || ap.security == "WEP"
                val secColor = if (insecure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${ap.band} · canal ${ap.channel}", style = MaterialTheme.typography.bodySmall)
                    Text(ap.security, style = MaterialTheme.typography.bodySmall, color = secColor)
                    if (ap.wps) Text("WPS", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Mono(ap.bssid)
            }
        }
    }
}

@Composable
private fun EspApList(aps: List<WifiAp>) {
    if (aps.isEmpty()) {
        Text("Nenhuma rede ainda. Conecte o módulo e toque em Escanear.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Label("${aps.size} redes")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(aps, key = { it.bssid }) { ap ->
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ap.ssid.ifEmpty { "(rede oculta)" },
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontStyle = if (ap.ssid.isEmpty()) FontStyle.Italic else FontStyle.Normal,
                    )
                    SignalText(ap.rssi)
                }
                val encColor = if (ap.enc == "open" || ap.enc == "wep") MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Mono(ap.bssid)
                    Text("canal ${ap.ch}", style = MaterialTheme.typography.bodySmall)
                    Text(ap.enc.uppercase(), style = MaterialTheme.typography.bodySmall, color = encColor)
                }
            }
        }
    }
}

// ================= Sniffer (pelo módulo) =================

@Composable
private fun SnifferSection(vm: MainViewModel) {
    if (vm.status != ConnStatus.Connected) {
        RequireModule(vm.status, vm::connect) {}
        return
    }
    val busy = vm.wifiBusy != null
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { vm.wifiSniff(channel = 0, secs = 60) }, enabled = !busy) { Text("Escutar 60 s") }
        if (busy) {
            OutlinedButton(onClick = { vm.stopAll() }) { Text("Parar") }
            BusyIndicator()
        }
    }
    Text(
        "Escuta passiva pelo módulo: mostra quais redes os aparelhos ao redor procuram. " +
            "O rádio do celular não faz isso. Nada é transmitido; não guarde nem compartilhe esses dados.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    vm.wifiStats?.let { s ->
        Mono("canal ${s.int("ch")} · beacons ${s.int("beacons")} · probes ${s.int("probes")} · únicos ${s.int("unique")}")
    }
    val deauths = vm.wifiAttacks
    if (deauths.isNotEmpty()) {
        SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
            Text(
                "⚠ ${deauths.size} quadro(s) de deauth/disassoc detectados. Uma rajada assim é um " +
                    "ataque de deauth (alguém derrubando clientes da rede). O módulo só detecta — não transmite.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (deauths.isNotEmpty()) {
            item { Label("ATAQUES · ${deauths.size}") }
            items(deauths.take(50)) { a -> AttackRow(a) }
            item { Label("PROBE REQUESTS") }
        }
        items(vm.wifiProbes) { p -> ProbeRow(p) }
    }
}

@Composable
private fun AttackRow(a: dev.ghostlink.module.WifiAttack) {
    SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${a.kindLabel}${if (a.broadcast) " (broadcast)" else ""}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SignalText(a.rssi)
        }
        Mono("rede ${a.bssid} · canal ${a.ch} · motivo ${a.reason}")
        Mono("de ${a.src} → ${a.dst}")
    }
}

@Composable
private fun ProbeRow(p: WifiProbe) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.ssid.ifEmpty { "(qualquer rede)" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            SignalText(p.rssi)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Mono(p.mac)
            if (p.random) Text("MAC aleatório", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            Text("canal ${p.ch}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ================= Rede local (recon) =================

@Composable
private fun LanReconView(vm: MainViewModel, onSendPacket: (String) -> Unit) {
    SectionCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Text(
            "Recon da rede conectada: hosts, portas TCP com banner e serviços anunciados " +
                "(mDNS/SSDP). Tipo nmap — use só em redes autorizadas.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (vm.netVpnActive()) {
        SectionCard(container = MaterialTheme.colorScheme.errorContainer) {
            Text(
                "VPN ativa (ex.: Tor/Orbot) tunelando o app: o tráfego vai pelo túnel e não alcança a LAN " +
                    "(hosts aparecem a mais ou a menos). Desligue a VPN, ou exclua o GhostLink dos apps tunelados, para o recon local.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    val busy = vm.netScanning != null
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = vm::netDiscover, enabled = !busy) { Text("Hosts") }
        OutlinedButton(onClick = vm::netDiscoverServices, enabled = !busy) { Text("Serviços") }
        if (busy) BusyIndicator()
    }
    vm.netProgress?.let { Mono(it, Modifier.fillMaxWidth()) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (vm.netServices.isNotEmpty()) {
            item { Label("SERVIÇOS · ${vm.netServices.size}") }
            items(vm.netServices) { svc -> ServiceRow(svc) }
            item { Label("HOSTS · ${vm.netHosts.size}") }
        }
        items(vm.netHosts, key = { it.ip }) { host -> HostRow(host, enabled = !busy, onPacket = { onSendPacket(host.ip) }) { vm.netScanPorts(host.ip) } }
    }
}

@Composable
private fun ServiceRow(svc: NetService) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(svc.name.ifBlank { "(serviço)" }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(svc.source, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (svc.address.isNotBlank()) Mono(svc.address)
            if (svc.info.isNotBlank() && svc.info != svc.name) Text(svc.info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun HostRow(host: NetHost, enabled: Boolean, onPacket: () -> Unit, onScanPorts: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(host.ip, style = MaterialTheme.typography.titleSmall)
                host.hostname?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            host.latencyMs?.let { Mono("${it} ms") }
            TextButton(onClick = onPacket) { Text("Pacote") }
            OutlinedButton(onClick = onScanPorts, enabled = enabled) { Text("Portas") }
        }
        host.ports.forEach { pb ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${pb.port}/${pb.service}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                pb.banner?.let { Mono(it, Modifier.weight(1f)) }
            }
        }
    }
}
