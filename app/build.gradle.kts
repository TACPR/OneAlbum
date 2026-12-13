import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
    id("org.jetbrains.kotlin.plugin.compose")
}

val debugSignatureHash = providers.environmentVariable("ONEALBUM_DEBUG_SIGNING_HASH").orNull
    ?.trim()?.takeIf(String::isNotEmpty) ?: "zBMgW1WtsDhwGTvfkvFPSohYofU="
val signingHashPattern = Regex("[A-Za-z0-9+/]{27}=")
require(debugSignatureHash.matches(signingHashPattern)) {
    "Set ONEALBUM_DEBUG_SIGNING_HASH to the Base64 SHA-1 of the debug certificate."
}
val releaseConfigFile = rootProject.file("release-signing.properties")
val releaseConfig = Properties().apply {
    if (releaseConfigFile.isFile) releaseConfigFile.inputStream().use(::load)
}
fun signingValue(key: String, environment: String): String? =
    providers.environmentVariable(environment).orNull ?: releaseConfig.getProperty(key)

val releaseStoreFile = signingValue("storeFile", "ONEALBUM_SIGNING_STORE")
val releaseSignatureHash = signingValue("signatureHash", "ONEALBUM_SIGNING_HASH").orEmpty().trim()
if (releaseStoreFile != null) {
    require(releaseSignatureHash.matches(signingHashPattern)) {
        "Set signatureHash to the Base64 SHA-1 of the release certificate."
    }
}

android {
    namespace = "com.onealbum.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.onealbum.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 9
        versionName = "0.5.0-rc.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        if (releaseStoreFile != null) create("distribution") {
            storeFile = rootProject.file(releaseStoreFile)
            storePassword = signingValue("storePassword", "ONEALBUM_SIGNING_PASS")
            keyAlias = signingValue("keyAlias", "ONEALBUM_SIGNING_ALIAS")
            keyPassword = signingValue("keyPassword", "ONEALBUM_SIGNING_KEY_PASS") ?: storePassword
        }
    }

    buildTypes {
        debug {
            manifestPlaceholders["msalRedirectPath"] = "/$debugSignatureHash"
            buildConfigField("String", "MSAL_SIGNATURE_HASH", "\"$debugSignatureHash\"")
        }
        release {
            manifestPlaceholders["msalRedirectPath"] = "/" + releaseSignatureHash.ifEmpty { "unconfigured" }
            buildConfigField("String", "MSAL_SIGNATURE_HASH", "\"$releaseSignatureHash\"")
            signingConfig = signingConfigs.findByName("distribution")
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging.resources.excludes += setOf(
        "META-INF/DEPENDENCIES",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*"
    )
}

kapt {
    arguments { arg("room.schemaLocation", project.layout.projectDirectory.dir("schemas").asFile.path) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.runtime:runtime-livedata")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("me.saket.telephoto:zoomable-image-coil:0.19.0")
    implementation("androidx.media3:media3-exoplayer:1.10.1")
    implementation("androidx.media3:media3-ui:1.10.1")
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    implementation("androidx.room:room-runtime:2.7.0")
    kapt("androidx.room:room-compiler:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.microsoft.identity.client:msal:8.4.1")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.06.01"))
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
