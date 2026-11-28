package dev.ghostlink.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ghostlink.MainViewModel
import dev.ghostlink.phone.PacketTools
import dev.ghostlink.phone.Payload

enum class PacketTool(val label: String, val help: String) {
    Ping("Ping", "ICMP echo: o host está vivo? Latência, perda e TTL (que dá uma pista do sistema)."),
    Trace("Traceroute", "Mostra cada roteador no caminho até o destino, aumentando o TTL um salto por vez."),
    Tcp("TCP", "Abre uma conexão (como o netcat), manda o payload e mostra a resposta. Use TLS para portas tipo 443."),
    Udp("UDP", "Manda um datagrama e espera resposta. Aceita broadcast (ex.: x.x.x.255)."),
    Dns("DNS", "Monta a consulta DNS à mão e decodifica a resposta: A, AAAA, MX, TXT, PTR…"),
    Http("HTTP", "Requisição HTTP crua: você vê exatamente os bytes que saem e que voltam."),
    Wol("Wake-on-LAN", "Liga um PC da sua rede mandando o magic packet para o MAC dele."),
    Listen("Escutar", "Abre uma porta no celular e mostra tudo o que chegar. Teste de firewall e de cliente."),
}

@Composable
fun PacketView(vm: MainViewModel) {
    val net = remember { vm.packetNet() }
    var tool by rememberSaveable { mutableStateOf(PacketTool.Ping) }

    var count by rememberSaveable { mutableStateOf("4") }
    var size by rememberSaveable { mutableStateOf("56") }
    var hops by rememberSaveable { mutableStateOf("30") }
    var port by rememberSaveable { mutableStateOf("80") }
    var payload by rememberSaveable { mutableStateOf("") }
    var hex by rememberSaveable { mutableStateOf(false) }
    var tls by rememberSaveable { mutableStateOf(false) }
    var wait by rememberSaveable { mutableStateOf("2000") }
    var dnsType by rememberSaveable { mutableStateOf("A") }
    var dnsServer by rememberSaveable { mutableStateOf(vm.packetDnsServer() ?: net?.gateway ?: "1.1.1.1") }
    var method by rememberSaveable { mutableStateOf("GET") }
    var headers by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var mac by rememberSaveable { mutableStateOf("") }
    var bcast by rememberSaveable { mutableStateOf(PacketTools.broadcastFor(net?.ip, net?.prefix)) }
    var wolPort by rememberSaveable { mutableStateOf("9") }
    var listenUdp by rememberSaveable { mutableStateOf(false) }
    var listenPort by rememberSaveable { mutableStateOf("4444") }
    var listenSecs by rememberSaveable { mutableStateOf("60") }
    var reply by rememberSaveable { mutableStateOf("") }

    val busy = vm.packetBusy != null

    fun num(s: String, def: Int, range: IntRange) = (s.trim().toIntOrNull() ?: def).coerceIn(range)

    val run: () -> Unit = run@{
        val target = vm.packetTarget.trim()
        val needsTarget = tool !in setOf(PacketTool.Wol, PacketTool.Listen)
        if (needsTarget && target.isEmpty()) {
            vm.notify("Informe o destino")
            return@run
        }
        try {
            when (tool) {
                PacketTool.Ping -> {
                    val c = num(count, 4, 1..100)
                    val sz = num(size, 56, 0..1472)
                    vm.packetRun("ping") { log -> ping(target, c, sz, log) }
                }
                PacketTool.Trace -> {
                    val h = num(hops, 30, 1..64)
                    vm.packetRun("traceroute") { log -> traceroute(target, h, log) }
                }
                PacketTool.Tcp -> {
                    val p = num(port, 80, 1..65535)
                    val data = Payload.parse(payload, hex)
                    val w = num(wait, 2000, 100..15000)
                    vm.packetRun("tcp") { log -> tcp(target, p, data, tls, w, log) }
                }
                PacketTool.Udp -> {
                    val p = num(port, 53, 1..65535)
                    val data = Payload.parse(payload, hex)
                    val w = num(wait, 2000, 100..15000)
                    vm.packetRun("udp") { log -> udp(target, p, data, w, log) }
                }
                PacketTool.Dns -> {
                    val srv = dnsServer.trim().ifEmpty { "1.1.1.1" }
                    vm.packetRun("dns") { log -> dns(target, dnsType, srv, log) }
                }
                PacketTool.Http -> {
                    val m = method.trim().uppercase().ifEmpty { "GET" }
                    vm.packetRun("http") { log -> http(target, m, headers, body, log) }
                }
                PacketTool.Wol -> {
                    val p = num(wolPort, 9, 1..65535)
                    val b = bcast.trim().ifEmpty { "255.255.255.255" }
                    vm.packetRun("wol") { log -> wakeOnLan(mac, b, p, log) }
                }
                PacketTool.Listen -> {
                    val p = num(listenPort, 4444, 1..65535)
                    val s = num(listenSecs, 60, 5..600)
                    val r = reply.takeIf { it.isNotEmpty() }?.let { Payload.parse(it, hex) }
                    vm.packetRun("listen") { log -> listen(listenUdp, p, s, r, log) }
                }
            }
        } catch (e: IllegalArgumentException) {
            vm.notify(e.message ?: "Valor inválido")
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PacketTool.entries.forEach { t ->
                    FilterChip(selected = tool == t, onClick = { tool = t }, label = { Text(t.label) }, enabled = !busy)
                }
            }
        }
        item {
            SectionCard(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(tool.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (net?.ip != null) Mono("celular ${net.ip}/${net.prefix ?: "?"} · gateway ${net.gateway ?: "?"}")
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                when (tool) {
                    PacketTool.Wol, PacketTool.Listen -> Unit
                    else -> Field(
                        when (tool) {
                            PacketTool.Http -> "URL (ex.: http://192.168.0.1/)"
                            PacketTool.Dns -> "Nome (ou IP para PTR)"
                            else -> "Destino (IP ou nome)"
                        },
                        vm.packetTarget, { vm.packetTarget = it },
                    )
                }
                when (tool) {
                    PacketTool.Ping -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field("Quantidade", count, { count = it }, Modifier.weight(1f), number = true)
                        Field("Bytes", size, { size = it }, Modifier.weight(1f), number = true)
                    }
                    PacketTool.Trace -> Field("Máx. saltos", hops, { hops = it }, number = true)
                    PacketTool.Tcp, PacketTool.Udp -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Porta", port, { port = it }, Modifier.weight(1f), number = true)
                            Field("Espera (ms)", wait, { wait = it }, Modifier.weight(1f), number = true)
                        }
                        Field(if (hex) "Payload (hex)" else "Payload (texto, aceita \\r\\n \\xNN)", payload, { payload = it }, singleLine = false)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Check("Hex", hex) { hex = it }
                            if (tool == PacketTool.Tcp) Check("TLS", tls) { tls = it }
                        }
                    }
                    PacketTool.Dns -> {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            PacketTools.DNS_TYPES.keys.forEach { t ->
                                FilterChip(selected = dnsType == t, onClick = { dnsType = t }, label = { Text(t) })
                            }
                        }
                        Field("Servidor DNS", dnsServer, { dnsServer = it })
                    }
                    PacketTool.Http -> {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS").forEach { m ->
                                FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m) })
                            }
                        }
                        Field("Cabeçalhos extras (um por linha)", headers, { headers = it }, singleLine = false)
                        if (method in setOf("POST", "PUT")) Field("Corpo", body, { body = it }, singleLine = false)
                    }
                    PacketTool.Wol -> {
                        Field("MAC do PC (AA:BB:CC:DD:EE:FF)", mac, { mac = it })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Broadcast", bcast, { bcast = it }, Modifier.weight(2f))
                            Field("Porta", wolPort, { wolPort = it }, Modifier.weight(1f), number = true)
                        }
                    }
                    PacketTool.Listen -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field("Porta", listenPort, { listenPort = it }, Modifier.weight(1f), number = true)
                            Field("Segundos", listenSecs, { listenSecs = it }, Modifier.weight(1f), number = true)
                        }
                        Field("Resposta automática (opcional)", reply, { reply = it })
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Check("UDP (senão TCP)", listenUdp) { listenUdp = it }
                            Check("Hex", hex) { hex = it }
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = run, enabled = !busy) { Text(if (tool == PacketTool.Listen) "Escutar" else "Enviar") }
                OutlinedButton(onClick = vm::packetStop, enabled = busy) { Text("Parar") }
                if (busy) BusyIndicator()
            }
        }

        vm.packetReport?.let { r ->
            item {
                SectionCard {
                    Label("CAMADAS")
                    r.layers.forEach { l ->
                        Row {
                            Text(l.name, Modifier.width(118.dp), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary)
                            Text(l.detail, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        if (vm.packetLog.isNotEmpty()) {
            item { Label("SAÍDA") }
            items(vm.packetLog) { line -> Mono(line, Modifier.fillMaxWidth()) }
        }

        vm.packetReport?.let { r ->
            r.sent?.takeIf { it.isNotEmpty() }?.let { b -> item { HexCard("ENVIADO · ${b.size} B", b) } }
            r.received?.takeIf { it.isNotEmpty() }?.let { b -> item { HexCard("RECEBIDO · ${b.size} B", b) } }
            item {
                Text(
                    "Sem root o Android não entrega os cabeçalhos IP/TCP crus: as camadas mostram os valores reais " +
                        "da conexão, e o hex mostra o payload. Use só em redes e hosts autorizados.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HexCard(title: String, bytes: ByteArray) {
    SectionCard {
        Label(title)
        Text(
            Payload.dump(bytes),
            Modifier.horizontalScroll(rememberScrollState()),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Normal,
            softWrap = false,
        )
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    number: Boolean = false,
    singleLine: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        label = { Text(label) },
        singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Uri),
    )
}

@Composable
private fun Check(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
