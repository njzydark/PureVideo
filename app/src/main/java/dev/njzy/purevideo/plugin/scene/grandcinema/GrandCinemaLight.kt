package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb

/** 12 horizontal light zones (2× precision mapped directly from 24-column AmbientField). */
internal const val ROOM_ZONES = 12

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

/**
 * Restrained matte edge bounce for the left or right minimalist architectural side wall,
 * sampled from the outermost 2 zones so dark areas stay pure black while bright edge imagery
 * softly delineates the wall-ceiling perspective crease.
 */
internal fun sideWallBounce(light: GrandCinemaRoomLight, rightSide: Boolean): Rgb {
    if (light.ceiling.isEmpty() || light.floor.isEmpty()) return Rgb()
    val count = minOf(2, light.ceiling.size, light.floor.size)
    var r = 0f
    var g = 0f
    var b = 0f
    for (k in 0 until count) {
        val idx = if (rightSide) light.ceiling.lastIndex - k else k
        val c = light.ceiling[idx]
        val f = light.floor[idx]
        r += c.r + f.r
        g += c.g + f.g
        b += c.b + f.b
    }
    val scale = 0.18f / (count * 2f)
    return Rgb(r * scale, g * scale, b * scale)
}

/**
 * Soft horizontal optical diffusion kernel (`[0.18, 0.64, 0.18]`) applied across the 12 strip
 * zones right before material upload so high-contrast spotlights (stadium lamps, headlights, titles)
 * spread organically like real matte Lambertian reflections with zero vertical strip seams while
 * preserving crisp left-vs-right contrast and exact `#000000` on unlit regions.
 */
internal fun diffuseHorizontalZones(zones: List<Rgb>): List<Rgb> {
    if (zones.size <= 1) return zones
    return List(zones.size) { i ->
        val left = zones[(i - 1).coerceAtLeast(0)]
        val center = zones[i]
        val right = zones[(i + 1).coerceAtMost(zones.lastIndex)]
        Rgb(
            0.18f * left.r + 0.64f * center.r + 0.18f * right.r,
            0.18f * left.g + 0.64f * center.g + 0.18f * right.g,
            0.18f * left.b + 0.64f * center.b + 0.18f * right.b,
        )
    }
}

/**
 * Broad room-wide Lambertian ceiling/floor secondary bounce so even 16:9 movies softly illuminate
 * the matte ceiling & floor all the way to the ±8.2 m side-wall seams, carving out Apple Vision
 * Pro's signature architectural perspective crease while still dropping to pure `#000000` on black.
 */
internal fun broadSurfaceBounce(zones: List<Rgb>): Rgb {
    if (zones.isEmpty()) return Rgb()
    var r = 0f
    var g = 0f
    var b = 0f
    for (c in zones) {
        r += c.r
        g += c.g
        b += c.b
    }
    val inv = 1f / zones.size
    return Rgb(r * inv, g * inv, b * inv)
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
    val maxColsPerZone = (w + ROOM_ZONES - 1) / ROOM_ZONES + 1
    val values = FloatArray(maxColsPerZone * rows.coerceAtLeast(1))
    fun color(firstRow: Int, start: Int, end: Int): Rgb {
        val safeEnd = end.coerceAtLeast(start + 1).coerceAtMost(w)
        fun mean(channel: Int): Float {
            var n = 0
            for (y in firstRow until firstRow + rows) {
                for (x in start until safeEnd) values[n++] = sample((y * w + x) * 3 + channel)
            }
            if (n <= 0) return 0f
            // Discard one row of extremes so a subtitle or spark cannot light the entire strip.
            values.sort(0, n)
            val trim = minOf(safeEnd - start, (n - 1) / 2).coerceAtLeast(0)
            var sum = 0f
            for (i in trim until n - trim) sum += values[i]
            return sum / (n - 2 * trim).coerceAtLeast(1)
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
    // Compress bright peaks gently while preserving 74% chromatic fidelity (calm, true-to-film warm
    // fire & cool cinema blues without overpowering screen contrast) and keeping <= 0.02 strict #000000.
    val t = (peak - 0.02f) / 0.98f
    val gain = 0.46f * t * (1.75f - 0.75f * t) / peak
    val neutral = (r + g + b) * (0.26f / 3f)
    return Rgb(
        (neutral + 0.74f * r) * gain,
        (neutral + 0.74f * g) * gain,
        (neutral + 0.74f * b) * gain,
    )
}
