plugins {
    alias(libs.plugins.kotlin.serialization)
    kotlin("multiplatform")
}

// The brain Android runs on: models, song matching, the recommendation engine, audio analysis
// maths, queue navigation. Nothing iPhone-specific belongs here (that's :ios-core, in
// iosApp/core, which depends on this module and never the other way round). No network either.
// Packages are the same
// as when they lived in :app, so Android code uses them unchanged.
kotlin {
    jvmToolchain(17)
    jvm()
    iosArm64()
    iosSimulatorArm64()
    // Same Kotlin/Native runtime as iPhone (regex, strings, Foundation): runs the shared
    // tests on this Mac without a simulator (`:shared:macosArm64Test`).
    macosArm64()

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
