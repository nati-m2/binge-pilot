package android.content

import android.content.res.Resources
import app.bingepilot.desktop.Strings
import java.io.File

/**
 * What the TV app's own screens and player ask of Android, on Windows. These stand-ins (android/, androidx/ in this
 * module) hold only what the shared files call, so the TV's code compiles and runs here as it is.
 */
abstract class Context {
    abstract val applicationContext: Context
    abstract val filesDir: File
    abstract val cacheDir: File
    abstract val noBackupFilesDir: File
    open fun getExternalFilesDir(type: String?): File? = null
    abstract fun getSharedPreferences(name: String, mode: Int): SharedPreferences
    abstract fun startActivity(intent: Intent)
    val resources: Resources get() = Resources
    fun getString(id: Int): String = Strings.get(id)
    fun getString(id: Int, vararg args: Any?): String = Strings.get(id, *args)

    companion object { const val MODE_PRIVATE = 0 }
}

/** A context that passes everything on to another one (an Activity). */
abstract class ContextWrapper : Context() {
    private lateinit var base: Context
    protected open fun attachBaseContext(newBase: Context) { base = newBase }
    override val applicationContext get() = base.applicationContext
    override val filesDir get() = base.filesDir
    override val cacheDir get() = base.cacheDir
    override val noBackupFilesDir get() = base.noBackupFilesDir
    override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences(name, mode)
    override fun startActivity(intent: Intent) = base.startActivity(intent)
}

class Intent(@Suppress("unused") ctx: Context, val target: Class<*>) {
    private val extras = HashMap<String, Any>()
    fun putExtra(key: String, v: String) = apply { extras[key] = v }
    fun putExtra(key: String, v: Long) = apply { extras[key] = v }
    fun getStringExtra(key: String) = extras[key] as? String
    fun getLongExtra(key: String, def: Long) = extras[key] as? Long ?: def
}

interface SharedPreferences {
    val all: Map<String, Any?>
    fun getString(key: String, def: String?): String?
    fun getInt(key: String, def: Int): Int
    fun getLong(key: String, def: Long): Long
    fun getFloat(key: String, def: Float): Float
    fun getBoolean(key: String, def: Boolean): Boolean
    fun getStringSet(key: String, def: Set<String>?): Set<String>?
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, v: String?): Editor
        fun putInt(key: String, v: Int): Editor
        fun putLong(key: String, v: Long): Editor
        fun putFloat(key: String, v: Float): Editor
        fun putBoolean(key: String, v: Boolean): Editor
        fun putStringSet(key: String, v: Set<String>?): Editor
        fun remove(key: String): Editor
        fun apply()
        fun commit(): Boolean
    }
}
