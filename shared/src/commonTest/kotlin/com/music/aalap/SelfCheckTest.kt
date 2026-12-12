package com.music.aalap

import kotlin.test.Test
import kotlin.test.assertTrue

class SelfCheckTest {
    @Test
    fun offlineChecksPass() {
        SelfCheck.offline().forEach { assertTrue(it.ok, "${it.name}: ${it.detail}") }
    }
}
