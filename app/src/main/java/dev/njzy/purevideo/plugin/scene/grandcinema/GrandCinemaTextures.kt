package dev.njzy.purevideo.plugin.scene.grandcinema

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Upload as SRGB with mipmaps and map bitmap row zero to the screen wall.
 *
 * Apple Vision Pro-grade minimalist matte architectural optics:
 * - Uniform high vertical depth resolution (`TEXTURE_HEIGHT = 2048`, ~7.8 mm/texel over 16.1 m)
 *   for both dynamic light strips and static cinema surfaces.
 * - Eliminates coarse blinds/stripes while retaining authentic ultra-fine architectural tactility:
 *   - Ceiling: serene matte architectural plane (`0.91..1.00`, damping smoothly to `0.97..1.00`
 *     at far grazing depths) so bright screen zones paint seamless translucent pools right up to
 *     the minimalist wall-ceiling perspective crease.
 *   - Floor: fine matte auditorium micro-groove (`0.86..1.00`, `4.8 cm` period, damping smoothly
 *     to `0.95..1.00` at far grazing depths) for silky high-contrast reflection pools with zero
 *     moiré and zero 8-bit banding.
 *   - Triangular interleaved-gradient-noise dither (`±0.4 / 255`) before 8-bit quantization
 *     eliminates dark gradient contour rings on OLED headsets while keeping pure `#000000` clean.
 *   - Side walls: undecorated ultra-dark matte enclosure (`sideWallSurface`) catching only a
 *     restrained whisper of outer-edge light near the screen corner before fading into `#000000`.
 */
internal object GrandCinemaTextures {
    internal const val STATIC_WIDTH = 256
    internal const val TEXTURE_HEIGHT = 2048
    internal const val SIDE_WALL_WIDTH = 128
    internal const val SIDE_WALL_HEIGHT = 512
    internal const val CEILING_PITCH_METERS = 0.064f
    internal const val FLOOR_PITCH_METERS = 0.048f

    private fun srgbFloat(value: Float): Float {
        val c = value.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) 12.92f * c else (1.055f * c.pow(1f / 2.4f) - 0.055f).coerceIn(0f, 1f)
    }

    private fun interleavedGradientNoise(x: Int, y: Int): Float {
        val dot = 0.06711056f * x + 0.00583715f * y
        val frac = dot - floor(dot)
        val v = 52.9829189f * frac
        return v - floor(v)
    }

    /**
     * Deterministic zero-mean triangular-PDF dither in `[-0.4, +0.4]` LSBs for 8-bit anti-banding.
     */
    internal fun triangularDitherLsb(x: Int, y: Int): Float {
        val u1 = interleavedGradientNoise(x, y)
        val u2 = interleavedGradientNoise(x + 17, y + 31)
        return (u1 - u2) * 0.4f
    }

    /** Quantizes linear `[0, 1]` light into an 8-bit sRGB channel with ±0.4 LSB triangular dither. */
    internal fun quantizeSrgbChannel(linear: Float, x: Int, y: Int): Int {
        if (!linear.isFinite() || linear <= 0f) return 0
        val encoded255 = srgbFloat(linear) * 255f
        return (encoded255 + triangularDitherLsb(x, y)).roundToInt().coerceIn(0, 255)
    }

    private fun packNeutralPixel(linear: Float, x: Int, y: Int): Int {
        val v = quantizeSrgbChannel(linear, x, y)
        return 0xff000000.toInt() or (v * 0x010101)
    }

    private fun packStaticPixel(linear: Float, x: Int, y: Int): Int {
        if (!linear.isFinite() || linear <= 0f) return 0xff000000.toInt()
        val r = quantizeSrgbChannel(0.88f * linear, x, y)
        val g = quantizeSrgbChannel(0.94f * linear, x, y)
        val b = quantizeSrgbChannel(linear, x, y)
        return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    internal fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Pure JVM fine matte architectural surface modulation along depth [zMeters]:
     * - Ceiling: serene matte micro-texture (`0.910..1.000` near screen, damping to `0.970..1.000`
     *   at far grazing angles — zero stripes, zero moiré).
     * - Floor: fine matte auditorium micro-groove (`0.860..1.000` near screen, `4.8 cm` period,
     *   damping smoothly to `0.950..1.000` at far grazing angles).
     */
    internal fun architecturalRibModulation(
        zMeters: Float,
        depthMeters: Float,
        ceiling: Boolean,
    ): Float {
        val safeZ = zMeters.coerceIn(0f, depthMeters.coerceAtLeast(0.1f))
        val pitch = if (ceiling) CEILING_PITCH_METERS else FLOOR_PITCH_METERS
        val cycle = safeZ / pitch
        val phi = (2.0 * PI * cycle).toFloat()
        // Smooth C∞ fine architectural micro-groove profile — zero staircase, zero zebra striping.
        val wave = 0.5f + 0.5f * (0.84f * cos(phi) + 0.16f * cos(2f * phi - 0.25f))

        // Smooth depth-dependent anti-moiré attenuation: crisp tactility near screen, calm matte far.
        val farFade = smooth((safeZ - 2.2f) / 8.5f)
        val contrastScale = 1f - farFade * (if (ceiling) 0.68f else 0.65f)
        val baseAmplitude = if (ceiling) 0.084f else 0.132f
        val effectiveAmplitude = baseAmplitude * contrastScale

        // Ultra-subtle organic micro-variation (<= 0.7%) to prevent digital sterility.
        val organicAmp = (if (ceiling) 0.005f else 0.007f) * (1f - 0.55f * farFade)
        val organic = 1f - organicAmp * (0.5f - 0.5f * sin(cycle * 1.618f) * cos(cycle * 0.37f))

        val minFloor = if (ceiling) 0.91f else 0.86f
        return ((1f - effectiveAmplitude * (1f - wave)) * organic).coerceIn(minFloor, 1f)
    }

    // Each of the 12 dynamic strips shares this wide (SPAN = 6 -> 7.0 m) high-precision footprint.
    private fun strip(ceiling: Boolean): Bitmap {
        val width = GrandCinemaLightMask.SPAN * 32
        val height = TEXTURE_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val weights = FloatArray(width)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val z = (y + 0.5f) * depth / height
            val zFromScreen = z + room.frontZ - room.screenZ
            GrandCinemaLightMask.row(zFromScreen, weights)
            val relief = architecturalRibModulation(z, depth, ceiling)
            // Restrained shadow bevel right at the screen junction + smooth fade toward back wall.
            val screenBevel = smooth(zFromScreen / 0.16f)
            val backFade = smooth((depth - z) / 3.0f)
            val finish = relief * screenBevel * backFade * if (ceiling) 0.88f else 1.0f
            for (x in weights.indices) {
                val energy = (finish * weights[x]).coerceIn(0f, 1f)
                pixels[y * width + x] = packNeutralPixel(energy, x, y)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    fun surface(ceiling: Boolean, dynamic: Boolean): Bitmap {
        if (dynamic) return strip(ceiling)
        val width = STATIC_WIDTH
        val height = TEXTURE_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val boxW = room.boxHalfWidth
        val x = FloatArray(width) { (2f * it / (width - 1) - 1f) * boxW }
        val across =
            FloatArray(width) {
                // Smooth gentle screen-centered rectangular falloff reaching cleanly to wall creases.
                val normX = abs(x[it]) / (CINEMA_FRAME_WIDTH * 0.5f)
                0.72f + 0.28f * (1f - smooth((normX - 0.55f) / 0.85f))
            }
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val z = depth * row / (height - 1)
            val near = (z - 0.28f).coerceAtLeast(0f) / 2.65f
            val direct = 1f / (1f + near * near)
            val bounce = 0.065f / (1f + z * z / 32f)
            val envelope = smooth((z - 0.08f) / 0.26f) * smooth((depth - z) / 3.0f)
            val relief = architecturalRibModulation(z, depth, ceiling)
            val intensity = envelope * relief * if (ceiling) 0.82f else 1.0f
            for (column in 0 until width) {
                val light = (intensity * (0.90f * direct * direct * across[column] + bounce)).coerceIn(0f, 1f)
                pixels[row * width + column] = packStaticPixel(light, column, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Neutral grayscale broad room-wide Lambertian fill texture (`height = 2048`) reaching cleanly
     * across `[-boxHalfWidth, +boxHalfWidth]` up to the matte side-wall seams so 16:9 and 2.39:1
     * frames alike reveal crisp Apple Vision Pro top/bottom architectural perspective creases.
     */
    fun broadBounceSurface(ceiling: Boolean): Bitmap {
        val width = STATIC_WIDTH
        val height = TEXTURE_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val boxW = room.boxHalfWidth
        val x = FloatArray(width) { (2f * it / (width - 1) - 1f) * boxW }
        val across =
            FloatArray(width) {
                val normX = abs(x[it]) / boxW
                // Gentle cosine-like broad horizontal spread retaining ~62% illumination right to the wall seam
                0.62f + 0.38f * (1f - smooth((normX - 0.15f) / 0.85f))
            }
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val z = depth * row / (height - 1)
            val zFromScreen = (z + room.frontZ - room.screenZ).coerceAtLeast(0f)
            val near = zFromScreen / 3.1f
            val falloff = (1f / (1f + near * near * 1.15f)) * smooth(zFromScreen / 0.16f) * smooth((depth - z) / 3.2f)
            val relief = architecturalRibModulation(z, depth, ceiling)
            val intensity = falloff * relief * if (ceiling) 0.88f else 1.0f
            for (col in 0 until width) {
                val energy = (intensity * across[col]).coerceIn(0f, 1f)
                pixels[row * width + col] = packNeutralPixel(energy, col, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Undecorated ultra-dark matte architectural side wall falloff texture:
     * - Column 0 sits at the screen front wall (`z = frontZ`), column `W-1` at `backZ`.
     * - Catches only a whisper-soft screen corner glow over the first ~4.5 m and decays cleanly
     *   into pure `#000000` so the ceiling-wall & floor-wall perspective creases read crisply.
     */
    fun sideWallSurface(dynamic: Boolean): Bitmap {
        val width = SIDE_WALL_WIDTH
        val height = SIDE_WALL_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        val depth = room.backZ - room.frontZ
        val wallHeight = room.ceilingY - room.floorY
        val screenCenterH = room.screenY - room.floorY
        val halfScreenH = CINEMA_FRAME_HEIGHT * 0.5f
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            // Top bitmap row maps to v=1 (ceilingY); bottom row maps to v=0 (floorY)
            val yFromFloor = wallHeight * (1f - row.toFloat() / (height - 1))
            val verticalDist = (abs(yFromFloor - screenCenterH) - halfScreenH * 0.65f).coerceAtLeast(0f)
            val verticalProfile = 1f - 0.42f * smooth(verticalDist / (wallHeight * 0.45f))
            // Soft corner shadow kiss right at ceiling & floor seams so architectural crease reads crisply
            val seamSoft = 0.78f + 0.22f * smooth(minOf(yFromFloor, wallHeight - yFromFloor) / 0.45f)
            for (col in 0 until width) {
                val z = depth * col / (width - 1)
                val zFromScreen = (z + room.frontZ - room.screenZ).coerceAtLeast(0f)
                val near = zFromScreen / 2.4f
                val depthFalloff = (1f / (1f + near * near * 1.45f)) * smooth(zFromScreen / 0.14f) * smooth((depth - z) / 4.5f)
                val energy = (depthFalloff * verticalProfile * seamSoft).coerceIn(0f, 1f)
                pixels[row * width + col] =
                    if (dynamic) packNeutralPixel(energy, col, row) else packStaticPixel(energy, col, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
