package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * One strip of a Lambertian area light. With `ROOM_ZONES = 12`, `SPAN = 6` restores the full
 * 7.0 m physical strip width (`6 * 14 m / 12 = 7.0 m`) so adjacent strips overlap smoothly with
 * zero vertical light-pillar seams on high-contrast scenes while preserving left/right locality.
 */
internal object GrandCinemaLightMask {
    const val SPAN = 6
    private const val STRIP = CINEMA_FRAME_WIDTH / ROOM_ZONES

    // Integrate cos(screen) * cos(surface) / distance^2 over a vertical rectangular emitter.
    // The same geometry applies to the floor and ceiling; only tints and micro-texture profiles differ.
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
        val wingFeather = SPAN * 0.25f
        for (i in weights.indices) {
            val x = abs((i + 0.5f) / weights.size - 0.5f) * SPAN
            val edge = ((SPAN * 0.5f - x) / wingFeather).coerceIn(0f, 1f)
            val energy = primitive((x + 0.5f) * STRIP) - primitive((x - 0.5f) * STRIP)
            weights[i] = energy * edge * edge * (3f - 2f * edge)
        }
        // Restore energy lost to the finite footprint so uniform scenes produce zero vertical seams.
        val total = 0.89f * (PI.toFloat() * 0.5f) * z * (1f / a - 1f / b) / (1f + z * z / 18f)
        val stride = weights.size / SPAN
        for (i in 0 until stride) {
            var columnSum = 0f
            for (j in 0 until SPAN) columnSum += weights[i + j * stride]
            if (columnSum > 1e-7f) {
                val scale = total / columnSum
                for (j in 0 until SPAN) weights[i + j * stride] *= scale
            }
        }
    }
}
