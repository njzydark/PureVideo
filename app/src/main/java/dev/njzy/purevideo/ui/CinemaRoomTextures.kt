package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** Upload as SRGB with mipmaps and map bitmap row zero to the screen wall. */
internal object CinemaRoomTextures {
    private const val WIDTH = 256
    private const val HEIGHT = 512

    // A linear-light ramp encoded once for both surfaces. Preserve the low levels under the seats.
    private val colors = IntArray(4097) { index ->
        val light = index / 4096f
        0xff000000.toInt() or (srgb(0.56f * light) shl 16) or (srgb(0.80f * light) shl 8) or srgb(light)
    }
    // The blue channel stores the full untinted ramp. Dynamic color comes from the material.
    private val neutral = IntArray(colors.size) { 0xff000000.toInt() or ((colors[it] and 0xff) * 0x010101) }

    private fun srgb(value: Float): Int {
        val encoded = if (value <= 0.0031308f) 12.92f * value else 1.055f * value.pow(1f / 2.4f) - 0.055f
        return (encoded * 255f).roundToInt()
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // Each of the six lights on a surface shares this small, mipmapped footprint.
    // Bake the grooves in world space once. Neighboring strips sample identical rib rows.
    private fun strip(ceiling: Boolean): Bitmap {
        val width = CinemaLightMask.SPAN * 32
        val height = 640
        val room = cinemaRoom(CinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val weights = FloatArray(width)
        val pixels = IntArray(width * height)
        val rib = if (ceiling) floatArrayOf(0.74f, 1f, 0.92f, 0.49f) else floatArrayOf(0.87f, 1f, 0.96f, 0.68f)
        for (y in 0 until height) {
            val z = (y + 0.5f) * depth / height
            CinemaLightMask.row(z + room.frontZ - room.screenZ, weights)
            val relief = rib[y % rib.size] * (0.975f + 0.025f * sin((y / 4) * 2.4f))
            val finish = relief * smooth((depth - z) / 2.5f) * if (ceiling) 0.97f else 1f
            for (x in weights.indices) {
                val energy = (finish * weights[x]).coerceIn(0f, 1f)
                pixels[y * width + x] = neutral[(energy * neutral.lastIndex).roundToInt()]
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    fun surface(ceiling: Boolean, dynamic: Boolean): Bitmap {
        if (dynamic) return strip(ceiling)
        // The room moves as a unit, so the same pair of bitmaps works for every seat.
        val room = cinemaRoom(CinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val x = FloatArray(WIDTH) { (2f * it / (WIDTH - 1) - 1f) * room.halfRoomWidth }
        val across = FloatArray(WIDTH) {
            val wave = sin(0.48f * x[it] + 0.24f)
            0.74f + 0.20f * wave * wave + 0.05f * sin(1.6f * x[it])
        }
        // Four samples per shallow rib. The mesh supplies the perspective.
        val rib = if (ceiling) floatArrayOf(0.80f, 1f, 0.91f, 0.52f) else floatArrayOf(0.91f, 1f, 0.96f, 0.76f)
        val pixels = IntArray(WIDTH * HEIGHT)
        for (row in 0 until HEIGHT) {
            val z = depth * row / (HEIGHT - 1)
            val near = (z - 0.35f).coerceAtLeast(0f) / 2.35f
            val direct = 1f / (1f + near * near)
            val bounce = 0.085f / (1f + z * z / 36f)
            val envelope = smooth((z - 0.1f) / 0.35f) * smooth((depth - z) / 2.5f)
            val intensity = envelope * rib[row % rib.size] * if (ceiling) 0.82f else 1f
            val halfWidth = minOf(room.halfRoomWidth, 8.6f + z * 0.42f)
            for (column in 0 until WIDTH) {
                val edge = smooth((halfWidth - abs(x[column])) / (halfWidth - 4.7f))
                val light = intensity * edge * (0.91f * direct * direct * across[column] + bounce)
                pixels[row * WIDTH + column] = colors[(light * colors.lastIndex).roundToInt()]
            }
        }
        return Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    }
}
