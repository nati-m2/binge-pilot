import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Server-neutral model and interfaces. No Android, no server-specific code.
plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// The model cards of today (models/library) inside the app: its list until it reads the folder itself (ModelLibrary)
val bundledModels = tasks.register("bundledModels") {
    val cards = fileTree("../models/library") { include("*.json") }
    val out = layout.buildDirectory.dir("bundledModels")
    inputs.files(cards); outputs.dir(out)
    doLast { out.get().file("opus-models.json").asFile.writeText(cards.files.sortedBy { it.name }.joinToString(",\n", "[", "]") { it.readText().trim() }) }
}
sourceSets.main { resources.srcDir(bundledModels) }

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
}

// Real subtitle files for AssKaraokeTest.realFiles: -PkaraDir=<dir>
tasks.test { (project.findProperty("karaDir") as String?)?.let { systemProperty("kara.dir", it); outputs.upToDateWhen { false } }; testLogging.showStandardStreams = project.hasProperty("karaDir") }
