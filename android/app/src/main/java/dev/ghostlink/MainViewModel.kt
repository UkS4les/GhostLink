package dev.ghostlink

import android.app.Application
import android.nfc.NdefMessage
import android.nfc.Tag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ghostlink.module.BleDevice
import dev.ghostlink.module.ConnStatus
import dev.ghostlink.module.EspFlasher
import dev.ghostlink.module.FirmwareAssets
import dev.ghostlink.module.IrCode
import dev.ghostlink.module.ModuleClient
import dev.ghostlink.module.UsbLink
import dev.ghostlink.module.WifiAp
import dev.ghostlink.module.WifiAttack
import dev.ghostlink.module.WifiProbe
import dev.ghostlink.module.bool
import dev.ghostlink.module.obj
import dev.ghostlink.module.str
import dev.ghostlink.phone.BleScanner
import dev.ghostlink.phone.Capabilities
import dev.ghostlink.phone.Capability
import dev.ghostlink.phone.ConnectedNet
import dev.ghostlink.phone.GattInspector
import dev.ghostlink.phone.GattService
import dev.ghostlink.phone.IrStore
import dev.ghostlink.phone.NetHost
import dev.ghostlink.phone.NetScanner
import dev.ghostlink.phone.NetService
import dev.ghostlink.phone.NetWatch
import dev.ghostlink.phone.NetWatchService
import dev.ghostlink.phone.PacketReport
import dev.ghostlink.phone.PacketTools
import dev.ghostlink.phone.PortBanner
import dev.ghostlink.phone.TrackerLog
import dev.ghostlink.phone.TrackerSighting
import dev.ghostlink.phone.Wardriving
import dev.ghostlink.phone.WarSpot
import dev.ghostlink.phone.NfcTagInfo
import dev.ghostlink.phone.NfcTools
import dev.ghostlink.phone.PhoneAp
import dev.ghostlink.phone.PhoneIr
import dev.ghostlink.phone.WifiScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val link = UsbLink(app)
    private val client = ModuleClient(link)
    private val irStore = IrStore(app)
    val phoneIr = PhoneIr(app)

    // ---- rádios do próprio celular ----
    private val phoneWifi = WifiScanner(app)
    private val phoneBle = BleScanner(app)
    private val gattInspector = GattInspector(app)
    private val netScanner = NetScanner(app)
    private val packetTools = PacketTools(app)
    private val wardriving = Wardriving(app)
    private val trackerLog = TrackerLog(app)

    // ---- módulo ----
    var status by mutableStateOf(ConnStatus.Disconnected)
        private set
    var info by mutableStateOf<JsonObject?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val console = mutableStateListOf<String>()

    // ---- Wi-Fi ----
    val wifiAps = mutableStateListOf<WifiAp>()
    val wifiProbes = mutableStateListOf<WifiProbe>()
    val wifiAttacks = mutableStateListOf<WifiAttack>()
    var wifiStats by mutableStateOf<JsonObject?>(null)
        private set
    var wifiBusy by mutableStateOf<String?>(null) // "wifi_scan" | "wifi_sniff"
        private set

    // ---- Wardriving (celular) ----
    val warSpots = mutableStateListOf<WarSpot>()
    var warRunning by mutableStateOf(false)
        private set
    var warStatus by mutableStateOf<String?>(null)
        private set
    private var warJob: kotlinx.coroutines.Job? = null

    // ---- Rastreadores (histórico/alarme) ----
    val trackerSightings = mutableStateListOf<TrackerSighting>()
    var blePairingSpam by mutableStateOf(0) // nº de anúncios de spam de pareamento na última varredura
        private set

    // ---- BLE ----
    val bleDevices = mutableStateMapOf<String, BleDevice>()
    var bleScanning by mutableStateOf(false)
        private set

    // ---- IR ----
    val irCaptures = mutableStateListOf<IrCode>()
    val irSaved = mutableStateListOf<IrCode>()
    var irListening by mutableStateOf(false)
        private set

    // ---- Dispositivo (hardware do celular) ----
    val capabilities = mutableStateListOf<Capability>()

    // ---- Wi-Fi pelo celular ----
    val phoneAps = mutableStateListOf<PhoneAp>()
    var phoneWifiScanning by mutableStateOf(false)
        private set
    var connectedNet by mutableStateOf<ConnectedNet?>(null)
        private set

    // ---- BLE pelo celular ----
    val phoneBleDevices = mutableStateMapOf<String, BleDevice>()
    var phoneBleScanning by mutableStateOf(false)
        private set

    // ---- GATT (recon de um dispositivo BLE) ----
    var gattTarget by mutableStateOf<String?>(null)
        private set
    var gattBusy by mutableStateOf(false)
        private set
    val gattServices = mutableStateListOf<GattService>()

    // ---- Recon de rede ----
    val netHosts = mutableStateListOf<NetHost>()
    val netServices = mutableStateListOf<NetService>()
    var netScanning by mutableStateOf<String?>(null) // "discover" | "ports" | "services" | null
        private set
    var netProgress by mutableStateOf<String?>(null)
        private set

    // ---- Pacotes (envio manual) ----
    var packetTarget by mutableStateOf("")
    val packetLog = mutableStateListOf<String>()
    var packetReport by mutableStateOf<PacketReport?>(null)
        private set
    var packetBusy by mutableStateOf<String?>(null)
        private set
    private var packetJob: Job? = null

    // ---- Flasher (gravar firmware) ----
    var flashing by mutableStateOf(false)
        private set
    var flashProgress by mutableStateOf(0)
        private set
    val flashLog = mutableStateListOf<String>()
    var needsFlash by mutableStateOf(false)
        private set

    // ---- NFC ----
    var nfcTag by mutableStateOf<NfcTagInfo?>(null)
        private set
    var nfcPendingWrite by mutableStateOf<String?>(null)
        private set
    @Volatile
    private var pendingNdef: NdefMessage? = null

    init {
        irSaved.addAll(irStore.load())
        trackerSightings.addAll(trackerLog.all())
        NetWatch.init(app)
        viewModelScope.launch { client.events.collect(::onEvent) }
        viewModelScope.launch {
            client.console.collect {
                console.add(it)
                if (console.size > 300) console.removeRange(0, console.size - 300)
            }
        }
        link.onClosed = { reason -> viewModelScope.launch { onDisconnected(reason ?: "Módulo desconectado") } }
    }

    fun consumeMessage() {
        message = null
    }

    /** Mostra uma mensagem na snackbar (ex.: permissão negada pela UI). */
    fun notify(text: String) {
        message = text
    }

    // ================= conexão =================

    fun connect() {
        if (status != ConnStatus.Disconnected) return
        viewModelScope.launch {
            status = ConnStatus.Connecting
            val driver = link.findDevice()
            if (driver == null) {
                status = ConnStatus.Disconnected
                message = "Nenhuma ESP32 encontrada. Confira o cabo OTG."
                return@launch
            }
            try {
                withContext(Dispatchers.IO) { link.open(driver) }
                status = ConnStatus.Connected
                delay(300)
                refreshInfo()
            } catch (e: Exception) {
                link.close()
                status = ConnStatus.Disconnected
                message = e.message ?: "Falha ao conectar"
            }
        }
    }

    fun disconnect() {
        link.close()
        onDisconnected(null)
    }

    private fun onDisconnected(reason: String?) {
        client.failAll()
        status = ConnStatus.Disconnected
        wifiBusy = null
        bleScanning = false
        irListening = false
        if (reason != null) message = reason
    }

    /** Chip do módulo conectado ("ESP32", "ESP8266"…), pelo info. */
    val moduleChip: String get() = info?.str("chip") ?: "Módulo"

    /** O módulo tem esta função? (lista "modules" do info; sem info, assume que sim.) */
    fun moduleHas(feature: String): Boolean {
        val mods = info?.get("modules") as? kotlinx.serialization.json.JsonArray ?: return true
        return mods.any { (it as? kotlinx.serialization.json.JsonPrimitive)?.content == feature }
    }

    fun refreshInfo() = viewModelScope.launch {
        val r = client.request("info")
        if (r?.bool("ok") == true) {
            info = r.obj("data")
            needsFlash = false
        } else {
            // Conectou pela serial mas não fala o protocolo GhostLink: provável falta de firmware.
            needsFlash = true
            message = "A placa não respondeu. Pode estar sem o firmware — use Gravar firmware."
        }
    }

    fun ping() = viewModelScope.launch {
        val start = System.currentTimeMillis()
        val r = client.request("ping")
        message = if (r != null) "Pong em ${System.currentTimeMillis() - start} ms" else "Sem resposta"
    }

    fun stopAll() = viewModelScope.launch { client.request("stop") }

    /** Inicia um comando de fluxo; se falhar, desfaz o estado de "ocupado". */
    private fun startFlow(cmd: String, args: JsonObject? = null, onFail: () -> Unit) = viewModelScope.launch {
        val r = client.request(cmd, args)
        if (r?.bool("ok") != true) {
            onFail()
            message = when (val err = r?.str("error")) {
                null -> "O módulo não respondeu"
                "busy" -> "O módulo está ocupado — toque em Parar"
                else -> "Erro: $err"
            }
        }
    }

    private fun onEvent(e: JsonObject) {
        val data = e.obj("data") ?: JsonObject(emptyMap())
        when (e.str("evt")) {
            "hello" -> info = data
            "wifi_ap" -> WifiAp.from(data).let { ap ->
                wifiAps.removeAll { it.bssid == ap.bssid }
                wifiAps.add(ap)
                wifiAps.sortByDescending { it.rssi }
            }
            "wifi_probe" -> {
                wifiProbes.add(0, WifiProbe.from(data))
                if (wifiProbes.size > 500) wifiProbes.removeAt(wifiProbes.lastIndex)
            }
            "wifi_stats" -> wifiStats = data
            "wifi_attack" -> {
                wifiAttacks.add(0, WifiAttack.from(data))
                if (wifiAttacks.size > 200) wifiAttacks.removeAt(wifiAttacks.lastIndex)
            }
            "ble_dev" -> BleDevice.from(data).let { dev ->
                val old = bleDevices[dev.addr]
                bleDevices[dev.addr] = dev.copy(
                    name = dev.name ?: old?.name,
                    seenCount = (old?.seenCount ?: 0) + 1,
                )
            }
            "ir_rx" -> {
                irCaptures.add(0, IrCode.from(data))
                if (irCaptures.size > 30) irCaptures.removeAt(irCaptures.lastIndex)
            }
            "done" -> when (e.str("cmd")) {
                "wifi_scan", "wifi_sniff" -> wifiBusy = null
                "ble_scan" -> bleScanning = false
                "ir_listen" -> irListening = false
            }
        }
    }

    // ================= Wi-Fi =================

    fun wifiScan() {
        wifiAps.clear()
        wifiBusy = "wifi_scan"
        startFlow("wifi_scan") { wifiBusy = null }
    }

    fun wifiSniff(channel: Int, secs: Int) {
        wifiProbes.clear()
        wifiAttacks.clear()
        wifiStats = null
        wifiBusy = "wifi_sniff"
        startFlow("wifi_sniff", buildJsonObject { put("ch", channel); put("secs", secs) }) { wifiBusy = null }
    }

    // ================= BLE =================

    fun bleScan(secs: Int) {
        bleDevices.clear()
        bleScanning = true
        startFlow("ble_scan", buildJsonObject { put("secs", secs) }) { bleScanning = false }
    }

    // ================= IR =================

    fun irListen() {
        irListening = true
        startFlow("ir_listen", buildJsonObject { put("secs", 60) }) { irListening = false }
    }

    fun irSendPhone(code: IrCode) {
        message = phoneIr.transmit(code) ?: "Enviado pelo Poco"
    }

    fun irSendModule(code: IrCode) = viewModelScope.launch {
        val args = buildJsonObject {
            if (code.proto != "UNKNOWN") {
                put("proto", code.proto)
                code.value?.let { put("value", it) }
                code.state?.let { put("state", it) }
                put("bits", code.bits)
            } else {
                putJsonArray("raw") { code.raw.forEach { add(it) } }
                put("khz", code.khz)
            }
        }
        val r = client.request("ir_send", args)
        message = if (r?.bool("ok") == true) "Enviado pela ESP32" else "Erro: ${r?.str("error") ?: "sem resposta"}"
    }

    fun irSave(code: IrCode, name: String) {
        irSaved.add(code.copy(name = name.ifBlank { code.summary }))
        persistIr()
    }

    fun irDelete(code: IrCode) {
        irSaved.remove(code)
        persistIr()
    }

    private fun persistIr() {
        val snapshot = irSaved.toList()
        viewModelScope.launch(Dispatchers.IO) { irStore.save(snapshot) }
    }

    // ================= Flasher =================

    fun flashFirmware() = viewModelScope.launch {
        if (flashing) return@launch
        // A gravação precisa da porta livre: desconecta a sessão normal.
        if (status != ConnStatus.Disconnected) {
            link.close()
            onDisconnected(null)
        }
        val driver = link.findDevice()
        if (driver == null) {
            message = "Nenhum módulo no USB. Ligue a ESP32/ESP8266 pelo cabo OTG."
            return@launch
        }
        if (!link.ensurePermission(driver)) {
            message = "Permissão USB negada"
            return@launch
        }
        flashing = true
        flashProgress = 0
        flashLog.clear()
        val log: (String) -> Unit = { line -> viewModelScope.launch(Dispatchers.Main) { flashLog.add(line) } }
        val flasher = EspFlasher(link.usbManager, driver)
        val result = flasher.flash(
            pick = { chip ->
                val bundle = FirmwareAssets.load(getApplication(), chip)
                log("Firmware ${bundle.version} para $chip")
                bundle.parts
            },
            log = log,
            onProgress = { pct -> viewModelScope.launch(Dispatchers.Main) { flashProgress = pct } },
        )
        flashing = false
        result.onSuccess {
            flashProgress = 100
            needsFlash = false
            message = "Firmware gravado! Reconecte o módulo."
        }.onFailure { e ->
            flashLog.add("ERRO: ${e.message}")
            message = "Falha na gravação: ${e.message}"
        }
    }

    // ================= Dispositivo =================

    fun refreshCapabilities() {
        capabilities.clear()
        capabilities.addAll(Capabilities.scan(getApplication()))
    }

    /** Monta um relatório de texto com tudo que foi coletado na sessão. */
    fun buildReport(): String = buildString {
        val now = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        appendLine("# GhostLink — relatório de sessão")
        appendLine("Gerado em: $now")
        appendLine()

        appendLine("## Hardware do aparelho")
        capabilities.forEach { appendLine("- ${it.title}: ${it.detail}") }
        appendLine()

        connectedNet?.let {
            appendLine("## Rede conectada")
            appendLine("SSID: ${it.ssid ?: "?"}   IP: ${it.ip ?: "?"}/${it.prefix ?: "?"}   gw: ${it.gateway ?: "?"}")
            appendLine("Sinal: ${it.rssi ?: "?"} dBm   ${it.linkSpeedMbps ?: "?"} Mbps   ${it.freq ?: "?"} MHz")
            appendLine()
        }

        if (phoneAps.isNotEmpty()) {
            appendLine("## Redes Wi-Fi (${phoneAps.size})")
            appendLine("ssid,bssid,rssi,banda,canal,seguranca,wps")
            phoneAps.forEach { appendLine("${it.ssid},${it.bssid},${it.rssi},${it.band},${it.channel},${it.security},${it.wps}") }
            appendLine()
        }

        val ble = if (phoneBleDevices.isNotEmpty()) phoneBleDevices.values else bleDevices.values
        if (ble.isNotEmpty()) {
            appendLine("## Dispositivos BLE (${ble.size})")
            appendLine("addr,rssi,nome,fabricante,rastreador")
            ble.forEach { appendLine("${it.addr},${it.rssi},${it.name ?: ""},${it.mfr?.let { m -> "0x%04X".format(m) } ?: ""},${it.trackerLabel ?: ""}") }
            appendLine()
        }

        if (netServices.isNotEmpty()) {
            appendLine("## Serviços na rede (${netServices.size})")
            netServices.forEach { appendLine("- [${it.source}] ${it.name} ${it.address} ${it.info}") }
            appendLine()
        }

        if (netHosts.isNotEmpty()) {
            appendLine("## Hosts da rede (${netHosts.size})")
            netHosts.forEach { h ->
                val ports = h.ports.joinToString("; ") { p -> "${p.port}/${p.service}${p.banner?.let { b -> " [$b]" } ?: ""}" }
                appendLine("- ${h.ip}${h.hostname?.let { " ($it)" } ?: ""}  ${h.latencyMs ?: "?"}ms  $ports")
            }
            appendLine()
        }

        nfcTag?.let { t ->
            appendLine("## Última tag NFC")
            appendLine("UID: ${t.uid}   Tipo: ${t.type}   Techs: ${t.techs.joinToString()}")
            t.ndef.forEach { appendLine("NDEF: $it") }
            appendLine()
        }

        appendLine("—")
        appendLine("Uso restrito aos próprios dispositivos/redes ou a engajamento autorizado.")
    }

    // ============ Wi-Fi pelo celular ============

    fun phoneWifiScan() = viewModelScope.launch {
        phoneWifiScanning = true
        connectedNet = phoneWifi.connected()
        try {
            if (!phoneWifi.isEnabled()) {
                message = "Ligue o Wi-Fi do celular para escanear"
                return@launch
            }
            val aps = phoneWifi.scan()
            phoneAps.clear()
            phoneAps.addAll(aps)
            if (aps.isEmpty()) message = "Nada no scan (o SO pode ter limitado; tente de novo em alguns segundos)"
        } catch (e: SecurityException) {
            message = "Falta permissão de localização para o scan de Wi-Fi"
        } catch (e: Exception) {
            message = e.message ?: "Falha no scan de Wi-Fi"
        } finally {
            phoneWifiScanning = false
        }
    }

    // ============ BLE pelo celular ============

    fun phoneBleScan(secs: Int) = viewModelScope.launch {
        if (!phoneBle.isEnabled()) {
            message = "Ligue o Bluetooth do celular para escanear"
            return@launch
        }
        phoneBleDevices.clear()
        phoneBleScanning = true
        try {
            phoneBle.scan(secs) { dev ->
                val old = phoneBleDevices[dev.addr]
                phoneBleDevices[dev.addr] = dev.copy(
                    name = dev.name ?: old?.name,
                    seenCount = (old?.seenCount ?: 0) + 1,
                )
            }
        } catch (e: SecurityException) {
            message = "Falta permissão de Bluetooth para o scan"
        } catch (e: Exception) {
            message = e.message ?: "Falha no scan BLE"
        } finally {
            phoneBleScanning = false
            analyzeBleScan()
        }
    }

    /** Após a varredura: atualiza o histórico de rastreadores e conta spam de pareamento. */
    private fun analyzeBleScan() {
        val devices = phoneBleDevices.values.toList()
        blePairingSpam = devices.count { it.pairing }
        val nowFollowing = trackerLog.record(devices.filter { it.isTracker })
        trackerSightings.clear()
        trackerSightings.addAll(trackerLog.all())
        if (nowFollowing.isNotEmpty()) {
            val n = nowFollowing.first()
            message = "⚠ ${n.label} parece estar te seguindo (${n.scans} varreduras)"
        } else if (blePairingSpam >= 4) {
            message = "⚠ $blePairingSpam anúncios de pareamento — possível spam BLE por perto"
        }
    }

    fun forgetTracker(addr: String) {
        trackerLog.forget(addr)
        trackerSightings.clear()
        trackerSightings.addAll(trackerLog.all())
    }

    fun clearTrackers() {
        trackerLog.clear()
        trackerSightings.clear()
    }

    fun isFollowing(s: TrackerSighting): Boolean = trackerLog.isFollowing(s)

    // ============ Wardriving ============

    fun warToggle(onNeedPerms: () -> Unit) {
        if (warRunning) warStop() else warStart(onNeedPerms)
    }

    private fun warStart(onNeedPerms: () -> Unit) {
        if (!phoneWifi.isEnabled()) {
            message = "Ligue o Wi-Fi para o wardriving"
            return
        }
        if (!wardriving.gpsEnabled()) {
            message = "Ligue o GPS (localização) para o wardriving"
            onNeedPerms()
            return
        }
        wardriving.start()
        warRunning = true
        warStatus = "procurando posição do GPS…"
        warJob = viewModelScope.launch {
            while (warRunning) {
                try {
                    val aps = phoneWifi.scan()
                    val added = wardriving.record(aps)
                    warSpots.clear()
                    warSpots.addAll(wardriving.spots().sortedByDescending { it.lastSeen })
                    val loc = wardriving.location()
                    warStatus = if (loc == null) "procurando posição do GPS…"
                    else "%d redes · %.5f, %.5f%s".format(
                        warSpots.size, loc.latitude, loc.longitude,
                        if (added > 0) " · +$added" else "",
                    )
                } catch (e: SecurityException) {
                    message = "Falta permissão de localização"
                    warStop()
                    return@launch
                } catch (e: Exception) {
                    warStatus = e.message
                }
                delay(4000)
            }
        }
    }

    fun warStop() {
        warRunning = false
        warJob?.cancel()
        wardriving.stop()
        warStatus = if (warSpots.isEmpty()) null else "${warSpots.size} redes mapeadas"
    }

    fun warClear() {
        wardriving.clear()
        warSpots.clear()
        warStatus = null
    }

    fun warCsv(): String = wardriving.toWigleCsv()

    fun inspectGatt(address: String, name: String?) {
        gattTarget = name ?: address
        gattBusy = true
        gattServices.clear()
        viewModelScope.launch {
            val r = gattInspector.inspect(address)
            gattBusy = false
            r.onSuccess { svcs ->
                gattServices.addAll(svcs)
                if (svcs.isEmpty()) message = "Nenhum serviço legível"
            }.onFailure { e ->
                message = e.message ?: "Falha ao inspecionar"
                gattTarget = null
            }
        }
    }

    fun closeGatt() {
        gattTarget = null
        gattServices.clear()
    }

    // ============ Recon de rede ============

    fun netDiscover() {
        val net = phoneWifi.connected().also { connectedNet = it }
        val ip = net?.ip
        if (ip == null) {
            message = "Conecte o celular a uma rede Wi-Fi primeiro"
            return
        }
        netHosts.clear()
        netScanning = "discover"
        netProgress = "procurando hosts em $ip/24…"
        viewModelScope.launch {
            try {
                val n = netScanner.discover(ip, net.prefix ?: 24) { host ->
                    viewModelScope.launch {
                        netHosts.removeAll { it.ip == host.ip }
                        netHosts.add(host)
                        netHosts.sortBy { ipKey(it.ip) }
                    }
                }
                netProgress = "$n host(s) encontrados"
            } catch (e: Exception) {
                message = e.message ?: "Falha na descoberta"
            } finally {
                netScanning = null
            }
        }
    }

    fun netScanPorts(ip: String) {
        netScanning = "ports"
        netProgress = "escaneando portas de $ip…"
        viewModelScope.launch {
            try {
                val ports = netScanner.scanPorts(ip, netScanner.commonPorts)
                val idx = netHosts.indexOfFirst { it.ip == ip }
                if (idx >= 0) netHosts[idx] = netHosts[idx].copy(ports = ports)
                netProgress = if (ports.isEmpty()) "nenhuma porta comum aberta em $ip"
                else "${ports.size} porta(s) aberta(s) em $ip"
            } catch (e: Exception) {
                message = e.message ?: "Falha no scan de portas"
            } finally {
                netScanning = null
            }
        }
    }

    fun netVpnActive(): Boolean = netScanner.isVpnActive()

    fun netDiscoverServices() {
        netServices.clear()
        netScanning = "services"
        netProgress = "procurando serviços (mDNS/SSDP)…"
        viewModelScope.launch {
            try {
                val n = netScanner.discoverServices { svc ->
                    viewModelScope.launch { netServices.add(svc) }
                }
                netProgress = "$n serviço(s) anunciado(s)"
            } catch (e: Exception) {
                message = e.message ?: "Falha na descoberta de serviços"
            } finally {
                netScanning = null
            }
        }
    }

    // ============ Pacotes ============

    /** Roda uma ferramenta de [PacketTools]; cada linha do [log] vai para o console da tela. */
    fun packetRun(label: String, block: suspend PacketTools.(log: (String) -> Unit) -> PacketReport) {
        if (packetJob?.isActive == true) return
        packetLog.clear()
        packetReport = null
        packetBusy = label
        val log: (String) -> Unit = { line ->
            viewModelScope.launch {
                packetLog.add(line)
                if (packetLog.size > 500) packetLog.removeRange(0, packetLog.size - 500)
            }
        }
        packetJob = viewModelScope.launch {
            try {
                packetReport = packetTools.block(log)
            } catch (e: CancellationException) {
                packetLog.add("— interrompido")
                throw e
            } catch (e: Exception) {
                packetLog.add("erro: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                packetBusy = null
            }
        }
    }

    fun packetStop() {
        packetJob?.cancel()
    }

    fun packetNet(): ConnectedNet? = phoneWifi.connected().also { connectedNet = it }

    fun packetDnsServer(): String? = packetTools.systemDns()

    // ============ Vigia da rede ============

    fun watchStart() = NetWatchService.start(getApplication())

    fun watchStop() = NetWatchService.stop(getApplication())

    fun watchScanNow() {
        if (NetWatch.running.value) NetWatchService.scanNow(getApplication())
        else viewModelScope.launch(Dispatchers.IO) { NetWatch.scanOnce(getApplication()) }
    }

    private fun ipKey(ip: String): Int =
        ip.substringAfterLast('.').toIntOrNull() ?: 0

    // ================= NFC =================

    fun nfcPrepareWrite(isUrl: Boolean, value: String) {
        if (value.isBlank()) return
        pendingNdef = if (isUrl) NfcTools.uriMessage(value) else NfcTools.textMessage(value)
        nfcPendingWrite = (if (isUrl) "URL: " else "Texto: ") + value
    }

    fun nfcCancelWrite() {
        pendingNdef = null
        nfcPendingWrite = null
    }

    /** Chamado pelo NFC do sistema numa thread de fundo. */
    fun onNfcTag(tag: Tag) {
        val toWrite = pendingNdef
        val writeResult = toWrite?.let { NfcTools.write(tag, it) }
        val read = NfcTools.read(tag)
        viewModelScope.launch {
            nfcTag = read
            if (writeResult != null) {
                message = writeResult
                nfcCancelWrite()
            }
        }
    }

    override fun onCleared() {
        link.close()
    }
}
