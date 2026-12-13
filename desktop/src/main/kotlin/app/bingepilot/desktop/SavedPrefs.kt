package app.bingepilot.desktop

import android.content.SharedPreferences

/** The TV app's Prefs over [Config]. Keys and defaults are the TV's, except where a PC differs ([pc]). */
class SavedPrefs(private val c: Config) : SharedPreferences {
    /** Decoded here, not converted by the server; no click on every arrow key. */
    private val pc = mapOf("surroundVia" to "device", "av1Convert" to "false", "uiSounds" to "false")
    private fun read(key: String) = c[key] ?: pc[key]

    override val all: Map<String, Any?> get() = c.all()
    override fun getString(key: String, def: String?) = read(key) ?: def
    override fun getInt(key: String, def: Int) = read(key)?.toIntOrNull() ?: def
    override fun getLong(key: String, def: Long) = read(key)?.toLongOrNull() ?: def
    override fun getFloat(key: String, def: Float) = read(key)?.toFloatOrNull() ?: def
    override fun getBoolean(key: String, def: Boolean) = read(key)?.toBooleanStrictOrNull() ?: def
    override fun getStringSet(key: String, def: Set<String>?) = read(key)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: def

    override fun edit() = object : SharedPreferences.Editor {
        private val changes = LinkedHashMap<String, String?>()
        private fun put(key: String, v: Any?): SharedPreferences.Editor { changes[key] = v?.toString(); return this }
        override fun putString(key: String, v: String?) = put(key, v)
        override fun putInt(key: String, v: Int) = put(key, v)
        override fun putLong(key: String, v: Long) = put(key, v)
        override fun putFloat(key: String, v: Float) = put(key, v)
        override fun putBoolean(key: String, v: Boolean) = put(key, v)
        override fun putStringSet(key: String, v: Set<String>?) = put(key, v?.joinToString(","))
        override fun remove(key: String) = put(key, null)
        override fun apply() { c.setAll(changes) }
        override fun commit(): Boolean { apply(); return true }
    }
}
