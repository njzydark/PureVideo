package dev.njzy.purevideo.ui

import kotlin.math.abs
import kotlin.math.exp

/** One filter per film. Only process new sampler frames and skip settled material writes. */
internal class RoomLightFilter(private var seen: AmbientField, private val aiStereo: Boolean) {
    companion object {
        val idle = CinemaRoomLight.uniform(Rgb(0.12f, 0.14f, 0.16f))
    }

    private var target = idle
    private var current = idle
    private var lastSampleMs = 0L
    private var lastStepMs = 0L

    fun update(field: AmbientField, nowMs: Long, playing: Boolean): CinemaRoomLight? {
        if (field !== seen && field !== AmbientField.Black) {
            seen = field
            lastSampleMs = nowMs
            val light = roomLight(field)
            // The AI processor reads GL rows bottom first, unlike the regular Eyes sampler.
            target = if (aiStereo) CinemaRoomLight(light.floor, light.ceiling) else light
        } else if (playing && nowMs - lastSampleMs > 1200L && !seen.isEffectivelyBlack()) {
            target = idle
        }
        val dt = (nowMs - lastStepMs).coerceIn(1L, 100L).toFloat()
        lastStepMs = nowMs
        if (current == target) return null
        current = CinemaRoomLight(
            List(ROOM_ZONES) { step(current.ceiling[it], target.ceiling[it], dt) },
            List(ROOM_ZONES) { step(current.floor[it], target.floor[it], dt) },
        )
        return current
    }

    private fun step(from: Rgb, to: Rgb, dt: Float): Rgb {
        if (from == to) return from
        // Let cuts to black extinguish quickly, while keeping ordinary cuts and pans smooth.
        val tau = when {
            to.luma() == 0f -> 95f
            to.luma() > from.luma() -> 120f
            else -> 180f
        }
        val next = from.lerpTo(to, 1f - exp(-dt / tau))
        return if (maxOf(abs(next.r - to.r), abs(next.g - to.g), abs(next.b - to.b)) < 0.0015f) to else next
    }
}
