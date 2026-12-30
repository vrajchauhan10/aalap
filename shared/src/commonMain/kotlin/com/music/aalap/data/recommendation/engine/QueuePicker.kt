package com.music.aalap.data.recommendation.engine

import kotlin.math.pow
import kotlin.random.Random
import kotlin.math.sqrt

/**
 * One song of the listening session right now. [weight] says how much it shows where
 * the session is: the song you chose counts most, songs you finished count, songs
 * queued for you count a little, and a song you skipped counts against its feel.
 */
data class SessionSong(
    val id: String,
    val artists: String,
    val vibe: Vibe,
    val language: String,
    val weight: Double,
)

/**
 * Where the listening session is: its feel, energy, languages and styles. Built from
 * the song you chose and what you finished or skipped since, so an energetic start
 * keeps the queue energetic, and skipping sad songs steers away from sad ones.
 * [prior] (what you usually play at this time of day) only matters while the session
 * itself says little.
 */
class Session(val songs: List<SessionSong>, prior: Map<Feel, Double> = emptyMap()) {

    val vibe: Vibe
    val languages: Map<String, Double>
    val styles: Map<String, Double>
    val skippedArtists: Set<String>
    /** How sure the session is of its feel (0..1). */
    val strength: Double

    init {
        val raw = HashMap<Feel, Double>()
        val neg = HashMap<Feel, Double>()
        val lang = HashMap<String, Double>()
        val style = HashMap<String, Double>()
        var known = 0.0
        for (s in songs) {
            val c = s.vibe.confidence
            if (s.weight > 0) {
                Vibe.addInto(raw, s.vibe.weights, s.weight * c)
                if (s.language.isNotBlank()) lang[s.language] = (lang[s.language] ?: 0.0) + s.weight
                if (s.vibe.known) {
                    known += s.weight
                    s.vibe.styles.forEach { style[it] = (style[it] ?: 0.0) + s.weight }
                }
            } else {
                Vibe.addInto(neg, s.vibe.weights, -s.weight * c)
            }
        }
        val mass = raw.values.sum()
        // Skipped feels are taken off, at most down to a third of what's there.
        for ((f, v) in neg) raw[f] = maxOf((raw[f] ?: 0.0) * 0.33, (raw[f] ?: 0.0) - 0.7 * v)
        if (prior.isNotEmpty()) Vibe.addInto(raw, prior, 0.25 / (1.0 + mass))
        vibe = Vibe.of(raw)
        strength = vibe.confidence
        val lt = lang.values.sum()
        languages = if (lt > 0) lang.mapValues { it.value / lt } else emptyMap()
        styles = if (known > 0) style.mapValues { it.value / known } else emptyMap()
        skippedArtists = songs.filter { it.weight < 0 }.flatMap { SongMatcher.artistKeys(it.artists) }.toSet()
    }

    /** 0..1: how well a song with [v] fits the session's feel (0.5 when either is unknown). */
    fun vibeScore(v: Vibe): Double {
        if (!v.known || !vibe.known) return 0.5
        // Feel first (sharpened, so "a bit alike" isn't enough), then tempo.
        val sim = v.similarity(vibe)
        var s = 0.78 * sim.pow(1.6) + 0.22 * Vibe.energyMatch(v.energy, vibe.energy)
        if (v.dominant == vibe.dominant) s += 0.06
        // The session's style (lofi, rap, sufi…) when it's clearly in one.
        val strongStyle = styles.filterValues { it >= 0.5 }.keys
        if (strongStyle.isNotEmpty()) s += if (v.styles.any { it in strongStyle }) 0.12 else -0.06
        val sure = sqrt(minOf(v.confidence, vibe.confidence))
        return (0.5 + (s - 0.5) * sure).coerceIn(0.0, 1.0)
    }

    /** 0..1: does the song's language fit (0.5 when unknown). */
    fun languageScore(language: String): Double {
        if (language.isBlank() || languages.isEmpty()) return 0.5
        return 0.25 + 0.75 * (languages[language] ?: 0.0)
    }

    companion object {
        val EMPTY = Session(emptyList())
    }
}

/** Everything known about one candidate for the next song. */
data class Features(
    val song: Song,
    /** What the world plays after the current song (fused, 0..1). */
    val global: Double,
    /** What the world plays after the whole session (the song you chose and the last few), 0..1. */
    val session: Double,
    val vibe: Vibe,
    val language: String,
    /** Your long-term taste (artists you finish, feels you like, languages, time of day), 0..1. */
    val taste: Double,
    /** How often you played it right after the current song, 0..1. */
    val habit: Double,
    /** On today's charts. */
    val trend: Boolean = false,
    /** You've played it before (finished it at least once). */
    val familiar: Boolean = false,
    val liked: Boolean = false,
    /** From the playlist you started from. */
    val fromList: Boolean = false,
    val sources: Set<Source> = emptySet(),
    /** Its place in YouTube Music's Up next for the song before (1 = first), when it's there. */
    val ytRank: Int? = null,
    /** A song you used to play a lot but haven't for a while. */
    val rediscover: Boolean = false,
    /** Fits the session but is outside your usual artists: a surprise. */
    val surprise: Boolean = false,
    /** Your "more / less like this" feedback, as a multiplier (1 = none). */
    val feedback: Double = 1.0,
    /** Its era (index into EngineGenres.ERAS: 70s-80s .. new), when known. */
    val era: Int? = null,
    /** Its genres (rap, sufi, ghazal, indie…), when known. */
    val genres: Set<String> = emptySet(),
    /** The music model ([SongVec], -1..1): how close it sits to the song you started… */
    val modelRoot: Double = 0.0,
    /** …and to the current song, */
    val modelCur: Double = 0.0,
    /** how well it suits now (time of day, weekend, headphones or car), */
    val modelCtx: Double = 0.0,
    /** and to where this session is heading (towards songs you finished, away from skips). */
    val modelSteer: Double = 0.0,
    /** How its key follows the current song's ([Harmony.flow], 0..1), when both are known. */
    val harmony: Double? = null,
    /** How close its artists are to the artist of the song you started, 0..1 ([ArtistLinks]). */
    val artistClose: Double = 0.0,
    /** Plays of its main artist in the last 12 hours (0 for the artist you started this queue with). */
    val artistToday: Int = 0,
)

/**
 * The song a queue grows from (the one you chose): its feel and energy, era and genres. Every
 * pick stays close to it, so song 30 still fits song 1 (picks used to drift a little each time).
 */
data class Anchor(val vibe: Vibe?, val era: Int? = null, val genres: Set<String> = emptySet(), val language: String = "")

/** How the songs picked so far are made up, so the queue keeps a good mix. */
data class PickState(
    /** Main artists of the session's songs and picks, most recent first. */
    val recentArtists: List<String> = emptyList(),
    val picks: Int = 0,
    val familiar: Int = 0,
    val liked: Int = 0,
    val fromList: Int = 0,
    val rediscover: Int = 0,
    val surprise: Int = 0,
    /** Picks per language. */
    val languages: Map<String, Int> = emptyMap(),
    /** The song before (for a smooth flow of energy and tempo). */
    val lastVibe: Vibe? = null,
) {
    fun after(f: Features): PickState = copy(
        recentArtists = listOfNotNull(SongMatcher.artistKeys(f.song.artists).firstOrNull()) + recentArtists,
        picks = picks + 1,
        familiar = familiar + if (f.familiar) 1 else 0,
        liked = liked + if (f.liked) 1 else 0,
        fromList = fromList + if (f.fromList) 1 else 0,
        rediscover = rediscover + if (f.rediscover) 1 else 0,
        surprise = surprise + if (f.surprise) 1 else 0,
        languages = if (f.language.isBlank()) languages else languages + (f.language to (languages[f.language] ?: 0) + 1),
        // A song whose feel isn't known can't set the pace: the one before keeps it (an unknown
        // pick used to free the next step from any pace rule).
        lastVibe = if (f.vibe.energyKnown || lastVibe == null) f.vibe else lastVibe,
    )
}

/**
 * The mix to aim for. [familiar]: share of songs you know (learned from how often you
 * finish new songs vs ones you know). [maxLiked]: liked songs are welcome but never
 * take over. [fromList]: share from the playlist you started from (0 if none).
 */
data class Targets(
    val familiar: Double = 0.35,
    val maxLiked: Double = 0.35,
    val fromList: Double = 0.0,
    /** Share of old favourites to bring back. */
    val rediscover: Double = 0.1,
    /** Share of surprises (from the discovery dial). */
    val surprise: Double = 0.1,
    /** Your chosen language mix (shares, adding up to 1); empty = follow the session. */
    val languageMix: Map<String, Double> = emptyMap(),
)

/** The score's parts, from what the world plays next to your own behaviour. */
data class Weights(val global: Double, val session: Double, val fit: Double, val taste: Double, val habit: Double, val trend: Double) {
    companion object {
        // "What people play next" counts more (0.28 → 0.34): picks drifted to songs that merely fit
        // the mood. Further (0.38) let a romantic queue lose its feel in the scenario test.
        val ESTABLISHED = Weights(global = 0.34, session = 0.12, fit = 0.25, taste = 0.14, habit = 0.10, trend = 0.05)
        /** A new listener: no taste or habits yet, so the world's choices and the session's feel decide. */
        val NEW = Weights(global = 0.40, session = 0.18, fit = 0.34, taste = 0.0, habit = 0.0, trend = 0.08)
    }
}

/**
 * Scores and picks the next song. The old engine scored mostly by "what plays next"
 * plus artist taste (where likes counted a lot). This one also asks: does it fit the
 * session's feel, energy, language and style; is it right after the whole session, not
 * just the last song; is it trending; and does the queue keep a good mix of known and
 * new songs without being taken over by likes or one artist.
 */
/** Where you asked the queue to go (the player's steer buttons). */
enum class Steer { CALMER, ENERGY, SAME, NEW }

object QueuePicker {
    const val TOP_N = 6

    // How much the music model counts (the rest of the score is ~0.3–0.8).
    const val MODEL_ROOT = 0.16
    const val MODEL_CUR = 0.08
    const val MODEL_CTX = 0.05
    const val MODEL_STEER = 0.10
    const val HARMONY = 0.06
    /** Artists who belong with the one you started: about as much as your own habits. */
    const val ARTIST_CLOSE = 0.08

    fun score(f: Features, session: Session, isNew: Boolean, state: PickState, targets: Targets): Scored {
        val w = if (isNew) Weights.NEW else Weights.ESTABLISHED
        val feel = session.vibeScore(f.vibe)
        val mixTop = targets.languageMix.values.maxOrNull() ?: 0.0
        val lang = if (mixTop > 0 && f.language.isNotBlank()) 0.25 + 0.75 * ((targets.languageMix[f.language] ?: 0.0) / mixTop)
            else session.languageScore(f.language)
        val fit = 0.7 * feel + 0.3 * lang
        var s = w.global * f.global + w.session * f.session + w.fit * fit + w.taste * f.taste +
            w.habit * f.habit + w.trend * (if (f.trend) 1.0 else 0.0)
        val tags = LinkedHashSet<String>()
        // The music model: the same kind of song as the one you started (and the one before), what
        // suits this moment, and where this session is heading. Songs it doesn't know score 0 here.
        val model = MODEL_ROOT * f.modelRoot.coerceAtLeast(0.0) + MODEL_CUR * f.modelCur.coerceAtLeast(0.0) +
            MODEL_CTX * f.modelCtx.coerceAtLeast(0.0) + MODEL_STEER * f.modelSteer
        if (model != 0.0) { s += model; if (f.modelRoot > 0.5) tags += "model-close" }
        if (f.modelSteer < -0.3) tags += "session-away"
        // In a key that flows from the song before (as DJs mix), a little higher; a clash a little lower.
        f.harmony?.let { h -> s += HARMONY * (h - 0.5); if (h >= 0.85) tags += "in-key" }

        if (f.artistClose > 0) { s += ARTIST_CLOSE * f.artistClose; if (f.artistClose >= 0.4) tags += "artist-close" }

        // A song clearly off the session's feel needs a lot to get in.
        if (session.vibe.known && f.vibe.known) when {
            feel < 0.45 -> { s *= 0.45; tags += "off-feel" }
            feel < 0.55 -> { s *= 0.8; tags += "loose-fit" }
        }

        val artist = SongMatcher.artistKeys(f.song.artists).firstOrNull().orEmpty()
        if (artist.isNotEmpty()) {
            if (artist in session.skippedArtists) { s *= 0.25; tags += "skipped-artist" }
            val lately = state.recentArtists.take(6).count { it == artist }
            if (lately >= 2) { s *= 0.35; tags += "artist-tired" } else if (lately == 1) { s *= 0.7; tags += "artist-again" }
            Affinity.tired(f.artistToday).let { if (it < 1.0) { s *= it; tags += "artist-all-day" } }
        }

        if (state.picks > 0 || targets.familiar > 0) {
            val famShare = if (state.picks == 0) 0.0 else state.familiar.toDouble() / state.picks
            // The further the dial is from the middle, the harder it pulls.
            if (f.familiar && famShare < targets.familiar) { s += 0.06 + 0.3 * maxOf(0.0, targets.familiar - 0.35); tags += "known" }
            if (!f.familiar && famShare >= targets.familiar) { s += 0.04 + 0.4 * maxOf(0.0, 0.35 - targets.familiar); tags += "new" }
            if (f.familiar && famShare >= targets.familiar + 0.1 && targets.familiar < 0.3) { s *= 0.7; tags += "known-capped" }
        }
        if (f.liked && state.picks > 0) {
            // Would picking it put liked songs over their share? Then other songs go first.
            val after = (state.liked + 1).toDouble() / (state.picks + 1)
            if (after > targets.maxLiked + 0.05) { s *= 0.45; tags += "likes-capped" }
        }
        if (f.fromList && targets.fromList > 0) {
            val listShare = if (state.picks == 0) 0.0 else state.fromList.toDouble() / state.picks
            when {
                listShare < targets.fromList -> { s += 0.1; tags += "from-list" }
                listShare > targets.fromList + 0.15 -> { s *= 0.7; tags += "list-capped" }
            }
        }
        if (f.trend) tags += "trending"

        // Smooth flow: no sudden jumps in energy or tempo from the song before.
        state.lastVibe?.let { prev ->
            if (prev.energyKnown && f.vibe.energyKnown) {
                val gap = kotlin.math.abs(prev.energy - f.vibe.energy)
                if (gap > 0.18) { s *= 1.0 - minOf(0.45, (gap - 0.18) * 1.6); tags += "energy-jump" }
            }
            val a = prev.bpm; val b = f.vibe.bpm
            if (a != null && b != null && a > 0 && b > 0) {
                // Half or double time flows fine (a 70 bpm song after a 140 bpm one).
                val r = maxOf(a, b) / minOf(a, b)
                val off = minOf(r, kotlin.math.abs(r - 2.0) + 1.0)
                if (off > 1.2) { s *= 0.6; tags += "tempo-jump" } else if (off < 1.06) { s += 0.03; tags += "tempo-match" }
            }
        }

        // A language you aren't listening to right now (under a tenth of the session, when the
        // session's languages are clear) stays a rare guest: it was taking over Hindi sessions
        // through the charts and other apps' "up next", which lean Punjabi.
        if (mixTop == 0.0 && f.language.isNotBlank() && session.languages.isNotEmpty() && !f.liked && f.habit < 0.3) {
            val inSession = session.languages[f.language] ?: 0.0
            if (inSession < 0.1) {
                val have = if (state.picks == 0) 0.0 else (state.languages[f.language] ?: 0).toDouble() / state.picks
                s *= if (have >= 0.1) 0.3 else 0.6
                tags += "other-language"
            }
        }

        // Your language mix: keep each language near its share, and none you turned off.
        if (mixTop > 0 && f.language.isNotBlank()) {
            val want = targets.languageMix[f.language] ?: 0.0
            if (want <= 0.0) { s *= 0.35; tags += "language-off" }
            else {
                val have = if (state.picks == 0) 0.0 else (state.languages[f.language] ?: 0).toDouble() / state.picks
                // The further a language is behind its share, the harder it pulls.
                // Behind its share it pulls harder, over it it steps back sooner: 60/40 came out 44/46.
                if (have < want) { s += 0.1 + 0.7 * (want - have); tags += "language-mix" }
                else if (have > want + 0.05) { s *= 0.7; tags += "language-full" }
            }
        }

        // Old favourites and surprises, each up to its share.
        val share = { n: Int -> if (state.picks == 0) 0.0 else n.toDouble() / state.picks }
        if (f.rediscover) {
            if (share(state.rediscover) < targets.rediscover) { s += 0.1; tags += "rediscover" }
            else { s *= 0.5; tags += "rediscover-capped" }
        }
        if (f.surprise && share(state.surprise) < targets.surprise) { s += 0.12 + 0.6 * maxOf(0.0, targets.surprise - 0.1); tags += "surprise" }

        // "More / less like this".
        if (f.feedback != 1.0) { s *= f.feedback; tags += if (f.feedback > 1.0) "more-like" else "less-like" }

        return Scored(
            song = f.song, global = f.global, taste = f.taste, habit = f.habit, final = s.coerceAtLeast(0.0),
            sources = f.sources, session = f.session, fit = fit, trend = if (f.trend) 1.0 else 0.0,
            vibe = f.vibe, tags = tags,
        )
    }

    /**
     * The next song: never the same artist twice in a row, nothing in [exclude], one of
     * the top [TOP_N] sampled by score² (strong songs are much likelier, but the queue
     * isn't the same every time).
     */
    private const val MIN_FLOW = TOP_N
    private const val LIKED_CAP = 0.35

    /**
     * Whether [next] can follow [prev] without a jump: energy within 0.22 of the song before
     * and 0.30 of the session (0.32 / 0.40 when [strict] is off), tempo within 12% (20%),
     * half or double time counting as the same pulse. Whatever isn't known can't fail.
     */
    fun flowOk(prev: Vibe, next: Vibe, session: Vibe, strict: Boolean): Boolean {
        val stepMax = if (strict) 0.22 else 0.32
        val sessionMax = if (strict) 0.30 else 0.40
        // Strict: a song whose energy nobody knows can't prove it fits a song whose energy we
        // do know. (Unknown songs used to pass freely: a slow romantic song followed a fast one.)
        if (strict && !next.energyKnown && next.bpm == null && (prev.energyKnown || session.energyKnown)) return false
        if (next.energyKnown) {
            if (prev.energyKnown && kotlin.math.abs(prev.energy - next.energy) > stepMax) return false
            if (session.energyKnown && kotlin.math.abs(session.energy - next.energy) > sessionMax) return false
        }
        val a = prev.bpm; val b = next.bpm
        if (a != null && b != null && a > 0 && b > 0) {
            val r = maxOf(a, b) / minOf(a, b)
            val off = minOf(r, kotlin.math.abs(r - 2.0) + 1.0)
            if (off > (if (strict) 1.12 else 1.20)) return false
        }
        return true
    }

    /**
     * Whether a candidate goes where you steered: calmer (lower energy or slower than the song
     * before), more energy (higher or faster), same vibe (close feel and pace), something new
     * (a song you've never finished, not a like). Unknown pace counts as "not calmer/livelier".
     */
    fun steerFits(steer: Steer, prev: Vibe?, f: Features): Boolean {
        val v = f.vibe
        // Tempo 5–20% slower / faster (half and double time count as the same pulse).
        fun ratio(): Double? {
            val a = prev?.bpm ?: return null; val b = v.bpm ?: return null
            if (a <= 0 || b <= 0) return null
            return listOf(b / a, b * 2 / a, b / 2 / a).minByOrNull { kotlin.math.abs(it - 1.0) }
        }
        val r = ratio()
        val de = if (prev?.energyKnown == true && v.energyKnown) v.energy - prev.energy else null
        return when (steer) {
            // Calmer: each next song 0.05–0.20 lower in energy, or 5–20% slower.
            Steer.CALMER -> v.energyKnown && ((de != null && de in -0.20..-0.05) || (r != null && r in 0.80..0.95) ||
                (de == null && r == null && v.energy <= 0.5))
            // More energy: 0.05–0.20 higher, or 5–20% faster.
            Steer.ENERGY -> v.energyKnown && ((de != null && de in 0.05..0.20) || (r != null && r in 1.05..1.20) ||
                (de == null && r == null && v.energy >= 0.6))
            // Same vibe: within ±0.08 energy and ±8% tempo, same feel.
            Steer.SAME -> prev == null || (v.energyKnown && (de == null || kotlin.math.abs(de) <= 0.08) &&
                (r == null || r in 0.92..1.08) && v.similarity(prev) >= 0.7)
            // Something new: never heard, not a like (language, pace and era rules still apply).
            Steer.NEW -> !f.familiar && !f.liked
        }
    }

    /** Upbeat (party, energetic) and soft (romantic, sad, chill, devotional, focus) feels don't follow each other. */
    private val UP = setOf(Feel.ENERGETIC, Feel.PARTY)
    private val SOFT = setOf(Feel.ROMANTIC, Feel.SAD, Feel.CHILL, Feel.DEVOTIONAL, Feel.FOCUS)

    fun sameFamily(a: Vibe, b: Vibe): Boolean {
        val x = a.dominant ?: return true; val y = b.dominant ?: return true
        if (!a.known || !b.known) return true
        return !((x in UP && y in SOFT) || (x in SOFT && y in UP))
    }

    /**
     * Whether a pick stays close to the song the queue grew from: energy within 0.25 (0.35 on the
     * looser step), the same family of feel (strict step), and at most one era away (two on the
     * looser step). Calmer / More energy move the energy on purpose, so it's left free then.
     * Whatever isn't known can't fail here (the pace rule already judges unknown energy).
     */
    fun fitsAnchor(anchor: Anchor, v: Vibe, era: Int?, strict: Boolean, steer: Steer?): Boolean {
        val a = anchor.vibe
        val moving = steer == Steer.CALMER || steer == Steer.ENERGY
        if (a != null && a.energyKnown && v.energyKnown && !moving &&
            kotlin.math.abs(a.energy - v.energy) > (if (strict) 0.25 else 0.35)) return false
        // Calmer / More energy change the energy, not the kind of song: the feel family still holds.
        if (strict && a != null && !sameFamily(a, v)) return false
        // At most one era away on every step (two let a 2004 song into a 70s queue).
        if (anchor.era != null && era != null && kotlin.math.abs(anchor.era - era) > 1) return false
        // After a 90s-or-older song, a song nobody knows the era of could be anything (a 2024 hit
        // slipped into a queue of classics): on the strict step it waits.
        if (strict && anchor.era != null && anchor.era <= 2 && era == null) return false
        return true
    }

    /**
     * A strong genre (rap, ghazal, sufi, devotional) of the song you started from carries on: on the
     * strict step a pick must share it (or not be known yet). Pure, unit-tested.
     */
    /** High-energy genres and soft ones, which don't follow each other. */
    private val LOUD_GENRES = setOf("rap", "dance", "rock", "metal", "edm")
    private val SOFT_GENRES = setOf("acoustic", "lofi", "sufi", "ghazal", "devotional")

    /** Whether [genres] clash with the start song's: loud after soft or soft after loud, nothing shared. Pure, unit-tested. */
    fun clashes(anchorGenres: Set<String>, genres: Set<String>): Boolean {
        if (anchorGenres.isEmpty() || genres.isEmpty() || genres.any { it in anchorGenres }) return false
        val aLoud = anchorGenres.any { it in LOUD_GENRES }; val aSoft = anchorGenres.any { it in SOFT_GENRES }
        val gLoud = genres.any { it in LOUD_GENRES }; val gSoft = genres.any { it in SOFT_GENRES }
        return (aLoud && !aSoft && gSoft && !gLoud) || (aSoft && !aLoud && gLoud && !gSoft)
    }

    /**
     * After a strong-genre song (rap, devotional, ghazal, sufi), a song with no genre known yet needs
     * proof: YouTube Music listeners play it right after this one (its top 10). Untagged 90s dance
     * numbers used to pass after a rap song. Pure, unit-tested.
     */
    fun provesStrongGenre(anchorGenres: Set<String>, f: Features): Boolean {
        if (anchorGenres.none { it in EngineGenres.STRONG_GENRES } || f.genres.isNotEmpty()) return true
        return f.ytRank != null && f.ytRank <= TRUSTED_YT_RANK
    }

    /**
     * After a song that's clearly devotional (its own feel), every pick must sound devotional too:
     * a devotional label alone let a romantic song through (Maiyya Mainu after Achyutam Keshavam),
     * and the looser step let Pehli Dafa in. A pick whose feel isn't known yet needs the label.
     * Pure, unit-tested.
     */
    fun keepsDevotion(anchor: Anchor, f: Features): Boolean {
        if (anchor.vibe?.known != true || anchor.vibe.dominant != Feel.DEVOTIONAL) return true
        if (!f.vibe.known) return "devotional" in f.genres
        return (f.vibe.weights[Feel.DEVOTIONAL] ?: 0.0) >= 0.3
    }

    fun keepsGenre(anchorGenres: Set<String>, genres: Set<String>, strict: Boolean): Boolean {
        // Devotional, ghazal and sufi only follow their own kind: a chant never lands in a dance queue.
        if (genres.any { it in EngineGenres.OWN_WORLD && it !in anchorGenres }) return false
        // Rap after a song known not to be rap: not on the strict step.
        if (strict && "rap" in genres && anchorGenres.isNotEmpty() && "rap" !in anchorGenres) return false
        // Genres that clash never follow each other, on any step (a soft acoustic or lofi song after a
        // Punjabi party track, a lofi song after rock), unless the song shares a genre with the start.
        if (clashes(anchorGenres, genres)) return false
        val strong = anchorGenres.filter { it in EngineGenres.STRONG_GENRES }
        if (!strict || strong.isEmpty() || genres.isEmpty()) return true
        return genres.any { it in strong }
    }

    /**
     * The era and genres of a song we know nothing about, read from the songs suggested after it
     * (a classic is followed by classics, rap by rap): the most common among at least 3 labelled.
     */
    fun stationEra(eras: List<Int>): Int? =
        eras.takeIf { it.size >= 4 }?.groupingBy { it }?.eachCount()?.maxByOrNull { it.value }?.takeIf { it.value * 5 >= eras.size * 3 }?.key

    /**
     * The language of a song we don't know it for, read from the songs suggested after it: the one
     * at least 60% of 4+ known ones share (a Gujarati song is followed by Gujarati songs). Pure, unit-tested.
     */
    fun stationLanguage(languages: List<String>): String? {
        val known = languages.map { it.lowercase().trim().let { l -> if (l == "urdu") "hindi" else l } }.filter { it.isNotBlank() }
        if (known.size < 4) return null
        val (lang, n) = known.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
        return lang.takeIf { n * 5 >= known.size * 3 }
    }

    fun stationGenres(genres: List<Set<String>>): Set<String> {
        val labelled = genres.filter { it.isNotEmpty() }
        if (labelled.size < 3) return emptySet()
        return labelled.flatten().groupingBy { it }.eachCount().filter { it.value * 2 >= labelled.size }.keys
    }

    /** Softer than [steerFits]: not going the other way, judged on the best guess of energy. */
    fun steerLeans(steer: Steer, prev: Vibe?, f: Features): Boolean {
        val e = f.vibe.energy
        val p = prev?.energy ?: 0.55
        return when (steer) {
            Steer.CALMER -> e < p
            Steer.ENERGY -> e > p
            Steer.SAME -> prev == null || kotlin.math.abs(e - p) <= 0.15
            Steer.NEW -> !f.familiar
        }
    }

    fun pick(
        candidates: List<Features>,
        session: Session,
        isNew: Boolean,
        state: PickState,
        targets: Targets,
        previousArtists: String,
        exclude: Set<String>,
        rnd: Random,
        steer: Steer? = null,
        anchor: Anchor? = null,
    ): Scored? {
        val scored = candidates.asSequence()
            .filter { it.song.id !in exclude }
            .distinctBy { it.song.id }
            .map { score(it, session, isNew, state, targets) }
            .toList()
        if (scored.isEmpty()) return null
        val fresh = scored.filter { previousArtists.isBlank() || !SongMatcher.artistsOverlap(it.song.artists, previousArtists) }
            .ifEmpty { scored }
        // Smooth flow is a rule, not a nudge: a mid-slow song was followed by a very energetic
        // one because "what the world plays next" outweighed a 15% tempo penalty. Only songs
        // close in energy and tempo to the one before (and to the session) can be picked; the
        // rule loosens one step, then lets go, only when too few songs pass.
        val byId = candidates.associateBy { it.song.id }
        val prev = state.lastVibe
        // Calmer / more energy move the pace on purpose: each step is still gentle (to the
        // song before), but the session's own pace no longer holds it back.
        val anchorVibe = if ((steer == Steer.CALMER || steer == Steer.ENERGY) && prev != null) prev else session.vibe
        fun passes(sc: Scored, strict: Boolean): Boolean {
            val f = byId[sc.song.id] ?: return false
            val v = f.vibe
            // Confirmed, never assumed: what the song you started from has known, the pick must have
            // known too (unknown used to pass, which is how songs slipped in).
            if (anchor != null && !confirmed(anchor, f)) return false
            if (prev != null && !flowOk(prev, v, anchorVibe, strict)) return false
            if (anchor != null && !keepsGenre(anchor.genres, f.genres, strict)) return false
            if (anchor != null && !provesStrongGenre(anchor.genres, f)) return false
            if (anchor != null && !keepsDevotion(anchor, f)) return false
            return anchor == null || fitsAnchor(anchor, v, f.era, strict, steer)
        }
        // Your liked songs often share the pace exactly; once they're over their share, a pace
        // step counts only if enough other songs pass it too, so likes don't fill the queue.
        val likedShare = if (state.picks == 0) 0.0 else state.liked.toDouble() / state.picks
        // A steer narrows the choice first (two songs that go that way are enough).
        // When few songs clearly go that way (their pace isn't known yet), at least none that
        // look like the opposite: calmer never picks a song that seems livelier, and back.
        val steered = if (steer == null) fresh else fresh.filter { sc ->
            byId[sc.song.id]?.let { steerFits(steer, prev, it) } ?: false
        }.takeIf { it.size >= 2 } ?: fresh.filter { sc ->
            byId[sc.song.id]?.let { steerLeans(steer, prev, it) } ?: false
        }.takeIf { it.size >= 2 } ?: fresh
        fun enough(l: List<Scored>) = l.count { likedShare < LIKED_CAP || byId[it.song.id]?.liked != true } >= MIN_FLOW
        fun known(sc: Scored) = byId[sc.song.id]?.vibe?.energyKnown == true
        // Strict first; then a looser step among songs whose feel is known; then unknown songs
        // too; anything at all only when nothing else is left (the engine adds songs from the
        // matching mood station before it gets that far, see QueueEngine.chain).
        val full = steered.filter { passes(it, strict = true) }.takeIf(::enough)
            ?: steered.filter { known(it) && passes(it, strict = false) }.takeIf(::enough)
        // Nothing that fits: no pick (the queue waits for more songs) rather than a wrong one.
        val paced = full
            ?: steered.filter { passes(it, strict = true) }.takeIf { it.isNotEmpty() }
            ?: steered.filter { passes(it, strict = false) }.takeIf { it.isNotEmpty() }
            ?: (if (anchor == null || (anchor.vibe == null && anchor.era == null)) steered else return null)
        // In the small fallback stages, liked songs past their share give way to others that
        // also passed (a stage with few songs could otherwise be all likes).
        val capped = if (full == null && likedShare >= LIKED_CAP) paced.filter { byId[it.song.id]?.liked != true }.ifEmpty { paced } else paced
        // Same genre and same era as the song you started from rank a little higher.
        fun kin(sc: Scored): Double {
            val f = byId[sc.song.id] ?: return 1.0
            var k = 1.0
            if (anchor != null && anchor.genres.isNotEmpty() && f.genres.any { it in anchor.genres }) k += 0.15
            if (anchor?.era != null && f.era == anchor.era) k += 0.10
            // After an old song, a song whose era nobody knows is a risk: it ranks lower.
            if (anchor?.era != null && anchor.era <= 2 && f.era == null) k -= 0.20
            if (anchor != null && anchor.genres.any { it in EngineGenres.STRONG_GENRES } && f.genres.isEmpty()) k -= 0.15
            return k
        }
        val pool = capped.sortedByDescending { it.final * kin(it) }.take(TOP_N)
        return Diversifier.sampleWeighted(pool, rnd) { it.final * it.final }
    }

    /**
     * A candidate is confirmed for this queue when everything the starting song has known is known
     * for it too: its feel and energy (when the start's are known) and its era (when the start's
     * is). Pure, unit-tested.
     */
    fun confirmed(anchor: Anchor, f: Features): Boolean {
        // YouTube Music's own top 10 after this song is what listeners really play next: trusted
        // even before Aalap knows its feel or era (most were turned away for that, and the queue
        // filled from mood playlists instead). Known era, pace, genre and language still apply.
        if (f.ytRank != null && f.ytRank <= TRUSTED_YT_RANK) return true
        if (anchor.vibe != null && anchor.vibe.known && !(f.vibe.known && f.vibe.energyKnown)) return false
        // A song of another of your languages (Mix languages on) after a 2000s-or-newer song may
        // have no era yet: Aalap learns eras from playlists in each language, and a language you
        // just added has none, so every English song was turned away. Its feel must still be known.
        if (anchor.era != null && f.era == null && !(anchor.era >= ERA_00 && otherMixLanguage(anchor, f))) return false
        return true
    }

    private const val ERA_00 = 3 // EngineGenres.ERAS index of the 2000s
    const val TRUSTED_YT_RANK = 10

    private fun otherMixLanguage(anchor: Anchor, f: Features) =
        anchor.language.isNotBlank() && f.language.isNotBlank() && !LanguageGuess.same(anchor.language, f.language)

    /**
     * The same song in another release or upload ("Dhadak Title Track" / "Dhadak - Title Track"):
     * a shared artist and one title's words all inside the other's. Pure, unit-tested.
     */
    fun sameTune(aTitle: String, aArtists: String, bTitle: String, bArtists: String): Boolean {
        fun words(t: String) = SongMatcher.titleKey(t).split(' ').filter { it.isNotBlank() }.toSet()
        val a = words(aTitle); val b = words(bTitle)
        // The same long title by another singer (bhajans, aartis, stotrams are sung by many): one song.
        if (a.size >= 3 && a == b) return true
        if (!SongMatcher.artistsOverlap(aArtists, bArtists)) return false
        if (a.isEmpty() || b.isEmpty()) return false
        return a.containsAll(b) || b.containsAll(a)
    }

    /** How many [candidates] can follow [prev] under the strict pace rule. */
    fun strictFits(candidates: List<Features>, prev: Vibe?, session: Vibe): Int =
        if (prev == null) candidates.size else candidates.count { flowOk(prev, it.vibe, session, strict = true) }

    /**
     * The feel of a song we know nothing about, read from what plays after it: the songs other
     * apps suggest next mostly share its mood and pace (that's how their radios stay in one
     * mood), so their known feels, weighted by how strongly they're suggested, stand in for it.
     * Needs at least 3 known suggestions; null otherwise.
     */
    fun stationFeel(suggestions: List<Pair<Vibe, Double>>): Vibe? {
        val known = suggestions.filter { it.first.energyKnown && it.second > 0 }.take(8)
        if (known.size < 3) return null
        val total = known.sumOf { it.second }
        val w = HashMap<Feel, Double>()
        known.forEach { (v, s) -> v.weights.forEach { (f, x) -> w[f] = (w[f] ?: 0.0) + x * s / total } }
        val energy = known.sumOf { it.first.energy * it.second } / total
        val bpms = known.mapNotNull { it.first.bpm }
        val sum = w.values.sum().takeIf { it > 0 } ?: 1.0
        return Vibe(w.mapValues { it.value / sum }, 0.3, audioEnergy = energy, bpm = bpms.takeIf { it.size >= 3 }?.sorted()?.get(bpms.size / 2))
    }

    /**
     * The mood station a queue draws on when its own suggestions run short: the station of the
     * song's main feel, or one step calmer / livelier when steered that way.
     */
    fun stationMood(v: Vibe?, steer: Steer?): String? {
        val feel = v?.dominant ?: return null
        val e = v.energy
        return when (steer) {
            Steer.CALMER -> when { e >= 0.8 -> "HAPPY"; e >= 0.55 -> "ROMANTIC"; else -> "CHILL" }
            Steer.ENERGY -> when { e < 0.4 -> "HAPPY"; e < 0.65 -> "PARTY"; else -> "ENERGETIC" }
            else -> when (feel) {
                Feel.ENERGETIC -> "ENERGETIC"; Feel.PARTY -> "PARTY"; Feel.HAPPY -> "HAPPY"
                Feel.ROMANTIC -> "ROMANTIC"; Feel.DEVOTIONAL -> "DEVOTIONAL"; Feel.CHILL -> "CHILL"
                Feel.SAD -> "SAD"; Feel.FOCUS -> "FOCUS"
            }
        }
    }
}
