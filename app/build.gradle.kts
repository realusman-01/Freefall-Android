plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.freefall.android"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.freefall.android"
        minSdk = 26
        targetSdk = 35
        versionCode = 12
        versionName = "0.4.8"
        buildConfigField("String", "GATEWAY_HTTPS_BASE_URL", "\"https://freefall-gateway-production.up.railway.app\"")
        buildConfigField("String", "GATEWAY_WSS_URL", "\"wss://freefall-gateway-production.up.railway.app/v1/session\"")
        buildConfigField("String", "GATEWAY_LIVE_WSS_URL", "\"wss://freefall-gateway-production.up.railway.app/v1/live\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
