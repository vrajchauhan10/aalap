package com.music.aalap.data.recommendation.engine

import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.delay

/** What a feed teaches: a feel (Feel name), an era or a genre. */
data class TrainerFeed(val query: String, val tag: String, val kind: String)

/** Where the Trainer reads playlists from: Android's `Api`, the iPhone's Spotify client. */
interface PlaylistSource {
    /** Ids of up to [max] playlists found for a category / search [query]. */
    suspend fun categoryPlaylists(query: String, max: Int): List<String>
    /** The first [max] songs of a playlist. */
    suspend fun playlistSongs(id: String, max: Int): List<SongsModel>
}

/**
 * The Trainer's rules, shared by Android and iPhone: which playlists teach which feel / era / genre
 * per language, which languages to learn, and how a playlist's songs become labels and a "sentence"
 * for the music model. Scheduling (weekly, Wi-Fi, resuming) stays with each platform.
 */
object TrainerRules {
    /** English: its own decades and genres (the Indian feeds' Bollywood eras and sufi/ghazal don't fit). */
    private fun englishFeeds(): List<TrainerFeed> = listOf(
        TrainerFeed("romantic english love songs", "ROMANTIC", "mood"),
        TrainerFeed("sad english songs", "SAD", "mood"),
        TrainerFeed("english party hits", "PARTY", "mood"),
        TrainerFeed("workout gym hits", "ENERGETIC", "mood"),
        TrainerFeed("happy feel good pop", "HAPPY", "mood"),
        TrainerFeed("chill lofi english", "CHILL", "mood"),
        TrainerFeed("christian worship gospel", "DEVOTIONAL", "mood"),
        TrainerFeed("50s 60s oldies", "ERA_5060", "era"),
        TrainerFeed("70s 80s hits", "ERA_7080", "era"),
        TrainerFeed("90s hits", "ERA_90", "era"),
        TrainerFeed("2000s hits", "ERA_00", "era"),
        TrainerFeed("2010s hits", "ERA_10", "era"),
        TrainerFeed("new music friday", "ERA_NEW", "era"),
        TrainerFeed("hip hop rap hits", "G_RAP", "genre"),
        TrainerFeed("edm dance electronic", "G_DANCE", "genre"),
        TrainerFeed("pop hits", "G_POP", "genre"),
        TrainerFeed("rock classics", "G_ROCK", "genre"),
        TrainerFeed("metal", "G_METAL", "genre"),
        TrainerFeed("r&b soul", "G_RNB", "genre"),
        TrainerFeed("indie alternative", "G_INDIE", "genre"),
        TrainerFeed("country hits", "G_COUNTRY", "genre"),
        TrainerFeed("acoustic covers chill", "G_ACOUSTIC", "genre"),
    )

    /** The feeds for one language. Pure, unit-tested. */
    fun feeds(lang: String): List<TrainerFeed> {
        val l = lang.lowercase()
        if (l == "english") return englishFeeds()
        val film = if (l == "hindi") "bollywood" else l
        return listOf(
            TrainerFeed("romantic $l songs", "ROMANTIC", "mood"),
            TrainerFeed("sad $l songs", "SAD", "mood"),
            TrainerFeed("party $l songs", "PARTY", "mood"),
            TrainerFeed("$l gym workout", "ENERGETIC", "mood"),
            TrainerFeed("happy $l songs", "HAPPY", "mood"),
            TrainerFeed("$l lofi chill", "CHILL", "mood"),
            TrainerFeed("$l devotional", "DEVOTIONAL", "mood"),
            TrainerFeed("50s 60s old $film classics", "ERA_5060", "era"),
            TrainerFeed("70s 80s $film songs", "ERA_7080", "era"),
            TrainerFeed("90s $film songs", "ERA_90", "era"),
            TrainerFeed("2000s $film songs", "ERA_00", "era"),
            TrainerFeed("2010s $film songs", "ERA_10", "era"),
            TrainerFeed("new $l songs this week", "ERA_NEW", "era"),
            TrainerFeed("$l rap hip hop", "G_RAP", "genre"),
            TrainerFeed("$l sufi qawwali", "G_SUFI", "genre"),
            TrainerFeed("$l ghazal", "G_GHAZAL", "genre"),
            TrainerFeed("$l indie", "G_INDIE", "genre"),
            TrainerFeed("$l folk", "G_FOLK", "genre"),
            TrainerFeed("$l dance edm remix", "G_DANCE", "genre"),
            TrainerFeed("$l pop hits", "G_POP", "genre"),
            TrainerFeed("$l unplugged acoustic", "G_ACOUSTIC", "genre"),
        ) + extraFeeds(l)
    }

    /** What each language is known for: its devotional songs, dance forms and rap. */
    private fun extraFeeds(l: String): List<TrainerFeed> = when (l) {
        "hindi" -> listOf(TrainerFeed("bhajan", "DEVOTIONAL", "mood"), TrainerFeed("aarti", "G_DEVOTIONAL", "genre"), TrainerFeed("desi hip hop", "G_RAP", "genre"))
        "gujarati" -> listOf(TrainerFeed("garba", "PARTY", "mood"), TrainerFeed("garba dandiya", "G_DANCE", "genre"), TrainerFeed("gujarati bhajan", "G_DEVOTIONAL", "genre"))
        "punjabi" -> listOf(TrainerFeed("bhangra", "G_DANCE", "genre"), TrainerFeed("gurbani shabad", "G_DEVOTIONAL", "genre"))
        "marathi" -> listOf(TrainerFeed("lavani", "G_FOLK", "genre"), TrainerFeed("marathi bhaktigeet", "G_DEVOTIONAL", "genre"))
        "tamil" -> listOf(TrainerFeed("tamil kuthu", "PARTY", "mood"), TrainerFeed("tamil bhakti", "G_DEVOTIONAL", "genre"))
        "telugu" -> listOf(TrainerFeed("telugu mass songs", "PARTY", "mood"), TrainerFeed("telugu bhakti", "G_DEVOTIONAL", "genre"))
        "bengali" -> listOf(TrainerFeed("rabindra sangeet", "G_FOLK", "genre"), TrainerFeed("baul", "G_FOLK", "genre"))
        else -> emptyList()
    }

    /**
     * The languages to learn: the ones you picked (and those you started queues in), plus any you
     * play for at least 3% of your listening (at most 5 in all, those first). Pure, unit-tested.
     */
    fun trainLanguages(chosen: Collection<String>, played: Map<String, Double>): List<String> {
        val norm = { l: String -> l.lowercase().trim().let { if (it == "urdu") "hindi" else it } }
        val total = played.values.filter { it > 0 }.sum()
        val extra = if (total <= 0) emptyList() else played.entries
            .filter { it.key.isNotBlank() && it.value / total >= 0.03 }
            .sortedByDescending { it.value }.map { norm(it.key) }
        return (chosen.map(norm).sorted() + extra).distinct().take(5)
    }

    /** Reads [feed]'s playlists and stores what they teach. [unmetered] (Wi-Fi) reads more of them. */
    suspend fun learn(source: PlaylistSource, db: RecoDb, lang: String, feed: TrainerFeed, unmetered: Boolean) {
        val playlists = source.categoryPlaylists(feed.query, if (unmetered) 6 else 4)
        var n = 0
        for (plId in playlists) {
            val songs = source.playlistSongs(plId, 80)
            if (songs.isEmpty()) continue
            val cands = songs.filterNot { EngineGenres.isVersion(it.title) || EngineGenres.isVersion(it.album) }.map(SongBridge::toCandidate)
            // Covers and karaoke versions match the original by title: only the playlist's own artists' songs count.
            val ids = db.resolveAll(cands).zip(cands).filter { (s, c) -> SongMatcher.artistsOverlap(s.artists, c.artists) }.map { it.first.id }
            // The playlist, in order, is also a sentence the music model learns from.
            db.putSeq("pl:$plId", ids)
            // The first playlist is the clearest example; the second still counts, a bit less.
            val w = if (n == 0) 1.0 else 0.8
            db.putTags(ids, feed.tag, feed.kind, w)
            // A Hindi mood playlist mostly holds Hindi songs: a language hint for songs nothing else places.
            // English playlists (chill, workout, acoustic) often hold Indian songs: those aren't tagged English.
            val langIds = if (lang != "english") ids else db.resolveAll(cands).zip(cands)
                .filter { (s, c) -> SongMatcher.artistsOverlap(s.artists, c.artists) && LanguageGuess.of(c.title, c.album).let { g -> g.isBlank() || g == "english" } }
                .map { it.first.id }
            db.putTags(langIds, "LANG_$lang", "lang", 0.6)
            n++
            delay(600)
        }
    }
}
