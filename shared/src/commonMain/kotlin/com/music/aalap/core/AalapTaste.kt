package com.music.aalap.core

import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.PlayContext
import com.music.aalap.data.recommendation.engine.Feedback
import com.music.aalap.data.recommendation.engine.Personalizer

/**
 * The recommendation settings and "more / less like this" feedback, in plain types for the
 * iPhone screens (the same rules and stored values Android uses).
 */
object AalapTaste {
    // ── languages ───────────────────────────────────────────────────────
    val languageCodes: List<String> = RecoPrefs.LANGUAGES.map { it.first }
    fun languageLabel(code: String): String = RecoPrefs.LANGUAGES.firstOrNull { it.first == code }?.second ?: code
    val levelNames: List<String> = RecoPrefs.LEVELS
    fun level(code: String): Int = RecoPrefs.languageLevels(null)[code] ?: 0
    fun setLevel(code: String, level: Int) {
        RecoPrefs.setLanguageLevels(null, RecoPrefs.languageLevels(null) + (code to level.coerceIn(0, 3)))
        Personalizer.invalidate()
    }
    fun languagesChosen(): Boolean = RecoPrefs.languagesChosen(null)
    fun markLanguagesChosen() = RecoPrefs.setLanguagesChosen(null)
    /** True when at least one language is turned on (needed before continuing). */
    fun anyLanguageOn(): Boolean = RecoPrefs.languageLevels(null).values.any { it > 0 }
    var mixLanguages: Boolean
        get() = RecoPrefs.mixLanguages(null)
        set(v) = RecoPrefs.setMixLanguages(null, v)

    // ── discovery dial and pace ─────────────────────────────────────────
    val discoveryNames: List<String> = RecoPrefs.Discovery.entries.map { it.label }
    val discoveryBlurbs: List<String> = RecoPrefs.Discovery.entries.map { it.blurb }
    fun discoveryIndex(): Int = RecoPrefs.discovery(null).ordinal
    fun setDiscoveryIndex(i: Int) = RecoPrefs.setDiscovery(null, RecoPrefs.Discovery.entries[i.coerceIn(0, RecoPrefs.Discovery.entries.size - 1)])
    var followPace: Boolean
        get() = RecoPrefs.followPace(null)
        set(v) = RecoPrefs.setFollowPace(null, v)

    // ── feedback ────────────────────────────────────────────────────────
    /** [kind]: "more", "less", "song" (never play this song) or "artist" (never play this artist). */
    fun feedback(track: AalapTrack, kind: String) {
        runCatching {
            val m = AalapCore.modelOf(track)
            when (kind) {
                "more" -> { Feedback.record(null, m, Feedback.Kind.MORE); PlayContext.nudge(m, 1.0) }
                "less" -> { Feedback.record(null, m, Feedback.Kind.LESS); PlayContext.nudge(m, -1.0) }
                "song" -> Feedback.record(null, m, Feedback.Kind.BLOCK_SONG)
                "artist" -> Feedback.record(null, m, Feedback.Kind.BLOCK_ARTIST)
            }
            Personalizer.invalidate()
        }
    }

    /** How many songs and artists are set to never play. */
    fun blockedCount(): Int = runCatching { Feedback.snapshot(null).let { it.blockedSongs.size + it.blockedArtists.size } }.getOrDefault(0)

    fun clearFeedback() { runCatching { Feedback.clearAll(null) } }
}
