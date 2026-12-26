package com.olgun.ekrankoprusu

import kotlin.math.min
import kotlin.math.roundToInt

/** Fixed 1080p (short edge), no upscaling; preserves portrait and landscape screen proportions. */
internal object CaptureSizing {
    const val SHORT_EDGE = 1080
    const val MAX_LONG_EDGE = 3200

    fun size(width: Int, height: Int): Pair<Int, Int> {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        val scale = min(1.0, min(SHORT_EDGE.toDouble() / min(w, h), MAX_LONG_EDGE.toDouble() / maxOf(w,h)))
        return (w * scale).roundToInt().coerceAtLeast(2) to (h * scale).roundToInt().coerceAtLeast(2)
    }
}
