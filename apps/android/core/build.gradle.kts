// The platform-free part of the Android app: models, the playback checks, download plans and size
// estimates, the Plex client and the offline store. Plain JVM, so its tests run anywhere and check
// every case in ../../../spec against the same expectations as the Swift side.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

tasks.test {
    useJUnitPlatform()
    val spec = rootProject.file("../../spec")
    // The fixtures are inputs: without this, Gradle calls the tests up to date after a spec change and skips them.
    inputs.dir(spec).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("spec")
    systemProperty("siphon.spec", spec.absolutePath)
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
