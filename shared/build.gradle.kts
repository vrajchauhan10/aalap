plugins {
    alias(libs.plugins.kotlin.serialization)
    kotlin("multiplatform")
}

// Plain-Kotlin app logic shared by Android (jvm) and iOS: models, song matching,
// recommendation scoring, audio analysis maths, queue navigation. Packages are the same
// as when they lived in :app, so Android code uses them unchanged.
kotlin {
    jvmToolchain(17)
    jvm()
    iosArm64()
    iosSimulatorArm64()
    // Same Kotlin/Native runtime as iPhone (regex, strings, Foundation): runs the shared
    // tests on this Mac without a simulator (`:shared:macosArm64Test`).
    macosArm64()

    // The system sqlite3 (every Apple platform has it) for the on-device recommendation database.
    listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach {
        it.compilations["main"].cinterops.create("sqlite3") {
            defFile(project.file("src/nativeInterop/cinterop/sqlite3.def"))
        }
    }

    listOf(iosArm64(), iosSimulatorArm64()).forEach {
        it.binaries.framework {
            baseName = "AalapShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":spotify"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation(libs.ktor.client.core)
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
    }
}
