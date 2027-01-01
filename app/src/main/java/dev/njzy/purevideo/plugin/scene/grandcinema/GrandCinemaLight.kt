package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb

internal const val ROOM_ZONES = 6

internal data class GrandCinemaRoomLight(
    val ceiling: List<Rgb>,
    val floor: List<Rgb>,
) {
    companion object {
        fun uniform(tint: Rgb): GrandCinemaRoomLight {
            val row = List(ROOM_ZONES) { tint }
            return GrandCinemaRoomLight(row, row)
        }
    }
}

/** Linear light per strip of the screen. AmbientField is ordered left-to-right, top-to-bottom. */
internal fun roomLight(field: AmbientField): GrandCinemaRoomLight {
    val rgb = field.rgb
    if (field === AmbientField.Black || rgb.size < AmbientField.FLOAT_COUNT) {
        return GrandCinemaRoomLight.uniform(Rgb())
    }
    val w = AmbientField.GRID_W
    val h = AmbientField.GRID_H
    fun sample(i: Int): Float = if (rgb[i].isFinite()) rgb[i].coerceIn(0f, 1f) else 0f

    fun darkLine(start: Int, step: Int, length: Int): Boolean {
        for (i in 0 until length) {
            val p = (start + i * step) * 3
            if (maxOf(sample(p), sample(p + 1), sample(p + 2)) > 0.03f) return false
        }
        return true
    }

    // Trim only paired bars, then partition the remaining picture symmetrically.
    var top = 0
    while (top < h / 4 && darkLine(top * w, 1, w) && darkLine((h - 1 - top) * w, 1, w)) top++
    var left = 0
    while (left < w / 4 && darkLine(left, w, h) && darkLine(w - 1 - left, w, h)) left++
    fun boundary(i: Int) = left + (i * (w - 2 * left) + ROOM_ZONES / 2) / ROOM_ZONES

    val rows = h / 2 - top
    val values = FloatArray((w / ROOM_ZONES) * rows)
    fun color(firstRow: Int, start: Int, end: Int): Rgb {
        fun mean(channel: Int): Float {
            var n = 0
            for (y in firstRow until firstRow + rows) {
                for (x in start until end) values[n++] = sample((y * w + x) * 3 + channel)
            }
            // Discard one row of extremes so a subtitle or spark cannot light the entire strip.
            values.sort(0, n)
            val trim = end - start
            var sum = 0f
            for (i in trim until n - trim) sum += values[i]
            return sum / (n - 2 * trim)
        }
        return Rgb(mean(0), mean(1), mean(2))
    }

    val ceiling = ArrayList<Rgb>(ROOM_ZONES)
    val floor = ArrayList<Rgb>(ROOM_ZONES)
    for (i in 0 until ROOM_ZONES) {
        val upper = color(top, boundary(i), boundary(i + 1))
        val lower = color(h / 2, boundary(i), boundary(i + 1))
        ceiling.add(upper.lerpTo(lower, 0.16f).bounce())
        floor.add(lower.lerpTo(upper, 0.16f).bounce())
    }
    return GrandCinemaRoomLight(ceiling, floor)
}

private fun Rgb.bounce(): Rgb {
    val peak = maxOf(r, g, b)
    if (peak <= 0.02f) return Rgb()
    // The sampler already favors saturated colors; compress peaks and blend diffuse neutral light.
    val t = (peak - 0.02f) / 0.98f
    val gain = 0.46f * t * (1.75f - 0.75f * t) / peak
    val neutral = (r + g + b) * (0.55f / 3f)
    return Rgb(
        (neutral + 0.45f * r) * gain,
        (neutral + 0.45f * g) * gain,
        (neutral + 0.45f * b) * gain,
    )
}
