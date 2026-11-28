package dev.ghostlink.phone

import android.content.Context
import dev.ghostlink.module.BleDevice
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Histórico de um rastreador visto ao longo do tempo. Chave = endereço BLE. */
@Serializable
data class TrackerSighting(
    val addr: String,
    val label: String,
    val name: String? = null,
    val firstSeen: Long,
    val lastSeen: Long,
    val scans: Int,
    val rssiBest: Int,
    val alerted: Boolean = false,
) {
    val spanMs: Long get() = lastSeen - firstSeen
}

/**
 * Registra rastreadores (AirTag, SmartTag, Tile) entre varreduras e marca os que estão
 * "te seguindo": o mesmo rastreador visto em várias varreduras ao longo de um intervalo.
 *
 * Limite honesto: AirTags trocam de endereço BLE a cada ~15 min quando longe do dono, então um
 * mesmo AirTag pode aparecer como vários registros curtos. A detecção é confiável dentro de uma
 * sessão; para intervalos longos, vale como pista, não prova. (É como o alerta oficial da Apple.)
 */
class TrackerLog(context: Context) {
    private val file = File(context.applicationContext.filesDir, "trackers.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var list: MutableList<TrackerSighting> =
        runCatching { json.decodeFromString<List<TrackerSighting>>(file.readText()).toMutableList() }
            .getOrDefault(mutableListOf())

    /** Varreduras distintas e intervalo mínimo para considerar que o rastreador segue você. */
    companion object {
        const val FOLLOW_SCANS = 3
        const val FOLLOW_SPAN_MS = 8 * 60_000L
    }

    fun all(): List<TrackerSighting> = list.sortedByDescending { it.lastSeen }

    fun isFollowing(s: TrackerSighting): Boolean = s.scans >= FOLLOW_SCANS && s.spanMs >= FOLLOW_SPAN_MS

    /**
     * Incorpora os rastreadores de uma varredura. Devolve os que **passaram a** seguir você
     * agora (para virar notificação), já marcando-os como avisados.
     */
    @Synchronized
    fun record(devices: List<BleDevice>): List<TrackerSighting> {
        val now = System.currentTimeMillis()
        val newlyFollowing = mutableListOf<TrackerSighting>()
        val byAddr = list.associateBy { it.addr }.toMutableMap()
        for (d in devices) {
            val label = d.trackerLabel ?: continue
            val old = byAddr[d.addr]
            val merged = if (old == null) {
                TrackerSighting(d.addr, label, d.name, now, now, 1, d.rssi)
            } else {
                old.copy(
                    lastSeen = now,
                    scans = old.scans + 1,
                    rssiBest = maxOf(old.rssiBest, d.rssi),
                    name = d.name ?: old.name,
                )
            }
            if (!merged.alerted && isFollowing(merged)) {
                val alerted = merged.copy(alerted = true)
                byAddr[d.addr] = alerted
                newlyFollowing += alerted
            } else {
                byAddr[d.addr] = merged
            }
        }
        list = byAddr.values.toMutableList()
        persist()
        return newlyFollowing
    }

    @Synchronized
    fun clear() {
        list.clear()
        persist()
    }

    @Synchronized
    fun forget(addr: String) {
        list.removeAll { it.addr == addr }
        persist()
    }

    private val serializer = kotlinx.serialization.builtins.ListSerializer(TrackerSighting.serializer())

    private fun persist() {
        runCatching { file.writeText(json.encodeToString(serializer, list)) }
    }
}
