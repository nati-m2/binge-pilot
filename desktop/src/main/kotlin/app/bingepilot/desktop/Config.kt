package app.bingepilot.desktop

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/** Settings and tokens in %APPDATA%\BingePilot (Linux: ~/.config/binge-pilot), one properties file. */
class Config(val dir: File = defaultDir()) {
    private val file = File(dir, "settings.properties")
    private val props = Properties().apply { if (file.exists()) file.inputStream().use { load(it) } }

    /** Big files (translation models, pictures) stay out of the roaming profile. */
    val localDir: File = System.getenv("LOCALAPPDATA")?.takeIf { dir == defaultDir() && System.getProperty("bp.configDir") == null }
        ?.let { File(it, "BingePilot") } ?: dir

    @Synchronized operator fun get(key: String): String? = props.getProperty(key)
    operator fun set(key: String, value: String?) = setAll(mapOf(key to value))
    @Synchronized fun setAll(changes: Map<String, String?>) {
        changes.forEach { (k, v) -> if (v == null) props.remove(k) else props.setProperty(k, v) }
        dir.mkdirs()
        // TODO: tokens with Windows DPAPI instead of plain text in the user's own folder
        // Written aside and swapped in: the sign-in is in here, and a crash half way would lose it
        val temp = File(dir, "settings.tmp")
        temp.outputStream().use { props.store(it, "Binge Pilot"); it.fd.sync() }
        temp.setReadable(false, false); temp.setReadable(true, true)
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
    @Synchronized fun all(): Map<String, String> = props.stringPropertyNames().associateWith { props.getProperty(it) }

    companion object {
        fun defaultDir(): File {
            System.getProperty("bp.configDir")?.let { return File(it) }
            val appData = System.getenv("APPDATA")
            return if (appData != null) File(appData, "BingePilot")
            else File(System.getProperty("user.home"), ".config/binge-pilot")
        }
    }
}
