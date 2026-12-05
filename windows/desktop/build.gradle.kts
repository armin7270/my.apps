import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

// Engine binaries are fetched by CI into <root>/engines-bundle/engines/
// (xray.exe, geph5-client.exe, foxybox.exe, tor/tor.exe, tor/lyrebird.exe, …).
// They are copied into a generated resources dir so they land inside the app
// jar and are extracted to the per-user data dir on first run (see
// core/CorePaths.kt). Binaries are NEVER committed to the repo.
val enginesBundleDir = rootProject.file("engines-bundle/engines")
val generatedEnginesResources = layout.buildDirectory.dir("generated/engines-resources")

val stageEngines = tasks.register<Copy>("stageEngines") {
    from(enginesBundleDir)
    into(generatedEnginesResources.map { it.dir("engines") })
    onlyIf { enginesBundleDir.exists() }
    // Index of every staged file, so the app can extract complete bundles
    // (e.g. tor.exe + its version-specific DLLs) without hardcoding names.
    doLast {
        val enginesDir = generatedEnginesResources.get().dir("engines").asFile
        val index = enginesDir.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(enginesDir).invariantSeparatorsPath }
            .sorted()
            .joinToString("\n")
        file("${enginesDir}/index.txt").writeText(index)
    }
}

sourceSets {
    main {
        resources.srcDir(generatedEnginesResources)
    }
}

tasks.named("processResources") { dependsOn(stageEngines) }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // BouncyCastle: Ed25519 key generation for Proton VPN, identical to the
    // Android app (which pins the 1.78.1 jdk18on line via bcpkix).
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    // JNA: registry access via Advapi32Util/WinReg (jna-platform). The v2
    // SystemProxy (core/) shells out to reg.exe instead, but these stay
    // declared so any JNA-referencing source compiles.
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
}

compose.desktop {
    application {
        mainClass = "com.tipstopnetwork.desktop.MainKt"

        buildTypes.release.proguard {
            configurationFiles.from(project.file("proguard-rules.pro"))
        }

        nativeDistributions {
            // App image ONLY. The end-user installer is built by Inno Setup
            // (installer/TipsTopNetwork.iss, driven from build-windows.yml)
            // from the distributable that :desktop:createReleaseDistributable
            // produces under build/compose/binaries/main-release/app/.
            // The old jpackage/WiX Exe+Msi installer was retired: its
            // per-user install frequently produced no desktop shortcut and
            // could leave a registered-but-incomplete install behind.
            // The release ProGuard pipeline feeds this distributable exactly
            // as it fed packageReleaseExe (same release app artifact).
            targetFormats(TargetFormat.AppImage)
            packageName = "TipsTopNetwork"
            packageVersion = "2.0.0"
            description = "TipsTopNetwork — Windows desktop client (all 7 engines)"
            vendor = "TipsTopNetwork"
            modules("java.net.http", "jdk.crypto.ec")
            // No windows { } block anymore: shortcuts, Start-menu group,
            // per-user install and uninstall are all defined explicitly in
            // the Inno Setup script, not by jpackage/WiX.
        }
    }
}
