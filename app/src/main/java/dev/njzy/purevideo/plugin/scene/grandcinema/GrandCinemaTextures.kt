package dev.njzy.purevideo.plugin.scene.grandcinema

import android.graphics.Bitmap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Upload as SRGB with mipmaps and map bitmap row zero to the screen wall.
 *
 * Nyquist-safe Apple Cinema dark architectural optics calibrated for PICO Spatial SDK `6.3.4`'s
 * isotropic `LINEAR_MIPMAP_LINEAR` sampler (no hardware anisotropy exposed):
 * - Depth resolution `TEXTURE_HEIGHT = 1024` (~`1.36 cm/texel` over `13.9 m`, ~9–11 texels/groove),
 *   keeping the GPU one full mip level sharper at `12°` grazing angles than `2048px` while staying
 *   silky smooth with zero 4-texel jagged stair-stepping.
 * - **Ceiling (`15 cm` pitch, `0.56..1.00` → `0.80..1.00`)**: asymmetric screen-facing acoustic
 *   rib micro-bevel (~4–5 screen pixels/period at Middle seat), crisp above Nyquist with zero moiré.
 * - **Floor (`12 cm` pitch, `0.64..1.00` → `0.84..1.00`)**: asymmetric screen-facing architectural
 *   micro-groove (~3.8 screen pixels/period), with **100%** of both diffuse bounce and near-screen
 *   GGX grazing sheen modulated by the groove relief (zero unmodulated flat grey wash).
 * - **Zero 8-bit dark contour banding**: deterministic `±0.4 / 255` triangular interleaved-gradient-
 *   noise dither before 8-bit quantization while keeping pure `0 -> #000000` untouched.
 */
internal object GrandCinemaTextures {
    internal const val DYNAMIC_WIDTH = GrandCinemaLightMask.SPAN * 32 // 192 px
    internal const val STATIC_WIDTH = 256
    internal const val TEXTURE_HEIGHT = 1024
    internal const val CEILING_PITCH_METERS = 0.15f
    internal const val FLOOR_PITCH_METERS = 0.12f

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
        val r = quantizeSrgbChannel(0.90f * linear, x, y)
        val g = quantizeSrgbChannel(0.95f * linear, x, y)
        val b = quantizeSrgbChannel(linear, x, y)
        return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    internal fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Pure JVM Nyquist-safe asymmetric architectural directional micro-bevel along depth [zMeters]:
     * - Ceiling (`15 cm` period): `0.56..1.00` near screen, damping smoothly to `0.80..1.00` far.
     * - Floor (`12 cm` period): `0.64..1.00` near screen, damping smoothly to `0.84..1.00` far.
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
        // Smooth C∞ asymmetric screen-facing micro-bevel: luminous front shoulder facing `-z`,
        // shadowed recessed architectural groove behind — zero stair-step aliasing.
        val asym = 0.70f * cos(phi - 0.54f) + 0.24f * sin(2f * phi - 0.22f) + 0.06f * cos(3f * phi)
        // Exact analytical bounds of `asym` are [-0.717021, +0.885346] (span 1.602367).
        val rawWave = ((asym + 0.717021f) / 1.602367f).coerceIn(0f, 1f)

        val farFade = smooth((safeZ - 2.2f) / 6.0f)
        val contrastScale = 1f - farFade * (if (ceiling) 0.55f else 0.56f)
        val baseAmplitude = if (ceiling) 0.436f else 0.356f
        val effectiveAmplitude = baseAmplitude * contrastScale

        // Subtle organic groove-to-groove variation (<= 1.0%) avoiding robotic repetition
        val organicAmp = 0.010f * (1f - 0.50f * farFade)
        val organic = 1f - organicAmp * (0.5f - 0.5f * sin(cycle * 1.618f) * cos(cycle * 0.37f))

        val minFloor = if (ceiling) 0.56f else 0.64f
        return ((1f - effectiveAmplitude * (1f - rawWave)) * organic).coerceIn(minFloor, 1f)
    }

    /**
     * Near-screen GGX-inspired grazing specular sheen band for the auditorium floor (`0.12..2.0 m`
     * ahead of the bottom edge of the screen), catching rich screen-bottom color reflections along
     * the screen-facing architectural micro-bevels while decaying rapidly to zero toward the seats.
     */
    internal fun floorGrazingSpecular(zFromScreen: Float): Float {
        if (zFromScreen <= 0f) return 0f
        val peakZ = 0.45f
        val u = zFromScreen / peakZ
        val lobe = u * exp(1f - u)
        val tail = exp(-(zFromScreen / 1.85f).pow(2f))
        return (0.24f * lobe * tail).coerceIn(0f, 0.30f)
    }

    // Each of the 12 dynamic strips shares this Nyquist-safe 192×1024 mipmapped architectural finish.
    private fun strip(ceiling: Boolean): Bitmap {
        val width = DYNAMIC_WIDTH
        val height = TEXTURE_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f)
        val depth = room.backZ - room.frontZ
        val weights = FloatArray(width)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val z = (y + 0.5f) * depth / height
            val zFromScreen = z + room.frontZ - room.screenZ
            GrandCinemaLightMask.row(zFromScreen, weights)
            val areaTotal = GrandCinemaLightMask.totalEnergyAtDepth(zFromScreen)
            val rib = architecturalRibModulation(z, depth, ceiling)
            val screenBevel =
                if (ceiling) smooth((zFromScreen - 0.04f) / 0.14f)
                else smooth((zFromScreen - 0.02f) / 0.11f)
            val backFade = smooth((depth - z) / 2.2f)
            val ggxRatio =
                if (!ceiling && areaTotal > 1e-5f) floorGrazingSpecular(zFromScreen) / areaTotal
                else 0f
            // 100% of both diffuse bounce and GGX grazing floor sheen ride the architectural ribs.
            val surfaceGain =
                if (ceiling) 0.94f * rib
                else (0.88f + ggxRatio) * rib
            val rowFinish = surfaceGain * screenBevel * backFade

            for (x in 0 until width) {
                val baseWeight = weights[x]
                if (baseWeight <= 1e-6f) {
                    pixels[y * width + x] = 0xff000000.toInt()
                    continue
                }
                val energy = (baseWeight * rowFinish).coerceIn(0f, 1f)
                pixels[y * width + x] = packNeutralPixel(energy, x, y)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Static cinema surface (`256 × 1024`): shares the exact same Nyquist-safe asymmetric ribs,
     * tight velvet depth decay, GGX near-screen floor sheen, and smooth horizontal roll-off
     * outside screen width into pure `#000000` (zero grey-box wash).
     */
    fun surface(
        ceiling: Boolean,
        dynamic: Boolean,
        geometry: GrandCinemaRoomGeometry = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f),
    ): Bitmap {
        if (dynamic) return strip(ceiling)
        val width = STATIC_WIDTH
        val height = TEXTURE_HEIGHT
        val depth = geometry.backZ - geometry.frontZ
        val halfRoomW = geometry.halfRoomWidth
        val halfScreenW = geometry.screenWidth * 0.5f
        val across =
            FloatArray(width) { col ->
                val wx = abs((2f * col / (width - 1) - 1f) * halfRoomW)
                1f - smooth((wx - halfScreenW * 0.72f) / (halfScreenW * 0.52f))
            }
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val z = (row + 0.5f) * depth / height
            val zFromScreen = z + geometry.frontZ - geometry.screenZ
            val areaTotal = GrandCinemaLightMask.totalEnergyAtDepth(zFromScreen)
            val ggx = if (ceiling) 0f else floorGrazingSpecular(zFromScreen)
            val screenBevel =
                if (ceiling) smooth((zFromScreen - 0.04f) / 0.14f)
                else smooth((zFromScreen - 0.02f) / 0.11f)
            val backFade = smooth((depth - z) / 2.2f)
            val rib = architecturalRibModulation(z, depth, ceiling)
            val rowEnergy =
                (if (ceiling) areaTotal * 0.94f else areaTotal * 0.88f + ggx) * rib * screenBevel * backFade
            for (col in 0 until width) {
                val horiz = across[col]
                if (horiz <= 1e-5f || rowEnergy <= 1e-6f) {
                    pixels[row * width + col] = 0xff000000.toInt()
                    continue
                }
                val light = (rowEnergy * horiz).coerceIn(0f, 1f)
                pixels[row * width + col] = packStaticPixel(light, col, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
