plugins {
    id("com.android.application")
    kotlin("android")
}
android {
    namespace = "dev.buzzkill"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.buzzkill"
        minSdk = 26          // PendingIntent-based background scans need API 26
        targetSdk = 35
        // CI passes the run number and tag; local builds fall back to 1 / 0.1.0-dev.
        versionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("versionName") as String?) ?: "0.1.0-dev"
    }
    signingConfigs {
        // Release keystore comes from CI secrets. Without them, release builds use the
        // debug key so the APK still installs.
        val ks = System.getenv("KEYSTORE_FILE")
        if (ks != null) create("release") {
            storeFile = file(ks)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.15.0")
}
