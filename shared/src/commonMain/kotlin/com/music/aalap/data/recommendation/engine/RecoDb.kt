package com.music.aalap.data.recommendation.engine

import com.music.aalap.data.sql.SqlDb
import com.music.aalap.data.sql.SqlRow
import com.music.aalap.nowMs
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The recommendation database (on the device, SQLite). Schema, also in
 * docs/recommendation/schema.sql:
 *
 *  - songs:        one row per canonical song with every service's id
 *  - source_cache: each source's ranked "next" list per seed, kept 24 hours
 *  - transitions:  how often this user played song B within 30 min after song A
 *  - user_taste:   snapshot of the learned taste (artist weights) and liked songs
 *  - play_history: every play, with whether it was skipped
 *  - song_tags:    what a song is known to be: a feel from a mood playlist it's on
 *                  (src "mood"), or on today's charts (tag TREND, src "chart")
 *  - song_audio:   tempo and energy measured from the sound while the song played
 *  - feedback:     "more / less like this", "don't play this song / artist"
 *
 * All access goes through this class; every method is safe off the main thread.
 */
class RecoDb(private val sql: SqlDb) {

    companion object {
        const val NAME = "aalap_reco.db"
        const val VERSION = 4

        private var opener: ((Any?) -> SqlDb)? = null
        private var userOf: ((Any?) -> String)? = null
        private var instance: RecoDb? = null

        /**
         * Each platform says how to open the database (Android: its SQLite, iPhone: sqlite3) and
         * who the signed-in user is, once at start-up. [context] is whatever the platform passes
         * around (an Android Context; ignored on iPhone).
         */
        fun install(open: (Any?) -> SqlDb, user: (Any?) -> String) { opener = open; userOf = user }

        fun get(context: Any? = null): RecoDb =
            instance ?: run {
                val o = opener ?: error("RecoDb.install() was not called")
                RecoDb(o(context)).also { instance = it }
            }

        /** The Aalap account on this device (the app has one user per install). */
        fun userId(context: Any? = null): String = (userOf?.invoke(context) ?: "").trim().lowercase().ifBlank { "local" }

        /** Test hook: forget the opened database. */
        fun reset() { instance = null }

        val SCHEMA = listOf(
            """CREATE TABLE IF NOT EXISTS songs(
                canonical_id TEXT PRIMARY KEY,
                isrc TEXT, title TEXT NOT NULL, artist TEXT NOT NULL,
                title_key TEXT NOT NULL, artist_key TEXT NOT NULL,
                yt_id TEXT, spotify_id TEXT, saavn_id TEXT, lastfm_mbid TEXT,
                language TEXT, album TEXT, cover TEXT,
                duration_sec INTEGER NOT NULL DEFAULT 0, explicit INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX IF NOT EXISTS songs_isrc ON songs(isrc)",
            "CREATE INDEX IF NOT EXISTS songs_yt ON songs(yt_id)",
            "CREATE INDEX IF NOT EXISTS songs_spotify ON songs(spotify_id)",
            "CREATE INDEX IF NOT EXISTS songs_saavn ON songs(saavn_id)",
            "CREATE INDEX IF NOT EXISTS songs_title_key ON songs(title_key)",
            "CREATE INDEX IF NOT EXISTS songs_artist_key ON songs(artist_key)",
            """CREATE TABLE IF NOT EXISTS source_cache(
                seed_id TEXT NOT NULL, source TEXT NOT NULL,
                ranked_ids TEXT NOT NULL, fetched_at INTEGER NOT NULL,
                PRIMARY KEY(seed_id, source))""",
            """CREATE TABLE IF NOT EXISTS transitions(
                user_id TEXT NOT NULL, from_id TEXT NOT NULL, to_id TEXT NOT NULL,
                count INTEGER NOT NULL DEFAULT 0, last_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(user_id, from_id, to_id))""",
            """CREATE TABLE IF NOT EXISTS user_taste(
                user_id TEXT PRIMARY KEY,
                artist_weights TEXT NOT NULL DEFAULT '{}',
                liked_ids TEXT NOT NULL DEFAULT '[]',
                updated_at INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE IF NOT EXISTS play_history(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id TEXT NOT NULL, song_id TEXT NOT NULL,
                played_at INTEGER NOT NULL, skipped INTEGER NOT NULL DEFAULT 0,
                listened_ms INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX IF NOT EXISTS play_user_time ON play_history(user_id, played_at)",
            """CREATE TABLE IF NOT EXISTS song_tags(
                song_id TEXT NOT NULL, tag TEXT NOT NULL, src TEXT NOT NULL,
                weight REAL NOT NULL DEFAULT 1, at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(song_id, tag, src))""",
            "CREATE INDEX IF NOT EXISTS song_tags_tag ON song_tags(tag, at)",
            """CREATE TABLE IF NOT EXISTS song_audio(
                song_id TEXT PRIMARY KEY, bpm REAL NOT NULL, energy REAL NOT NULL,
                loudness_db REAL NOT NULL DEFAULT 0, beat REAL NOT NULL DEFAULT 0, at INTEGER NOT NULL DEFAULT 0)""",
            // The music model (SongVec): each song's (and context word's) point on the map, the
            // sentences it learns from (playlists), each song's key, and where you listened.
            """CREATE TABLE IF NOT EXISTS song_vec(id TEXT PRIMARY KEY, v BLOB NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS song_seq(id TEXT PRIMARY KEY, ids TEXT NOT NULL, at INTEGER NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS song_key(song_id TEXT PRIMARY KEY, key INTEGER NOT NULL, at INTEGER NOT NULL)""",
            """CREATE TABLE IF NOT EXISTS play_ctx(user_id TEXT NOT NULL, played_at INTEGER NOT NULL, ctx TEXT NOT NULL,
                PRIMARY KEY(user_id, played_at))""",
            """CREATE TABLE IF NOT EXISTS feedback(
                user_id TEXT NOT NULL, kind TEXT NOT NULL, target TEXT NOT NULL, at INTEGER NOT NULL,
                PRIMARY KEY(user_id, kind, target))""",
        )
    }

    // ── backup ──────────────────────────────────────────────────────────────

    /**
     * What a backup keeps of the database: what Aalap learned about you and your songs.
     * The source cache isn't kept (it's only a 24-hour shortcut and refills by itself).
     */
    private val backupTables = listOf("songs", "play_history", "transitions", "user_taste", "song_tags", "song_audio", "feedback")

    /** Every row of [backupTables] as JSON text (play ids left out: they're only local row numbers). */
    fun exportJson(): String {
        val out = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
        for (t in backupTables) {
            out[t] = JsonArray(sql.query("SELECT * FROM $t").map { r ->
                val row = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
                for (i in 0 until r.size) {
                    val col = r.name(i)
                    if (t == "play_history" && col == "id") continue
                    when (val v = r.raw(i)) {
                        is Long -> row[col] = JsonPrimitive(v)
                        is Double -> row[col] = JsonPrimitive(v)
                        is String -> row[col] = JsonPrimitive(v)
                        else -> {}
                    }
                }
                JsonObject(row)
            })
        }
        return JsonObject(out).toString()
    }

    /**
     * Adds a backup's rows to this database in one transaction. Rows already here are
     * replaced by the backup's; plays already here (same song at the same moment) aren't
     * added twice, so restoring the same backup again changes nothing.
     */
    fun importJson(text: String) {
        val json = Json.parseToJsonElement(text) as? JsonObject ?: return
        sql.transaction {
            for (t in backupTables) {
                val rows = json[t] as? JsonArray ?: continue
                for (el in rows) {
                    val row = el as? JsonObject ?: continue
                    val cols = ArrayList<String>(); val vals = ArrayList<Any?>()
                    for ((k, x) in row) {
                        val p = x as? JsonPrimitive ?: continue
                        cols += k
                        vals += if (p.isString) p.content else (p.longOrNull ?: p.doubleOrNull)
                    }
                    if (cols.isEmpty()) continue
                    if (t == "play_history") {
                        val dup = sql.query(
                            "SELECT 1 FROM play_history WHERE user_id = ? AND song_id = ? AND played_at = ? LIMIT 1",
                            (row["user_id"] as? JsonPrimitive)?.content.orEmpty(),
                            (row["song_id"] as? JsonPrimitive)?.content.orEmpty(),
                            (row["played_at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                        ).isNotEmpty()
                        if (!dup) sql.exec("INSERT INTO $t(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})", *vals.toTypedArray())
                    } else {
                        sql.exec("INSERT OR REPLACE INTO $t(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})", *vals.toTypedArray())
                    }
                }
            }
        }
    }

    private fun replace(table: String, vararg kv: Pair<String, Any?>) =
        sql.exec("INSERT OR REPLACE INTO $table(${kv.joinToString(",") { it.first }}) VALUES(${kv.joinToString(",") { "?" }})", *kv.map { it.second }.toTypedArray())

    private fun insert(table: String, vararg kv: Pair<String, Any?>) =
        sql.exec("INSERT INTO $table(${kv.joinToString(",") { it.first }}) VALUES(${kv.joinToString(",") { "?" }})", *kv.map { it.second }.toTypedArray())

    private fun SqlRow.toSong() = Song(
        str("canonical_id"),
        Candidate(
            title = str("title"), artists = str("artist"), durationSec = int("duration_sec"),
            album = str("album"), cover = str("cover"), isrc = str("isrc"), ytId = str("yt_id"),
            spotifyId = str("spotify_id"), saavnId = str("saavn_id"), lastfmMbid = str("lastfm_mbid"),
            language = str("language"), explicit = int("explicit") == 1,
        ),
    )

    private fun query(q: String, vararg args: Any?): List<Song> = sql.query(q, *args).map { it.toSong() }

    private fun marks(n: Int) = List(n) { "?" }.joinToString(",")

    private fun strings(list: List<String>): String = Json.encodeToString(ListSerializer(String.serializer()), list)
    private fun unstrings(text: String): List<String> = Json.decodeFromString(ListSerializer(String.serializer()), text)

    // ── songs ───────────────────────────────────────────────────────────────

    fun song(id: String): Song? = query("SELECT * FROM songs WHERE canonical_id = ?", id).firstOrNull()

    fun songs(ids: Collection<String>): Map<String, Song> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, Song>()
        ids.chunked(400).forEach { chunk ->
            query("SELECT * FROM songs WHERE canonical_id IN (${marks(chunk.size)})", *chunk.toTypedArray()).forEach { out[it.id] = it }
        }
        return out
    }

    fun songBySpotifyId(spotifyId: String): Song? =
        if (spotifyId.isBlank()) null else query("SELECT * FROM songs WHERE spotify_id = ? LIMIT 1", spotifyId).firstOrNull()

    /**
     * RESOLVE: the canonical song for [c]. Looks up by ISRC, then each service id, then
     * a fuzzy title + artist match; merges any new ids into the row it finds, or adds a
     * new row (id "isrc:…" when there is an ISRC, else "key:title|artist").
     */
    fun resolve(c: Candidate): Song = sql.transaction {
        val found = findExisting(c)
        if (found != null) {
            val merged = merge(found.info, c)
            if (merged != found.info) write(found.id, merged)
            Song(found.id, merged)
        } else {
            val id = if (c.isrc.isNotBlank()) "isrc:${c.isrc.uppercase()}" else SongMatcher.canonicalKey(c)
            val existing = song(id)
            // An entry under this key that is another version (saved before versions had keys of
            // their own) is put right: the key without a version is the original's.
            val info = if (existing != null && sameVersion(existing.info, c)) merge(existing.info, c) else c
            write(id, info)
            Song(id, info)
        }
    }

    /** Adds ids/details a source learned about song [id] (e.g. its YouTube video). */
    fun enrich(id: String, c: Candidate): Song? = sql.transaction {
        val row = song(id)
        if (row == null) null else {
            val merged = merge(row.info, c)
            if (merged != row.info) write(id, merged)
            Song(id, merged)
        }
    }

    /** Resolves many at once in one transaction. */
    fun resolveAll(list: List<Candidate>): List<Song> = sql.transaction { list.map { resolve(it) } }

    private fun sameVersion(a: Candidate, b: Candidate) =
        EngineGenres.versionWords(a.title) == EngineGenres.versionWords(b.title)

    private fun findExisting(c: Candidate): Song? {
        // An id match must also be the same version: entries saved before versions were told apart
        // can hold the original's ids under a remix's title (and the remix played instead).
        if (c.isrc.isNotBlank()) query("SELECT * FROM songs WHERE isrc = ? LIMIT 5", c.isrc.uppercase()).firstOrNull { sameVersion(it.info, c) }?.let { return it }
        if (c.spotifyId.isNotBlank()) query("SELECT * FROM songs WHERE spotify_id = ? LIMIT 5", c.spotifyId).firstOrNull { sameVersion(it.info, c) }?.let { return it }
        if (c.ytId.isNotBlank()) query("SELECT * FROM songs WHERE yt_id = ? LIMIT 5", c.ytId).firstOrNull { sameVersion(it.info, c) }?.let { return it }
        if (c.saavnId.isNotBlank()) query("SELECT * FROM songs WHERE saavn_id = ? LIMIT 5", c.saavnId).firstOrNull { sameVersion(it.info, c) }?.let { return it }
        val titleKey = SongMatcher.titleKey(c.title, c.artists)
        if (titleKey.isBlank()) return null
        // Exact title first (any artist spelling), then same main artist with a close title.
        query("SELECT * FROM songs WHERE title_key = ? LIMIT 20", titleKey)
            .firstOrNull { sameUnlessConflicting(it.info, c) }?.let { return it }
        val artistKey = SongMatcher.artistKeys(c.artists).firstOrNull() ?: return null
        return query("SELECT * FROM songs WHERE artist_key = ? LIMIT 200", artistKey)
            .firstOrNull { sameUnlessConflicting(it.info, c) }
    }

    /** Same song, unless both sides carry different ids of the same service (different recordings). */
    private fun sameUnlessConflicting(a: Candidate, b: Candidate): Boolean {
        fun clash(x: String, y: String) = x.isNotBlank() && y.isNotBlank() && !x.equals(y, ignoreCase = true)
        if (clash(a.isrc, b.isrc) || clash(a.spotifyId, b.spotifyId)) return false
        return SongMatcher.sameSong(a, b)
    }

    private fun merge(a: Candidate, b: Candidate) = a.copy(
        title = a.title.ifBlank { b.title },
        artists = a.artists.ifBlank { b.artists },
        durationSec = if (a.durationSec > 0) a.durationSec else b.durationSec,
        album = a.album.ifBlank { b.album },
        // Square album art beats a 16:9 video thumbnail.
        cover = if (a.cover.isBlank() || (a.ytId.isNotBlank() && a.cover.contains("ytimg") && b.cover.isNotBlank() && !b.cover.contains("ytimg"))) b.cover.ifBlank { a.cover } else a.cover,
        isrc = a.isrc.ifBlank { b.isrc.uppercase() },
        ytId = a.ytId.ifBlank { b.ytId },
        spotifyId = a.spotifyId.ifBlank { b.spotifyId },
        saavnId = a.saavnId.ifBlank { b.saavnId },
        lastfmMbid = a.lastfmMbid.ifBlank { b.lastfmMbid },
        language = a.language.ifBlank { b.language },
        explicit = a.explicit || b.explicit,
    )

    private fun write(id: String, c: Candidate) {
        replace(
            "songs",
            "canonical_id" to id,
            "isrc" to c.isrc.uppercase(), "title" to c.title, "artist" to c.artists,
            "title_key" to SongMatcher.titleKey(c.title, c.artists),
            "artist_key" to SongMatcher.artistKeys(c.artists).firstOrNull().orEmpty(),
            "yt_id" to c.ytId, "spotify_id" to c.spotifyId, "saavn_id" to c.saavnId,
            "lastfm_mbid" to c.lastfmMbid, "language" to c.language.lowercase(),
            "album" to c.album, "cover" to c.cover,
            "duration_sec" to c.durationSec, "explicit" to (if (c.explicit) 1 else 0),
            "updated_at" to nowMs(),
        )
    }

    /** Songs whose main artist is [artistKey] (for the artist's usual feel and language). */
    fun songsByArtist(artistKey: String, limit: Int = 120): List<Song> =
        if (artistKey.isBlank()) emptyList() else query("SELECT * FROM songs WHERE artist_key = ? LIMIT $limit", artistKey)

    // ── song_tags ───────────────────────────────────────────────────────────

    /**
     * Songs the trained playlists confirm: labelled with every tag in [all] and at least one of
     * [any] (empty = no such condition). The pool of songs known to fit, for queues.
     */
    fun songsWithTags(all: List<String>, any: List<String>, limit: Int = 80): List<Song> {
        if (all.isEmpty() && any.isEmpty()) return emptyList()
        val conds = ArrayList<String>(); val args = ArrayList<Any?>()
        all.forEach { t -> conds += "song_id IN (SELECT song_id FROM song_tags WHERE tag = ?)"; args += t }
        if (any.isNotEmpty()) { conds += "song_id IN (SELECT song_id FROM song_tags WHERE tag IN (${marks(any.size)}))"; args.addAll(any) }
        val ids = sql.query(
            "SELECT DISTINCT song_id FROM song_tags WHERE ${conds.joinToString(" AND ")} ORDER BY RANDOM() LIMIT $limit",
            *args.toTypedArray(),
        ).map { it.str(0) }
        return songs(ids).values.toList()
    }

    data class Tag(val tag: String, val src: String, val weight: Double, val at: Long)

    /**
     * Forgets learned labels (mood, era, genre, and those guessed from neighbours) not confirmed
     * since [before]: called when a clean retrain has finished, so labels are never missing meanwhile.
     */
    fun clearLearnedTagsBefore(before: Long) {
        sql.exec("DELETE FROM song_tags WHERE src IN ('mood', 'era', 'genre', 'near') AND at < ?", before)
    }

    /** Tags [ids] with [tag] from [src] (re-tagging keeps the higher weight and the new time). */
    fun putTags(ids: Collection<String>, tag: String, src: String, weight: Double, at: Long = nowMs()) {
        if (ids.isEmpty()) return
        sql.transaction {
            ids.forEach { id ->
                if (sql.exec("UPDATE song_tags SET weight = MAX(weight, ?), at = ? WHERE song_id = ? AND tag = ? AND src = ?", weight, at, id, tag, src) == 0)
                    insert("song_tags", "song_id" to id, "tag" to tag, "src" to src, "weight" to weight, "at" to at)
            }
        }
    }

    /**
     * A vote for [tag] on each of [ids]: [first] the first time, then [step] more each time another
     * playlist agrees, up to [cap]. (putTags keeps only the highest, so ten playlists said no more than one.)
     */
    fun voteTags(ids: Collection<String>, tag: String, src: String, first: Double, step: Double, cap: Double, at: Long = nowMs()) {
        if (ids.isEmpty()) return
        sql.transaction {
            ids.distinct().forEach { id ->
                if (sql.exec("UPDATE song_tags SET weight = MIN(?, weight + ?), at = ? WHERE song_id = ? AND tag = ? AND src = ?", cap, step, at, id, tag, src) == 0)
                    insert("song_tags", "song_id" to id, "tag" to tag, "src" to src, "weight" to first, "at" to at)
            }
        }
    }

    /** How much the engine knows: songs, and songs with a mood, era, genre or language label. */
    data class Knowledge(val songs: Int, val mood: Int, val era: Int, val genre: Int, val lang: Int, val measured: Int, val playlists: Int)

    fun knowledge(): Knowledge {
        fun n(q: String) = sql.query(q).firstOrNull()?.int(0) ?: 0
        return Knowledge(
            songs = n("SELECT COUNT(*) FROM songs"),
            mood = tagCount("mood"), era = tagCount("era"), genre = tagCount("genre"), lang = tagCount("lang"),
            measured = n("SELECT COUNT(*) FROM song_audio"), playlists = seqCount(),
        )
    }

    fun tags(ids: Collection<String>): Map<String, List<Tag>> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, MutableList<Tag>>()
        ids.chunked(400).forEach { chunk ->
            sql.query("SELECT song_id, tag, src, weight, at FROM song_tags WHERE song_id IN (${marks(chunk.size)})", *chunk.toTypedArray())
                .forEach { r -> out.getOrPut(r.str(0)) { ArrayList() } += Tag(r.str(1), r.str(2), r.double(3), r.long(4)) }
        }
        return out
    }

    fun idsWithTag(tag: String, sinceMs: Long, limit: Int = 500): List<String> =
        sql.query("SELECT song_id FROM song_tags WHERE tag = ? AND at >= ? ORDER BY at DESC LIMIT $limit", tag, sinceMs).map { it.str(0) }

    fun tagCount(src: String): Int =
        sql.query("SELECT COUNT(DISTINCT song_id) FROM song_tags WHERE src = ?", src).firstOrNull()?.int(0) ?: 0

    // ── song_audio ──────────────────────────────────────────────────────────

    data class Audio(val bpm: Double, val energy: Double)

    fun putAudio(songId: String, bpm: Double, energy: Double, loudnessDb: Double, beat: Double) {
        replace("song_audio", "song_id" to songId, "bpm" to bpm, "energy" to energy, "loudness_db" to loudnessDb, "beat" to beat, "at" to nowMs())
    }

    fun audio(ids: Collection<String>): Map<String, Audio> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, Audio>()
        ids.chunked(400).forEach { chunk ->
            sql.query("SELECT song_id, bpm, energy FROM song_audio WHERE song_id IN (${marks(chunk.size)})", *chunk.toTypedArray())
                .forEach { out[it.str(0)] = Audio(it.double(1), it.double(2)) }
        }
        return out
    }

    /** The newest measurements with their song, for the debug endpoint: (title, artist, bpm, energy, loudness dB). */
    fun recentAudio(limit: Int = 20): List<List<Any>> = sql.query(
        "SELECT s.title, s.artist, a.bpm, a.energy, a.loudness_db FROM song_audio a LEFT JOIN songs s ON s.canonical_id = a.song_id ORDER BY a.at DESC LIMIT $limit",
    ).map { listOf(it.str(0), it.str(1), it.double(2), it.double(3), it.double(4)) }

    fun audioCount(): Int = sql.query("SELECT COUNT(*) FROM song_audio").firstOrNull()?.int(0) ?: 0

    // ── music model ─────────────────────────────────────────────────────────

    /** A song's key (0..23), or -1 when it was listened to but no key was clear. */
    fun putKey(songId: String, key: Int) {
        replace("song_key", "song_id" to songId, "key" to key, "at" to nowMs())
    }

    fun hasKey(songId: String): Boolean = sql.query("SELECT 1 FROM song_key WHERE song_id = ? LIMIT 1", songId).isNotEmpty()

    /** Known keys (0..23) of [ids]. */
    fun keys(ids: Collection<String>): Map<String, Int> {
        if (ids.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>()
        ids.chunked(400).forEach { chunk ->
            sql.query("SELECT song_id, key FROM song_key WHERE key >= 0 AND song_id IN (${marks(chunk.size)})", *chunk.toTypedArray())
                .forEach { out[it.str(0)] = it.int(1) }
        }
        return out
    }

    /** One training sentence (a playlist's songs, in order), replacing the last copy of it. */
    fun putSeq(id: String, ids: List<String>) {
        if (ids.size < 3) return
        replace("song_seq", "id" to id, "ids" to ids.joinToString(","), "at" to nowMs())
    }

    /** The newest [limit] training sentences. */
    fun seqs(limit: Int = 4_000): List<List<String>> =
        sql.query("SELECT ids FROM song_seq ORDER BY at DESC LIMIT $limit").map { r -> r.str(0).split(',').filter { it.isNotBlank() } }

    fun seqCount(): Int = sql.query("SELECT COUNT(*) FROM song_seq").firstOrNull()?.int(0) ?: 0

    /** Where (and when) a play happened: context words such as "ctx:night ctx:bt ctx:weekend". */
    fun putPlayCtx(userId: String, playedAt: Long, ctx: String) {
        replace("play_ctx", "user_id" to userId, "played_at" to playedAt, "ctx" to ctx)
    }

    fun playCtx(userId: String, since: Long): Map<Long, String> =
        sql.query("SELECT played_at, ctx FROM play_ctx WHERE user_id = ? AND played_at >= ?", userId, since)
            .associate { it.long(0) to it.str(1) }

    /** Replaces the whole model with [vectors]. */
    fun putVecs(vectors: Map<String, FloatArray>) {
        // A few hundred rows per step, so the database is free in between. As one step it was held
        // for the whole model (tens of thousands of rows, seconds on a phone), and Home, the next
        // songs and song lookups all waited. Between steps the table mixes old and new words, which
        // nothing sees: the model in memory is only replaced once this is done.
        vectors.entries.chunked(400).forEach { part ->
            sql.transaction { part.forEach { (id, v) -> sql.exec("INSERT OR REPLACE INTO song_vec(id, v) VALUES(?, ?)", id, floatsToBytes(v)) } }
        }
        val gone = sql.query("SELECT id FROM song_vec").map { it.str(0) }.filter { it !in vectors }
        gone.chunked(400).forEach { part -> sql.transaction { part.forEach { sql.exec("DELETE FROM song_vec WHERE id = ?", it) } } }
    }

    fun vecs(): Map<String, FloatArray> {
        val rows = sql.query("SELECT id, v FROM song_vec")
        return HashMap<String, FloatArray>(rows.size * 2).apply { rows.forEach { put(it.str(0), bytesToFloats(it.blob(1))) } }
    }

    // ── feedback ────────────────────────────────────────────────────────────

    /** [kind]: MORE / LESS (target = song id), BLOCK_SONG (song id), BLOCK_ARTIST (artist key). */
    fun putFeedback(userId: String, kind: String, target: String) {
        replace("feedback", "user_id" to userId, "kind" to kind, "target" to target, "at" to nowMs())
    }

    fun removeFeedback(userId: String, kind: String, target: String) {
        sql.exec("DELETE FROM feedback WHERE user_id = ? AND kind = ? AND target = ?", userId, kind, target)
    }

    fun clearFeedback(userId: String) { sql.exec("DELETE FROM feedback WHERE user_id = ?", userId) }

    fun feedback(userId: String): List<Pair<String, String>> =
        sql.query("SELECT kind, target FROM feedback WHERE user_id = ? ORDER BY at DESC", userId).map { it.str(0) to it.str(1) }

    // ── source_cache ────────────────────────────────────────────────────────

    fun cachedList(seedId: String, source: Source, maxAgeMs: Long): List<String>? {
        val r = sql.query("SELECT ranked_ids, fetched_at FROM source_cache WHERE seed_id = ? AND source = ?", seedId, source.name).firstOrNull() ?: return null
        if (nowMs() - r.long(1) > maxAgeMs) return null
        return unstrings(r.str(0))
    }

    fun putList(seedId: String, source: Source, ids: List<String>) {
        replace("source_cache", "seed_id" to seedId, "source" to source.name, "ranked_ids" to strings(ids), "fetched_at" to nowMs())
    }

    fun pruneCache(maxAgeMs: Long) {
        sql.exec("DELETE FROM source_cache WHERE fetched_at < ?", nowMs() - maxAgeMs)
    }

    // ── play_history + transitions ─────────────────────────────────────────

    data class Play(val rowId: Long, val songId: String, val playedAt: Long, val skipped: Boolean, val listenedMs: Long)

    fun plays(userId: String, sinceMs: Long = 0, limit: Int = 5000): List<Play> =
        sql.query(
            "SELECT id, song_id, played_at, skipped, listened_ms FROM play_history WHERE user_id = ? AND played_at >= ? ORDER BY played_at DESC LIMIT $limit",
            userId, sinceMs,
        ).map { Play(it.long(0), it.str(1), it.long(2), it.int(3) == 1, it.long(4)) }

    fun playCount(userId: String): Int =
        sql.query("SELECT COUNT(*) FROM play_history WHERE user_id = ?", userId).firstOrNull()?.int(0) ?: 0

    /**
     * Logs a play of [songId] at [at]. The previous play is closed first: if it lasted
     * under 30 s (or under half a short song) it counts as skipped, and the habit that
     * led to it is taken back. A play within 30 minutes of the previous one adds the
     * transition previous → this.
     */
    fun recordPlay(userId: String, songId: String, at: Long) {
        sql.transaction {
            val recent = plays(userId, limit = 2)
            val prev = recent.getOrNull(0)
            if (prev != null && prev.songId == songId && at - prev.playedAt < 60_000) return@transaction // same song restarted
            if (prev != null) {
                val listened = (at - prev.playedAt).coerceAtLeast(0)
                val durMs = (song(prev.songId)?.info?.durationSec ?: 0) * 1000L
                val skipped = listened < minOf(30_000L, if (durMs > 0) durMs / 2 else 30_000L)
                sql.exec("UPDATE play_history SET skipped = ?, listened_ms = ? WHERE id = ?",
                    if (skipped) 1 else 0, minOf(listened, if (durMs > 0) durMs else listened), prev.rowId)
                val before = recent.getOrNull(1)
                if (skipped && before != null && prev.playedAt - before.playedAt <= 30 * 60_000L) {
                    sql.exec("UPDATE transitions SET count = MAX(count - 1, 0) WHERE user_id = ? AND from_id = ? AND to_id = ?",
                        userId, before.songId, prev.songId)
                }
                if (at - prev.playedAt <= 30 * 60_000L && prev.songId != songId) addTransition(userId, prev.songId, songId, at)
            }
            insert("play_history", "user_id" to userId, "song_id" to songId, "played_at" to at)
        }
    }

    private fun addTransition(userId: String, from: String, to: String, at: Long) {
        // UPDATE-then-INSERT (not an SQLite upsert, which old Androids lack).
        if (sql.exec("UPDATE transitions SET count = count + 1, last_at = ? WHERE user_id = ? AND from_id = ? AND to_id = ?", at, userId, from, to) == 0) {
            insert("transitions", "user_id" to userId, "from_id" to from, "to_id" to to, "count" to 1, "last_at" to at)
        }
    }

    data class Transition(val toId: String, val count: Int, val lastAt: Long)

    fun transitionsFrom(userId: String, fromId: String): List<Transition> =
        sql.query(
            "SELECT to_id, count, last_at FROM transitions WHERE user_id = ? AND from_id = ? AND count > 0 ORDER BY count DESC, last_at DESC LIMIT 30",
            userId, fromId,
        ).map { Transition(it.str(0), it.int(1), it.long(2)) }

    /** Imports plays logged before this database existed (oldest first). */
    fun importHistory(userId: String, plays: List<Pair<Candidate, Long>>) {
        sql.transaction {
            var prev: Pair<String, Long>? = null
            for ((c, at) in plays.sortedBy { it.second }) {
                val id = resolve(c).id
                insert("play_history", "user_id" to userId, "song_id" to id, "played_at" to at)
                prev?.let { (pid, pat) -> if (pid != id && at - pat <= 30 * 60_000L) addTransition(userId, pid, id, at) }
                prev = id to at
            }
        }
    }

    /** Moves everything logged under [from] (e.g. "local", before an email was set) to [to]. */
    fun adoptUser(from: String, to: String) {
        if (from == to) return
        sql.transaction {
            sql.exec("UPDATE play_history SET user_id = ? WHERE user_id = ?", to, from)
            sql.exec("UPDATE OR IGNORE transitions SET user_id = ? WHERE user_id = ?", to, from)
            sql.exec("UPDATE OR IGNORE user_taste SET user_id = ? WHERE user_id = ?", to, from)
        }
    }

    // ── user_taste ──────────────────────────────────────────────────────────

    fun likedIds(userId: String): Set<String> {
        val r = sql.query("SELECT liked_ids FROM user_taste WHERE user_id = ?", userId).firstOrNull() ?: return emptySet()
        return unstrings(r.str(0)).toHashSet()
    }

    fun addLiked(userId: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        val all = likedIds(userId) + ids
        upsertTaste(userId, "liked_ids", strings(all.toList()))
    }

    fun saveArtistWeights(userId: String, json: String) {
        upsertTaste(userId, "artist_weights", json)
    }

    private fun upsertTaste(userId: String, column: String, value: String) {
        sql.transaction {
            if (sql.exec("UPDATE user_taste SET $column = ?, updated_at = ? WHERE user_id = ?", value, nowMs(), userId) == 0)
                insert("user_taste", "user_id" to userId, column to value, "updated_at" to nowMs())
        }
    }
}

/** A vector as bytes (4 per number, big-endian: the format already stored on Android phones). */
fun floatsToBytes(v: FloatArray): ByteArray {
    val out = ByteArray(v.size * 4)
    v.forEachIndexed { i, f -> val b = f.toRawBits(); for (k in 0..3) out[i * 4 + k] = (b ushr (24 - 8 * k)).toByte() }
    return out
}

fun bytesToFloats(b: ByteArray): FloatArray = FloatArray(b.size / 4) { i ->
    var bits = 0
    for (k in 0..3) bits = (bits shl 8) or (b[i * 4 + k].toInt() and 0xFF)
    Float.fromBits(bits)
}
