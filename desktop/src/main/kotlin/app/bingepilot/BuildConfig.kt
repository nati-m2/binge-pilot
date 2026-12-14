package app.bingepilot

/** Android's generated class, for the sources shared with the TV app. -Dbp.debug=true: subtitle decisions on stderr. */
object BuildConfig {
    val DEBUG = System.getProperty("bp.debug") == "true"
    val VERSION_NAME: String = System.getProperty("bp.version") ?: "0.1.0"
    const val VERSION_CODE = 1
    val OS_API_KEY: String = System.getProperty("bp.osKey") ?: ""
    val REPORT_URL: String = System.getProperty("bp.reportUrl") ?: ""
}
