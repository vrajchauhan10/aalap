package com.music.aalap.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SaavnResolverTest {
    @Test
    fun decryptsMediaLinks() {
        // Made with javax.crypto DES/ECB/PKCS5 and JioSaavn's key: iOS (CommonCrypto) must agree.
        assertEquals(
            "https://aac.saavncdn.com/123/abcdef_96.mp4",
            SaavnResolver.decrypt("ID2ieOjCrwfgWvL5sXl4B1ImC5QfbsDyQd+aqn5Yzr3aGttEjbIm9m+XHLUinhCK"),
        )
    }

    @Test
    fun unescapesTitles() {
        assertEquals("Tum Hi Ho \"Aashiqui 2\" & More's", SaavnResolver.clean("Tum Hi Ho &quot;Aashiqui 2&quot; &amp; More&#039;s"))
    }

    @Test
    fun titleSimilarityIgnoresFilmTags() {
        assertTrue(SaavnResolver.titleSimilarity("Tum Hi Ho", "Tum Hi Ho (From \"Aashiqui 2\")") >= 0.9f)
    }
}
