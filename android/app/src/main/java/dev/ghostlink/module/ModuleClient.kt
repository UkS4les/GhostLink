package dev.ghostlink.module

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cliente do protocolo GhostLink (firmware/PROTOCOL.md): uma mensagem JSON por linha.
 * Respostas são casadas pelo "id"; eventos ("evt") saem no fluxo [events].
 */
class ModuleClient(private val link: UsbLink) {
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()

    private val _events = MutableSharedFlow<JsonObject>(extraBufferCapacity = 512)
    val events: SharedFlow<JsonObject> = _events.asSharedFlow()

    /** Todas as linhas trocadas, para o console. */
    private val _console = MutableSharedFlow<String>(extraBufferCapacity = 512)
    val console: SharedFlow<String> = _console.asSharedFlow()

    init {
        link.onLine = ::onLine
    }

    private fun onLine(line: String) {
        _console.tryEmit("< $line")
        val obj = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return
        val id = obj.int("id")
        if (obj["evt"] == null && id != null) {
            pending.remove(id)?.complete(obj)
        } else {
            _events.tryEmit(obj)
        }
    }

    /** Envia um comando e espera a resposta. Retorna null se o módulo não responder. */
    suspend fun request(cmd: String, args: JsonObject? = null, timeoutMs: Long = 5000): JsonObject? {
        val id = nextId.getAndIncrement()
        val msg = buildJsonObject {
            put("id", id)
            put("cmd", cmd)
            if (args != null && args.isNotEmpty()) put("args", args)
        }.toString()
        val deferred = CompletableDeferred<JsonObject>()
        pending[id] = deferred
        try {
            withContext(Dispatchers.IO) { link.write(msg) }
            _console.tryEmit("> $msg")
            return withTimeoutOrNull(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            _console.tryEmit("! ${e.message}")
            return null
        } finally {
            pending.remove(id)
        }
    }

    fun failAll() {
        pending.values.forEach { it.cancel() }
        pending.clear()
    }
}

// Leitura tolerante de campos JSON.
fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.content?.toLongOrNull()
fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()
fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
