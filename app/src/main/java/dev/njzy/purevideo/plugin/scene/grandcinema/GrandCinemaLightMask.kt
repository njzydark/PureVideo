package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * One strip of a Lambertian area light. With `ROOM_ZONES = 12`, `SPAN = 8` gives each strip an
 * auditorium-scale `10.4 m` physical footprint (`±5.2 m` wingspan, `DYNAMIC_WIDTH = 128 px`,
 * exact `stride = 16`) so 6 mirrored symmetric strip pairs stay 100% free of vertical seams while
 * multiplying cleanly with [ellipticalCanopyEnvelope]'s wide oblate C∞ Gaussian falloff for a
 * borderless Apple Vision Pro canopy & floor glow with zero Mach-band saucer rings.
 */
internal object GrandCinemaLightMask {
    const val SPAN = 8
    internal const val CANOPY_ELLIPSE_RX_METERS = 16.5f
    internal const val CANOPY_ELLIPSE_RZ_METERS = 13.8f
    private const val CANOPY_CORE_RADIUS = 0.45f
    private const val CANOPY_GAUSSIAN_SIGMA = 0.48f
    private const val STRIP = CINEMA_FRAME_WIDTH / ROOM_ZONES
    private const val EMITTER_NEAR_METERS = 0.16f
    private const val VELVET_DECAY_METERS = 11.5f
    private const val VELVET_DECAY_POWER = 1.60f

    /**
     * Wide oblate C∞ Gaussian canopy & floor light envelope (`rx = 16.5 m > rz = 13.8 m`,
     * `r <= 0.45 -> 1.0`, `r > 0.45 -> exp(-0.5 * ((r - 0.45) / 0.48)^2)`):
     * preserves `~0.998` full width at the giant screen corners (`±7.8 m`), opens generously across
     * mid-auditorium, and melts invisibly into `#000000` with zero Mach-band saucer outline.
     */
    internal fun ellipticalCanopyEnvelope(
        xWorld: Float,
        zFromScreen: Float,
        canopyRx: Float = CANOPY_ELLIPSE_RX_METERS,
        canopyRz: Float = CANOPY_ELLIPSE_RZ_METERS,
    ): Float {
        if (!xWorld.isFinite() || !zFromScreen.isFinite()) return 0f
        val rx = canopyRx.coerceAtLeast(0.5f)
        val rz = canopyRz.coerceAtLeast(0.5f)
        val r = hypot(abs(xWorld) / rx, maxOf(0f, zFromScreen) / rz)
        if (r <= CANOPY_CORE_RADIUS) return 1f
        val u = (r - CANOPY_CORE_RADIUS) / CANOPY_GAUSSIAN_SIGMA
        return exp(-0.5f * u * u).coerceIn(0f, 1f)
    }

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
