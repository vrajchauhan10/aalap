package com.music.aalap.data.api

/**
 * Which lyric line you typed: the line sharing the most of your words (with the line after it
 * when your words run on). Shown under a "Matches the lyrics" result, like YouTube's search.
 *
 * Many Hindi lyrics are stored in Devanagari (केसरिया तेरा इश्क़ है पिया) while you type in English
 * letters, and the same word is spelled many ways (jaayenge / jayenge, ishq / ishk, wajood /
 * vajud). So both sides are turned into Latin letters and compared by their sound "skeleton":
 * the consonants in order, with the first letter. Pure, unit-tested.
 */
object LyricMatch {
    private val NON_WORD = Regex("[^\\p{L}\\p{Nd}\\p{Nl}\\p{No} ]")

    fun words(s: String): List<String> =
        s.lowercase().replace(NON_WORD, " ").split(' ').filter { it.isNotBlank() }

    /** The best line (two lines when your query spans them), or null when none shares enough words. */
    fun bestLine(lines: List<String>, query: String): String? {
        val q = words(query).map(::skeleton).filter { it.isNotBlank() }.toSet()
        if (q.size < 2) return null
        val clean = lines.map { it.trim() }.filter { it.isNotBlank() }
        var best: String? = null; var bestScore = 0.0
        clean.forEachIndexed { i, line ->
            listOfNotNull(line, clean.getOrNull(i + 1)?.let { "$line\n$it" }).forEach { cand ->
                val w = words(latin(cand)).map(::skeleton).toSet()
                val hit = q.count { it in w }
                // Most of your words, and one line beats two with the same hits.
                val score = hit.toDouble() / q.size - (if ('\n' in cand) 0.05 else 0.0)
                if (hit >= 2 && score > bestScore) { bestScore = score; best = cand }
            }
        }
        return best?.takeIf { bestScore >= 0.6 }
    }

    /** A word's sound skeleton: "jaayenge" and "jayenge" → "jyng"; "ishq", "ishk" and इश्क़ → "isk". */
    fun skeleton(word: String): String {
        var w = word.lowercase()
            .replace("ph", "f").replace('w', 'v').replace('z', 'j').replace('q', 'k').replace("x", "ks")
        // An h after a consonant only colours it (kh, bh, sh, th, chh): drop it.
        w = w.replace(Regex("(?<=[bcdfgjklmnprstv])h"), "")
        if (w.isEmpty()) return ""
        val rest = w.drop(1).filter { it !in "aeiouy" }
        return (w.first() + rest).replace(Regex("(.)\\1+"), "$1")
    }

    // ── Devanagari → Latin letters (enough to compare words, not a full transliteration) ──

    private val CONSONANT = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n", 'च' to "ch", 'छ' to "chh", 'ज' to "j",
        'झ' to "jh", 'ञ' to "n", 'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n", 'त' to "t",
        'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n", 'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh",
        'म' to "m", 'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh", 'ष' to "sh", 'स' to "s",
        'ह' to "h", 'ळ' to "l",
    )
    private val VOWEL = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo", 'ए' to "e", 'ऐ' to "ai",
        'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
    )
    private val MATRA = mapOf(
        'ा' to "aa", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo", 'े' to "e", 'ै' to "ai", 'ो' to "o",
        'ौ' to "au", 'ृ' to "ri", 'ं' to "n", 'ँ' to "n", 'ः' to "h",
    )
    private const val VIRAMA = '्'
    private const val NUKTA = '़'

    /** Devanagari in [s] written in Latin letters; anything else stays as it is. */
    fun latin(s: String): String {
        if (s.none { it in 'ऀ'..'ॿ' }) return s
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val cons = CONSONANT[c]
            when {
                cons != null -> {
                    var j = i + 1
                    var sound = cons
                    if (j < s.length && s[j] == NUKTA) {
                        sound = when (c) { 'क' -> "q"; 'ज' -> "z"; 'फ' -> "f"; 'ड' -> "r"; 'ढ' -> "rh"; else -> cons }
                        j++
                    }
                    out.append(sound)
                    val next = s.getOrNull(j)
                    when {
                        next == VIRAMA -> j++
                        next != null && MATRA.containsKey(next) -> { out.append(MATRA[next]); j++ }
                        // The vowel every consonant carries, except at the end of a word.
                        next != null && (CONSONANT.containsKey(next) || next == 'ं') -> out.append('a')
                    }
                    i = j
                }
                VOWEL.containsKey(c) -> { out.append(VOWEL[c]); i++ }
                MATRA.containsKey(c) -> { out.append(MATRA[c]); i++ }
                c == VIRAMA || c == NUKTA -> i++
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}
