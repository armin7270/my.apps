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
    // Pinned to the NDK CI installs (same as build-direct-core.yml).
    ndkVersion = "26.3.11579264"

    // libdirect_jni.so is built from core/direct/android/jni.cpp
    // linking the CI-packaged libDirect.so; see src/main/cpp/CMakeLists.txt.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
        // Per-ABI builds (CI sets TIPFREE_ABI_FILTER) package only
        // that ABI's jniLibs; universal (no env) packages every ABI
        // (arm64-v8a, armeabi-v7a, x86_64). --split-per-abi is never
        // used: it offsets versionCodes and broke installs.
        val abiFilter = providers.environmentVariable("TIPFREE_ABI_FILTER").orNull
        if (abiFilter != null) {
            ndk { abiFilters += abiFilter }
        }
    }


    // Native cores live in src/main/jniLibs/<abi>/ and are packaged by
    // CI — never vendored by hand, never copied from an old APK:
    //   libDirect.so            core/direct Rust cdylib (AGPL-3.0-only)
    //   libdirect_jni.so        core/direct/android/jni.cpp, links Direct
    //   libhev-socks5-tunnel.so hev-socks5-tunnel (MIT, heiher)
    // Full CI steps: src/main/jniLibs/README.md. The directory is empty
    // in source control; without the .so files Direct start fails
    // honestly with START_FAILED and TUN with TUN_FAILED at runtime.
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    packaging {
        jniLibs {
            // Same as the current app: the prebuilt cores expect legacy
            // extraction to the native library directory.
            useLegacyPackaging = true
            // abiFilters alone did not drop manual jniLibs of other
            // ABIs (3.0.24 first build: splits still 96MB, all ABIs),
            // so exclude them explicitly for per-ABI builds.
            val abiFilter = providers.environmentVariable("TIPFREE_ABI_FILTER").orNull
            if (abiFilter != null) {
                for (other in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")) {
                    if (other != abiFilter) excludes += "lib/$other/**"
                }
            }
        }
    }

    // Fixed CI signing: the same keystore/secrets as the production app
    // (KEYSTORE_PATH etc. decoded by the workflow from GitHub secrets).
    // Every CI build must carry this one signature — ephemeral debug
    // keystores change per run and Android then rejects installs/updates
    // as an invalid package. Local builds without the env vars fall back
    // to debug signing only.
    signingConfigs {
        val fixedKeystorePath = providers.environmentVariable("KEYSTORE_PATH").orNull
        if (fixedKeystorePath != null) {
            create("fixed") {
                storeFile = file(fixedKeystorePath)
                storePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("fixed")
                ?: signingConfigs.getByName("debug")
            // R8 on, with proguard-rules.pro keeping every JNI name
            // contract (protectSocket, DirectNative, HevSocks5Tunnel).
            // 3.0.6 shipped without these rules and Direct start died
            // with NoSuchMethodError protectSocket(I)Z on device.
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

// Direct is wired in code (DirectNative + HevSocks5Tunnel bridges);
// its .so files arrive via jniLibs in CI (above), not as Gradle
// dependencies. Other cores (Xray/Geph/Tor/Psiphon) are not wired yet;
// when they are, add them here together with their NOTICE entries —
// see NOTICE.md. Never vendor a binary without its licence text.
dependencies {
    // TIP PoW Psiphon core: pinned AAR fetched + SHA-verified +
    // isolated by CI into libs/ (go.* stripped, its native runtime
    // renamed libgojni.so -> libgopsi.so; libv2ray's Seq patched to
    // GoJniLoader so each process loads its own gomobile runtime).
    // See workflow and NOTICE.md. Empty locally = no dependency,
    // and PowPsiphonService then fails honestly at runtime.
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar"))))
    // QR scan/generate for Xray profile import/share. ZXing core is
    // pure Java, Apache-2.0 (see NOTICE.md) — the minimal credible
    // dependency; no ML Kit / Play services needed.
    implementation("com.google.zxing:core:3.5.3")
}
