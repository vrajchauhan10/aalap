package com.music.aalap.data.preferences

/**
 * Equalizer presets as gains (dB) at five reference frequencies. They are mapped
 * onto whatever bands the phone's equalizer actually has (see AudioEffects).
 */
enum class EqPreset(val label: String, val gainsDb: List<Float>) {
    FLAT("Flat", listOf(0f, 0f, 0f, 0f, 0f)),
    BOLLYWOOD("Bollywood", listOf(4f, 2f, 0f, 2f, 3f)),
    BASS("Bass", listOf(6f, 4f, 0f, 0f, 0f)),
    VOCAL("Vocal", listOf(-2f, 0f, 3f, 3f, 1f)),
    CLASSICAL("Classical", listOf(3f, 2f, -1f, 2f, 3f)),
    DEVOTIONAL("Devotional", listOf(2f, 1f, 2f, 1f, -1f)),
    CUSTOM("Custom", listOf(0f, 0f, 0f, 0f, 0f)),
}

/** Reference centre frequencies (Hz) the preset gains are defined at. */
val EQ_REFERENCE_HZ = listOf(60, 230, 910, 3_600, 14_000)
