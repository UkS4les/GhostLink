package dev.ghostlink.module

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Lê o firmware embutido em assets/firmware/<chip>/ (manifest + .bin). */
object FirmwareAssets {

    data class Bundle(val chip: String, val version: String, val parts: List<FwPart>)

    fun load(context: Context, chip: String): Bundle {
        val am = context.assets
        val dir = "firmware/$chip"
        val mani = am.open("$dir/manifest.json").bufferedReader().use { it.readText() }
        val obj = Json.parseToJsonElement(mani).jsonObject
                val version = obj["version"]?.jsonPrimitive?.content ?: "?"
        val parts = obj["parts"]!!.jsonArray.map { el ->
            val o = el.jsonObject
            val name = o["name"]!!.jsonPrimitive.content
            val offset = o["offset"]!!.jsonPrimitive.int
            val data = am.open("$dir/$name").use { it.readBytes() }
            FwPart(name, offset, data)
        }
        return Bundle(chip, version, parts)
    }
}
