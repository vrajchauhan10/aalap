package com.music.aalap.data.recommendation.engine

/** Era and genre rules the queue picker and the (Android) trainer both use; plain Kotlin so iOS shares them. */
object EngineGenres {
    /** Era labels, oldest to newest (the engine moves at most one step at a time). */
    val ERAS = listOf("ERA_5060", "ERA_7080", "ERA_90", "ERA_00", "ERA_10", "ERA_NEW")

    /** Genres strong enough that what follows must share them (rap after rap, ghazal after ghazal). */
    val STRONG_GENRES = setOf("rap", "ghazal", "sufi", "devotional")

    /** Genres that never come into a queue that didn't start with them. */
    val OWN_WORLD = setOf("ghazal", "sufi", "devotional")

    /** A song's genres, with devotional added when that's its main feel (bhajans, stotrams). */
    fun genresOf(labels: Set<String>, vibe: Vibe): Set<String> =
        if (vibe.known && vibe.dominant == Feel.DEVOTIONAL) labels + "devotional" else labels

    /**
     * A remix, lofi, slowed, mashup, cover… of a song. Skipped when learning: the matcher counts it
     * as the original, so "Brown Rang (LoFi Remix)" on a chill playlist made Brown Rang itself
     * "chill", and romantic songs followed a party song. Pure, unit-tested.
     */
    fun isVersion(title: String): Boolean = VERSION.containsMatchIn(title)

    /**
     * Which kind of version [title] is ("remix", "dance mix", "lofi"…), empty for the original. Two
     * listings are only the same song when these match: "Kesariya - Dance Mix" has the same artist
     * and length as Kesariya, was taken for it, and asking for Kesariya played the Dance Mix (which
     * no source had, so another song played instead).
     */
    fun versionWords(title: String): Set<String> =
        VERSION.findAll(title).map { it.value.lowercase().replace(Regex("[^a-z0-9]"), "").replace("lofi", "lofi") }.toSet()

    private val VERSION = Regex(
        "(?i)\\b(lo-?fi|slowed|reverb|remix|mashup|mash-up|unplugged|sped ?up|8d|karaoke|instrumental|cover|reprise|" +
            "jhankar|bass ?boosted|nightcore|acoustic version|female version|male version|rewind|unwind|chill mix|lofi mix|" +
            "dance mix|club mix|dj mix|extended mix|party mix)\\b",
    )
}
