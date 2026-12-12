package android.os

import javax.swing.SwingUtilities
import javax.swing.Timer

class Bundle

class Looper private constructor() { companion object { private val main = Looper(); fun getMainLooper() = main } }

/** The UI thread's queue. */
class Handler(@Suppress("UNUSED_PARAMETER") looper: Looper) {
    fun post(block: () -> Unit): Boolean { SwingUtilities.invokeLater(block); return true }
    fun postDelayed(block: () -> Unit, ms: Long): Boolean {
        Timer(ms.toInt()) { block() }.apply { isRepeats = false; start() }
        return true
    }
}

object SystemClock {
    fun uptimeMillis() = System.nanoTime() / 1_000_000
    fun elapsedRealtime() = uptimeMillis()
}

object Process {
    /** CPU time of this app, all cores together. */
    fun getElapsedCpuTime(): Long = ProcessHandle.current().info().totalCpuDuration().map { it.toMillis() }.orElse(0)
}

object Build {
    object VERSION { val RELEASE: String = System.getProperty("os.version") ?: "" }
    val MODEL: String = header(runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull())

    /** The computer's name goes into HTTP headers, which take only plain ASCII: a Hebrew name failed every request. */
    internal fun header(name: String?) = name.orEmpty().filter { it in ' '..'~' }.trim(' ', '-', '_').ifEmpty { "PC" }
}
