pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "aalap"
include(":app")
include(":spotify")
include(":innertube")
include(":shared")
// iPhone only: lives with the iPhone app. Nothing Android uses depends on it.
include(":ios-core")
project(":ios-core").projectDir = file("iosApp/core")
