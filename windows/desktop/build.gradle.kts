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
            // jpackage under the hood — must run on a Windows machine/runner
            // to produce .exe / .msi (see build-windows.yml).
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "TipsTopNetwork"
            packageVersion = "2.0.0"
            description = "TipsTopNetwork — Windows desktop client (all 7 engines)"
            vendor = "TipsTopNetwork"
            modules("java.net.http", "jdk.crypto.ec")
            windows {
                // Start-menu group + entry.
                menuGroup = "TipsTopNetwork"
                menu = true
                // Desktop shortcut: creates a shortcut on the user's desktop
                // during install (jpackage --win-shortcut).
                shortcut = true
                // Per-user install (no admin prompt), stable identity so new
                // versions upgrade in place instead of side-by-side installs.
                perUserInstall = true
                dirChooser = true
                upgradeUuid = "b8f4c1a2-7d3e-4f5a-9c6b-2e8d1a0f3b57"
                // iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}
