package dev.ghostlink.phone

import android.content.Context
import android.hardware.ConsumerIrManager
import dev.ghostlink.module.IrCode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Emissor IR do próprio celular (o Poco X3 tem um). */
class PhoneIr(context: Context) {
    private val ir: ConsumerIrManager? = context.getSystemService(ConsumerIrManager::class.java)

    val available: Boolean get() = ir?.hasIrEmitter() == true

    /** Retorna null se deu certo, ou a mensagem de erro. */
    fun transmit(code: IrCode): String? {
        val manager = ir ?: return "Este celular não tem emissor IR"
        if (!manager.hasIrEmitter()) return "Este celular não tem emissor IR"
        if (code.raw.isEmpty()) return "Código sem tempos raw"
        return try {
            manager.transmit(code.khz * 1000, code.raw.toIntArray())
            null
        } catch (e: Exception) {
            e.message ?: "Falha ao transmitir"
        }
    }
}

/** Códigos IR salvos, num arquivo JSON privado do app. */
class IrStore(context: Context) {
    private val file = File(context.filesDir, "ir_codes.json")
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<IrCode> =
        runCatching { json.decodeFromString<List<IrCode>>(file.readText()) }.getOrDefault(emptyList())

    fun save(codes: List<IrCode>) {
        file.writeText(json.encodeToString(codes))
    }
}
