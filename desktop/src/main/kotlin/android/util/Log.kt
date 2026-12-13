package android.util

/** The calls the sources shared with the TV app make (desktop/build.gradle.kts). */
object Log {
    fun d(tag: String, msg: String): Int { if (app.bingepilot.BuildConfig.DEBUG) System.err.println("$tag: $msg"); return 0 }
    fun i(tag: String, msg: String): Int { System.err.println("$tag: $msg"); return 0 }
    fun w(tag: String, msg: String): Int { System.err.println("$tag: $msg"); return 0 }
}
