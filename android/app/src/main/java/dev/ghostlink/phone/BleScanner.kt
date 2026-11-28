package dev.ghostlink.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import dev.ghostlink.module.BleDevice
import kotlinx.coroutines.delay

/** Varredura BLE pelo rádio do celular, com a mesma marcação de rastreadores da ESP32. */
class BleScanner(context: Context) {
    private val context = context.applicationContext
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun isEnabled(): Boolean = adapter?.isEnabled == true

    /** Escaneia por [secs] segundos e entrega cada atualização em [onDevice]. */
    @SuppressLint("MissingPermission")
    suspend fun scan(secs: Int, onDevice: (BleDevice) -> Unit) {
        val scanner = adapter?.bluetoothLeScanner ?: return
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                onDevice(result.toBleDevice())
            }
            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach { onDevice(it.toBleDevice()) }
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            scanner.startScan(null, settings, cb)
            delay(secs * 1000L)
        } finally {
            runCatching { scanner.stopScan(cb) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun ScanResult.toBleDevice(): BleDevice {
        val rec = scanRecord
        val uuids = rec?.serviceUuids.orEmpty().map { it.uuid.toString().lowercase() }
        val mfrIds = rec?.manufacturerSpecificData
        val firstMfr = if (mfrIds != null && mfrIds.size() > 0) mfrIds.keyAt(0) else null
        val name = runCatching { device.name }.getOrNull() ?: rec?.deviceName
        return BleDevice(
            addr = device.address ?: "",
            random = (device.address?.firstOrNull()?.let { Character.digit(it, 16) } ?: 0) and 0x2 != 0,
            rssi = rssi,
            name = name?.takeIf { it.isNotBlank() },
            mfr = firstMfr,
            tag = detectTracker(uuids, firstMfr, mfrIds),
        )
    }

    private fun detectTracker(
        uuids: List<String>,
        firstMfr: Int?,
        mfr: android.util.SparseArray<ByteArray>?,
    ): String? {
        if (uuids.any { it.startsWith("0000fd5a") }) return "samsung_smarttag"
        if (uuids.any { it.startsWith("0000feed") || it.startsWith("0000feec") }) return "tile"
        // Apple offline finding (rede Buscar): fabricante 0x004C, 1º byte do payload 0x12.
        if (firstMfr == 0x004C) {
            val data = mfr?.get(0x004C)
            if (data != null && data.isNotEmpty() && (data[0].toInt() and 0xFF) == 0x12) return "apple_findmy"
        }
        return null
    }

    companion object {
        val FIND_MY: ParcelUuid = ParcelUuid.fromString("0000fd44-0000-1000-8000-00805f9b34fb")
    }
}
