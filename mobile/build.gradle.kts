// Plugin versions are declared in settings.gradle.kts
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The phone app: the TV app's own logic (servers, player, subtitles, settings), with screens made for a finger
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val stamp = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
val verName = providers.gradleProperty("versionName").orNull ?: "0.2.0"
// The same key as the TV app (app/build.gradle.kts); without it, the debug key
val keyFile = providers.gradleProperty("bp.keystore").orNull?.let { file(it) }?.takeIf { it.exists() }
// The TV app's sources and texts: nothing in app/ knows about this module
val tvApp = "../app/src/main"

android {
    namespace = "app.bingepilot"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bingepilot"
        minSdk = 30
        targetSdk = 36
        versionCode = stamp
        versionName = verName
        val osKey = providers.gradleProperty("bp.osApiKey").orNull ?: System.getenv("OS_API_KEY") ?: ""
        buildConfigField("String", "OS_API_KEY", "\"$osKey\"")
        val reportUrl = providers.gradleProperty("bp.reportUrl").orNull ?: System.getenv("REPORT_URL") ?: ""
        buildConfigField("String", "REPORT_URL", "\"$reportUrl\"")
        // Phones are 64-bit; -Pabi=x86_64 for an emulator
        ndk { abiFilters += (providers.gradleProperty("abi").orNull ?: "arm64-v8a").split(',') }
        resourceConfigurations += listOf("en", "iw", "es", "fr", "de", "pt", "ru", "ar")
    }

    signingConfigs {
        if (keyFile != null) create("bp") {
            storeFile = keyFile
            storePassword = providers.gradleProperty("bp.keyPass").get()
            keyAlias = providers.gradleProperty("bp.keyAlias").orNull ?: "bingepilot"
            keyPassword = providers.gradleProperty("bp.keyPass").get()
        }
    }
    val signing = signingConfigs.findByName("bp") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signing
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "../app/proguard-rules.pro")
            signingConfig = signing
        }
    }

    // The TV app's resources below, this module's own over them: a text here with the same name wins on the phone
    sourceSets {
        getByName("main").res.setSrcDirs(listOf("$tvApp/res"))
        getByName("debug").res.srcDir("src/main/res")
        getByName("release").res.srcDir("src/main/res")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += listOf("META-INF/*.kotlin_module", "META-INF/versions/**", "DebugProbesKt.bin")
    }

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all { t ->
            t.maxHeapSize = "2g"
            // No outside address from a test: the app reads its list of models at once where it has none (GitHub limits how often)
            t.systemProperty("https.proxyHost", "127.0.0.1"); t.systemProperty("https.proxyPort", "9")
            t.systemProperty("java.io.tmpdir", t.temporaryDir.path) // downloads ask how much room there is: not a small /tmp
            t.systemProperty("robolectric.graphicsMode", "NATIVE")
            t.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            // Where the screens' pictures go, and pictures to show in them (none: plain colors)
            t.systemProperty("bp.shots", layout.buildDirectory.dir("shots").get().asFile.path)
            providers.gradleProperty("bpArt").orNull?.let { t.systemProperty("bp.art", it) }
        }
    }
}

/**
 * The TV app's own files, compiled here as they are, so one fix serves both. Left out: what only a TV has, each
 * replaced by a file of the same name here (the window, the remote, HDMI modes, the home screen's Play Next row).
 */
abstract class SharedSources : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val from: DirectoryProperty
    @get:Input abstract val leaveOut: ListProperty<String>
    @get:Input abstract val rewrites: MapProperty<String, List<String>>
    @get:OutputDirectory abstract val out: DirectoryProperty

    @TaskAction fun copy() {
        val src = from.get().asFile
        val dir = out.get().asFile.apply { deleteRecursively(); mkdirs() }
        val missing = leaveOut.get().filterNot { File(src, it).exists() }
        if (missing.isNotEmpty()) throw GradleException("sharedSources: no longer in app/: $missing")
        src.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val path = f.relativeTo(src).invariantSeparatorsPath
            if (path in leaveOut.get()) return@forEach
            var s = f.readText()
            rewrites.get()[path]?.let { (a, b) ->
                if (s.split(a).size != 2) throw GradleException("sharedSources: not once in $path: $a")
                s = s.replace(a, b)
            }
            File(dir, path).apply { parentFile.mkdirs() }.writeText(s)
        }
    }
}

val shared = tasks.register<SharedSources>("sharedSources") {
    from.set(layout.projectDirectory.dir("$tvApp/kotlin"))
    leaveOut.set(listOf("MainActivity", "data/WatchNext", "player/PlayerActivity", "player/RemoteKeys", "player/DisplayMode")
        .map { "app/bingepilot/$it.kt" })
    // A release has both apps: each updates from its own file
    rewrites.put("app/bingepilot/data/Updater.kt", listOf("\"\"\"binge-pilot-.+-(\\d+)\\.apk\"\"\"", "\"\"\"bingepilot-mobile-.+-(\\d+)\\.apk\"\"\""))
}
androidComponents.onVariants { v ->
    // The Kotlin plugin reads the java directories too; it doesn't see ones added to `kotlin` this way
    v.sources.java?.addGeneratedSourceDirectory(shared, SharedSources::out)
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":plex"))
    implementation(project(":jellyfin"))
    implementation(libs.onnxruntime.android)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3) // sheets, ripple, pull to refresh
    implementation(libs.tv.material) // the shared screens; R8 drops what the phone doesn't show
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.zxing.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.nextlib.media3ext)
    implementation(libs.media3.ui)
    debugImplementation(libs.compose.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test)
    debugImplementation(libs.compose.ui.test.manifest)
}
