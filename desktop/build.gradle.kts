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

val verName = providers.gradleProperty("versionName").orNull ?: "0.1.0"

dependencies {
    implementation(project(":plex"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:${libs.versions.coroutines.get()}")
    implementation(libs.serialization.json)
    // Binds libmpv (player/Mpv.kt)
    implementation("net.java.dev.jna:jna:5.19.1")
    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "app.bingepilot.desktop.MainKt"
        jvmArgs += listOf("-Xmx512m")
        // Local runs and tests: -PbpArgs="-Dbp.shot=a.png -Dbp.configDir=..."
        providers.gradleProperty("bpArgs").orNull?.let { jvmArgs += it.split(" ").filter(String::isNotBlank) }
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Binge Pilot"
            packageVersion = verName
            vendor = "Binge Pilot"
            // libmpv-2.dll goes in mpv/windows-x64 (scripts/get-mpv.ps1; not in git)
            appResourcesRootDir.set(layout.projectDirectory.dir("mpv"))
            windows {
                menuGroup = "Binge Pilot"
                shortcut = true
                upgradeUuid = "5b0e3c9a-2f8e-4d7b-9a51-7c1f0b6e2d44"
            }
        }
    }
}
