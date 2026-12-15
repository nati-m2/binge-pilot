import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    api(libs.okhttp)
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.coroutines.test)
}

// -PjfUrl=http://host:8096 -PjfUser=... -PjfPass=... runs RealServerTest against a real Jellyfin server (read-mostly)
tasks.test {
    listOf("jfUrl", "jfUser", "jfPass").forEach { k -> providers.gradleProperty(k).orNull?.let { systemProperty(k, it) } }
}
