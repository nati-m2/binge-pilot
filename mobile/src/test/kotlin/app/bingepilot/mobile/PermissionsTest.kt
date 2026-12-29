package app.bingepilot.mobile

import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the phone app may do: no more than it needs, also after a library asks for something of its own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "iw-ldrtl-w412dp-h892dp-port-xhdpi")
class PermissionsTest {
    @Test fun permissions() {
        val ctx = RuntimeEnvironment.getApplication()
        val i = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES)
        assertEquals(setOf("INTERNET", "ACCESS_NETWORK_STATE", "WAKE_LOCK", "RUN_USER_INITIATED_JOBS"),
            i.requestedPermissions.orEmpty().filter { it.startsWith("android.permission.") }.map { it.removePrefix("android.permission.") }.toSet())
        assertEquals(listOf("app.bingepilot.offline.DownloadJob"), i.services.orEmpty().map { it.name }.filter { it.startsWith("app.bingepilot") })
    }
}
