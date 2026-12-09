import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// install.ps1 passes a time-based code so every build installs over the last one
val stamp = providers.gradleProperty("versionCode").orNull?.toIntOrNull() ?: 1

android {
    namespace = "app.bingepilot"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.bingepilot"
        minSdk = 30
        targetSdk = 36
        versionCode = stamp
        versionName = "0.1.0"
        // The Shield (Android 11) runs 32-bit apps only (abilist: armeabi-v7a): arm64 libs (VLC, FFmpeg) were dead weight
        ndk { abiFilters += listOf("armeabi-v7a") }
        resourceConfigurations += listOf("en", "iw")
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // Closest to real memory use; signed with the debug key for sideloading
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    implementation(libs.libvlc)
    implementation(libs.zxing.core) // login QR code
    implementation(libs.media3.exoplayer)
    // MediaExtractorCompat for subtitle sync: reads Matroska while it downloads (Android's waits for the end)
    implementation(libs.media3.inspector)
    implementation(libs.media3.hls) // server-converted streams (start.m3u8)
    implementation(libs.nextlib.media3ext) // FFmpeg audio decoders for Media3 (DTS, TrueHD)
    implementation(libs.media3.ui) // SubtitleView and AspectRatioFrameLayout only
    debugImplementation(libs.compose.tooling)
    // Debug only: reports leaked Activities/Views to logcat (tag LeakCanary); never in release
    debugImplementation(libs.leakcanary)
}
