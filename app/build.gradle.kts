plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}

android {
    namespace = "mx.cristopher.motodeck"
    compileSdk = 35

    defaultConfig {
        applicationId = "mx.cristopher.motodeck"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.8"
        // Solo procesadores de 64 bits (tu Oppo A60): APK más ligero
        ndk { abiFilters += "arm64-v8a" }
    }

    // Llave fija para que cada versión nueva se instale encima de la anterior
    signingConfigs {
        getByName("debug") {
            storeFile = file("motodeck-debug.keystore")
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

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.5")
    // Mapa: MapLibre + OpenFreeMap (gratis, sin clave, con descarga sin datos)
    implementation("org.maplibre.gl:android-sdk:13.7.1")

    // Radio por internet
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")

    // Pruebas en la computadora (map matching, topes)
    testImplementation("junit:junit:4.13.2")
}
