plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ghani.audiocast"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.ghani.audiocast"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    // Cek versi terbaru di Maven Central: io.github.webrtc-sdk:android
    implementation("io.github.webrtc-sdk:android:125.6422.06")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    implementation("androidx.core:core-ktx:1.13.1")
}
