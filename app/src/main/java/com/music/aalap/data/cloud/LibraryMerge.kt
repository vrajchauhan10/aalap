package com.music.aalap.data.cloud

/**
 * How the library on this phone and the one saved with your Google sign-in become one.
 *
 * Once something is added it stays added: a song missing from one side is never read as
 * "remove it" (a new phone, a Spotify log-out and a failed sync all look like that). Only you
 * unliking a song or deleting a playlist removes it, and that is remembered with its time, so
 * another phone that still has the song doesn't bring it back.
 *
 * Pure Kotlin, so the rule can be tested without a phone or a network.
 */
object LibraryMerge {
    /** One liked song, playlist, or song in a playlist. [data] is its details ("" when [removed]). */
    data class Entry(val at: Long, val removed: Boolean, val data: String)

    /** For songs that were here before the sign-in: older than anything you did since. */
    const val BEFORE = 1L

    /**
     * What this phone has to say: everything it holds now ([here], key → details), with the time
     * you added it when known, and what you removed here ([log], key → time; negative = removed).
     */
    fun local(here: Map<String, String>, log: Map<String, Long>): Map<String, Entry> {
        val out = HashMap<String, Entry>()
        here.forEach { (k, data) -> out[k] = Entry(log[k]?.takeIf { it > 0 } ?: BEFORE, false, data) }
        log.forEach { (k, at) -> if (at < 0 && k !in here) out[k] = Entry(-at, true, "") }
        return out
    }

    /**
     * The newest word on each thing wins; on a tie it's kept, with the details already saved (so two
     * phones that describe a song differently don't keep rewriting each other's copy).
     */
    fun merge(cloud: Map<String, Entry>, phone: Map<String, Entry>): Map<String, Entry> {
        val out = HashMap(cloud)
        phone.forEach { (k, p) ->
            val c = cloud[k]
            out[k] = when {
                c == null || p.at > c.at -> p
                p.at == c.at && c.removed && !p.removed -> p
                else -> c
            }
        }
        return out
    }
}
