package dev.ghostlink.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

/** Access point visto pelo rádio do próprio celular. */
data class PhoneAp(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val freq: Int,
    val channel: Int,
    val band: String,
    val security: String,
    val wps: Boolean,
    val hidden: Boolean,
)

/** Resumo da rede Wi-Fi em que o celular está conectado. */
data class ConnectedNet(
    val ssid: String?,
    val bssid: String?,
    val ip: String?,
    val gateway: String?,
    val prefix: Int?,
    val rssi: Int?,
    val linkSpeedMbps: Int?,
    val freq: Int?,
)

/** Varredura de Wi-Fi usando o rádio do celular (sem ESP32). Passivo: só recebe. */
class WifiScanner(context: Context) {
    private val context = context.applicationContext
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    fun isEnabled(): Boolean = wifi?.isWifiEnabled == true

    /** A rede de transporte Wi-Fi (ignora VPNs que sejam a rede ativa). */
    private fun wifiNetwork(): android.net.Network? {
        val c = cm ?: return null
        @Suppress("DEPRECATION")
        return c.allNetworks.firstOrNull {
            c.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /** Dispara um scan e devolve os APs. Se o SO limitar o scan, usa o último resultado. */
    suspend fun scan(timeoutMs: Long = 8000): List<PhoneAp> {
        val mgr = wifi ?: return emptyList()
        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, i: Intent) {
                        val ok = i.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, true)
                        runCatching { context.unregisterReceiver(this) }
                        if (cont.isActive) cont.resume(ok)
                    }
                }
                context.registerReceiver(receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION))
                cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
                @Suppress("DEPRECATION")
                val started = mgr.startScan()
                if (!started && cont.isActive) cont.resume(false) // scan limitado; cai no cache
            }
        }
        val results = runCatching { mgr.scanResults }.getOrDefault(emptyList())
        return results.map { it.toPhoneAp() }.sortedByDescending { it.rssi }
    }

    @Suppress("DEPRECATION")
    fun connected(): ConnectedNet? {
        val mgr = wifi ?: return null
        val info = runCatching { mgr.connectionInfo }.getOrNull()
        if (info == null || info.networkId == -1) return null
        // Usa a interface Wi-Fi, não a rede ativa (que pode ser uma VPN local).
        val lp: LinkProperties? = wifiNetwork()?.let { cm?.getLinkProperties(it) }
        val v4 = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        val gw = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        val ssid = info.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
        return ConnectedNet(
            ssid = ssid,
            bssid = info.bssid,
            ip = v4?.address?.hostAddress,
            gateway = gw,
            prefix = v4?.prefixLength,
            rssi = info.rssi,
            linkSpeedMbps = info.linkSpeed.takeIf { it > 0 },
            freq = if (android.os.Build.VERSION.SDK_INT >= 21) info.frequency else null,
        )
    }

    private fun ScanResult.toPhoneAp(): PhoneAp {
        val name = if (android.os.Build.VERSION.SDK_INT >= 33) wifiSsidString() else @Suppress("DEPRECATION") SSID
        val caps = capabilities ?: ""
        return PhoneAp(
            ssid = name,
            bssid = BSSID ?: "",
            rssi = level,
            freq = frequency,
            channel = freqToChannel(frequency),
            band = bandOf(frequency),
            security = securityOf(caps),
            wps = caps.contains("WPS"),
            hidden = name.isBlank(),
        )
    }

    @Suppress("DEPRECATION")
    private fun ScanResult.wifiSsidString(): String =
        runCatching { wifiSsid?.toString()?.trim('"') ?: SSID }.getOrDefault(SSID ?: "")

    companion object {
        fun freqToChannel(f: Int): Int = when {
            f == 2484 -> 14
            f in 2412..2472 -> (f - 2412) / 5 + 1
            f in 5160..5885 -> (f - 5000) / 5
            f in 5955..7115 -> (f - 5950) / 5           // 6 GHz (Wi-Fi 6E)
            else -> 0
        }

        fun bandOf(f: Int): String = when {
            f < 2500 -> "2.4 GHz"
            f in 4900..5900 -> "5 GHz"
            f >= 5925 -> "6 GHz"
            else -> "?"
        }

        private fun securityOf(caps: String): String = when {
            caps.contains("WPA3") || caps.contains("SAE") -> "WPA3"
            caps.contains("WPA2") || caps.contains("RSN") -> "WPA2"
            caps.contains("WPA") -> "WPA"
            caps.contains("WEP") -> "WEP"
            else -> "aberta"
        }
    }
}
