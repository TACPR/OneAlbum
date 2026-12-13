import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
    kotlin("kapt")
    id("com.google.dagger.hilt.android")
}

val demoPackage = "dev.photolibrary.graphdemo"
val localConfig = Properties().apply {
    val config = rootProject.file("graph-demo.properties")
    if (config.isFile) config.inputStream().use { load(it) }
}
val msalClientId = localConfig.getProperty("msal.clientId", "").trim()
val msalSignatureHash = localConfig.getProperty("msal.signatureHash", "").trim()
val localApplicationId = localConfig.getProperty("msal.applicationId", "").trim()
require(localApplicationId.isEmpty() || localApplicationId.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+"))) {
    "msal.applicationId must be a valid Android application ID."
}
require(msalClientId.isEmpty() == msalSignatureHash.isEmpty()) {
    "Set both msal.clientId and msal.signatureHash in graph-demo.properties."
}
require(msalClientId.isEmpty() || msalClientId.matches(
    Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
)) { "msal.clientId must be an Entra application UUID." }
require(msalSignatureHash.isEmpty() || msalSignatureHash.matches(Regex("[A-Za-z0-9+/]{27}="))) {
    "msal.signatureHash must be the raw Base64 SHA-1 of the signing certificate."
}

android {
    namespace = demoPackage
    compileSdk = 36

    defaultConfig {
        applicationId = localApplicationId.ifEmpty { demoPackage }
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        manifestPlaceholders["msalRedirectPath"] = "/" + msalSignatureHash.ifEmpty { "unconfigured" }
        buildConfigField("String", "MSAL_CLIENT_ID", "\"$msalClientId\"")
        buildConfigField("String", "MSAL_SIGNATURE_HASH", "\"$msalSignatureHash\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }
kapt {
    correctErrorTypes = true
    arguments { arg("room.schemaLocation", file("schemas").absolutePath) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.room:room-runtime:2.7.0")
    kapt("androidx.room:room-compiler:2.7.0")
    implementation("androidx.work:work-runtime:2.11.2")
    implementation("com.google.dagger:hilt-android:2.57.2")
    kapt("com.google.dagger:hilt-compiler:2.57.2")
    implementation("com.microsoft.identity.client:msal:8.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
