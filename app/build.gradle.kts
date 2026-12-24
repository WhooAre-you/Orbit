plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Signing credentials come from the environment only (CI secrets or a
// local shell), never from files in this repo. One fixed key signs every
// build, including trial APKs, so updates install over previous versions.
val keystorePath = System.getenv("ORBIT_KEYSTORE_PATH")
val hasSigning = !keystorePath.isNullOrBlank()

android {
    namespace = "app.orbit"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.orbit"
        // Recent Android only: personal app, keeps code and size down.
        minSdk = 29
        targetSdk = 35
        versionCode = 36
        versionName = "0.5.17"
    }

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("ORBIT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ORBIT_KEY_ALIAS")
                keyPassword = System.getenv("ORBIT_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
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

// No AndroidX, no Compose: plain Android Views + Kotlin stdlib only,
// to keep the APK as small and light as possible.
dependencies {
}
