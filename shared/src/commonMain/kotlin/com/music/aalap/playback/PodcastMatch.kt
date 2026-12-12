package com.music.aalap.playback

/**
 * Finding a podcast episode on YouTube, where most shows post full episodes as videos. Songs are
 * matched by strict rules (artist, length, version) that reject an episode's upload; episodes are
 * matched by their title words instead. Pure, so it is unit-tested.
 */
object PodcastMatch {
    private val filler = setOf("the", "a", "an", "and", "of", "on", "in", "ft", "feat", "with", "ep", "episode", "podcast", "show", "full", "hindi", "हिंदी")

    fun words(t: String): Set<String> =
        t.lowercase().replace(Regex("[^\\p{L}\\p{Nd}\\p{Nl}\\p{No}]+"), " ").split(' ')
            .filter { it.length > 1 && it !in filler }.toSet()

    /**
     * How well a video title fits an episode title: the share of the episode's words in the
     * video title (episode titles are often cut short or carry extra tags on YouTube), 0..1.
     */
    fun score(episodeTitle: String, videoTitle: String): Double {
        val want = words(episodeTitle).take(12).toSet()
        if (want.isEmpty()) return 0.0
        val have = words(videoTitle)
        return want.count { it in have }.toDouble() / want.size
    }

    /** The best video of [candidates] (id to title) for the episode, when it's a good enough fit. */
    fun best(episodeTitle: String, candidates: List<Pair<String, String>>, min: Double = 0.55): String? =
        candidates.map { it.first to score(episodeTitle, it.second) }
            .filter { it.second >= min }.maxByOrNull { it.second }?.first

    /** What to search YouTube for: the title's main part, then that with the show's name (no script tags). */
    fun queries(title: String, show: String): List<String> {
        val main = title.split('|').first().trim().take(90)
        val showLatin = show.map { if (it.isWhitespace() || it in NUMBER || isLatinLetter(it)) it else ' ' }
            .joinToString("").replace(Regex("\\s+"), " ").trim()
        return listOf(main, "$main $showLatin".trim()).distinct()
    }

    private val NUMBER = Regex("[\\p{Nd}\\p{Nl}\\p{No}]")
    private operator fun Regex.contains(c: Char) = matches(c.toString())

    /**
     * A Latin-script letter (what Java's \p{IsLatin} matches). iOS regex has no script
     * classes, so this is a check on the Unicode ranges where Latin letters live.
     */
    // Letters Java's \p{IsLatin} matches (generated from JDK 17's Unicode data; LatinLetterTest checks it).
    private val LATIN = arrayOf(
        0x41..0x5A, 0x61..0x7A, 0xAA..0xAA, 0xBA..0xBA, 0xC0..0xD6, 0xD8..0xF6,
        0xF8..0x2B8, 0x2E0..0x2E4, 0x1D00..0x1D25, 0x1D2C..0x1D5C, 0x1D62..0x1D65, 0x1D6B..0x1D77,
        0x1D79..0x1DBE, 0x1E00..0x1EFF, 0x2071..0x2071, 0x207F..0x207F, 0x2090..0x209C, 0x212A..0x212B,
        0x2132..0x2132, 0x214E..0x214E, 0x2183..0x2184, 0x2C60..0x2C7F, 0xA722..0xA787, 0xA78B..0xA7BF,
        0xA7C2..0xA7CA, 0xA7F5..0xA7FF, 0xAB30..0xAB5A, 0xAB5C..0xAB64, 0xAB66..0xAB69, 0xFB00..0xFB06,
        0xFF21..0xFF3A, 0xFF41..0xFF5A,
    )

    internal fun isLatinLetter(c: Char): Boolean {
        if (!c.isLetter()) return false
        val u = c.code
        return LATIN.any { u in it }
    }
}
