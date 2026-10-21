// MyMusic Hub: the home sync service for the NAS (Docker). Plain Kotlin/JVM, shares the sync rules with the apps.
plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(17) }

application { mainClass.set("app.mymusic.hub.MainKt") }

dependencies {
    implementation(project(":core"))
    implementation("org.xerial:sqlite-jdbc:3.46.1.3")
    implementation("org.json:json:20240303")
    implementation("net.jthink:jaudiotagger:3.0.1") // reads tags and cover art from the music files
    testImplementation(kotlin("test"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test { useJUnitPlatform() }
