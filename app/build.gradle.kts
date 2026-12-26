plugins {
    alias(libs.plugins.android.application) // AGP 9 compiles Kotlin itself (built-in Kotlin)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    // Screenshot tests (Robolectric draws the screens on the JVM, e.g. in the Titan 2 Elite's size).
    testOptions { unitTests { isIncludeAndroidResources = true } }
    // Lint reports every finding (CI summarises them) instead of stopping the build.
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    namespace = "app.mymusic"
    compileSdk = 37 // required by current AndroidX (AAR metadata); targetSdk stays 36

    defaultConfig {
        applicationId = "app.mymusic"
        minSdk = 26
        targetSdk = 36
        // CI builds count up (GitHub run number), so the app can tell whether a newer build exists.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = build ?: 2
        versionName = if (build != null) "1.$build" else "1.0.0"
    }

    // A fixed debug key: CI otherwise generates a new one per run, and Android refuses to update an
    // app whose signature changed (forcing an uninstall that deletes settings and listening history).
    // Debug-only key in a private repository; a real release key must never be committed.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

// Failing tests print their message and stack in the CI log.
tasks.withType<Test>().configureEach {
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        events("failed")
        showStandardStreams = false
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(platform(libs.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.exoplayer.hls) // HLS radio streams (.m3u8), e.g. public broadcasters
    implementation(libs.litertlm.android)     // on-device language model for the DJ
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
}

ksp {
    // Schema history for safe migrations (committed with the code).
    arg("room.schemaLocation", "$projectDir/schemas")
}
