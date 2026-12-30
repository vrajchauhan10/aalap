package com.music.aalap.data.cloud

import com.music.aalap.data.cloud.LibraryMerge.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryMergeTest {
    private fun sync(cloud: Map<String, Entry>, here: Map<String, String>, log: Map<String, Long> = emptyMap()) =
        LibraryMerge.merge(cloud, LibraryMerge.local(here, log))
    private fun Map<String, Entry>.kept() = filterValues { !it.removed }.keys

    @Test fun firstSignInKeepsBothSides() =
        assertEquals(setOf("a", "b", "c"), sync(sync(emptyMap(), mapOf("a" to "A", "b" to "B")), mapOf("b" to "B", "c" to "C")).kept())

    @Test fun anEmptyPhoneNeverEmptiesTheSavedLibrary() {
        val cloud = sync(emptyMap(), mapOf("a" to "A", "b" to "B"), mapOf("a" to 100L))
        assertEquals(cloud, sync(cloud, emptyMap()))
        // It was added here, then the phone lost it without you removing it (a Spotify log-out).
        assertEquals(setOf("a", "b"), sync(cloud, emptyMap(), mapOf("a" to 100L)).kept())
    }

    @Test fun unlikingRemovesItOnEveryPhone() {
        val cloud = sync(emptyMap(), mapOf("a" to "A"), mapOf("a" to 100L))
        val after = sync(cloud, emptyMap(), mapOf("a" to -200L))
        assertTrue(after.getValue("a").removed)
        // The other phone still has it, from before: it doesn't bring it back.
        assertTrue(sync(after, mapOf("a" to "A"), mapOf("a" to 100L)).getValue("a").removed)
        assertTrue(sync(after, mapOf("a" to "A")).getValue("a").removed)
    }

    @Test fun likingItAgainLaterBringsItBack() {
        val removed = mapOf("a" to Entry(200, true, ""))
        assertFalse(sync(removed, mapOf("a" to "A"), mapOf("a" to 300L)).getValue("a").removed)
    }

    @Test fun songsAddedToOnePlaylistOnTwoPhonesBothStay() {
        val start = sync(emptyMap(), mapOf("pl:1" to "Road"))
        val one = sync(start, mapOf("pl:1" to "Road", "ps:1|7" to "x"), mapOf("ps:1|7" to 50L))
        assertEquals(setOf("pl:1", "ps:1|7", "ps:1|8"), sync(one, mapOf("pl:1" to "Road", "ps:1|8" to "y"), mapOf("ps:1|8" to 60L)).kept())
    }

    @Test fun syncingAgainChangesNothing() {
        val here = mapOf("a" to "A", "b" to "B")
        val cloud = sync(emptyMap(), here, mapOf("a" to 100L))
        // Another phone describes the same songs a little differently: no rewrite.
        assertEquals(cloud, sync(cloud, mapOf("a" to "A2", "b" to "B2"), mapOf("a" to 100L)))
    }
}
