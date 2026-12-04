import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    kotlin("plugin.serialization")
    id("org.jetbrains.compose")
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    // Share-link / config JSON parsing (vless://, vmess://, trojan://, raw JSON)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // Windows registry + WinINet proxy notifications (system proxy on/off)
    implementation("net.java.dev.jna:jna:5.14.0")
    implementation("net.java.dev.jna:jna-platform:5.14.0")
}

compose.desktop {
    application {
        mainClass = "com.tipstopnetwork.desktop.MainKt"

        nativeDistributions {
            // jpackage under the hood — must run on a Windows machine/runner
            // to produce .exe / .msi (see the build-windows workflow).
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "TipsTopNetwork"
            packageVersion = "1.0.0"
            description = "TipsTopNetwork — Windows desktop client"
            vendor = "TipsTopNetwork"
            modules("java.net.http")
            // The CI workflow downloads the engine binaries (xray.exe, …) into
            // ../engines-bundle/engines/ before packaging; everything under
            // ../engines-bundle lands in the app image's resources folder, so
            // at runtime the engines sit in <resources>/engines/ next to the app.
            appResourcesRootDir.set(project.file("../engines-bundle"))
            windows {
                menuGroup = "TipsTopNetwork"
                shortcut = true
                // iconFile.set(project.file("src/main/resources/icon.ico"))
            }
        }
    }
}
