import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// install.ps1 passes a time-based code so every build installs over the last one
val stamp = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1
// CI passes the tag's version; locally the one below
val verName = providers.gradleProperty("versionName").orNull ?: "0.2.0"
// The release key (bp.* in ~/.gradle/gradle.properties or -P); without it, the debug key
val keyFile = providers.gradleProperty("bp.keystore").orNull?.let { file(it) }?.takeIf { it.exists() }

android {
    namespace = "app.bingepilot"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bingepilot"
        minSdk = 30
        targetSdk = 36
        versionCode = stamp
        versionName = verName
        // OpenSubtitles API key (search by IMDb id): bp.osApiKey in ~/.gradle/gradle.properties, or OS_API_KEY in CI; none: off
        val osKey = providers.gradleProperty("bp.osApiKey").orNull ?: System.getenv("OS_API_KEY") ?: ""
        buildConfigField("String", "OS_API_KEY", "\"$osKey\"")
        // Crash/diagnostics reports go here (Apps Script web app): bp.reportUrl in ~/.gradle/gradle.properties, or REPORT_URL in CI; none: off
        val reportUrl = providers.gradleProperty("bp.reportUrl").orNull ?: System.getenv("REPORT_URL") ?: ""
        buildConfigField("String", "REPORT_URL", "\"$reportUrl\"")
        // The Shield (Android 11) runs 32-bit apps only (abilist: armeabi-v7a): arm64 libs (FFmpeg) were dead weight
        ndk { abiFilters += listOf("armeabi-v7a") }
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
    // Debug and release share the key, so either installs over the other (and over updates)
    val signing = signingConfigs.findByName("bp") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signing
        }
        release {
            // Closest to real memory use
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signing
        }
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
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":plex"))
    implementation(project(":jellyfin"))
    // On-device English -> Hebrew subtitle translation (the model downloads once, ~39 MB)
    implementation(libs.onnxruntime.android) // opus-mt translation (data/OpusMt)
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.tv.material)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.zxing.core) // login QR code
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls) // server-converted streams (start.m3u8)
    implementation(libs.nextlib.media3ext) // FFmpeg audio decoders for Media3 (DTS, TrueHD)
    implementation(libs.media3.ui) // SubtitleView and AspectRatioFrameLayout only
    debugImplementation(libs.compose.tooling)
    // Debug only: reports leaked Activities/Views to logcat (tag LeakCanary); never in release
    debugImplementation(libs.leakcanary)
}
