// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    id("com.android.application") version "8.9.1" apply false
    id("com.android.library") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.2.0" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.0" apply false
    id("org.jetbrains.kotlin.multiplatform") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.0" apply false
    id("com.google.devtools.ksp") version "2.2.0-2.0.2" apply false
    id("com.google.dagger.hilt.android") version "2.57.1" apply false
}

// Ktor 3.4's iOS libraries are built with a newer Kotlin than this project's 2.2.0, so the
// iOS and shared-metadata builds of the multiplatform modules use the last Ktor built with
// 2.2. Android (jvm) keeps the same Ktor as the rest of the app. Remove once Kotlin is upgraded.
val ktorForKotlin22 = "3.3.3"
subprojects {
    if (name == "spotify" || name == "shared" || name == "ios-core") {
        configurations.configureEach {
            if (!name.startsWith("jvm")) {
                resolutionStrategy.eachDependency {
                    if (requested.group == "io.ktor") useVersion(ktorForKotlin22)
                }
            }
        }
    }
}
