package dev.ghostlink.module

import android.hardware.usb.UsbManager
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Um pedaço do firmware a gravar num offset da flash. */
data class FwPart(val name: String, val offset: Int, val data: ByteArray)

/**
 * Grava o firmware falando direto com o bootloader ROM pela serial
 * (mesmo protocolo do esptool: SLIP + SYNC + FLASH_*). Sem root, pelo OTG.
 *
 * Detecta o chip pelo registrador mágico do ROM: ESP32 clássico ou ESP8266.
 */
class EspFlasher(
    private val usb: UsbManager,
    private val driver: UsbSerialDriver,
) {
    private var port: UsbSerialPort? = null

    // Opcodes do loader ROM
    private companion object {
        const val FLASH_BEGIN = 0x02
        const val FLASH_DATA = 0x03
        const val FLASH_END = 0x04
        const val SYNC = 0x08
        const val SPI_ATTACH = 0x0D
        const val CHANGE_BAUD = 0x0F
        const val READ_REG = 0x0A
        const val CHIP_MAGIC_REG = 0x40001000
        const val SECTOR = 4096
        const val ROM_BLOCK = 0x400          // tamanho de bloco de escrita no ROM
        const val CHECKSUM_SEED = 0xEF
    }

    /**
     * Detecta o chip e grava as partes que [pick] devolver para ele ("esp32" ou "esp8266").
     * [log] para texto, [onProgress] 0..100.
     */
    suspend fun flash(
        pick: (chip: String) -> List<FwPart>,
        log: (String) -> Unit,
        onProgress: (Int) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            open()
            log("Entrando no bootloader…")
            enterBootloader()
            if (!sync(log)) error("A placa não respondeu ao SYNC (segure BOOT e tente de novo)")
            log("Bootloader OK")
            val chip = detectChip()
            log("Chip: ${chip.uppercase()}")
            val parts = pick(chip)
            val is8266 = chip == "esp8266"

            // O ROM do ESP8266 não tem SPI_ATTACH nem CHANGE_BAUD: grava a 115200.
            val fast = if (is8266) false else {
                command(SPI_ATTACH, le32(0) + le32(0), timeoutMs = 3000)
                tryChangeBaud(460800, log)
            }

            val total = parts.sumOf { it.data.size }.coerceAtLeast(1)
            var done = 0
            for (part in parts) {
                log("Gravando ${part.name} (${part.data.size} B @ 0x%X)".format(part.offset))
                flashBegin(part.data.size, part.offset, is8266)
                var seq = 0
                var off = 0
                while (off < part.data.size) {
                    val n = minOf(ROM_BLOCK, part.data.size - off)
                    val block = ByteArray(ROM_BLOCK) { 0xFF.toByte() }
                    System.arraycopy(part.data, off, block, 0, n)
                    flashData(block, seq)
                    seq++
                    off += n
                    done += n
                    onProgress(done * 100 / total)
                }
            }
            log("Finalizando…")
            // ESP8266 (como no esptool): um FLASH_BEGIN vazio antes do FLASH_END deixa a flash consistente.
            if (is8266) flashBegin(0, 0, true)
            command(FLASH_END, le32(1), timeoutMs = 3000) // 1 = sai do modo flash sem reiniciar
            hardReset()
            log("Pronto — firmware gravado. Reconecte o módulo.")
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            runCatching { port?.close() }
            port = null
        }
    }

    // ---------------- abertura / reset ----------------

    private fun open() {
        if (!usb.hasPermission(driver.device)) error("Permissão USB negada")
        val conn = usb.openDevice(driver.device) ?: error("Não foi possível abrir a USB")
        val p = driver.ports[0]
        p.open(conn)
        p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        port = p
    }

    /** Sequência clássica de auto-reset (DTR→IO0, RTS→EN) para cair no bootloader. */
    private fun enterBootloader() {
        val p = port!!
        p.dtr = false; p.rts = true   // EN baixo: placa em reset
        Thread.sleep(100)
        p.dtr = true; p.rts = false   // IO0 baixo, EN alto: entra no loader
        Thread.sleep(50)
        p.dtr = false                 // solta IO0
        Thread.sleep(50)
        drain()
    }

    private fun hardReset() {
        val p = port ?: return
        runCatching {
            p.dtr = false; p.rts = true
            Thread.sleep(100)
            p.rts = false
        }
    }

    // ---------------- protocolo SLIP ----------------

    private fun sync(log: (String) -> Unit): Boolean {
        val payload = byteArrayOf(0x07, 0x07, 0x12, 0x20) + ByteArray(32) { 0x55 }
        repeat(7) { attempt ->
            runCatching {
                writePacket(SYNC, payload)
                // o ROM responde várias vezes; basta uma resposta válida
                val r = readPacket(1000)
                if (r != null) {
                    repeat(3) { runCatching { readPacket(200) } } // drena respostas extras
                    return true
                }
            }
            if (attempt == 2) {
                log("SYNC sem resposta, tentando re-entrar no bootloader…")
                runCatching { enterBootloader() }
            }
        }
        return false
    }

    private suspend fun tryChangeBaud(baud: Int, log: (String) -> Unit): Boolean {
        return try {
            command(CHANGE_BAUD, le32(baud) + le32(0), timeoutMs = 3000)
            delay(50)
            port!!.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            delay(50)
            drain()
            // confirma com um SYNC no novo baud
            writePacket(SYNC, byteArrayOf(0x07, 0x07, 0x12, 0x20) + ByteArray(32) { 0x55 })
            val ok = readPacket(500) != null
            repeat(3) { runCatching { readPacket(150) } }
            if (ok) log("Velocidade: $baud baud") else log("Mantendo 115200 baud")
            ok
        } catch (e: Exception) {
            runCatching { port!!.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE) }
            false
        }
    }

    /** Lê o registrador mágico do ROM para saber qual chip é. */
    private fun detectChip(): String {
        val resp = command(READ_REG, le32(CHIP_MAGIC_REG), timeoutMs = 3000)
        val v = (resp[4].toInt() and 0xFF) or ((resp[5].toInt() and 0xFF) shl 8) or
            ((resp[6].toInt() and 0xFF) shl 16) or ((resp[7].toInt() and 0xFF) shl 24)
        return when (v) {
            0xFFF0C101.toInt() -> "esp8266"
            0x00F01D83 -> "esp32"
            else -> error("Chip não suportado (magic 0x%08X). Só ESP32 clássico e ESP8266.".format(v))
        }
    }

    private fun flashBegin(size: Int, offset: Int, is8266: Boolean) {
        val blocks = (size + ROM_BLOCK - 1) / ROM_BLOCK
        val erase = if (is8266) esp8266EraseSize(offset, size) else size
        val data = le32(erase) + le32(blocks) + le32(ROM_BLOCK) + le32(offset)
        command(FLASH_BEGIN, data, timeoutMs = 20000) // o erase pode demorar
    }

    private fun flashData(block: ByteArray, seq: Int) {
        val header = le32(block.size) + le32(seq) + le32(0) + le32(0)
        command(FLASH_DATA, header + block, checksumOf(block), timeoutMs = 5000)
    }

    /**
     * O ROM do ESP8266 apaga mais do que o pedido (bug conhecido); o esptool compensa
     * pedindo um tamanho menor. Mesma fórmula do esptool (ESP8266ROM.get_erase_size).
     */
    private fun esp8266EraseSize(offset: Int, size: Int): Int {
        val perBlock = 16
        val sectors = (size + SECTOR - 1) / SECTOR
        val start = offset / SECTOR
        var head = perBlock - (start % perBlock)
        if (sectors < head) head = sectors
        return if (sectors < 2 * head) (sectors + 1) / 2 * SECTOR else (sectors - head) * SECTOR
    }

    /** Envia um comando, confere o status e devolve a resposta. */
    private fun command(op: Int, data: ByteArray, checksum: Int = 0, timeoutMs: Int): ByteArray {
        writePacket(op, data, checksum)
        val resp = readPacket(timeoutMs) ?: error("Sem resposta ao comando 0x%02X".format(op))
        // resp = [dir, op, lenLo, lenHi, val0..3, data...]; status nos 2 últimos bytes de data
        val size = (resp[2].toInt() and 0xFF) or ((resp[3].toInt() and 0xFF) shl 8)
        if (resp.size >= 8 + size && size >= 2) {
            val status = resp[8 + size - 2].toInt() and 0xFF
            if (status != 0) {
                val err = resp[8 + size - 1].toInt() and 0xFF
                error("Comando 0x%02X falhou (status %d, erro %d)".format(op, status, err))
            }
        }
        return resp
    }

    private fun writePacket(op: Int, data: ByteArray, checksum: Int = 0) {
        val p = port!!
        val head = ByteArray(8)
        head[0] = 0x00
        head[1] = op.toByte()
        head[2] = (data.size and 0xFF).toByte()
        head[3] = ((data.size shr 8) and 0xFF).toByte()
        head[4] = (checksum and 0xFF).toByte()
        head[5] = ((checksum shr 8) and 0xFF).toByte()
        head[6] = ((checksum shr 16) and 0xFF).toByte()
        head[7] = ((checksum shr 24) and 0xFF).toByte()
        val frame = slipEncode(head + data)
        p.write(frame, 2000)
    }

    /** Lê um frame SLIP completo (entre 0xC0…0xC0), desfazendo o escape. */
    private fun readPacket(timeoutMs: Int): ByteArray? {
        val p = port ?: return null
        val deadline = System.currentTimeMillis() + timeoutMs
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256)
        var started = false
        var escape = false
        while (System.currentTimeMillis() < deadline) {
            val n = runCatching { p.read(buf, 200) }.getOrDefault(0)
            if (n <= 0) continue
            for (i in 0 until n) {
                val b = buf[i].toInt() and 0xFF
                if (!started) {
                    if (b == 0xC0) started = true
                    continue
                }
                when {
                    escape -> {
                        out.write(if (b == 0xDC) 0xC0 else if (b == 0xDD) 0xDB else b)
                        escape = false
                    }
                    b == 0xDB -> escape = true
                    b == 0xC0 -> if (out.size() > 0) return out.toByteArray() else { /* frame vazio, segue */ }
                    else -> out.write(b)
                }
            }
        }
        return null
    }

    private fun drain() {
        val p = port ?: return
        val buf = ByteArray(256)
        repeat(8) { if (runCatching { p.read(buf, 50) }.getOrDefault(0) <= 0) return }
    }

    private fun slipEncode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 2)
        out.write(0xC0)
        for (byte in data) {
            when (val b = byte.toInt() and 0xFF) {
                0xC0 -> { out.write(0xDB); out.write(0xDC) }
                0xDB -> { out.write(0xDB); out.write(0xDD) }
                else -> out.write(b)
            }
        }
        out.write(0xC0)
        return out.toByteArray()
    }

    private fun checksumOf(data: ByteArray): Int {
        var c = CHECKSUM_SEED
        for (b in data) c = c xor (b.toInt() and 0xFF)
        return c
    }

    private fun le32(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )
}
