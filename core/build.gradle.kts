// Pure Kotlin/JVM module: no Android dependencies, so it is unit-testable anywhere and is consumed
// by the Android modules as a normal project dependency.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "2g" // ScaleTest builds a 50,000-track library
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true }
}
