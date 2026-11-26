import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// Strava API keys live in local.properties (never committed or shared). See README, "Connect Strava".
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun quoted(s: String) = "\"" + s.trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "app.runcompanion"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.runcompanion"
        // Only ever runs on the Galaxy S24 (One UI 8 / Android 16), so no backwards compatibility.
        minSdk = 36
        targetSdk = 36
        versionCode = 2
        versionName = "0.2 (FIT auto-save + library backup)"

        buildConfigField("String", "STRAVA_CLIENT_ID", quoted(localProps.getProperty("strava.clientId", "")))
        buildConfigField("String", "STRAVA_CLIENT_SECRET", quoted(localProps.getProperty("strava.clientSecret", "")))
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Personal install: sign release builds with the debug key so they install like debug builds.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    val room = "2.7.2"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    // Phase 5: background uploads that wait for a connection and retry.
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    testImplementation("junit:junit:4.13.2")
}
