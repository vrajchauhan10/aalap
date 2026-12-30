// Draws Android's Aaj ka Aalap posters on the Mac (Compose for desktop, the same Skia drawing as
// Android) so the iPhone shows the same artwork. Reads the posters straight from the app's sources.
// Run: scripts/export-posters.sh
plugins {
    kotlin("jvm") version "2.2.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.0"
    id("org.jetbrains.compose") version "1.8.2"
    application
}
dependencies { implementation(compose.desktop.currentOs) }
kotlin { jvmToolchain(17) }
// Only the poster files (and CraftArt.kt for its mandala), copied fresh on every run.
val posterSources by tasks.registering(Sync::class) {
    from("../../app/src/main/java/com/music/aalap/ui/components") { include("PosterDesign*.kt", "CraftArt.kt") }
    into(layout.buildDirectory.dir("poster-src"))
}
sourceSets.main { kotlin.srcDir("src"); kotlin.srcDir(posterSources) }
application { mainClass.set("com.music.aalap.ui.components.ExportKt") }
