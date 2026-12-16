// TipsTopNetwork redesign — minimal Flutter Android app module.
// Skeleton only: NOT built or verified in this environment (no Java /
// Flutter SDK). Versions are placeholders to pin when the real Flutter
// project is generated (`flutter create`) and CI takes over; the current
// production build (Android 2.0.<run>) still comes from the old repo.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // The Flutter Gradle plugin must be applied after the Android and
    // Kotlin plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "ir.tipstopnetwork.app"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = JavaVersion.VERSION_17.toString()
    }

    defaultConfig {
        // TODO(release): confirm the production applicationId before any
        // release build; changing it later breaks in-place upgrades and
        // the fixed signing-key continuity used since build #67.
        applicationId = "ir.tipstopnetwork.app"
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    buildTypes {
        release {
            // TODO(release): wire the existing fixed signing key via CI
            // secrets (never commit a keystore or passwords). Debug
            // signing is only a skeleton placeholder.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

flutter {
    source = "../.."
}

// No engine-core dependencies yet. When cores are wired, add them here
// (Xray/Geph/Tor/Psiphon/Direct-MASQUE artifacts) together with their
// NOTICE entries — see NOTICE.md. Never vendor a binary without its
// licence text.
dependencies {
}
