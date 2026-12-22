plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.kj.signalduo"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kj.signalduo"
        minSdk = 31          // TelephonyCallback per SIM; S24 Ultra is far above this
        targetSdk = 35
        versionCode = 8
        versionName = "1.7"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // WorkManager asks for room 2.5.0 / sqlite 2.3.0; use the newer cached ones (offline build)
    implementation("androidx.room:room-ktx:2.6.1")
    implementation("androidx.sqlite:sqlite-framework:2.4.0")
    // Supplies ListenableFuture (needed by androidx) from the offline cache instead of downloading listenablefuture-1.0
    implementation("com.google.guava:guava:31.1-android")
    testImplementation("junit:junit:4.13.2")
}
