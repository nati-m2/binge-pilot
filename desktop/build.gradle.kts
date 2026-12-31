import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Windows desktop app: same core/ and plex/ as the TV app, Compose Desktop UI, mpv for playback
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

/**
 * The screens, the player and the subtitle chain are the TV app's own files, compiled here as they are, so the two
 * apps look and act the same. What they ask of Android is in this module's android/ and androidx/ folders; the few
 * lines that must differ are rewritten below, and the build fails when one of them is no longer there.
 */
val tvApp = "../app/src/main"
fun once(from: String, to: String): (String) -> String = { s ->
    val n = s.split(from).size - 1
    if (n != 1) throw GradleException("sharedSources: $n times, not once: $from")
    s.replace(from, to)
}
fun lines(pattern: String, count: Int, to: String): (String) -> String = { s ->
    val r = Regex(pattern, RegexOption.MULTILINE)
    val n = r.findAll(s).count()
    if (n != count) throw GradleException("sharedSources: $n times, not $count: $pattern")
    r.replace(s, to)
}
val rewrites: Map<String, List<(String) -> String>> = mapOf(
    "AppContainer.kt" to listOf(once("version = BuildConfig.VERSION_NAME,", "version = BuildConfig.VERSION_NAME, platform = \"Windows\",")),
    "PlaybackEngine.kt" to listOf(once("= Media3Engine(", "= app.bingepilot.desktop.player.MpvPlayback(")),
    // A button that opens the QR code's page here
    "LoginScreen.kt" to listOf(once("                Text(stringResource(R.string.login_step1)", "                qr?.let { BrowserSignIn.Button(it) }\n                Text(stringResource(R.string.login_step1)")),
    // mpv doesn't count the frames it showed
    "PlayerController.kt" to listOf(once("Frames: shown \${st.shownFrames} · dropped", "Frames: dropped")),
    // The video is a window under this one; and the mouse (player/PlayerMouse.kt)
    "PlayerScreen.kt" to listOf(
        once("lines.forEach { Text(it, style = Type.Small.copy(color = Pal.Text)) }", "StatsLines(lines)"),
        once("Box(Modifier.fillMaxSize().background(Color.Black)) {", "Box(Modifier.fillMaxSize()) {"),
        once(".clip(RoundedCornerShape(20.dp))\n", ".mouse(Hit.Skip).clip(RoundedCornerShape(20.dp))\n"),
        lines("(Btn\\.\\w+ -> )(CtlButton\\(.*\\))$", 7, "$1MouseBox(Hit.Button(b)) { $2 }"),
        lines("^( +)(SeekBar\\(shown.*\\))$", 1, "$1MouseBox(Hit.Bar) { $2 }"),
        once("Box(Modifier.offset(x = x).size(w, h).zIndex(", "Box(Modifier.offset(x = x).size(w, h).mouse(Hit.Chapter(i)).zIndex("),
        once("itemsIndexed(items) { i, it -> PanelRow(it, i == sel) }", "itemsIndexed(items) { i, it -> MouseBox(Hit.Row(i)) { PanelRow(it, i == sel) } }"),
        once("Row(Modifier.clip(RoundedCornerShape(50)).background(if (cf)", "Row(Modifier.mouse(Hit.Row(i + k)).clip(RoundedCornerShape(50)).background(if (cf)"),
        once("Row(Modifier.fillMaxWidth().background(if (f) Pal.Accent else Color.Transparent)", "Row(Modifier.fillMaxWidth().mouse(Hit.Row(i)).background(if (f) Pal.Accent else Color.Transparent)"),
        once("if (arrows) Text(\"‹\", ", "if (arrows) Text(\"‹\", Modifier.mouse(Hit.Step(-1)), "),
        once("if (arrows) Text(\"›\", ", "if (arrows) Text(\"›\", Modifier.mouse(Hit.Step(1)), "),
        once("Text(\"‹\", style = TextStyle(shadow", "Text(\"‹\", Modifier.mouse(Hit.Step(-1)), style = TextStyle(shadow"),
        once("Text(\"›\", style = TextStyle(shadow", "Text(\"›\", Modifier.mouse(Hit.Step(1)), style = TextStyle(shadow"),
        once("modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (f) Pal.Accent else Pal.Text", "modifier = Modifier.mouse(Hit.Row(1)).clip(RoundedCornerShape(6.dp)).background(if (f) Pal.Accent else Pal.Text")),
)
val sharedSources = tasks.register("sharedSources") {
    notCompatibleWithConfigurationCache("uses the rewrites above")
    val src = file("$tvApp/kotlin")
    val strings = file("$tvApp/res/values/strings.xml")
    val out = layout.buildDirectory.dir("shared")
    val files = fileTree(src) {
        include("app/bingepilot/AppContainer.kt", "app/bingepilot/ui/**")
        listOf("PlayerScreen", "PlayerActivity", "PlayerController", "PlayerModel", "RemoteKeys", "PlaybackEngine", "SubPilot", "PlayerSession", "PlayerTracks", "SubSync", "PilotRunner", "SubWindow").forEach { include("app/bingepilot/player/$it.kt") }
        listOf("Prefs", "WatchlistRepo", "LocalStore", "MachineTranslator", "DevTools", "OpusMt", "Tagger", "SubLangs", "Languages", "Connections")
            .forEach { include("app/bingepilot/data/$it.kt") }
        exclude("app/bingepilot/ui/Sounds.kt")
    }
    inputs.files(files, strings, "build.gradle.kts")
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile.apply { deleteRecursively() }
        files.forEach { f ->
            var s = f.readText().replace("\r\n", "\n")
            rewrites[f.name]?.forEach { s = it(s) }
            s = s.replace(Regex("import androidx\\.compose\\.ui\\.window\\.Dialog\n"), "import androidx.compose.ui.window.TvDialog as Dialog\n")
                .replace("androidx.compose.ui.window.Dialog(", "androidx.compose.ui.window.TvDialog(")
                .replace(Regex("(androidx\\.compose\\.runtime\\.)?\\bLaunchedEffect\\("), "androidx.compose.ui.platform.TvLaunchedEffect(")
                .replace("@LaunchedEffect", "@TvLaunchedEffect")
                .replace(Regex("\\w+\\.nativeKeyEvent\\.repeatCount"), "androidx.compose.ui.input.key.KeyRepeat.count")
                .replace("ImageRequest.Builder(ctx)", "ImageRequest.Builder(coil3.PlatformContext.INSTANCE)")
                .replace("SingletonImageLoader.get(ctx)", "SingletonImageLoader.get(coil3.PlatformContext.INSTANCE)")
            File(dir, f.relativeTo(src).path).apply { parentFile.mkdirs() }.writeText(s)
        }
        // Android's R, with each string's name to look it up by
        val names = Regex("<string name=\"(\\w+)\"").findAll(strings.readText()).map { it.groupValues[1] }.toList()
        File(dir, "app/bingepilot/R.kt").writeText(buildString {
            appendLine("package app.bingepilot\n\nobject R {\n    object drawable { const val ic_launcher_fg = 0 }\n    object string {")
            names.forEachIndexed { i, n -> appendLine("        const val $n = $i") }
            appendLine("    }\n}\n\nobject RNames { val string = arrayOf(" + names.joinToString { "\"$it\"" } + ") }")
        })
    }
}
kotlin.sourceSets.named("main") { kotlin.srcDir(sharedSources) }
tasks.processResources {
    from("$tvApp/res") { include("values*/strings.xml", "drawable-nodpi/ic_launcher_fg.png"); into("res") }
}

val verName = providers.gradleProperty("versionName").orNull ?: "0.1.0"
/** OpenSubtitles API key (search by IMDb id), as in app/build.gradle.kts; none: off. */
val osKey = providers.gradleProperty("bp.osApiKey").orNull ?: System.getenv("OS_API_KEY") ?: ""
/** Where reports are sent, as in app/build.gradle.kts; none: saved to a file instead. */
val reportUrl = providers.gradleProperty("bp.reportUrl").orNull ?: System.getenv("REPORT_URL") ?: ""

dependencies {
    implementation(project(":plex"))
    implementation(project(":jellyfin"))
    implementation(compose.desktop.currentOs)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
    implementation(libs.serialization.json)
    implementation(libs.zxing.core)
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.9.6")
    implementation("androidx.annotation:annotation:1.9.1")
    // Binds libmpv (player/Mpv.kt)
    implementation("net.java.dev.jna:jna:5.19.1")
    // opus-mt (OpusMt.kt); same version as the TV app's onnxruntime-android
    implementation("com.microsoft.onnxruntime:onnxruntime:${libs.versions.onnxruntime.get()}")
    testImplementation(libs.junit)
    implementation("net.java.dev.jna:jna-platform:5.19.1")
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "app.bingepilot.desktop.MainKt"
        jvmArgs += listOf("-Xmx512m", "-Dbp.version=$verName")
        if (osKey.isNotBlank()) jvmArgs += "-Dbp.osKey=$osKey"
        if (reportUrl.isNotBlank()) jvmArgs += "-Dbp.reportUrl=$reportUrl"
        // Local runs and tests: -PbpArgs="-Dbp.shot=a.png -Dbp.configDir=..."
        providers.gradleProperty("bpArgs").orNull?.let { jvmArgs += it.split(" ").filter(String::isNotBlank) }
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Binge Pilot"
            modules("java.instrument", "jdk.unsupported") // gradlew :desktop:suggestRuntimeModules
            packageVersion = verName.substringBefore('-') // numbers only: a beta says the rest itself
            vendor = "Binge Pilot"
            // libmpv-2.dll goes in mpv/windows-x64 (scripts/get-mpv.ps1; not in git)
            appResourcesRootDir.set(layout.projectDirectory.dir("mpv"))
            windows {
                iconFile.set(project.file("icon.ico")) // scripts/make_desktop_icon.py
                menuGroup = "Binge Pilot"
                shortcut = true
                upgradeUuid = "5b0e3c9a-2f8e-4d7b-9a51-7c1f0b6e2d44"
            }
        }
    }
}

// The user's own server, read only: -PbpReal=true (RealServerTest)
tasks.withType<Test>().configureEach {
    providers.gradleProperty("bpReal").orNull?.let { systemProperty("bp.real", it); outputs.upToDateWhen { false } }
        // Else no outside address from a test: the app reads its list of models at once where it has none (GitHub limits how often)
        ?: run { systemProperty("https.proxyHost", "127.0.0.1"); systemProperty("https.proxyPort", "9") }
}
