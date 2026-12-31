import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

ksp {
    // One list of all of Aalap's AppFunctions for the system to index.
    arg("appfunctions:aggregateAppFunctions", "true")
}

android {
    namespace = "com.music.aalap"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.music.aalap"
        minSdk = 26
        targetSdk = 34
        // Must exceed every published build (1.6 shipped as versionCode 16).
        // 2.0.0 is the first Aalap release.
        versionCode = 120
        versionName = "9.14.0"
        // Optional Last.fm key for the similar-tracks source (empty = source off).
        // Blend sync (Firebase, free plan): read from app/google-services.json when it's there;
        // without it Blends still work, on each phone on its own.
        val firebase = file("google-services.json").takeIf { it.exists() }?.let { f ->
            @Suppress("UNCHECKED_CAST")
            val json = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
            val project = (json["project_info"] as Map<String, Any?>)["project_id"] as String
            val client = (json["client"] as List<Map<String, Any?>>).first {
                ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == "com.music.aalap"
            }
            val appId = (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"] as String
            val key = ((client["api_key"] as List<Map<String, Any?>>).first())["current_key"] as String
            // The "web" client id (type 3) is there once Google sign-in is switched on in Firebase
            // and google-services.json is downloaded again; until then the button stays hidden.
            val web = (client["oauth_client"] as? List<Map<String, Any?>>).orEmpty()
                .firstOrNull { (it["client_type"] as? Number)?.toInt() == 3 }?.get("client_id") as? String
            listOf(project, appId, key, web.orEmpty())
        }
        buildConfigField("String", "FIREBASE_PROJECT", "\"${firebase?.get(0).orEmpty()}\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"${firebase?.get(1).orEmpty()}\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${firebase?.get(2).orEmpty()}\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"${firebase?.get(3).orEmpty()}\"")
        buildConfigField("String", "LASTFM_API_KEY", "\"${(project.findProperty("lastfmApiKey") as String?).orEmpty()}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // One fixed release key, kept out of git in keystore.properties (storeFile,
    // storePassword, keyAlias, keyPassword). Releases used to be signed with whatever
    // debug key the building machine had, so 1.4 and 1.5 could not upgrade each other.
    val releaseKeys = rootProject.file("keystore.properties").takeIf { it.exists() }
        ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (releaseKeys != null) create("release") {
            storeFile = rootProject.file(releaseKeys.getProperty("storeFile"))
            storePassword = releaseKeys.getProperty("storePassword")
            keyAlias = releaseKeys.getProperty("keyAlias")
            keyPassword = releaseKeys.getProperty("keyPassword")
        }
    }

    buildTypes {
        // Debug builds install beside the real app (their own id and data), so a fresh install
        // can be tried on a phone without touching the installed Aalap.
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // Optimised, with debug logging stripped, but nothing renamed or removed (see
            // proguard-rules.pro): YouTube's decoding, the JSON models and the web logins
            // look code up by name.
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Falls back to this machine's debug key without keystore.properties; such a
            // build only upgrades installs signed by that same machine.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // Spotify metadata + YouTube streaming, ported from Meld (replaces Firebase data layer)
    implementation(project(":spotify"))
    implementation(project(":shared"))
    implementation(project(":innertube"))
    // Real org.json for unit tests (Android's is a stub off the device).
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
    // Test-only (not in the app): Espresso 3.7+ is needed on Android 16, older ones fail to start there.
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.06.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    implementation("androidx.navigation:navigation-compose:2.7.7")

    //hilt
    implementation("com.google.dagger:hilt-android:2.57.1")
    ksp("com.google.dagger:hilt-android-compiler:2.57.1")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    //coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.7.3")

    // Android AppFunctions: Aalap's actions for Gemini and other assistants (Android 16+).
    implementation("androidx.appfunctions:appfunctions:1.0.0-alpha08")
    implementation("androidx.appfunctions:appfunctions-service:1.0.0-alpha08")
    ksp("androidx.appfunctions:appfunctions-compiler:1.0.0-alpha08")

    //glide
    implementation("com.github.bumptech.glide:compose:1.0.0-beta01")

    //splashScreen
    implementation("androidx.core:core-splashscreen:1.0.1")

    //palette
    implementation("androidx.palette:palette-ktx:1.0.0")

    //exoplayer
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    // Installs the compile-ahead profile (src/main/baseline-prof.txt) on any phone, not only via Play.
    implementation("androidx.profileinstaller:profileinstaller:1.3.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
    // HLS: Gaana streams are HLS (m3u8).
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    // Hourly background sync of the Spotify + YouTube Music library.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // PlayerView for the Spotify Canvas looping video on the now-playing screen.
    implementation("androidx.media3:media3-ui:1.5.1")
    // media session + system media notification (lock screen / notification center)
    implementation("androidx.media3:media3-session:1.5.1")
    // Story videos (a song's moving cover with its title over it), made on the phone's video
    // chip rather than frame by frame on the processor: a few seconds, only when you share.
    implementation("androidx.media3:media3-transformer:1.5.1")
    implementation("androidx.media3:media3-effect:1.5.1")
    // Real frosted glass for the tab bar and mini player (blurs the page scrolling under them,
    // Android 12+; a plain see-through fill below that). 0.7.x is the line built for Compose 1.6.
    implementation("dev.chrisbanes.haze:haze:0.7.3")
    // The old-style media session API Google Assistant talks to (debug voice test sends through it).
    implementation("androidx.media:media:1.7.0")

    //Storage Access Framework folder enumeration (local music import)
    implementation("androidx.documentfile:documentfile:1.0.1")

    // "Continue with Google": Android's own account sheet (Google blocks sign-in inside web views).
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    //okhttp + timber (used by the ported YouTube streaming flow)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    //core library desugaring (required by :innertube)
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
}
