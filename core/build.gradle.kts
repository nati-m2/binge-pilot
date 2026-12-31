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

dependencies {
    api(libs.coroutines.core)
    implementation(libs.serialization.json)
    testImplementation(libs.junit)
}

// Real subtitle files for AssKaraokeTest.realFiles: -PkaraDir=<dir>
tasks.test { (project.findProperty("karaDir") as String?)?.let { systemProperty("kara.dir", it); outputs.upToDateWhen { false } }; testLogging.showStandardStreams = project.hasProperty("karaDir") }
