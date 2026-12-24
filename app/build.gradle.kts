plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// === VERSI: cukup ubah satu baris ini, versionCode ikut naik otomatis ===
// MAJOR.MINOR.PATCH  ->  MAJOR = perombakan besar, MINOR = fitur baru, PATCH = perbaikan bug
val appVersion = "2.1.0"
val (vMajor, vMinor, vPatch) = appVersion.split(".").map { it.toInt() }
val appVersionCode = vMajor * 10000 + vMinor * 100 + vPatch

android {
    namespace = "com.ghani.audiocast"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.ghani.audiocast"
        minSdk = 29
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersion
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

dependencies {
    // Varian "prefixed" (package livekit.org.webrtc) yang menyertakan AudioBufferCallback
    implementation("io.github.webrtc-sdk:android-prefixed:125.6422.06.1")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("androidx.core:core-ktx:1.13.1")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.0")
}
