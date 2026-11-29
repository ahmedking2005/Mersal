import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    keystoreProps.load(FileInputStream(keystorePropsFile))
}

android {
    namespace = "com.ahmed.mersal"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ahmed.mersal"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.0.2"
    }

    signingConfigs {
        create("release") {
            if (keystorePropsFile.exists()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Deliberately minimal (checklist §أ): framework Android APIs + Kotlin stdlib.
    // The ONLY AndroidX dependency is androidx.core, used solely for FileProvider
    // (safe content:// URIs when pushing files into SHAREit/Xender/Quick Share via
    // the system sharesheet). Version 1.16.0 verified present in the local Gradle
    // cache before adoption. No ads SDKs, no analytics, no network libraries —
    // the transfer engines are hand-written on java.net sockets so the whole
    // protocol surface is auditable and unit-testable.
    implementation("androidx.core:core:1.16.0")
    // ZXing core (v1.0.2): QR generation + decoding (camera frames, gallery
    // images) — pure-Java library, no Android-specific modules, no ads/analytics.
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
