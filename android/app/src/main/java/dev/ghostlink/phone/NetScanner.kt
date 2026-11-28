package dev.ghostlink.phone

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Porta aberta com o serviço reconhecido e o banner capturado. */
data class PortBanner(val port: Int, val service: String, val banner: String?)

/** Host encontrado na rede local. */
data class NetHost(
    val ip: String,
    val hostname: String?,
    val latencyMs: Long?,
    val ports: List<PortBanner> = emptyList(),
)

/** Serviço anunciado na rede (mDNS/SSDP/NetBIOS). */
data class NetService(val source: String, val name: String, val address: String, val info: String)

/**
 * Recon da rede local: descoberta de hosts (via [HostProbe]), port scan TCP com banner, e descoberta
 * de serviços por mDNS/SSDP/NetBIOS. Scanning padrão (tipo nmap) — sem DoS nem injeção.
 * Use apenas em redes autorizadas.
 */
class NetScanner(context: Context) {
    private val appContext = context.applicationContext

    val commonPorts = listOf(21, 22, 23, 25, 53, 80, 110, 139, 143, 443, 445, 554, 1883, 3306, 3389, 5000, 5900, 8080, 8443, 9100)

    // Rede Wi-Fi para amarrar os sockets e furar a VPN local (scan sai pela LAN de verdade).
    @Volatile
    private var boundNet: android.net.Network? = null

    private fun refreshNet() {
        val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        boundNet = runCatching {
            cm?.allNetworks?.firstOrNull {
                cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrNull()
    }

    // Amarrar à rede Wi-Fi quebra quando há VPN full-tunnel (ENETUNREACH), então deixamos
    // o SO rotear normalmente.
    private fun newSocket(): Socket = Socket()

    private val serviceNames = mapOf(
        21 to "ftp", 22 to "ssh", 23 to "telnet", 25 to "smtp", 53 to "dns",
        80 to "http", 110 to "pop3", 139 to "netbios", 143 to "imap", 443 to "https",
        445 to "smb", 554 to "rtsp", 1883 to "mqtt", 3306 to "mysql", 3389 to "rdp",
        5000 to "upnp/http", 5900 to "vnc", 8080 to "http-alt", 8443 to "https-alt", 9100 to "printer",
    )

    // ---------------- descoberta de hosts ----------------

    suspend fun discover(
        ip: String,
        prefix: Int,
        timeoutMs: Int = 300,
        onHost: (NetHost) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        val base = ip.substringBeforeLast('.', "")
        if (base.isEmpty()) return@withContext 0
        refreshNet()
        val gate = Semaphore(64)
        var found = 0
        coroutineScope {
            (1..254).map { host ->
                async {
                    gate.withPermit {
                        val target = "$base.$host"
                        val latency = HostProbe.alive(target, timeoutMs)
                        if (latency != null) {
                            val name = HostProbe.hostname(target)
                            synchronized(this@NetScanner) { found++ }
                            onHost(NetHost(target, name, latency))
                        }
                    }
                }
            }.awaitAll()
        }
        found
    }

    /** Há uma VPN ativa? (Avisa que o scan da LAN pode não refletir a realidade.) */
    fun isVpnActive(): Boolean {
        val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        return runCatching {
            cm.allNetworks.any {
                cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    // ---------------- port scan + banner ----------------

    suspend fun scanPorts(
        ip: String,
        ports: List<Int>,
        timeoutMs: Int = 600,
    ): List<PortBanner> = withContext(Dispatchers.IO) {
        refreshNet()
        val gate = Semaphore(24)
        coroutineScope {
            ports.map { p ->
                async {
                    gate.withPermit {
                        if (connect(ip, p, timeoutMs)) {
                            PortBanner(p, serviceNames[p] ?: "?", grabBanner(ip, p, timeoutMs))
                        } else null
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.port }
        }
    }

    /** Lê o banner de um serviço: linha de saudação, cabeçalho HTTP ou CN do certificado TLS. */
    private fun grabBanner(ip: String, port: Int, timeoutMs: Int): String? = runCatching {
        when (port) {
            443, 8443 -> tlsBanner(ip, port, timeoutMs)
            80, 8080, 8000, 5000 -> httpBanner(ip, port, timeoutMs, tls = false)
            else -> plainBanner(ip, port, timeoutMs)
        }
    }.getOrNull()?.trim()?.take(120)?.takeIf { it.isNotEmpty() }

    private fun plainBanner(ip: String, port: Int, timeoutMs: Int): String? {
        newSocket().use { s ->
            s.connect(InetSocketAddress(ip, port), timeoutMs)
            s.soTimeout = timeoutMs
            val buf = ByteArray(256)
            val n = runCatching { s.getInputStream().read(buf) }.getOrDefault(-1)
            return if (n > 0) String(buf, 0, n, Charsets.ISO_8859_1).lineSequence().firstOrNull { it.isNotBlank() } else null
        }
    }

    private fun httpBanner(ip: String, port: Int, timeoutMs: Int, tls: Boolean): String? {
        val socket = if (tls) tlsSocket(ip, port, timeoutMs) else newSocket().apply { connect(InetSocketAddress(ip, port), timeoutMs) }
        socket.use { s ->
            s.soTimeout = timeoutMs
            s.getOutputStream().write("GET / HTTP/1.0\r\nHost: $ip\r\nUser-Agent: GhostLink\r\n\r\n".toByteArray())
            s.getOutputStream().flush()
            val text = s.getInputStream().readBounded(2048)
            val server = Regex("(?im)^Server:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()
            val title = Regex("(?is)<title>(.*?)</title>").find(text)?.groupValues?.get(1)?.trim()
            val code = text.lineSequence().firstOrNull()?.trim()
            return listOfNotNull(server?.let { "Server: $it" }, title?.let { "“$it”" }, code).firstOrNull()
        }
    }

    private fun tlsBanner(ip: String, port: Int, timeoutMs: Int): String? {
        val s = tlsSocket(ip, port, timeoutMs)
        s.use {
            it.startHandshake()
            val cn = it.session.peerCertificates.firstOrNull()
                ?.let { c -> Regex("CN=([^,]+)").find((c as? java.security.cert.X509Certificate)?.subjectX500Principal?.name ?: "")?.groupValues?.get(1) }
            val http = runCatching { httpOver(it, ip, timeoutMs) }.getOrNull()
            return listOfNotNull(cn?.let { "TLS CN=$it" }, http).firstOrNull() ?: "TLS"
        }
    }

    private fun httpOver(s: SSLSocket, ip: String, timeoutMs: Int): String? {
        s.soTimeout = timeoutMs
        s.getOutputStream().write("GET / HTTP/1.0\r\nHost: $ip\r\n\r\n".toByteArray())
        s.getOutputStream().flush()
        val text = s.getInputStream().readBounded(1024)
        return Regex("(?im)^Server:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()?.let { "Server: $it" }
    }

    private fun tlsSocket(ip: String, port: Int, timeoutMs: Int): SSLSocket {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(trustAll), java.security.SecureRandom())
        // Socket base amarrado à LAN, com TLS por cima (fura a VPN).
        val base = newSocket()
        base.connect(InetSocketAddress(ip, port), timeoutMs)
        return ctx.socketFactory.createSocket(base, ip, port, true) as SSLSocket
    }

    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
        override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
        override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
    }

    private fun java.io.InputStream.readBounded(max: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(512)
        while (out.size() < max) {
            val n = runCatching { read(buf) }.getOrDefault(-1)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toString("ISO-8859-1")
    }

    private fun connect(ip: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        newSocket().use { s -> s.connect(InetSocketAddress(ip, port), timeoutMs); true }
    }.getOrDefault(false)

    // ---------------- descoberta de serviços ----------------

    suspend fun discoverServices(onFound: (NetService) -> Unit): Int = withContext(Dispatchers.IO) {
        refreshNet()
        val wifi = appContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("ghostlink-mdns")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        val seen = java.util.Collections.synchronizedSet(HashSet<String>())
        var count = 0
        fun emit(s: NetService) {
            if (seen.add("${s.source}|${s.name}|${s.address}")) { count++; onFound(s) }
        }
        try {
            coroutineScope {
                listOf(
                    async { runCatching { ssdp(::emit) } },
                    async { runCatching { mdns(::emit) } },
                ).awaitAll()
            }
        } finally {
            runCatching { lock?.release() }
        }
        count
    }

    /** Interface da LAN (Wi-Fi), ignorando tun/rmnet para o multicast sair pelo lugar certo. */
    private fun lanInterface(): java.net.NetworkInterface? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().firstOrNull { ni ->
            ni.isUp && !ni.isLoopback &&
                !ni.name.startsWith("tun") && !ni.name.startsWith("rmnet") && !ni.name.startsWith("ppp") &&
                ni.inetAddresses.toList().any { it is java.net.Inet4Address && it.isSiteLocalAddress }
        }
    }.getOrNull()

    private fun ssdp(emit: (NetService) -> Unit) {
        val msg = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: 2\r\n" +
                "ST: ssdp:all\r\n\r\n"
            ).toByteArray()
        MulticastSocket().use { sock ->
            sock.soTimeout = 3000
            runCatching { boundNet?.bindSocket(sock) }
            runCatching { lanInterface()?.let { sock.networkInterface = it } }
            sock.send(DatagramPacket(msg, msg.size, InetAddress.getByName("239.255.255.250"), 1900))
            val buf = ByteArray(2048)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(pkt)
                } catch (e: Exception) {
                    break
                }
                val text = String(pkt.data, 0, pkt.length, Charsets.ISO_8859_1)
                val server = Regex("(?im)^SERVER:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()
                val st = Regex("(?im)^ST:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()
                emit(NetService("SSDP", server ?: st ?: "dispositivo UPnP", pkt.address.hostAddress ?: "", st ?: ""))
            }
        }
    }

    private fun mdns(emit: (NetService) -> Unit) {
        val queries = listOf(
            "_services._dns-sd._udp.local", "_http._tcp.local", "_airplay._tcp.local",
            "_googlecast._tcp.local", "_ipp._tcp.local", "_raop._tcp.local", "_smb._tcp.local", "_hap._tcp.local",
        )
        val group = InetAddress.getByName("224.0.0.251")
        MulticastSocket(5353).use { sock ->
            sock.soTimeout = 3000
            runCatching { boundNet?.bindSocket(sock) }
            val lan = lanInterface()
            runCatching { lan?.let { sock.networkInterface = it } }
            runCatching {
                if (lan != null) sock.joinGroup(InetSocketAddress(group, 5353), lan) else sock.joinGroup(group)
            }
            for (q in queries) sock.send(DatagramPacket(buildMdnsQuery(q), buildMdnsQuery(q).size, group, 5353))
            val buf = ByteArray(4096)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(pkt)
                } catch (e: Exception) {
                    break
                }
                parseMdns(pkt.data, pkt.length, pkt.address.hostAddress ?: "", emit)
            }
            runCatching { sock.leaveGroup(group) }
        }
    }

    private fun buildMdnsQuery(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0)) // header: 1 question
        for (label in name.split('.')) {
            out.write(label.length)
            out.write(label.toByteArray())
        }
        out.write(0)
        out.write(byteArrayOf(0, 12, 0, 1)) // QTYPE=PTR, QCLASS=IN
        return out.toByteArray()
    }

    private fun parseMdns(data: ByteArray, len: Int, from: String, emit: (NetService) -> Unit) {
        try {
            val qd = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
            val an = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
            if (an == 0) return
            var off = 12
            repeat(qd) { off = skipName(data, off) + 4 }
            repeat(an) {
                val (name, afterName) = readName(data, off, len)
                var p = afterName
                val type = ((data[p].toInt() and 0xFF) shl 8) or (data[p + 1].toInt() and 0xFF)
                val rdlen = ((data[p + 8].toInt() and 0xFF) shl 8) or (data[p + 9].toInt() and 0xFF)
                p += 10
                if (type == 12) { // PTR
                    val (target, _) = readName(data, p, len)
                    emit(NetService("mDNS", prettyMdns(target.ifEmpty { name }), from, prettyMdns(name)))
                }
                off = p + rdlen
            }
        } catch (_: Exception) {
        }
    }

    private fun prettyMdns(n: String): String =
        n.removeSuffix(".local").replace("._tcp", "").replace("._udp", "").replace('.', ' ').trim()

    private fun readName(data: ByteArray, start: Int, len: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var off = start
        var jumped = false
        var afterPointer = start
        var guard = 0
        while (off < len && guard++ < 128) {
            val b = data[off].toInt() and 0xFF
            if (b == 0) { off++; break }
            if (b and 0xC0 == 0xC0) {
                val ptr = ((b and 0x3F) shl 8) or (data[off + 1].toInt() and 0xFF)
                if (!jumped) afterPointer = off + 2
                off = ptr
                jumped = true
                continue
            }
            off++
            if (off + b > len) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(data, off, b, Charsets.UTF_8))
            off += b
        }
        return sb.toString() to if (jumped) afterPointer else off
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var off = start
        while (off < data.size) {
            val b = data[off].toInt() and 0xFF
            if (b == 0) return off + 1
            if (b and 0xC0 == 0xC0) return off + 2
            off += b + 1
        }
        return off
    }
}
