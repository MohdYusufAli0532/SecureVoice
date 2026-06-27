plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")   // Phase 5: Firebase
}

android {
    namespace = "com.securevoice"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.securevoice"
        minSdk = 27        // API 26+ guarantees AES-GCM & Android Keystore v2
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            // FLAG_SECURE is still applied in code — screenshots blocked in debug too
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Prevent accidental inclusion of sensitive test data in APK
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // ── Core Android ─────────────────────────────────────────────────────
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // ── UI (Material Design 3 + Activity extensions) ────────────────────
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.1")

    // ── Coroutines (UDP streaming, async key derivation) ────────────────
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ── Jetpack Navigation (bottom nav + fragments) ─────────────────────
    implementation("androidx.navigation:navigation-fragment-ktx:2.8.5")
    implementation("androidx.navigation:navigation-ui-ktx:2.8.5")

    // ── Firebase (signaling only — no secrets transmitted) ───────────────
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-database-ktx")

    // ── Crypto: no external libraries needed ─────────────────────────────
    // javax.crypto and java.security ship with the JDK/Android SDK.
    // Android Keystore APIs are part of the android.security package.

    // ── Unit testing (JVM — no device needed) ────────────────────────────
    testImplementation("junit:junit:4.13.2")

    // ── Instrumented testing (for Keystore tests on device/emulator) ─────
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
