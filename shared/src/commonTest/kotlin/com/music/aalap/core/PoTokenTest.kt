package com.music.aalap.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PoTokenTest {
    @Test fun bytesToUrlSafeBase64() {
        assertEquals("YWJj", PoTokenMinter.u8ToBase64("97,98,99"))
        assertEquals("-_8=", PoTokenMinter.u8ToBase64("251,255"))   // + and / become - and _
    }

    @Test fun stringBecomesAUint8Array() {
        assertEquals("new Uint8Array([97,98,99])", PoTokenMinter.stringToU8("abc"))
    }

    @Test fun integrityTokenIsDecodedWithYouTubesBase64() {
        val (u8, secs) = PoTokenMinter.parseIntegrityTokenData("""["YWJj",43200]""")
        assertEquals("new Uint8Array([97,98,99])", u8); assertEquals(43200, secs)
    }

    @Test fun plainChallengeBecomesTheObjectTheScriptWants() {
        val raw = """[["msg",null,["https://x/y.js"],"hash","prog","glob",null,"blob"]]"""
        val o = PoTokenMinter.parseChallengeData(raw)
        assertTrue(""""messageId":"msg"""" in o && """"program":"prog"""" in o && """"globalName":"glob"""" in o)
        assertTrue("""TrustedResourceUrlWrappedValue":"https://x/y.js"""" in o)
    }

    @Test fun scrambledChallengeIsUnscrambledFirst() {
        // [..] with every byte lowered by 97, base64'd: "A" + 97 = "b" etc.
        val inner = """["m",null,null,"h","p","g",null,"b"]"""
        val enc = kotlin.io.encoding.Base64.encode(inner.encodeToByteArray().map { (it - 97).toByte() }.toByteArray())
        val o = PoTokenMinter.parseChallengeData("""[null,"$enc"]""")
        assertTrue(""""messageId":"m"""" in o && """"interpreterHash":"h"""" in o)
    }
}

class YouTubeStreamTest {
    private fun parse(s: String) = kotlinx.serialization.json.Json.parseToJsonElement(s)

    @Test fun picksTheBestM4a() {
        val p = parse("""{"playabilityStatus":{"status":"OK"},"streamingData":{"adaptiveFormats":[
          {"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","bitrate":160000,"url":"https://a/webm"},
          {"itag":139,"mimeType":"audio/mp4; codecs=\"mp4a.40.5\"","bitrate":48000,"url":"https://a/139"},
          {"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","bitrate":130000,"approxDurationMs":"213000","url":"https://a/140"},
          {"itag":18,"mimeType":"video/mp4","bitrate":900000,"url":"https://a/v"}]}}""") as kotlinx.serialization.json.JsonObject
        val a = YouTubeStream.pickAudio(p)
        assertEquals(140, a?.itag); assertEquals("https://a/140", a?.url); assertEquals(213000L, a?.durationMs)
        assertEquals(null, YouTubeStream.pickAudio(parse("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""") as kotlinx.serialization.json.JsonObject))
    }

    private val search = """{"a":[{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"v1"},"flexColumns":[
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Never Gonna Give You Up"}]}}},
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Rick Astley"},{"text":" • "},{"text":"Whenever You Need Somebody"},{"text":" • "},{"text":"3:34"}]}}}]}},
      {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"v2"},"flexColumns":[
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Never Gonna Give You Up"}]}}},
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Some Cover"},{"text":" • "},{"text":"Album"},{"text":" • "},{"text":"4:10"}]}}}]}}]}"""

    @Test fun readsSearchRowsAndPicksTheRightArtistAndLength() {
        val hits = YouTubeStream.parseHits(parse(search))
        assertEquals(listOf("v1", "v2"), hits.map { it.videoId }); assertEquals(214, hits[0].seconds); assertEquals("Rick Astley", hits[0].artists)
        assertEquals("v1", YouTubeStream.bestHit(hits, "Never Gonna Give You Up", "Rick Astley", 213_000)?.videoId)
        assertEquals(null, YouTubeStream.bestHit(hits, "Never Gonna Give You Up", "Rick Astley", 300_000))   // wrong length: not that song
        assertEquals(null, YouTubeStream.bestHit(hits, "Other Song", "Someone", 0))
    }
}
