package com.music.aalap.core

import com.music.aalap.audio.AalapEq
import com.music.aalap.data.preferences.EQ_REFERENCE_HZ
import com.music.aalap.data.preferences.EqPreset

/** The Sound settings for the iPhone screens: presets, band labels and the filters to run (plain types for Swift). */
object AalapSound {
    val presetKeys: List<String> get() = EqPreset.entries.map { it.name }
    fun presetLabel(key: String): String = EqPreset.valueOf(key).label
    fun presetGains(key: String): List<Float> = EqPreset.valueOf(key).gainsDb
    val bandLabels: List<String> get() = EQ_REFERENCE_HZ.map { if (it >= 1000) "${it / 1000}k" else "$it" }

    /** Biquad filters ([b0, b1, b2, a1, a2] each) for these gains and bass strength (0..1000) at [sampleRate]. */
    fun filters(gains: List<Float>, bassStrength: Int, sampleRate: Double): List<List<Double>> =
        AalapEq.filters(gains, bassStrength, sampleRate).map { it.toList() }
}
