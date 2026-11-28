package dev.ghostlink.phone

import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * "Esse IP tem alguém?" — usado pela descoberta da aba LAN e pelo Vigia.
 *
 * 1. ping ICMP pelo binário do sistema (o InetAddress.isReachable é pouco confiável no Android);
 * 2. se não responder, sondagem TCP: uma conexão aceita **ou recusada** (RST) prova que o host
 *    existe — é assim que aparecem celulares, que não têm porta aberta e às vezes ignoram ping.
 */
object HostProbe {
    // 62078 = iPhone (lockdownd)
    private val ports = intArrayOf(80, 443, 62078, 445, 22, 8080)

    /** Latência em ms se o host respondeu, senão null. */
    fun alive(ip: String, timeoutMs: Int = 300): Long? {
        val t0 = System.nanoTime()
        if (ping(ip) || tcp(ip, timeoutMs)) return (System.nanoTime() - t0) / 1_000_000
        return null
    }

    fun hostname(ip: String): String? = runCatching {
        InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip }
    }.getOrNull()

    private fun ping(ip: String): Boolean = runCatching {
        val p = ProcessBuilder("/system/bin/ping", "-n", "-c", "1", "-W", "1", ip).redirectErrorStream(true).start()
        try {
            p.inputStream.readBytes()
            p.waitFor(3, TimeUnit.SECONDS) && p.exitValue() == 0
        } finally {
            p.destroy()
        }
    }.getOrDefault(false)

    private fun tcp(ip: String, timeoutMs: Int): Boolean {
        for (port in ports) {
            try {
                Socket().use { it.connect(InetSocketAddress(ip, port), timeoutMs) }
                return true
            } catch (e: ConnectException) {
                if (e.message?.contains("ECONNREFUSED") == true) return true
            } catch (_: Exception) {
            }
        }
        return false
    }
}
