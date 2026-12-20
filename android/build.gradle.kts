// Versions are pinned to a combination that is known to work together:
// AGP 8.11 needs Gradle >= 8.14 (see gradle/wrapper) and supports compileSdk 36.
plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0" apply false
}
