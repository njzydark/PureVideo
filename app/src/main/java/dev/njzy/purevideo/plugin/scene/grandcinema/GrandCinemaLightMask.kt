package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One strip of a Lambertian area light. With `ROOM_ZONES = 12`, `SPAN = 8` gives each strip an
 * auditorium-scale `10.4 m` physical footprint (`±5.2 m` wingspan, `DYNAMIC_WIDTH = 256 px`,
 * exact `stride = 32`) so overlapping strips stay 100% free of vertical seams while spreading
 * smoothly into Apple Vision Pro's sweeping architectural trapezoidal light cone at `z = 5–12 m`,
 * yet remaining tightly focused on bright screen regions near the screen wall (`z < 2 m`).
 */
internal object GrandCinemaLightMask {
    const val SPAN = 8
    private const val STRIP = CINEMA_FRAME_WIDTH / ROOM_ZONES
    private const val EMITTER_NEAR_METERS = 0.16f
    private const val VELVET_DECAY_METERS = 11.5f
    private const val VELVET_DECAY_POWER = 1.60f

    /** Auditorium-scale depth bounce energy at distance [z] ahead of the screen wall (`12–15 m` sweep). */
    internal fun totalEnergyAtDepth(z: Float): Float {
        if (z <= 0f) return 0f
        val near = EMITTER_NEAR_METERS
        val far = near + CINEMA_MAX_HEIGHT
        val a = sqrt(z * z + near * near)
        val b = sqrt(z * z + far * far)
        val velvet = exp(-(z / VELVET_DECAY_METERS).pow(VELVET_DECAY_POWER))
        return (0.78f * (PI.toFloat() * 0.5f) * z * (1f / a - 1f / b) * velvet).coerceIn(0f, 1f)
    }

    // Integrate cos(screen) * cos(surface) / distance^2 over a vertical rectangular emitter,
    // modulated by the auditorium-scale velvet depth decay so far floor/ceiling sink cleanly to `#000000`.
    fun row(z: Float, weights: FloatArray) {
        if (z <= 0f) {
            weights.fill(0f)
            return
        }
        val near = EMITTER_NEAR_METERS
        val far = near + CINEMA_MAX_HEIGHT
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
        val total = totalEnergyAtDepth(z)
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
