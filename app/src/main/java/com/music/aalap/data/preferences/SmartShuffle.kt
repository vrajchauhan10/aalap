package com.music.aalap.data.preferences

/**
 * [songs] in [SmartShuffle] order, from this phone's listening history (the last 500 plays,
 * already in memory-sized JSON, so this is quick enough for a tap).
 */
fun smartShuffled(context: android.content.Context, songs: List<com.music.aalap.data.entity.SongsModel>): List<com.music.aalap.data.entity.SongsModel> {
    val plays = ListeningStats.plays(getListeningHistory(context))
    val last = HashMap<Int, Long>()
    plays.forEach { p -> if (p.entry.ts > (last[p.entry.songId] ?: 0L)) last[p.entry.songId] = p.entry.ts }
    val now = System.currentTimeMillis()
    val tired = com.music.aalap.data.recommendation.engine.SkipMemory.tiredOf(
        plays.map { com.music.aalap.data.recommendation.engine.SkipMemory.Heard(it.entry.songId.toString(), it.entry.ts, it.listenedMs, it.skipped) },
        now,
    )
    return SmartShuffle.order(songs, { last[it.id] }, { it.id.toString() in tired }, now)
}
