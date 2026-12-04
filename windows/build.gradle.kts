// Root build file — plugin versions only; the app lives in :desktop.
// This is a STANDALONE build: it is not included from the Android project's
// root settings.gradle.kts, so the Android build is completely unaffected.
plugins {
    kotlin("jvm") version "2.0.21" apply false
    kotlin("plugin.compose") version "2.0.21" apply false
    kotlin("plugin.serialization") version "2.0.21" apply false
    id("org.jetbrains.compose") version "1.7.3" apply false
}
