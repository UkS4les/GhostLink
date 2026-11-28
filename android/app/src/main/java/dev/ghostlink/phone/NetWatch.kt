package dev.ghostlink.phone

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Um aparelho visto na rede vigiada. Identificado pelo IP (o Android 10+ não deixa ler a tabela ARP). */
@Serializable
data class WatchDevice(
    val ip: String,
    val hostname: String? = null,
    val label: String? = null,
    val trusted: Boolean = false,
    val important: Boolean = false,
    val firstSeen: Long,
    val lastSeen: Long,
    val online: Boolean = true,
    val missed: Int = 0,
) {
    val title: String get() = label ?: hostname ?: ip
}

@Serializable
data class WatchEvent(val time: Long, val kind: String, val text: String) {
    companion object {
        const val NEW = "new"
        const val DOWN = "down"
        const val UP = "up"
        const val INFO = "info"
    }
}

@Serializable
data class WatchState(
    /** Chave da rede vigiada (sub-rede, ex.: 192.168.0.0/24). null = ainda não aprendeu. */
    val network: String? = null,
    val networkName: String? = null,
    val devices: List<WatchDevice> = emptyList(),
    val events: List<WatchEvent> = emptyList(),
    val lastScan: Long? = null,
    val intervalMin: Int = 5,
    /** Situação da última varredura (ex.: "fora da rede vigiada"). */
    val note: String? = null,
)

/**
 * Vigia da rede: varre a sub-rede de tempos em tempos e avisa quando entra um aparelho
 * desconhecido ou quando um aparelho marcado como importante cai/volta.
 *
 * Descoberta pelo [HostProbe] (ping + TCP). Só pacotes comuns; sem flood.
 */
object NetWatch {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _state = MutableStateFlow(WatchState())
    val state: StateFlow<WatchState> = _state.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    /** O serviço em segundo plano está rodando? (O serviço liga/desliga isso.) */
    val running = MutableStateFlow(false)

    private val lock = Mutex()
    private var file: File? = null

    /** Faltas seguidas antes de considerar o aparelho fora do ar (evita alarme por um ping perdido). */
    private const val MISSES_TO_DOWN = 2
    private const val MAX_EVENTS = 100

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val f = File(context.applicationContext.filesDir, "netwatch.json")
        file = f
        _state.value = runCatching { json.decodeFromString<WatchState>(f.readText()) }.getOrDefault(WatchState())
    }

    @Synchronized
    private fun update(f: (WatchState) -> WatchState) {
        val s = f(_state.value)
        _state.value = s
        runCatching { file?.writeText(json.encodeToString(WatchState.serializer(), s)) }
    }

    // ---------------- ações da tela ----------------

    fun setInterval(min: Int) = update { it.copy(intervalMin = min) }
    fun setTrusted(ip: String, v: Boolean) = editDevice(ip) { it.copy(trusted = v) }
    fun setImportant(ip: String, v: Boolean) = editDevice(ip) { it.copy(important = v, trusted = it.trusted || v) }
    fun rename(ip: String, label: String) = editDevice(ip) { it.copy(label = label.trim().ifEmpty { null }) }
    fun forget(ip: String) = update { s -> s.copy(devices = s.devices.filterNot { it.ip == ip }) }
    fun trustAll() = update { s -> s.copy(devices = s.devices.map { it.copy(trusted = true) }) }
    fun clearEvents() = update { it.copy(events = emptyList()) }

    /** Esquece tudo: a próxima varredura aprende a rede atual como "normal". */
    fun reset() = update { WatchState(intervalMin = it.intervalMin) }

    private fun editDevice(ip: String, f: (WatchDevice) -> WatchDevice) =
        update { s -> s.copy(devices = s.devices.map { if (it.ip == ip) f(it) else it }) }

    // ---------------- varredura ----------------

    /** Faz uma varredura e devolve os eventos novos (para virar notificação). */
    suspend fun scanOnce(context: Context): List<WatchEvent> = lock.withLock {
        init(context)
        _scanning.value = true
        try {
            doScan(context)
        } finally {
            _scanning.value = false
        }
    }

    private suspend fun doScan(context: Context): List<WatchEvent> {
        val now = System.currentTimeMillis()
        val net = WifiScanner(context).connected()
        val myIp = net?.ip
        if (net == null || myIp == null) {
            update { it.copy(note = "sem Wi-Fi — varredura pulada", lastScan = now) }
            return emptyList()
        }
        val prefix = (net.prefix ?: 24).coerceIn(24, 30) // /16 seriam 65 mil IPs: limita a uma /24
        val base = myIp.substringBeforeLast('.')
        val key = "$base.0/$prefix"
        val current = _state.value
        if (current.network != null && current.network != key) {
            update { it.copy(note = "fora da rede vigiada (${it.networkName ?: it.network})", lastScan = now) }
            return emptyList()
        }
        val learning = current.network == null

        val found = sweep(base, prefix, myIp)

        val events = mutableListOf<WatchEvent>()
        val known = current.devices.associateBy { it.ip }.toMutableMap()
        for ((ip, host) in found) {
            val old = known[ip]
            if (old == null) {
                known[ip] = WatchDevice(ip, host, trusted = learning, firstSeen = now, lastSeen = now)
                if (!learning) events += WatchEvent(now, WatchEvent.NEW, "Aparelho desconhecido: $ip" + (host?.let { " ($it)" } ?: ""))
            } else {
                if (!old.online && old.important) events += WatchEvent(now, WatchEvent.UP, "${old.title} voltou")
                known[ip] = old.copy(hostname = host ?: old.hostname, lastSeen = now, online = true, missed = 0)
            }
        }
        for ((ip, d) in known.toMap()) {
            if (ip in found) continue
            val missed = d.missed + 1
            val down = missed >= MISSES_TO_DOWN
            if (down && d.online && d.important) events += WatchEvent(now, WatchEvent.DOWN, "${d.title} caiu (sem resposta)")
            known[ip] = d.copy(missed = missed, online = !down && d.online)
        }
        if (learning) {
            events += WatchEvent(now, WatchEvent.INFO, "Rede aprendida: ${found.size} aparelho(s) marcados como conhecidos")
        }

        val vpn = NetScanner(context).isVpnActive()
        update { s ->
            s.copy(
                network = key,
                networkName = net.ssid ?: s.networkName ?: key,
                devices = known.values.sortedBy { it.ip.substringAfterLast('.').toIntOrNull() ?: 0 },
                events = (events.reversed() + s.events).take(MAX_EVENTS),
                lastScan = now,
                note = if (vpn) "VPN ativa: a varredura pode não enxergar a LAN" else "${found.size} online",
            )
        }
        return events.filter { it.kind != WatchEvent.INFO }
    }

    /** IP → hostname (reverso, se houver) de todo host que respondeu. */
    private suspend fun sweep(base: String, prefix: Int, myIp: String): Map<String, String?> =
        withContext(Dispatchers.IO) {
            val last = myIp.substringAfterLast('.').toInt()
            val size = 1 shl (32 - prefix)
            val start = (last / size) * size
            val hosts = ((start + 1) until (start + size - 1)).map { "$base.$it" }.filter { it != myIp }
            val gate = Semaphore(48)
            coroutineScope {
                hosts.map { ip ->
                    async {
                        gate.withPermit {
                            if (HostProbe.alive(ip) != null) ip to HostProbe.hostname(ip) else null
                        }
                    }
                }.awaitAll().filterNotNull().toMap()
            }
        }
}
