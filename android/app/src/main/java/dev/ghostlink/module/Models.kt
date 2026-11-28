package dev.ghostlink.module

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

enum class ConnStatus { Disconnected, Connecting, Connected }

data class WifiAp(val ssid: String, val bssid: String, val rssi: Int, val ch: Int, val enc: String) {
    companion object {
        fun from(d: JsonObject) = WifiAp(
            ssid = d.str("ssid").orEmpty(),
            bssid = d.str("bssid").orEmpty(),
            rssi = d.int("rssi") ?: 0,
            ch = d.int("ch") ?: 0,
            enc = d.str("enc") ?: "?",
        )
    }
}

data class WifiProbe(val mac: String, val random: Boolean, val ssid: String, val rssi: Int, val ch: Int) {
    companion object {
        fun from(d: JsonObject) = WifiProbe(
            mac = d.str("mac").orEmpty(),
            random = d.bool("rand") ?: false,
            ssid = d.str("ssid").orEmpty(),
            rssi = d.int("rssi") ?: 0,
            ch = d.int("ch") ?: 0,
        )
    }
}

data class BleDevice(
    val addr: String,
    val random: Boolean,
    val rssi: Int,
    val name: String?,
    val mfr: Int?,
    val tag: String?,
    val seenCount: Int = 1,
    /** Anúncio típico de spam de pareamento (Apple/FastPair/SwiftPair). */
    val pairing: Boolean = false,
) {
    /** Rastreadores de localização (contam para o alarme de "te seguindo"). */
    val trackerLabel: String?
        get() = when (tag) {
            "apple_findmy" -> "AirTag / rede Buscar da Apple"
            "samsung_smarttag" -> "Samsung SmartTag"
            "tile" -> "Tile"
            else -> null
        }

    /** Rótulo de qualquer aparelho reconhecido (inclui Flipper, que não é rastreador). */
    val tagLabel: String?
        get() = trackerLabel ?: when (tag) {
            "flipper" -> "Flipper Zero"
            "apple" -> "Apple (continuity)"
            else -> null
        }

    val isTracker: Boolean get() = trackerLabel != null

    companion object {
        fun from(d: JsonObject) = BleDevice(
            addr = d.str("addr").orEmpty(),
            random = d.bool("random") ?: false,
            rssi = d.int("rssi") ?: 0,
            name = d.str("name"),
            mfr = d.int("mfr"),
            tag = d.str("tag"),
        )
    }
}

/** Quadro de deauth/disassoc detectado pelo sniffer (IDS passivo). */
data class WifiAttack(
    val kind: String,
    val src: String,
    val dst: String,
    val bssid: String,
    val reason: Int,
    val rssi: Int,
    val ch: Int,
    val time: Long = System.currentTimeMillis(),
) {
    val kindLabel: String get() = if (kind == "disassoc") "Disassoc" else "Deauth"
    val broadcast: Boolean get() = dst.startsWith("ff:ff:ff")

    companion object {
        fun from(d: JsonObject) = WifiAttack(
            kind = d.str("kind") ?: "deauth",
            src = d.str("src").orEmpty(),
            dst = d.str("dst").orEmpty(),
            bssid = d.str("bssid").orEmpty(),
            reason = d.int("reason") ?: 0,
            rssi = d.int("rssi") ?: 0,
            ch = d.int("ch") ?: 0,
        )
    }
}

/** Código IR capturado ou salvo. `raw` = µs ligado/desligado (formato do ConsumerIrManager). */
@Serializable
data class IrCode(
    val name: String = "",
    val proto: String = "UNKNOWN",
    val value: String? = null,
    val state: String? = null,
    val bits: Int = 0,
    val khz: Int = 38,
    val raw: List<Int> = emptyList(),
) {
    val summary: String
        get() = when {
            proto == "UNKNOWN" -> "Desconhecido · ${raw.size} pulsos"
            value != null -> "$proto · 0x$value · $bits bits"
            else -> "$proto · $bits bits"
        }

    companion object {
        fun from(d: JsonObject) = IrCode(
            proto = d.str("proto") ?: "UNKNOWN",
            value = d.str("value"),
            state = d.str("state"),
            bits = d.int("bits") ?: 0,
            khz = d.int("khz") ?: 38,
            raw = d["raw"]?.jsonArray?.map { it.jsonPrimitive.int } ?: emptyList(),
        )
    }
}
