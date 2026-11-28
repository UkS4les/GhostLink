package dev.ghostlink.phone

import android.content.Context
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.coroutineContext

/** Uma camada do pacote, com os valores reais da conexão. */
data class PacketLayer(val name: String, val detail: String)

/** Resultado de um envio: camadas + bytes enviados/recebidos (payload) para a visão em hex. */
data class PacketReport(
    val layers: List<PacketLayer>,
    val sent: ByteArray? = null,
    val received: ByteArray? = null,
)

/**
 * Ferramentas de envio de pacotes na rede real (sem root): ping, traceroute, TCP, UDP, DNS,
 * HTTP, Wake-on-LAN e um "escutador" TCP/UDP. Tudo pelos sockets normais do Android — sem
 * IP cru, sem injeção, sem flood. Use só em redes e hosts autorizados.
 */
class PacketTools(context: Context) {
    private val appContext = context.applicationContext

    // ======================= ping / traceroute =======================

    suspend fun ping(host: String, count: Int, size: Int, log: (String) -> Unit): PacketReport {
        val out = exec(listOf(PING, "-c", "$count", "-W", "2", "-s", "$size", host), log)
        val ip = Regex("PING \\S+ \\(([^)]+)\\)").find(out)?.groupValues?.get(1)
        val tx = Regex("(\\d+) packets transmitted").find(out)?.groupValues?.get(1)
        val rx = Regex("(\\d+) (?:packets )?received").find(out)?.groupValues?.get(1)
        val loss = Regex("([\\d.]+)% packet loss").find(out)?.groupValues?.get(1)
        val rtt = Regex("= ([\\d.]+)/([\\d.]+)/([\\d.]+)").find(out)?.groupValues
        val ttl = Regex("ttl=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull()
        val layers = buildList {
            add(PacketLayer("Rede · L3", "IPv4/ICMP  ${localIp() ?: "?"} → ${ip ?: host}"))
            add(PacketLayer("ICMP", "echo request/reply · $size B de dados · ${tx ?: "?"} enviados, ${rx ?: "0"} recebidos, ${loss ?: "?"}% perda"))
            if (rtt != null) add(PacketLayer("Latência", "mín ${rtt[1]} · méd ${rtt[2]} · máx ${rtt[3]} ms"))
            if (ttl != null) add(PacketLayer("TTL recebido", "$ttl → ${osGuess(ttl)}"))
        }
        return PacketReport(layers)
    }

    suspend fun traceroute(host: String, maxHops: Int, log: (String) -> Unit): PacketReport {
        val target = resolve(host)
        val dst = target.hostAddress ?: host
        log("traceroute para $host ($dst), máx $maxHops saltos")
        var hops = 0
        var reached = false
        for (ttl in 1..maxHops) {
            coroutineContext.ensureActive()
            val t0 = System.nanoTime()
            val out = exec(listOf(PING, "-n", "-c", "1", "-W", "1", "-t", "$ttl", dst), log = {})
            val elapsed = (System.nanoTime() - t0) / 1_000_000
            val from = Regex("[Ff]rom ([0-9a-fA-F.:]+)").find(out)?.groupValues?.get(1)?.trimEnd(':')
            val time = Regex("time=([\\d.]+)").find(out)?.groupValues?.get(1)
            reached = out.contains("bytes from")
            hops = ttl
            val rtt = time?.let { "$it ms" } ?: if (from != null) "~$elapsed ms" else ""
            log("%2d  %-16s %s".format(ttl, from ?: "*", rtt).trimEnd())
            if (reached) break
        }
        log(if (reached) "destino alcançado em $hops salto(s)" else "destino não respondeu em $maxHops saltos")
        return PacketReport(
            listOf(
                PacketLayer("Rede · L3", "IPv4/ICMP  ${localIp() ?: "?"} → $dst"),
                PacketLayer("Técnica", "echo ICMP com TTL 1, 2, 3… — cada roteador que zera o TTL responde \"time exceeded\""),
                PacketLayer("Resultado", if (reached) "$hops salto(s) até o destino" else "sem resposta final (firewall ou ICMP bloqueado)"),
            ),
        )
    }

    // ======================= TCP / HTTP =======================

    suspend fun tcp(
        host: String,
        port: Int,
        payload: ByteArray,
        tls: Boolean,
        waitMs: Int,
        log: (String) -> Unit,
        app: String? = null,
    ): PacketReport = withContext(Dispatchers.IO) {
        val addr = resolve(host)
        val raw = Socket()
        val t0 = System.nanoTime()
        raw.connect(InetSocketAddress(addr, port), 4000)
        val handshake = (System.nanoTime() - t0) / 1_000_000
        log("conectado a ${addr.hostAddress}:$port em $handshake ms (SYN → SYN/ACK → ACK)")
        var tlsInfo: String? = null
        val sock: Socket = if (tls) {
            val s = tlsWrap(raw, host, port)
            s.startHandshake()
            val cn = s.session.peerCertificates.firstOrNull()?.let { c ->
                Regex("CN=([^,]+)").find((c as? java.security.cert.X509Certificate)?.subjectX500Principal?.name ?: "")?.groupValues?.get(1)
            }
            tlsInfo = "${s.session.protocol} · ${s.session.cipherSuite}" + (cn?.let { " · CN=$it" } ?: "")
            log("TLS: $tlsInfo (certificado não validado)")
            s
        } else raw
        sock.use { s ->
            s.soTimeout = waitMs
            if (payload.isNotEmpty()) {
                s.getOutputStream().write(payload)
                s.getOutputStream().flush()
                log("→ ${payload.size} bytes enviados")
            }
            val rx = s.getInputStream().readUntilQuiet(MAX_RX)
            log(if (rx.isEmpty()) "← nada recebido em $waitMs ms" else "← ${rx.size} bytes recebidos")
            val layers = buildList {
                add(ipLayer(s.localAddress, addr))
                add(PacketLayer("Transporte · L4", "TCP :${s.localPort} → :$port · handshake $handshake ms"))
                tlsInfo?.let { add(PacketLayer("Sessão · TLS", it)) }
                add(PacketLayer("Aplicação · L7", app ?: "${payload.size} B enviados · ${rx.size} B recebidos"))
            }
            PacketReport(layers, payload, rx)
        }
    }

    suspend fun http(url: String, method: String, extraHeaders: String, body: String, log: (String) -> Unit): PacketReport {
        val uri = URI(if ("://" in url) url else "http://$url")
        val https = uri.scheme.equals("https", ignoreCase = true)
        val host = uri.host ?: throw IllegalArgumentException("URL sem host")
        val port = if (uri.port > 0) uri.port else if (https) 443 else 80
        val path = (uri.rawPath?.ifEmpty { null } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        val hostHeader = if (uri.port > 0) "$host:$port" else host
        val bodyBytes = body.toByteArray()
        val req = buildString {
            append("$method $path HTTP/1.1\r\n")
            append("Host: $hostHeader\r\n")
            append("User-Agent: GhostLink\r\n")
            append("Accept: */*\r\n")
            append("Connection: close\r\n")
            extraHeaders.lines().map { it.trim() }.filter { ':' in it }.forEach { append(it).append("\r\n") }
            if (bodyBytes.isNotEmpty()) append("Content-Length: ${bodyBytes.size}\r\n")
            append("\r\n")
        }.toByteArray() + bodyBytes
        val r = tcp(host, port, req, https, 5000, log)
        val text = String(r.received ?: ByteArray(0), Charsets.ISO_8859_1)
        val head = text.substringBefore("\r\n\r\n")
        val status = head.lineSequence().firstOrNull()?.trim().orEmpty()
        head.lineSequence().take(25).forEach { log("  $it") }
        val bodyLen = (r.received?.size ?: 0) - head.length - 4
        if (bodyLen > 0) log("  … corpo: $bodyLen bytes")
        val ctype = Regex("(?im)^Content-Type:\\s*(.+)$").find(head)?.groupValues?.get(1)?.trim()
        val app = "HTTP $method $path → ${status.ifEmpty { "sem resposta" }}" + (ctype?.let { " · $it" } ?: "")
        return r.copy(layers = r.layers.dropLast(1) + PacketLayer("Aplicação · L7", app))
    }

    // ======================= UDP / WoL =======================

    suspend fun udp(host: String, port: Int, payload: ByteArray, waitMs: Int, log: (String) -> Unit): PacketReport =
        withContext(Dispatchers.IO) {
            val addr = resolve(host)
            DatagramSocket().use { s ->
                s.broadcast = true
                s.soTimeout = waitMs
                s.connectIfUnicast(addr, port)
                s.send(DatagramPacket(payload, payload.size, addr, port))
                log("→ ${payload.size} bytes para ${addr.hostAddress}:$port (UDP não tem conexão: chegar ou não, ninguém avisa)")
                var first: ByteArray? = null
                var replies = 0
                val buf = ByteArray(MAX_RX)
                val end = System.currentTimeMillis() + waitMs
                while (System.currentTimeMillis() < end && isActive) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        s.receive(pkt)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (e: java.net.PortUnreachableException) {
                        log("← ICMP port unreachable: nada escutando em $port")
                        break
                    }
                    replies++
                    if (first == null) first = pkt.data.copyOf(pkt.length)
                    log("← ${pkt.length} bytes de ${pkt.address.hostAddress}:${pkt.port}")
                }
                if (replies == 0) log("← nenhuma resposta em $waitMs ms")
                PacketReport(
                    listOf(
                        ipLayer(s.localAddress.takeUnless { it.isAnyLocalAddress } ?: localIpAddr(), addr),
                        PacketLayer("Transporte · L4", "UDP :${s.localPort} → :$port · $replies resposta(s)"),
                        PacketLayer("Aplicação · L7", "${payload.size} B enviados · ${first?.size ?: 0} B na 1ª resposta"),
                    ),
                    payload, first,
                )
            }
        }

    suspend fun wakeOnLan(mac: String, broadcast: String, port: Int, log: (String) -> Unit): PacketReport =
        withContext(Dispatchers.IO) {
            val clean = mac.filter { it.isLetterOrDigit() }
            require(clean.length == 12 && clean.all { it.isHexDigitChar() }) { "MAC inválido (ex.: AA:BB:CC:DD:EE:FF)" }
            val macBytes = ByteArray(6) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            val magic = ByteArray(6) { 0xFF.toByte() } + ByteArray(16 * 6) { macBytes[it % 6] }
            val addr = InetAddress.getByName(broadcast)
            DatagramSocket().use { s ->
                s.broadcast = true
                repeat(3) {
                    s.send(DatagramPacket(magic, magic.size, addr, port))
                }
                log("magic packet (${magic.size} B) enviado 3× para $broadcast:$port")
                log("o PC alvo precisa ter Wake-on-LAN ligado na BIOS e na placa de rede")
                PacketReport(
                    listOf(
                        PacketLayer("Enlace · L2", "broadcast — chega a todas as máquinas do segmento"),
                        PacketLayer("Rede · L3", "IPv4  ${localIp() ?: "?"} → $broadcast"),
                        PacketLayer("Transporte · L4", "UDP :${s.localPort} → :$port"),
                        PacketLayer("Aplicação", "6× FF + 16× ${clean.uppercase().chunked(2).joinToString(":")}"),
                    ),
                    magic, null,
                )
            }
        }

    // ======================= DNS =======================

    suspend fun dns(name: String, type: String, server: String, log: (String) -> Unit): PacketReport =
        withContext(Dispatchers.IO) {
            val qtype = DNS_TYPES[type.uppercase()] ?: throw IllegalArgumentException("tipo DNS desconhecido: $type")
            val qname = if (qtype == 12 && isIpLiteral(name)) reverseName(name) else name.trimEnd('.')
            val id = (0..0xFFFF).random()
            val query = buildDnsQuery(id, qname, qtype)
            val srv = InetAddress.getByName(server)
            DatagramSocket().use { s ->
                s.soTimeout = 3000
                s.connect(srv, 53)
                val t0 = System.nanoTime()
                s.send(DatagramPacket(query, query.size, srv, 53))
                log("→ consulta $type $qname para $server:53 (id 0x%04x)".format(id))
                val buf = ByteArray(4096)
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    s.receive(pkt)
                } catch (_: SocketTimeoutException) {
                    log("← sem resposta em 3 s")
                    return@withContext PacketReport(
                        listOf(ipLayer(s.localAddress, srv), PacketLayer("Transporte · L4", "UDP :${s.localPort} → :53 · sem resposta")),
                        query, null,
                    )
                }
                val ms = (System.nanoTime() - t0) / 1_000_000
                val resp = buf.copyOf(pkt.length)
                val dec = decodeDns(resp)
                log("← ${resp.size} bytes em $ms ms · ${dec.rcode} · ${dec.flags}")
                if (dec.records.isEmpty()) log("  (nenhum registro)")
                dec.records.forEach { log("  $it") }
                PacketReport(
                    listOf(
                        ipLayer(s.localAddress, srv),
                        PacketLayer("Transporte · L4", "UDP :${s.localPort} → :53 · $ms ms"),
                        PacketLayer("Aplicação · DNS", "id 0x%04x · %s · %s · %d resp, %d autor., %d adic.".format(
                            dec.id, dec.flags, dec.rcode, dec.an, dec.ns, dec.ar,
                        )),
                    ),
                    query, resp,
                )
            }
        }

    // ======================= escutar (TCP/UDP) =======================

    /** Abre uma porta no celular e mostra o que chegar. [reply] (opcional) é devolvido a cada remetente. */
    suspend fun listen(udp: Boolean, port: Int, secs: Int, reply: ByteArray?, log: (String) -> Unit): PacketReport =
        withContext(Dispatchers.IO) {
            val me = localIp() ?: "?"
            var count = 0
            var last: ByteArray? = null
            val end = System.currentTimeMillis() + secs * 1000L
            try {
                if (udp) {
                    DatagramSocket(port).use { s ->
                        s.soTimeout = 500
                        log("escutando UDP em $me:$port por $secs s — mande algo de outro aparelho")
                        val buf = ByteArray(MAX_RX)
                        while (isActive && System.currentTimeMillis() < end) {
                            val pkt = DatagramPacket(buf, buf.size)
                            try {
                                s.receive(pkt)
                            } catch (_: SocketTimeoutException) {
                                continue
                            }
                            count++
                            last = buf.copyOf(pkt.length)
                            log("← ${pkt.length} B de ${pkt.address.hostAddress}:${pkt.port}: ${Payload.preview(last!!)}")
                            if (reply != null && reply.isNotEmpty()) {
                                s.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                                log("→ resposta de ${reply.size} B")
                            }
                        }
                    }
                } else {
                    ServerSocket(port).use { ss ->
                        ss.soTimeout = 500
                        log("escutando TCP em $me:$port por $secs s — ex.: nc $me $port")
                        while (isActive && System.currentTimeMillis() < end) {
                            val c = try {
                                ss.accept()
                            } catch (_: SocketTimeoutException) {
                                continue
                            }
                            c.use {
                                count++
                                log("conexão de ${it.inetAddress.hostAddress}:${it.port}")
                                if (reply != null && reply.isNotEmpty()) {
                                    it.getOutputStream().write(reply)
                                    it.getOutputStream().flush()
                                }
                                it.soTimeout = 1500
                                val rx = it.getInputStream().readUntilQuiet(MAX_RX)
                                if (rx.isNotEmpty()) last = rx
                                log("← ${rx.size} B" + if (rx.isNotEmpty()) ": ${Payload.preview(rx)}" else "")
                                if (reply != null && reply.isNotEmpty()) log("→ resposta de ${reply.size} B")
                            }
                        }
                    }
                }
            } catch (e: BindException) {
                throw IllegalStateException(
                    if (port < 1024) "portas abaixo de 1024 exigem root — use 1024 ou mais" else "porta $port já está em uso",
                )
            }
            log("fim: $count ${if (udp) "datagrama(s)" else "conexão(ões)"}")
            PacketReport(
                listOf(
                    PacketLayer("Rede · L3", "IPv4  * → $me"),
                    PacketLayer("Transporte · L4", "${if (udp) "UDP" else "TCP"} :$port (escuta) · $count recebido(s)"),
                ),
                reply, last,
            )
        }

    // ======================= rede local =======================

    /** DNS configurado no sistema (o primeiro IPv4 da rede ativa). */
    fun systemDns(): String? = runCatching {
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)?.dnsServers?.firstOrNull { it is Inet4Address }?.hostAddress
    }.getOrNull()

    private fun localIpAddr(): InetAddress? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("rmnet") }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }.getOrNull()

    private fun localIp(): String? = localIpAddr()?.hostAddress

    // ======================= internos =======================

    /** Roda um comando, passa cada linha ao [log] e devolve a saída. Cancelar mata o processo. */
    private suspend fun exec(args: List<String>, log: (String) -> Unit): String = coroutineScope {
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        val reader = async(Dispatchers.IO) {
            val sb = StringBuilder()
            p.inputStream.bufferedReader().useLines { lines ->
                lines.forEach {
                    sb.appendLine(it)
                    log(it)
                }
            }
            sb.toString()
        }
        try {
            reader.await()
        } finally {
            p.destroy()
        }
    }

    private suspend fun resolve(host: String): InetAddress = withContext(Dispatchers.IO) {
        require(host.isNotBlank()) { "informe o destino" }
        InetAddress.getByName(host.trim())
    }

    private fun DatagramSocket.connectIfUnicast(addr: InetAddress, port: Int) {
        // "Conectar" o UDP faz o Android entregar o ICMP port unreachable; broadcast/multicast não pode.
        val bytes = addr.address
        val isBroadcast = addr is Inet4Address && (bytes[3].toInt() and 0xFF) == 255
        if (!addr.isMulticastAddress && !isBroadcast) runCatching { connect(addr, port) }
    }

    private fun ipLayer(local: InetAddress?, remote: InetAddress) = PacketLayer(
        "Rede · L3",
        "${if (remote is Inet6Address) "IPv6" else "IPv4"}  ${local?.hostAddress ?: "?"} → ${remote.hostAddress}",
    )

    private fun osGuess(ttl: Int) = when {
        ttl <= 64 -> "TTL inicial 64: Linux, Android, macOS, iOS ou roteador doméstico (${64 - ttl} salto(s))"
        ttl <= 128 -> "TTL inicial 128: Windows (${128 - ttl} salto(s))"
        else -> "TTL inicial 255: equipamento de rede, Cisco ou Solaris (${255 - ttl} salto(s))"
    }

    private fun tlsWrap(base: Socket, host: String, port: Int): SSLSocket {
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf<TrustManager>(trustAll), java.security.SecureRandom())
        return ctx.socketFactory.createSocket(base, host, port, true) as SSLSocket
    }

    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
        override fun checkServerTrusted(c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
        override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
    }

    /** Lê até o outro lado fechar, ficar quieto pelo soTimeout, ou chegar em [max]. */
    private fun InputStream.readUntilQuiet(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(2048)
        while (out.size() < max) {
            val n = try {
                read(buf)
            } catch (_: SocketTimeoutException) {
                break
            } catch (_: java.io.IOException) {
                break
            }
            if (n <= 0) break
            out.write(buf, 0, minOf(n, max - out.size()))
        }
        return out.toByteArray()
    }

    // ---------------- DNS ----------------

    private class DnsDecoded(
        val id: Int, val flags: String, val rcode: String,
        val an: Int, val ns: Int, val ar: Int, val records: List<String>,
    )

    private fun buildDnsQuery(id: Int, name: String, qtype: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in name.split('.').filter { it.isNotEmpty() }) {
            val b = label.toByteArray()
            require(b.size in 1..63) { "rótulo DNS inválido: $label" }
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
        out.write(byteArrayOf((qtype shr 8).toByte(), qtype.toByte(), 0, 1))
        return out.toByteArray()
    }

    private fun decodeDns(d: ByteArray): DnsDecoded {
        fun u16(o: Int) = ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)
        fun u32(o: Int) = (u16(o).toLong() shl 16) or u16(o + 2).toLong()
        val id = u16(0)
        val f = u16(2)
        val flags = listOfNotNull(
            if (f and 0x8000 != 0) "QR" else null, if (f and 0x0400 != 0) "AA" else null,
            if (f and 0x0200 != 0) "TC" else null, if (f and 0x0100 != 0) "RD" else null,
            if (f and 0x0080 != 0) "RA" else null,
        ).joinToString(" ")
        val rcode = when (f and 0xF) {
            0 -> "NOERROR"; 1 -> "FORMERR"; 2 -> "SERVFAIL"; 3 -> "NXDOMAIN"; 4 -> "NOTIMP"; 5 -> "REFUSED"
            else -> "RCODE ${f and 0xF}"
        }
        val qd = u16(4); val an = u16(6); val ns = u16(8); val ar = u16(10)
        val recs = mutableListOf<String>()
        runCatching {
            var off = 12
            repeat(qd) { off = readName(d, off).second + 4 }
            repeat(an + ns + ar) { i ->
                val (name, p0) = readName(d, off)
                val type = u16(p0)
                val ttl = u32(p0 + 4)
                val len = u16(p0 + 8)
                val p = p0 + 10
                val tname = DNS_TYPES.entries.firstOrNull { it.value == type }?.key ?: "TYPE$type"
                val value = when (type) {
                    1 -> InetAddress.getByAddress(d.copyOfRange(p, p + 4)).hostAddress
                    28 -> InetAddress.getByAddress(d.copyOfRange(p, p + 16)).hostAddress
                    2, 5, 12 -> readName(d, p).first
                    15 -> "${u16(p)} ${readName(d, p + 2).first}"
                    16 -> buildList {
                        var q = p
                        while (q < p + len) {
                            val l = d[q].toInt() and 0xFF
                            add("\"" + String(d, q + 1, l, Charsets.UTF_8) + "\"")
                            q += 1 + l
                        }
                    }.joinToString(" ")
                    33 -> "${u16(p)} ${u16(p + 2)} ${u16(p + 4)} ${readName(d, p + 6).first}"
                    6 -> {
                        val (mname, a) = readName(d, p)
                        val (rname, b) = readName(d, a)
                        "$mname $rname serial ${u32(b)}"
                    }
                    else -> Payload.hex(d.copyOfRange(p, p + len))
                }
                val section = when {
                    i < an -> ""
                    i < an + ns -> "[autor.] "
                    else -> "[adic.] "
                }
                if (type != 41) recs += "$section${name.ifEmpty { "." }}  ${ttl}s  $tname  $value"
                off = p + len
            }
        }
        return DnsDecoded(id, flags, rcode, an, ns, ar, recs)
    }

    private fun readName(d: ByteArray, start: Int): Pair<String, Int> {
        val parts = mutableListOf<String>()
        var off = start
        var after = -1
        var guard = 0
        while (off < d.size && guard++ < 128) {
            val b = d[off].toInt() and 0xFF
            if (b == 0) {
                off++
                break
            }
            if (b and 0xC0 == 0xC0) {
                if (after < 0) after = off + 2
                off = ((b and 0x3F) shl 8) or (d[off + 1].toInt() and 0xFF)
                continue
            }
            parts += String(d, off + 1, b, Charsets.UTF_8)
            off += 1 + b
        }
        return parts.joinToString(".") to if (after >= 0) after else off
    }

    private fun isIpLiteral(s: String) = s.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))
    private fun reverseName(ip: String) = ip.split('.').reversed().joinToString(".") + ".in-addr.arpa"
    private fun Char.isHexDigitChar() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    companion object {
        private const val PING = "/system/bin/ping"
        private const val MAX_RX = 64 * 1024

        val DNS_TYPES = linkedMapOf(
            "A" to 1, "AAAA" to 28, "CNAME" to 5, "MX" to 15, "TXT" to 16,
            "NS" to 2, "PTR" to 12, "SRV" to 33, "SOA" to 6, "ANY" to 255,
        )

        /** Endereço de broadcast da sub-rede (ex.: 192.168.0.10/24 → 192.168.0.255). */
        fun broadcastFor(ip: String?, prefix: Int?): String {
            val parts = ip?.split('.')?.mapNotNull { it.toIntOrNull() }
            if (parts == null || parts.size != 4 || prefix == null || prefix !in 0..32) return "255.255.255.255"
            val addr = parts.fold(0L) { acc, p -> (acc shl 8) or p.toLong() }
            val mask = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
            val bc = addr or (mask.inv() and 0xFFFFFFFFL)
            return (3 downTo 0).joinToString(".") { ((bc shr (it * 8)) and 0xFF).toString() }
        }
    }
}

/** Conversões de payload: texto com escapes ou hex, e dump hex estilo Wireshark. */
object Payload {
    /** Texto aceita \n \r \t \0 \\ e \xNN. Hex aceita espaços, ':' e prefixo 0x. */
    fun parse(text: String, hex: Boolean): ByteArray {
        if (hex) {
            val clean = text.replace("0x", "").filter { !it.isWhitespace() && it != ':' && it != ',' }
            require(clean.length % 2 == 0 && clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                "hex inválido: use pares de dígitos (ex.: 48 65 6c 6c 6f)"
            }
            return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> { out.write('\n'.code); i += 2; continue }
                    'r' -> { out.write('\r'.code); i += 2; continue }
                    't' -> { out.write('\t'.code); i += 2; continue }
                    '0' -> { out.write(0); i += 2; continue }
                    '\\' -> { out.write('\\'.code); i += 2; continue }
                    'x' -> {
                        val h = text.substring(i + 2, minOf(i + 4, text.length)).toIntOrNull(16)
                        if (h != null && i + 4 <= text.length) { out.write(h); i += 4; continue }
                    }
                }
            }
            out.write(c.toString().toByteArray())
            i++
        }
        return out.toByteArray()
    }

    fun hex(b: ByteArray): String = b.joinToString(" ") { "%02x".format(it) }

    /** Prévia curta e legível (caracteres de controle viram '.'). */
    fun preview(b: ByteArray, max: Int = 60): String =
        b.take(max).map { val c = it.toInt() and 0xFF; if (c in 32..126) c.toChar() else '.' }.joinToString("") +
            if (b.size > max) "…" else ""

    /** Dump: offset, 16 bytes em hex, ASCII. */
    fun dump(b: ByteArray, maxBytes: Int = 2048): String = buildString {
        val n = minOf(b.size, maxBytes)
        for (row in 0 until n step 16) {
            append("%04x  ".format(row))
            for (i in 0 until 16) {
                append(if (row + i < n) "%02x ".format(b[row + i]) else "   ")
                if (i == 7) append(' ')
            }
            append(' ')
            for (i in row until minOf(row + 16, n)) {
                val c = b[i].toInt() and 0xFF
                append(if (c in 32..126) c.toChar() else '.')
            }
            append('\n')
        }
        if (b.size > maxBytes) append("… mais ${b.size - maxBytes} bytes")
    }.trimEnd()
}
