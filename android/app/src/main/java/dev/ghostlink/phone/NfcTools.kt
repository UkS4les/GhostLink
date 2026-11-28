package dev.ghostlink.phone

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.nfc.tech.NfcA
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV
import java.io.IOException

data class NfcTagInfo(
    val uid: String,
    val type: String,
    val techs: List<String>,
    val details: List<Pair<String, String>>,
    val ndef: List<String>,
    val dump: List<String>,
)

/** Leitura e gravação de tags com o NFC do celular. Roda fora da thread principal. */
object NfcTools {

    fun read(tag: Tag): NfcTagInfo {
        val techs = tag.techList.map { it.substringAfterLast('.') }
        val details = mutableListOf<Pair<String, String>>()
        val ndefRecords = mutableListOf<String>()
        val dump = mutableListOf<String>()
        var type: String? = null

        NfcA.get(tag)?.let {
            details += "ATQA" to it.atqa.hex(" ")
            details += "SAK" to "%02X".format(it.sak)
        }
        IsoDep.get(tag)?.historicalBytes?.let { details += "Historical bytes" to it.hex(" ") }

        Ndef.get(tag)?.let { ndef ->
            val access = if (ndef.isWritable) "gravável" else "somente leitura"
            details += "NDEF" to "${ndef.maxSize} bytes, $access"
            ndef.cachedNdefMessage?.records?.forEach { ndefRecords += describe(it) }
        }

        MifareUltralight.get(tag)?.let {
            type = if (it.type == MifareUltralight.TYPE_ULTRALIGHT_C) "MIFARE Ultralight C" else "MIFARE Ultralight / NTAG"
            dump += readUltralight(it)
        }

        // Alguns chips NFC (não-NXP) lançam exceção ao abrir MIFARE Classic.
        runCatching { MifareClassic.get(tag) }.getOrNull()?.let {
            type = "MIFARE Classic ${it.size / 1024}K"
            details += "Setores" to it.sectorCount.toString()
            dump += readClassicSector0(it)
        }

        return NfcTagInfo(
            uid = tag.id.hex(":"),
            type = type ?: when {
                IsoDep.get(tag) != null -> "ISO 14443-4 (cartão inteligente)"
                NfcV.get(tag) != null -> "ISO 15693 (NfcV)"
                NfcF.get(tag) != null -> "FeliCa"
                else -> techs.firstOrNull() ?: "?"
            },
            techs = techs,
            details = details,
            ndef = ndefRecords,
            dump = dump,
        )
    }

    /** Grava uma mensagem NDEF. Retorna a mensagem para o usuário. */
    fun write(tag: Tag, message: NdefMessage): String = try {
        val ndef = Ndef.get(tag)
        val formatable = NdefFormatable.get(tag)
        when {
            ndef != null -> ndef.use {
                it.connect()
                when {
                    !it.isWritable -> "A tag é somente leitura"
                    message.byteArrayLength > it.maxSize -> "Conteúdo grande demais (máx. ${it.maxSize} bytes)"
                    else -> {
                        it.writeNdefMessage(message)
                        "Gravado com sucesso"
                    }
                }
            }
            formatable != null -> formatable.use {
                it.connect()
                it.format(message)
                "Tag formatada e gravada"
            }
            else -> "Esta tag não suporta NDEF"
        }
    } catch (e: Exception) {
        "Falha ao gravar: ${e.message ?: "afaste e aproxime a tag de novo"}"
    }

    fun textMessage(text: String) = NdefMessage(NdefRecord.createTextRecord("pt", text))

    fun uriMessage(uri: String) = NdefMessage(NdefRecord.createUri(uri))

    private fun describe(record: NdefRecord): String {
        record.toUri()?.let { return "URL: $it" }
        if (record.tnf == NdefRecord.TNF_WELL_KNOWN && record.type.contentEquals(NdefRecord.RTD_TEXT)) {
            val payload = record.payload
            val status = payload[0].toInt()
            val langLen = status and 0x3F
            val charset = if (status and 0x80 != 0) Charsets.UTF_16 else Charsets.UTF_8
            return "Texto: " + String(payload, 1 + langLen, payload.size - 1 - langLen, charset)
        }
        record.toMimeType()?.let { return "MIME $it (${record.payload.size} bytes)" }
        return "TNF ${record.tnf} (${record.payload.size} bytes)"
    }

    private fun readUltralight(mu: MifareUltralight): List<String> {
        val lines = mutableListOf<String>()
        try {
            mu.connect()
            var page = 0
            while (page < 256) {
                val data = try {
                    mu.readPages(page)
                } catch (e: IOException) {
                    break // fim da memória
                }
                for (i in 0 until 4) {
                    lines += "Pág %03d: %s".format(page + i, data.copyOfRange(i * 4, i * 4 + 4).hex(" "))
                }
                page += 4
            }
        } catch (_: IOException) {
        } finally {
            runCatching { mu.close() }
        }
        return lines
    }

    /** Lê o setor 0 (fabricante) com a chave padrão — funciona em cartões não configurados. */
    private fun readClassicSector0(mc: MifareClassic): List<String> {
        val lines = mutableListOf<String>()
        try {
            mc.connect()
            if (mc.authenticateSectorWithKeyA(0, MifareClassic.KEY_DEFAULT)) {
                for (b in 0 until mc.getBlockCountInSector(0)) {
                    lines += "Bloco %02d: %s".format(b, mc.readBlock(b).hex(" "))
                }
            } else {
                lines += "Setor 0: a chave padrão não abriu este cartão"
            }
        } catch (e: IOException) {
            lines += "Erro de leitura: ${e.message}"
        } finally {
            runCatching { mc.close() }
        }
        return lines
    }
}

fun ByteArray.hex(sep: String = ""): String = joinToString(sep) { "%02X".format(it) }
