package dev.ghostlink.phone

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Locale

/** Um ponto de acesso visto durante o wardriving, com a melhor posição em que apareceu. */
data class WarSpot(
    val bssid: String,
    val ssid: String,
    val security: String,
    val channel: Int,
    val band: String,
    val bestRssi: Int,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val acc: Float,
    val firstSeen: Long,
    val lastSeen: Long,
)

/**
 * Wardriving: cruza o scan de Wi-Fi do rádio do celular com a posição do GPS, montando um mapa
 * de "onde cada rede foi vista". 100% passivo (só escuta beacons). Exporta no formato WiGLE.
 *
 * O [Locator] mantém a última posição enquanto está ativo; cada ciclo de scan grava, para cada AP,
 * a posição do momento, guardando a de melhor sinal.
 */
class Wardriving(context: Context) {
    private val appContext = context.applicationContext
    private val lm = appContext.getSystemService(LocationManager::class.java)

    private val spots = LinkedHashMap<String, WarSpot>()

    @Volatile
    private var lastFix: Location? = null

    @Volatile
    var running = false
        private set

    private val listener = LocationListener { loc -> lastFix = loc }

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER.takeIf { lm?.isProviderEnabled(it) == true },
            LocationManager.NETWORK_PROVIDER.takeIf { runCatching { lm?.isProviderEnabled(it) }.getOrNull() == true },
        )
        for (p in providers) {
            runCatching { lm?.requestLocationUpdates(p, 1000L, 0f, listener) }
            lastFix = lastFix ?: runCatching { lm?.getLastKnownLocation(p) }.getOrNull()
        }
    }

    fun stop() {
        running = false
        runCatching { lm?.removeUpdates(listener) }
    }

    /** Posição atual estimada (pode ser null até o 1º fix). */
    fun location(): Location? = lastFix

    fun gpsEnabled(): Boolean = runCatching { lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrNull() == true

    /** Registra os APs do scan com a posição atual. Devolve quantos APs novos entraram. */
    @Synchronized
    fun record(aps: List<PhoneAp>): Int {
        val loc = lastFix ?: return 0
        val now = System.currentTimeMillis()
        var added = 0
        for (ap in aps) {
            if (ap.bssid.isBlank() || ap.bssid == "02:00:00:00:00:00") continue
            val old = spots[ap.bssid]
            if (old == null) {
                spots[ap.bssid] = ap.toSpot(loc, now, now)
                added++
            } else if (ap.rssi > old.bestRssi) {
                // sinal melhor: provavelmente estamos mais perto — atualiza a posição.
                spots[ap.bssid] = ap.toSpot(loc, old.firstSeen, now)
            } else {
                spots[ap.bssid] = old.copy(lastSeen = now)
            }
        }
        return added
    }

    @Synchronized
    fun spots(): List<WarSpot> = spots.values.toList()

    @Synchronized
    fun clear() = spots.clear()

    private fun PhoneAp.toSpot(loc: Location, first: Long, last: Long) = WarSpot(
        bssid = bssid,
        ssid = ssid,
        security = security,
        channel = channel,
        band = band,
        bestRssi = rssi,
        lat = loc.latitude,
        lon = loc.longitude,
        alt = if (loc.hasAltitude()) loc.altitude else 0.0,
        acc = if (loc.hasAccuracy()) loc.accuracy else 0f,
        firstSeen = first,
        lastSeen = last,
    )

    /** CSV no formato WiGLE 1.4 (importável no wigle.net e em ferramentas de mapa). */
    fun toWigleCsv(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.append("WigleWifi-1.4,appRelease=0.1.0,model=${Build.MODEL},release=${Build.VERSION.RELEASE},")
        sb.append("device=${Build.DEVICE},display=${Build.DISPLAY},board=${Build.BOARD},brand=${Build.BRAND}\n")
        sb.append("MAC,SSID,AuthMode,FirstSeen,Channel,RSSI,CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,Type\n")
        for (s in spots.values) {
            val auth = "[${s.security}][ESS]"
            val ssid = s.ssid.replace(",", " ").replace("\n", " ")
            sb.append("${s.bssid},$ssid,$auth,${fmt.format(s.firstSeen)},${s.channel},${s.bestRssi},")
            sb.append("${s.lat},${s.lon},${s.alt},${s.acc},WIFI\n")
        }
        return sb.toString()
    }
}
