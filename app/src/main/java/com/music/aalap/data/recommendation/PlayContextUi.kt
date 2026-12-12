package com.music.aalap.data.recommendation

import androidx.compose.runtime.mutableStateOf
import com.music.aalap.data.recommendation.engine.Steer

/** Compose view of [PlayContext]'s steer, so the player screen redraws when it changes. */
object PlayContextUi {
    val steerState = mutableStateOf<Steer?>(null)
    fun install() { PlayContext.onSteerChanged = { steerState.value = it } }
}
