package app.bingepilot.desktop

import java.io.File
import java.util.Properties
import java.util.UUID

/** Settings and tokens in %APPDATA%\BingePilot (Linux: ~/.config/binge-pilot), one properties file. */
class Config(val dir: File = defaultDir()) {
    private val file = File(dir, "settings.properties")
    private val props = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }

    operator fun get(key: String): String? = props.getProperty(key)
    operator fun set(key: String, value: String?) {
        if (value == null) props.remove(key) else props.setProperty(key, value)
        dir.mkdirs()
        // TODO: tokens with Windows DPAPI instead of plain text in the user's own folder
        file.outputStream().use { props.store(it, "Binge Pilot") }
        file.setReadable(false, false); file.setReadable(true, true)
    }

    val clientId: String get() = this["clientId"] ?: UUID.randomUUID().toString().also { this["clientId"] = it }
    var accountToken by key("accountToken")
    var serverToken by key("serverToken")
    var serverId by key("serverId")
    var serverName by key("serverName")
    var serverUri by key("serverUri")

    private fun key(k: String) = object : kotlin.properties.ReadWriteProperty<Any?, String?> {
        override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = get(k)
        override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: String?) = set(k, value)
    }

    companion object {
        fun defaultDir(): File {
            System.getProperty("bp.configDir")?.let { return File(it) }
            val appData = System.getenv("APPDATA")
            return if (appData != null) File(appData, "BingePilot")
            else File(System.getProperty("user.home"), ".config/binge-pilot")
        }
    }
}
