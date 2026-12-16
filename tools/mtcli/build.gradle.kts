import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// mtcli: the app's own translation engine (OpusMt, MachineTranslator) on the command line, for the mt-lab bench.
// The engine files are the TV app's, compiled here as they are: what this prints is what the TV shows.
// Build: gradlew -PplexOnly -Pmtcli :tools:mtcli:jar  (a single runnable jar)
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

val data = "../../app/src/main/kotlin/app/bingepilot/data"
val engine = tasks.register<Copy>("engineSources") {
    from(data) { include("OpusMt.kt", "OpusModels.kt", "MachineTranslator.kt", "Languages.kt") }
    into(layout.buildDirectory.dir("engine/app/bingepilot/data"))
}
kotlin.sourceSets.named("main") { kotlin.srcDir(engine) }

dependencies {
    implementation(project(":core"))
    implementation(libs.okhttp)
    // Same version as the TV app's onnxruntime-android
    implementation("com.microsoft.onnxruntime:onnxruntime:${libs.versions.onnxruntime.get()}")
}

tasks.jar {
    manifest { attributes("Main-Class" to "app.bingepilot.mtcli.MainKt") }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    // Only Linux x64 natives: the bench runs there
    exclude("ai/onnxruntime/native/win-*/**", "ai/onnxruntime/native/osx-*/**", "ai/onnxruntime/native/linux-aarch64/**")
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
}
