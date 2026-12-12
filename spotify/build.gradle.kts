plugins {
    alias(libs.plugins.kotlin.serialization)
    kotlin("multiplatform")
}

// Shared between the Android app (JVM target) and the iOS app (iOS targets).
// Platform-only code lives in jvmMain / iosMain behind small expect/actual helpers
// (Platform.kt): the HTTP engine, the clock, HMAC-SHA1 and the time zone.
kotlin {
    jvmToolchain(17)
    jvm()
    iosArm64()
    iosSimulatorArm64()
    // Same Kotlin/Native runtime as iPhone (regex, strings, Foundation): runs the shared
    // tests on this Mac without a simulator (`:spotify:macosArm64Test`).
    macosArm64()

    // The iOS app imports this as the "AalapSpotify" framework (see iosApp/).
    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "AalapSpotify"
            isStatic = true
        }
    }

    sourceSets {
        all { languageSettings.optIn("kotlin.concurrent.atomics.ExperimentalAtomicApi") }
        commonMain.dependencies {
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.client.encoding)
        }
        jvmMain.dependencies {
            implementation(libs.ktor.client.okhttp)
        }
        appleMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmTest.dependencies {
            implementation(libs.junit)
        }
    }
}

