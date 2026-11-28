package dev.ghostlink.phone

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.usb.UsbManager
import android.nfc.NfcAdapter
import android.os.Build

/** Uma capacidade de hardware do aparelho e se dá para usar agora. */
data class Capability(
    val id: String,
    val title: String,
    val detail: String,
    val present: Boolean,
    val usesModule: Boolean = false,
)

/**
 * Varre o que o aparelho tem. É isto que transforma o app num "Flipper":
 * cada celular habilita só as ferramentas que o seu hardware suporta.
 */
object Capabilities {

    fun scan(context: Context): List<Capability> {
        val pm = context.packageManager
        val list = mutableListOf<Capability>()

        // NFC
        val nfc = NfcAdapter.getDefaultAdapter(context)
        list += Capability(
            id = "nfc",
            title = "NFC",
            detail = when {
                nfc == null -> "não existe neste aparelho"
                !nfc.isEnabled -> "presente, mas desligado nas configurações"
                else -> "pronto — ler/gravar tags e cartões"
            },
            present = nfc != null,
        )

        // Emissor IR
        val ir = pm.hasSystemFeature(PackageManager.FEATURE_CONSUMER_IR)
        list += Capability(
            id = "ir_tx",
            title = "Emissor IR",
            detail = if (ir) "pronto — enviar códigos de controle remoto" else "não existe (controle remoto por IR indisponível)",
            present = ir,
        )

        // Wi-Fi
        val wifi = pm.hasSystemFeature(PackageManager.FEATURE_WIFI)
        val wifi5 = Build.VERSION.SDK_INT >= 21 && pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
        list += Capability(
            id = "wifi",
            title = "Wi-Fi",
            detail = if (wifi) "pronto — escanear redes e analisar a rede conectada" else "não existe",
            present = wifi,
        )

        // Bluetooth / BLE
        val btMgr = context.getSystemService(BluetoothManager::class.java)
        val adapter: BluetoothAdapter? = btMgr?.adapter
        val ble = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        list += Capability(
            id = "ble",
            title = "Bluetooth LE",
            detail = when {
                !ble || adapter == null -> "não existe"
                !adapter.isEnabled -> "presente, mas desligado"
                else -> "pronto — escanear dispositivos e rastreadores"
            },
            present = ble && adapter != null,
        )

        // USB host (OTG) — para a ESP32 e BadUSB
        val otg = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val usbMgr = context.getSystemService(UsbManager::class.java)
        val attached = usbMgr?.deviceList?.size ?: 0
        list += Capability(
            id = "usb_host",
            title = "USB Host (OTG)",
            detail = when {
                !otg -> "não existe (sem módulos externos)"
                attached > 0 -> "pronto — $attached dispositivo(s) USB conectado(s)"
                else -> "pronto — ligue a ESP32 ou o ESP8266 por um cabo OTG"
            },
            present = otg,
        )

        // GPS
        val gps = pm.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS)
        list += Capability(
            id = "gps",
            title = "GPS",
            detail = if (gps) "presente — localização para mapear sinais" else "não existe",
            present = gps,
        )

        // Telefonia
        val tel = pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        list += Capability(
            id = "telephony",
            title = "Celular (SIM)",
            detail = if (tel) "presente" else "só Wi-Fi (sem modem celular)",
            present = tel,
        )

        // Sensores úteis
        val sm = context.getSystemService(SensorManager::class.java)
        val mag = sm?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null
        list += Capability(
            id = "magnetometer",
            title = "Magnetômetro",
            detail = if (mag) "presente — detectar campos/ímãs" else "não existe",
            present = mag,
        )

        return list
    }
}
