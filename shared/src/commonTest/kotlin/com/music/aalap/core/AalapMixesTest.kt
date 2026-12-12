package com.music.aalap.core

import kotlin.test.Test
import kotlin.test.assertEquals

class AalapMixesTest {
    private fun t(id: String, artist: String = "A") = AalapTrack(id, "t$id", artist, "", "", 200_000, false)

    @Test fun blendTakesTurnsAndSkipsRepeatsAndExcluded() {
        val out = AalapMixes.blend(listOf(listOf(t("1"), t("2"), t("3")), listOf(t("2"), t("9"), t("8"))), setOf("1"), 10)
        assertEquals(listOf("2", "9", "3", "8"), out.map { it.id })
    }

    @Test fun blendStopsAtTheCap() {
        assertEquals(2, AalapMixes.blend(listOf(listOf(t("1"), t("2")), listOf(t("3"), t("4"))), emptySet(), 2).size)
    }

    @Test fun seedsAreSpreadOverRecentPlays() {
        val heard = (1..10).map { t("$it") }
        assertEquals(listOf("1", "4", "9"), AalapMixes.yourMixSeeds(heard).map { it.id })
        assertEquals(listOf("1"), AalapMixes.yourMixSeeds(listOf(t("1"))).map { it.id })
    }

    @Test fun topArtistsNeedTwoPlaysAndKeepTheLatestSong() {
        val heard = listOf(t("1", "X"), t("2", "Y"), t("3", "X, Z"), t("4", "X"), t("5", "Y"), t("6", "Q"))
        val top = AalapMixes.topArtists(heard, 2)
        assertEquals(listOf("X", "Y"), top.map { it.first })
        assertEquals("1", top[0].second.id); assertEquals("2", top[1].second.id)
    }
}
