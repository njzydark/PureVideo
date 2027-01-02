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
 * Apple Cinema minimalist dark-space architectural optics (`384 × 2048` high-precision 2D finish):
 * - Eliminates both coarse blinds AND flat "plastic CG grey" by combining:
 *   1. **Floor (luxury dark acoustic micro-bevel flooring)**:
 *      - Asymmetric screen-facing architectural micro-bevel (`4.4 cm` period, `0.80..1.00` near
 *        screen, smooth depth anti-moiré damping to `0.94..1.00`) so grazing light reveals subtle
 *        tactile 3D grooves facing the screen.
 *      - Seamless periodic 2D deterministic acoustic fabric/micro-grain (`±6%` X+Z dual-axis
 *        micro-weave + subtle lateral panel breathing) aligned pixel-for-pixel across overlapping
 *        additive strips (`period = STRIP_STRIDE = 64` texels).
 *      - Near-screen GGX grazing specular-diffuse reflection pool (`0.12..2.0 m` ahead of bottom
 *        edge) that catches vivid screen colors while fading swiftly into pure velvet `#000000`
 *        well before the viewer's feet (`floorFar ≈ 0..2/255`).
 *   2. **Ceiling (quiet matte acoustic dark ceiling)**:
 *      - Crisp `0..0.14 m` architectural shadow reveal right above the screen top edge.
 *      - Calmer fine matte acoustic micro-texture (`6.2 cm` period, `0.88..1.00` near screen) +
 *        restrained 2D matte micro-grain (`±4%`), fading smoothly into pure velvet `#000000`.
 *   3. **Zero 8-bit dark contour banding**: triangular interleaved-gradient-noise dither
 *      (`±0.4 / 255`) before 8-bit quantization while preserving exact `0 -> #000000`.
 */
internal object GrandCinemaTextures {
    internal const val STRIP_STRIDE = 64
    internal const val DYNAMIC_WIDTH = GrandCinemaLightMask.SPAN * STRIP_STRIDE // 384 px
    internal const val STATIC_WIDTH = 384
    internal const val TEXTURE_HEIGHT = 2048
    internal const val CEILING_PITCH_METERS = 0.060f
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
        val r = quantizeSrgbChannel(0.90f * linear, x, y)
        val g = quantizeSrgbChannel(0.95f * linear, x, y)
        val b = quantizeSrgbChannel(linear, x, y)
        return 0xff000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    internal fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun hash2D(ix: Int, iy: Int, periodX: Int): Float {
        val wx = ((ix % periodX) + periodX) % periodX
        var h = wx * 374761393 + iy * 668265263 + 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return ((h and 0x7fffffff).toFloat() / 0x7fffffff.toFloat())
    }

    /** Tileable smooth 2D value noise periodic along X with [periodX] grid cells. */
    private fun tileableValueNoise(fx: Float, fy: Float, periodX: Int): Float {
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val tx = smooth(fx - x0)
        val ty = smooth(fy - y0)
        val n00 = hash2D(x0, y0, periodX)
        val n10 = hash2D(x0 + 1, y0, periodX)
        val n01 = hash2D(x0, y0 + 1, periodX)
        val n11 = hash2D(x0 + 1, y0 + 1, periodX)
        val nx0 = n00 + (n10 - n00) * tx
        val nx1 = n01 + (n11 - n01) * tx
        return nx0 + (nx1 - nx0) * ty
    }

    /**
     * Pure JVM 1D architectural directional micro-bevel profile along depth [zMeters]:
     * - Ceiling (`6.0 cm` period): crisp refined asymmetric screen-facing acoustic slat micro-groove
     *   (`0.76..1.00` near screen, damping smoothly at far grazing angles — finer than PR #6's coarse
     *   blinds while preserving unmistakably tactile dark architectural depth).
     * - Floor (`4.8 cm` period): tactile asymmetric screen-facing architectural micro-groove
     *   (`0.80..1.00` near screen, smoothly anti-moiré damped at far grazing angles).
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
        // Asymmetric C∞ screen-facing micro-bevel on BOTH ceiling and floor: bright front shoulder
        // facing the screen (-z), shadowed recessed acoustic micro-groove behind.
        val asym = 0.70f * cos(phi - 0.54f) + 0.24f * sin(2f * phi - 0.22f) + 0.06f * cos(3f * phi)
        val rawWave = ((asym + 0.94f) / 1.88f).coerceIn(0f, 1f)

        val farFade = smooth((safeZ - 2.4f) / 6.0f)
        val contrastScale = 1f - farFade * (if (ceiling) 0.55f else 0.58f)
        val baseAmplitude = if (ceiling) 0.232f else 0.192f
        val effectiveAmplitude = baseAmplitude * contrastScale

        val organicAmp = (if (ceiling) 0.010f else 0.012f) * (1f - 0.50f * farFade)
        val organic = 1f - organicAmp * (0.5f - 0.5f * sin(cycle * 1.618f) * cos(cycle * 0.37f))

        val minFloor = if (ceiling) 0.76f else 0.80f
        return ((1f - effectiveAmplitude * (1f - rawWave)) * organic).coerceIn(minFloor, 1f)
    }

    /**
     * Pure JVM 2D periodic acoustic micro-grain & subtle lateral seam texture (`±6%` floor,
     * `±4%` ceiling) aligned seamlessly across all `SPAN = 6` overlapping strips (`period = STRIP_STRIDE`).
     */
    internal fun microGrain2D(
        xTexel: Int,
        zMeters: Float,
        ceiling: Boolean,
    ): Float {
        val uStride = ((xTexel % STRIP_STRIDE) + STRIP_STRIDE) % STRIP_STRIDE
        val uFrac = uStride.toFloat() / STRIP_STRIDE.toFloat() // [0, 1) periodic per 1.30 m strip pitch
        // Two octaves of tileable 2D value noise (coarse ~8 cm acoustic felt + fine ~2.5 cm grain)
        val coarse = tileableValueNoise(uFrac * 16f, zMeters * 12f, periodX = 16)
        val fine = tileableValueNoise(uFrac * 32f, zMeters * 38f, periodX = 32)
        val centeredGrain = (0.45f * coarse + 0.55f * fine) * 2f - 1f // [-1, +1]

        // Ultra-subtle lateral architectural acoustic panel breathing (periodic over 1.30 m)
        val lateralSeam = cos(2.0 * PI * uFrac).toFloat() * 0.22f

        val farFade = smooth((zMeters - 1.8f) / 6.2f)
        val grainAmp = (if (ceiling) 0.040f else 0.062f) * (1f - 0.50f * farFade)
        return (1f + grainAmp * (centeredGrain * 0.84f + lateralSeam * 0.16f)).coerceIn(0.88f, 1.08f)
    }

    /**
     * Near-screen GGX-inspired grazing specular sheen band for the auditorium floor (`0.12..2.0 m`
     * ahead of the bottom edge of the screen), catching rich screen-bottom color reflections while
     * decaying rapidly to zero well before the seats.
     */
    internal fun floorGrazingSpecular(zFromScreen: Float): Float {
        if (zFromScreen <= 0f) return 0f
        val peakZ = 0.45f
        val u = zFromScreen / peakZ
        val lobe = u * exp(1f - u)
        val tail = exp(-(zFromScreen / 1.85f).pow(2f))
        return (0.24f * lobe * tail).coerceIn(0f, 0.30f)
    }

    // Each of the 12 dynamic strips shares this 384×2048 mipmapped 2D architectural finish.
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

            for (x in 0 until width) {
                val baseWeight = weights[x]
                if (baseWeight <= 1e-6f) {
                    pixels[y * width + x] = 0xff000000.toInt()
                    continue
                }
                val finish2D = (rib * microGrain2D(x, z, ceiling)).coerceIn(0.70f, 1.06f)
                val surfaceGain =
                    if (ceiling) {
                        0.92f * finish2D
                    } else {
                        // Diffuse micro-textured acoustic floor + grazing GGX sheen riding 45% of micro-bevel
                        0.86f * finish2D + ggxRatio * (0.55f + 0.45f * finish2D)
                    }
                val energy = (baseWeight * surfaceGain * screenBevel * backFade).coerceIn(0f, 1f)
                pixels[y * width + x] = packNeutralPixel(energy, x, y)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Static cinema surface (`384 × 2048`): uses the exact same tight velvet depth decay, GGX
     * near-screen floor sheen, 2D tactile architectural micro-texture, and smooth horizontal
     * roll-off outside screen width into pure `#000000` (zero grey-box wash).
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
                // Smooth horizontal roll-off outside active screen edges straight into pure velvet black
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
            for (col in 0 until width) {
                val horiz = across[col]
                if (horiz <= 1e-5f || (areaTotal <= 1e-6f && ggx <= 1e-6f)) {
                    pixels[row * width + col] = 0xff000000.toInt()
                    continue
                }
                val finish2D = (rib * microGrain2D(col, z, ceiling)).coerceIn(0.70f, 1.06f)
                val baseEnergy =
                    if (ceiling) {
                        areaTotal * 0.92f * finish2D
                    } else {
                        areaTotal * 0.86f * finish2D + ggx * (0.55f + 0.45f * finish2D)
                    }
                val light = (baseEnergy * horiz * screenBevel * backFade).coerceIn(0f, 1f)
                pixels[row * width + col] = packStaticPixel(light, col, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
