package com.music.aalap.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricMatchTest {
    private val lyrics = listOf(
        "Hum tere bin ab reh nahi sakte",
        "Tere bina kya wajood mera",
        "Tujhse juda agar ho jaayenge",
        "To khud se hi ho jaayenge juda",
    )

    @Test fun findsTheLineYouTyped() {
        assertEquals("Tere bina kya wajood mera", LyricMatch.bestLine(lyrics, "tere bina kya wajood"))
        assertEquals("Hum tere bin ab reh nahi sakte", LyricMatch.bestLine(lyrics, "hum tere bin ab reh nahi"))
    }

    @Test fun queryAcrossTwoLines() {
        assertEquals("Tujhse juda agar ho jaayenge\nTo khud se hi ho jaayenge juda",
            LyricMatch.bestLine(lyrics, "agar ho jaayenge to khud se hi"))
    }

    @Test fun noMatchOrTooShort() {
        assertNull(LyricMatch.bestLine(lyrics, "blinding lights"))
        assertNull(LyricMatch.bestLine(lyrics, "tere"))
    }
}

class LyricMatchScriptTest {
    @Test fun typedLatinMatchesDevanagariLyrics() {
        val lines = listOf("मुझको इतना बताए कोई", "केसरिया तेरा इश्क़ है पिया", "रंग जाऊँ जो मैं हाथ लगाऊँ")
        assertEquals("केसरिया तेरा इश्क़ है पिया", LyricMatch.bestLine(lines, "kesariya tera ishq hai piya"))
        assertEquals("मुझको इतना बताए कोई", LyricMatch.bestLine(lines, "mujhko itna bataye koi"))
    }

    @Test fun spellingsOfTheSameWordMatch() {
        assertEquals(LyricMatch.skeleton("jaayenge"), LyricMatch.skeleton("jayenge"))
        assertEquals(LyricMatch.skeleton("ishq"), LyricMatch.skeleton("ishk"))
        assertEquals(LyricMatch.skeleton("wajood"), LyricMatch.skeleton("vajud"))
        assertEquals(LyricMatch.skeleton("kesariya"), LyricMatch.skeleton(LyricMatch.latin("केसरिया")))
        assertEquals("Tujh se juda agar ho jaayenge",
            LyricMatch.bestLine(listOf("Hum tere bin ab reh nahi sakte", "Tujh se juda agar ho jaayenge"), "tujhse juda agar ho jayenge"))
    }
}
