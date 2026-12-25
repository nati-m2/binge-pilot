package app.bingepilot.desktop

import app.bingepilot.BingePilotApp
import app.bingepilot.data.Updater
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest

/** Finding and downloading an update, from a made-up GitHub. Installing it is tried in windows.yml. */
class UpdaterTest {
    private val dir = Files.createTempDirectory("bp-update").toFile()
    private val file = ByteArray(300_000) { it.toByte() }
    private var assets = ""
    private var more = "" // releases of the list before that one
    private val web = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/latest") { x -> val b = """{"tag_name":"v1.2.0","assets":[$assets]}""".toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
        createContext("/list") { x -> val b = """[$more{"tag_name":"v1.2.0","assets":[$assets]}]""".toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
        createContext("/setup") { x -> x.sendResponseHeaders(200, file.size.toLong()); x.responseBody.use { it.write(file) } }
        start()
    }
    private val url = "http://127.0.0.1:${web.address.port}"
    private val http = OkHttpClient()
    private val sha = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
    @After fun clean() { web.stop(0); dir.deleteRecursively() }

    private fun asset(name: String, digest: String = "\"sha256:$sha\"") = """{"name":"$name","size":${file.size},"digest":$digest,"browser_download_url":"$url/setup"}"""
    private fun check(current: String, beta: Boolean = false) = runBlocking { Updater.check(http, if (beta) "$url/list" else "$url/latest", current, beta).getOrThrow() }

    @Test fun onlyANewerWizardCounts() {
        assets = asset("binge-pilot-1.2.0-299.apk")
        assertNull("the APK alone", check("1.1.9"))
        assets += "," + asset("BingePilot-Setup-1.2.0.exe")
        assertEquals("1.2.0", check("1.1.9")!!.version)
        assertEquals("1.2.0", check("0.3.10")!!.version)
        assertNull(check("1.2.0")); assertNull(check("1.10.0"))
        assets = asset("BingePilot-Setup-1.2.0.exe", "null")
        assertNull("nothing to check it by", check("1.1.9"))
    }

    /** A beta's wizard, for who asked for beta versions; from it, the finished version. */
    @Test fun betaVersions() {
        assets = asset("BingePilot-Setup-1.2.0.exe")
        more = """{"tag_name":"v1.3.0-beta.2","prerelease":true,"assets":[${asset("BingePilot-Setup-1.3.0-beta.2.exe")}]},"""
        assertEquals("1.2.0", check("1.1.9")!!.version)
        val b = check("1.1.9", beta = true)!!
        assertEquals("1.3.0-beta.2", b.version); assertTrue("put off: only a newer one is offered again", b.code > check("1.1.9")!!.code)
        assertNull(check("1.3.0-beta.2", beta = true)); assertEquals("1.3.0-beta.2", check("1.3.0-beta.1", beta = true)!!.version)
        more = """{"tag_name":"v1.3.0","assets":[${asset("BingePilot-Setup-1.3.0.exe")}]},""" + more
        assertEquals("1.3.0", check("1.3.0-beta.2", beta = true)!!.version)
    }

    @Test fun theFileIsChecked() = runBlocking {
        val app = BingePilotApp(Config(dir))
        assets = asset("BingePilot-Setup-1.2.0.exe")
        val rel = check("1.0.0")!!
        var last = 0f
        assertTrue(Updater.download(http, app, rel) { last = it }.readBytes().contentEquals(file))
        assertEquals(1f, last)
        assertTrue(runCatching { Updater.download(http, app, rel.copy(sha256 = "00")) {} }.isFailure)
    }

    @Test fun aRunFromTheCodeIsNotUpdated() = runBlocking { assertNull(Updater.check(http, beta = false).getOrThrow()) }
}
