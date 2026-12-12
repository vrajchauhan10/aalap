package com.music.aalap

import kotlin.math.abs
import kotlin.math.floor

/**
 * [x] with [decimals] digits after the point, rounded half up, like Java's "%.Nf" — which
 * isn't available on iOS. Used for readable debug text, not for maths.
 */
fun fixed(x: Double, decimals: Int): String {
    if (x.isNaN()) return "NaN"
    if (x.isInfinite()) return if (x > 0) "Infinity" else "-Infinity"
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val scaled = floor(abs(x) * scale + 0.5).toLong()
    val whole = scaled / scale
    val frac = (scaled % scale).toString().padStart(decimals, '0')
    val sign = if (x < 0 && scaled != 0L) "-" else ""
    return if (decimals == 0) "$sign$whole" else "$sign$whole.$frac"
}

/** A tiny `String.format` for debug text: supports %s, %d and %.Nf (what Java-only `format` was used for). */
fun String.fmt(vararg args: Any?): String {
    var next = 0
    return Regex("%(\\.(\\d+))?([sdf])").replace(this) { m ->
        val a = args.getOrNull(next++)
        when (m.groupValues[3]) {
            "f" -> fixed((a as? Number)?.toDouble() ?: 0.0, m.groupValues[2].ifEmpty { "6" }.toInt())
            else -> a.toString()
        }
    }
}
