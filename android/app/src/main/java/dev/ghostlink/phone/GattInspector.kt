package dev.ghostlink.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

data class GattChar(val uuid: String, val props: String, val value: String?)
data class GattService(val uuid: String, val chars: List<GattChar>)

/**
 * Conecta a um dispositivo BLE, descobre serviços/características e lê os valores
 * legíveis. Recon de IoT — só em dispositivos seus ou autorizados.
 */
class GattInspector(context: Context) {
    private val context = context.applicationContext
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    suspend fun inspect(address: String, timeoutMs: Long = 15000): Result<List<GattService>> {
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()
            ?: return Result.failure(IllegalStateException("Endereço inválido"))

        val done = CompletableDeferred<Result<List<GattService>>>()
        val readQueue = ArrayDeque<BluetoothGattCharacteristic>()
        val values = HashMap<String, String>()
        var gatt: BluetoothGatt? = null

        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (!done.isCompleted) done.complete(Result.failure(IllegalStateException("Desconectado (status $status)")))
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                for (svc in g.services) {
                    for (ch in svc.characteristics) {
                        if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) readQueue.add(ch)
                    }
                }
                readNext(g)
            }

            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    values[ch.uuid.toString()] = formatValue(ch.value)
                }
                readNext(g)
            }

            private fun readNext(g: BluetoothGatt) {
                val next = readQueue.removeFirstOrNull()
                if (next != null) {
                    @Suppress("DEPRECATION")
                    if (!g.readCharacteristic(next)) readNext(g) // falhou ao iniciar: pula
                } else {
                    done.complete(Result.success(build(g, values)))
                }
            }
        }

        gatt = try {
            device.connectGatt(context, false, cb)
        } catch (e: SecurityException) {
            return Result.failure(IllegalStateException("Falta permissão de Bluetooth"))
        }
        val result = withTimeoutOrNull(timeoutMs) { done.await() }
            ?: Result.failure(IllegalStateException("Tempo esgotado (dispositivo fora de alcance ou não conectável)"))
        runCatching { gatt?.disconnect(); gatt?.close() }
        return result
    }

    private fun build(g: BluetoothGatt, values: Map<String, String>): List<GattService> =
        g.services.map { svc ->
            GattService(
                uuid = shortUuid(svc.uuid.toString()),
                chars = svc.characteristics.map { ch ->
                    GattChar(
                        uuid = shortUuid(ch.uuid.toString()),
                        props = propsOf(ch.properties),
                        value = values[ch.uuid.toString()],
                    )
                },
            )
        }

    private fun formatValue(data: ByteArray?): String {
        if (data == null || data.isEmpty()) return ""
        val hex = data.joinToString(" ") { "%02X".format(it) }
        val ascii = data.map { if (it in 32..126) it.toInt().toChar() else '.' }.joinToString("")
        return if (ascii.any { it.isLetterOrDigit() }) "$hex  “$ascii”" else hex
    }

    private fun propsOf(p: Int): String = buildList {
        if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("R")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("W")
        if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("w")
        if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("N")
        if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("I")
    }.joinToString("")

    /** Encurta UUIDs da base Bluetooth SIG (0000xxxx-0000-1000-8000-00805f9b34fb → 0xXXXX). */
    private fun shortUuid(uuid: String): String {
        val u = uuid.lowercase()
        return if (u.startsWith("0000") && u.endsWith("-0000-1000-8000-00805f9b34fb")) "0x" + u.substring(4, 8)
        else uuid
    }
}
