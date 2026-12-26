// Repo-root Gradle project. Canonical build entry point is app/ (cd app && ./gradlew).
// This root project is kept for IDE discovery only; plugin versions must match app/build.gradle.kts.
plugins {
    id("com.android.application") version "9.2.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
    id("app.cash.paparazzi") version "2.0.0-alpha05" apply false
}
