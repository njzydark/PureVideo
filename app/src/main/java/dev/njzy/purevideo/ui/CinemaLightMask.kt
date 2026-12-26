package dev.njzy.purevideo.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/** One strip of an area light. Three overlapping copies cover each point in the interior. */
internal object CinemaLightMask {
    const val SPAN = 3
    private const val STRIP = CINEMA_FRAME_WIDTH / ROOM_ZONES

    // Integrate cos(screen) * cos(surface) / distance² over a vertical rectangular emitter.
    // The same geometry applies to the floor and ceiling. Only their tints and rib profiles differ.
    fun row(z: Float, weights: FloatArray) {
        if (z <= 0f) {
            weights.fill(0f)
            return
        }
        val near = CINEMA_CLEARANCE
        val far = near + CINEMA_FRAME_HEIGHT
        val a = sqrt(z * z + near * near)
        val b = sqrt(z * z + far * far)
        fun primitive(x: Float) = atan(x / a) / a - atan(x / b) / b
        for (i in weights.indices) {
            val x = abs((i + 0.5f) / weights.size - 0.5f) * SPAN
            val edge = (SPAN * 0.5f - x).coerceIn(0f, 1f)
            val energy = primitive((x + 0.5f) * STRIP) - primitive((x - 0.5f) * STRIP)
            weights[i] = energy * edge * edge * (3f - 2f * edge)
        }
        // Restore the energy lost to the finite footprint. For uniform content there must be
        // no vertical bands, even far from the screen where the light spreads across strips.
        val total = 0.89f * (PI.toFloat() * 0.5f) * z * (1f / a - 1f / b) / (1f + z * z / 18f)
        val stride = weights.size / SPAN
        for (i in 0 until stride) {
            val scale = total / (weights[i] + weights[i + stride] + weights[i + 2 * stride])
            for (j in 0 until SPAN) weights[i + j * stride] *= scale
        }
    }
}
