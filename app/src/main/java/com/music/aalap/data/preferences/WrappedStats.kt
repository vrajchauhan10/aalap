package com.music.aalap.data.preferences

import com.music.aalap.data.recommendation.engine.Feel

/**
 * The numbers behind the Wrapped story that aren't plain counts: your mood as a rasa (the
 * classical Indian moods), and when in the day you listen. Pure, so it's tested.
 */
object WrappedStats {
    enum class Rasa(val title: String, val meaning: String, val line: String) {
        SHRINGAR("Shringar", "love", "Love songs led the way."),
        KARUNA("Karuna", "longing", "You let the sad songs in."),
        VEER("Veer", "fire", "High energy, start to finish."),
        HASYA("Hasya", "joy", "Happy songs and dance floors."),
        BHAKTI("Bhakti", "devotion", "Devotion set the tone."),
        SHAANT("Shaant", "calm", "Calm, easy and unhurried."),
    }

    fun rasaOf(feel: Feel): Rasa = when (feel) {
        Feel.ROMANTIC -> Rasa.SHRINGAR
        Feel.SAD -> Rasa.KARUNA
        Feel.ENERGETIC -> Rasa.VEER
        Feel.PARTY, Feel.HAPPY -> Rasa.HASYA
        Feel.DEVOTIONAL -> Rasa.BHAKTI
        Feel.CHILL, Feel.FOCUS -> Rasa.SHAANT
    }

    /** Feel weights (summed over your plays) → each rasa's share, biggest first. */
    fun rasas(feels: Map<Feel, Double>): List<Pair<Rasa, Double>> {
        val byRasa = HashMap<Rasa, Double>()
        feels.forEach { (f, w) -> if (w > 0) byRasa[rasaOf(f)] = (byRasa[rasaOf(f)] ?: 0.0) + w }
        val total = byRasa.values.sum()
        if (total <= 0) return emptyList()
        return byRasa.entries.sortedWith(compareByDescending<Map.Entry<Rasa, Double>> { it.value }.thenBy { it.key.ordinal })
            .map { it.key to it.value / total }
    }

    /** "11 pm", "6 am", "12 pm". */
    fun hourLabel(hour: Int): String {
        val h = ((hour % 24) + 24) % 24
        val twelve = if (h % 12 == 0) 12 else h % 12
        return "$twelve ${if (h < 12) "am" else "pm"}"
    }

    /** The hour with the most plays (ties: the earlier hour); null with no plays. */
    fun peakHour(perHour: IntArray): Int? {
        val max = perHour.maxOrNull() ?: return null
        return if (max <= 0) null else perHour.indexOfFirst { it == max }
    }

    /** Morning / afternoon / evening / night, from the plays per hour. */
    fun listener(perHour: IntArray): Pair<String, String> {
        fun sum(r: IntRange) = r.sumOf { perHour[it] }
        val parts = listOf(sum(5..11), sum(12..16), sum(17..21), sum(22..23) + sum(0..4))
        if (parts.sum() == 0) return "Fresh Ears" to "Play a few songs to find out."
        return when (parts.indices.maxByOrNull { parts[it] }) {
            0 -> "Subah ka saathi" to "Most of your music played before noon."
            1 -> "Dopahar ki dhun" to "Your afternoons had a soundtrack."
            2 -> "Shaam ki mehfil" to "Evenings were when the music came alive."
            else -> "Raat ka raahi" to "You did your best listening after 10 pm."
        }
    }

    /**
     * The year whose Wrapped opens by itself: in the last week of December (from the 24th) it's
     * this year's; in the first week of January, last year's if it wasn't seen yet. Once per
     * year ([shownYear] is the last one shown). Null otherwise.
     */
    fun yearEndDue(today: java.time.LocalDate, shownYear: Int): Int? {
        val year = when {
            today.monthValue == 12 && today.dayOfMonth >= 24 -> today.year
            today.monthValue == 1 && today.dayOfMonth <= 7 -> today.year - 1
            else -> return null
        }
        return if (shownYear >= year) null else year
    }
}
