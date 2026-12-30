plugins {
    alias(libs.plugins.kotlin.serialization)
    kotlin("multiplatform")
}

// Everything only the iPhone app needs in Kotlin: the facade Swift talks to (AalapCore…), its
// audio sources, its storage (sqlite3, UserDefaults) and its equalizer maths. It uses the same
// engine as Android (:shared), but :app never depends on this module, so nothing here can
// change, slow down or break the Android app.
kotlin {
    jvmToolchain(17)
    iosArm64()
    iosSimulatorArm64()
    // Same Kotlin/Native runtime as iPhone: runs the tests on this Mac without a simulator.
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
            // Swift sees the engine's own types (RecoPrefs, SongsModel…) under their plain names.
            export(project(":shared"))
        }
    }

    sourceSets {
        appleMain.dependencies {
            api(project(":shared"))
            implementation(project(":spotify"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.darwin)
        }
        appleTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
