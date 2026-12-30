package com.music.aalap.core

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class YouTubeUpNextTest {
    private fun row(id: String, title: String, byline: String, length: String, type: String) = """
        {"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"$title"}]},
         "longBylineText":{"runs":[{"text":"$byline"}]},"lengthText":{"runs":[{"text":"$length"}]},
         "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/$id/default.jpg"},{"url":"https://lh3.googleusercontent.com/$id=w120-h120"}]},
         "navigationEndpoint":{"watchEndpoint":{"watchEndpointMusicSupportedConfigs":{"watchEndpointMusicConfig":{"musicVideoType":"$type"}}}}}}"""

    @Test fun readsUpNext() {
        val body = """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":
            {"tabs":[{"tabRenderer":{"content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":{"contents":[
            ${row("seed1", "Kesariya", "Pritam & Arijit Singh • Brahmastra • 2022", "4:28", "MUSIC_VIDEO_TYPE_ATV")},
            ${row("v2", "Tum Hi Ho", "Arijit Singh • Aashiqui 2 • 2013", "4:22", "MUSIC_VIDEO_TYPE_ATV")},
            ${row("v3", "Raataan Lambiyan", "Jubin Nautiyal & Asees Kaur • Shershaah", "1:03:50", "MUSIC_VIDEO_TYPE_OMV")}
            ]}}}}}}]}}}}}"""
        val list = YouTubeStream.parseUpNext(Json.parseToJsonElement(body))
        assertEquals(listOf("seed1", "v2", "v3"), list.map { it.videoId })
        assertEquals("Pritam, Arijit Singh", list[0].artists)
        assertEquals(268, list[0].seconds)
        assertEquals(3830, list[2].seconds)
        assertEquals("https://lh3.googleusercontent.com/v2=w120-h120", list[1].thumbnail)
        assertEquals("MUSIC_VIDEO_TYPE_OMV", list[2].type)
    }

    @Test fun emptyWhenNoQueue() {
        assertEquals(0, YouTubeStream.parseUpNext(Json.parseToJsonElement("{}")).size)
    }

    @Test
    fun signInProofMatchesGooglesFormula() {
        // SHA-1 of "1700000000 abc https://music.youtube.com", worked out separately (Python hashlib).
        assertEquals(
            "SAPISIDHASH 1700000000_" + "2f3ec011e870f3fbd0238c090c2062c208cead32",
            YouTubeStream.authHeader("abc", "https://music.youtube.com", 1700000000),
        )
    }
}
