plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ir.nino.phonecompanion"
    compileSdk = 35

    defaultConfig {
        applicationId = "ir.nino.phonecompanion"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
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

    kotlinOptions {
        jvmTarget = "17"
    }
}

// No dependencies block on purpose: v0.1 uses only the Android framework
// (Activity, AccessibilityService, NotificationListenerService, foreground
// Service) so the skeleton stays small and auditable.
