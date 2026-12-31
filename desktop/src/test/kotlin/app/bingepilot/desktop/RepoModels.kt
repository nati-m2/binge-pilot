package app.bingepilot.desktop

import app.bingepilot.core.ModelLibrary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** The repo's model cards as the list a device kept from its last read, in [opus] (none ships inside the app). */
fun seedModels(opus: File) {
    val cards = File("../models/library").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
    opus.mkdirs()
    File(opus, "models.json").writeText(JsonArray(cards.map { f -> val t = f.readText()
        buildJsonObject { put("name", f.name); put("sha", ModelLibrary.gitHash(t.toByteArray())); put("text", t) } }).toString())
}
