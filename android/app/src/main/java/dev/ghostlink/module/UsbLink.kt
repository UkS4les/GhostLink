package dev.ghostlink.module

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import com.hoho.android.usbserial.driver.CdcAcmSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import com.hoho.android.usbserial.util.SerialInputOutputManager
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

/** Conexão USB-serial (OTG) com o módulo, entregando linhas de texto. */
class UsbLink(context: Context) {
    private val context = context.applicationContext
    private val usb = context.getSystemService(UsbManager::class.java)

    private var port: UsbSerialPort? = null
    private var io: SerialInputOutputManager? = null
    private val lineBuf = ByteArrayOutputStream()

    /** Chamados na thread de leitura USB. */
    var onLine: (String) -> Unit = {}
    var onClosed: (String?) -> Unit = {}

    val isOpen get() = port != null

    private val prober: UsbSerialProber by lazy {
        val table = UsbSerialProber.getDefaultProbeTable().apply {
            addProduct(0x303A, 0x1001, CdcAcmSerialDriver::class.java) // ESP32-S2/S3/C3 USB nativo
        }
        UsbSerialProber(table)
    }

    fun findDevice(): UsbSerialDriver? = prober.findAllDrivers(usb).firstOrNull()

    val usbManager get() = usb

    /** Garante permissão USB para o dispositivo (reusa o fluxo do broadcast). */
    suspend fun ensurePermission(driver: UsbSerialDriver): Boolean =
        usb.hasPermission(driver.device) || requestPermission(driver.device)

    /** Abre a porta (bloqueante — chame fora da thread principal). */
    suspend fun open(driver: UsbSerialDriver) {
        if (!usb.hasPermission(driver.device) && !requestPermission(driver.device)) {
            error("Permissão USB negada")
        }
        val connection = usb.openDevice(driver.device) ?: error("Não foi possível abrir o dispositivo USB")
        val p = driver.ports[0]
        p.open(connection)
        p.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        // DTR/RTS iguais: o circuito de auto-reset da ESP32 não reinicia a placa.
        runCatching {
            p.dtr = false
            p.rts = false
        }
        lineBuf.reset()
        port = p
        io = SerialInputOutputManager(p, listener).also { it.start() }
    }

    fun write(line: String) {
        val p = port ?: error("Módulo desconectado")
        p.write((line + "\n").toByteArray(), 1000)
    }

    fun close() {
        io?.listener = null
        io?.stop()
        io = null
        runCatching { port?.close() }
        port = null
    }

    private val listener = object : SerialInputOutputManager.Listener {
        override fun onNewData(data: ByteArray) {
            for (b in data) {
                if (b == '\n'.code.toByte()) {
                    val line = lineBuf.toString(Charsets.UTF_8.name()).trim()
                    lineBuf.reset()
                    if (line.isNotEmpty()) onLine(line)
                } else if (lineBuf.size() < 16384) {
                    lineBuf.write(b.toInt())
                }
            }
        }

        override fun onRunError(e: Exception) {
            close()
            onClosed(e.message)
        }
    }

    private suspend fun requestPermission(device: UsbDevice): Boolean = suspendCancellableCoroutine { cont ->
        val action = "${context.packageName}.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                context.unregisterReceiver(this)
                if (cont.isActive) cont.resume(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val intent = Intent(action).setPackage(context.packageName)
        val pending = PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        usb.requestPermission(device, pending)
        cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
    }
}
