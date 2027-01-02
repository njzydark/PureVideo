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
 * Apple Vision Pro differentiated dark architectural materials (`avp_00.5` / `avp_20.5`):
 * - **Ceiling (`16 cm` pitch, `0.86..1.00` → `~0.93..1.00`)**: refined fine acoustic micro-louver
 *   weave (`14%` subtle relief) above Nyquist on PICO Spatial SDK `6.3.4`'s isotropic mipmap sampler.
 * - **Floor (`15 cm` pitch, `0.955..1.00` → `~0.98..1.00`)**: near-smooth matte velvet auditorium
 *   floor (`4.5%` whisper-soft relief + faint matte grain), differentiating floor from ceiling so
 *   the hall never looks like copy-pasted stripes.
 * - **Semi-elliptical canopy envelope (`6` mirrored symmetric `128 × 1024` `ADD` strips)**:
 *   each dynamic strip pixel evaluates `ellipticalCanopyEnvelope(xWorld, zFromScreen)` at exact
 *   world coordinates, yielding an organic rounded Vision Pro ceiling/floor halo with 0 seams and
 *   ~8 MB total GPU mipmapped footprint.
 * - **Soft curved side-curtain wing mask (`64 × 128`)**: smooth 4-edge falloff peaking at `~0.86`
 *   linear so `sideWallBounce * CINEMA_SIDE_WING_LIGHT_GAIN (0.24)` casts an ultra-restrained
 *   `rgb(10..16)` post-tonemap dark charcoal frame on bright scenes and exact `#000000` on black.
 * - **Zero 8-bit dark contour banding**: deterministic `±0.4 / 255` triangular interleaved-gradient-
 *   noise dither before 8-bit quantization while keeping pure `0 -> #000000` untouched.
 */
internal object GrandCinemaTextures {
    internal const val DYNAMIC_WIDTH = GrandCinemaLightMask.SPAN * 16 // 128 px (stride = 16)
    internal const val DYNAMIC_SYMMETRIC_PAIRS = ROOM_ZONES / 2 // 6 mirrored left/right pairs
    internal const val STATIC_WIDTH = 256
    internal const val TEXTURE_HEIGHT = 1024
    internal const val SIDE_WING_WIDTH = 64
    internal const val SIDE_WING_HEIGHT = 128
    internal const val CEILING_PITCH_METERS = 0.16f
    internal const val FLOOR_PITCH_METERS = 0.15f

    /** Exact canonical world-space X coordinate for texel [x] on dynamic strip [stripIndex] (`0..11`). */
    internal fun stripWorldX(
        stripIndex: Int,
        x: Int,
        width: Int = DYNAMIC_WIDTH,
    ): Float {
        val pitch = CINEMA_FRAME_WIDTH / ROOM_ZONES
        val xCenter = (stripIndex + 0.5f - ROOM_ZONES * 0.5f) * pitch
        val u = (x + 0.5f) / width.coerceAtLeast(1)
        return xCenter + (u - 0.5f) * GrandCinemaLightMask.SPAN * pitch
    }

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
     * Pure JVM Vision Pro differentiated velvet architectural micro-texture along depth [zMeters]:
     * - Ceiling (`16 cm` period): `0.86..1.00` (`14%` subtle acoustic louver weave), damping to `~0.93..1.00`.
     * - Floor (`15 cm` period): `0.955..1.00` (`4.5%` near-smooth matte velvet ground), damping to `~0.98..1.00`.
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
        val asym = 0.86f * cos(phi - 0.35f) + 0.14f * sin(2f * phi - 0.15f)
        // Exact analytical bounds of `asym` are [-0.828965, +0.956760] (span 1.785725).
        val rawWave = ((asym + 0.828965f) / 1.785725f).coerceIn(0f, 1f)

        val farFade = smooth((safeZ - 5.0f) / 10.0f)
        val contrastScale = 1f - farFade * (if (ceiling) 0.50f else 0.55f)
        val baseAmplitude = if (ceiling) 0.14f else 0.045f
        val effectiveAmplitude = baseAmplitude * contrastScale

        // Ultra-subtle organic/matte micro-variation avoiding sterile repetition
        val organicAmp = (if (ceiling) 0.005f else 0.003f) * (1f - 0.50f * farFade)
        val organic = 1f - organicAmp * (0.5f - 0.5f * sin(cycle * 1.618f) * cos(cycle * 0.37f))

        val minFloor = if (ceiling) 0.86f else 0.955f
        return ((1f - effectiveAmplitude * (1f - rawWave)) * organic).coerceIn(minFloor, 1f)
    }

    /**
     * Focused near-screen GGX-inspired grazing specular sheen band for the matte velvet floor
     * (`peakZ = 0.65 m`, `tail = 3.2 m`): keeps uniform scenes naturally deeper than the ceiling
     * ("ceiling brighter, floor deeper"), while letting bright bottom-edge highlights & credits
     * cast a crisp silky specular pool directly beneath the screen edge.
     */
    internal fun floorGrazingSpecular(zFromScreen: Float): Float {
        if (zFromScreen <= 0f) return 0f
        val peakZ = 0.65f
        val u = zFromScreen / peakZ
        val lobe = u * exp(1f - u)
        val tail = exp(-(zFromScreen / 3.2f).pow(2f))
        return (0.15f * lobe * tail).coerceIn(0f, 0.20f)
    }

    /**
     * Generates the 6 left-half symmetric `128 × 1024` dynamic strip bitmaps (`stripIndex = 0..5`)
     * with per-pixel exact [GrandCinemaLightMask.ellipticalCanopyEnvelope] modulation. Right-half
     * strips (`11..6`) reuse these exact bitmaps on horizontally mirrored UV geometry for bit-exact
     * left/right symmetry and 0 vertical seams.
     */
    fun dynamicStrips(ceiling: Boolean): List<Bitmap> =
        List(DYNAMIC_SYMMETRIC_PAIRS) { stripIndex -> strip(ceiling = ceiling, stripIndex = stripIndex) }

    private fun strip(ceiling: Boolean, stripIndex: Int): Bitmap {
        val width = DYNAMIC_WIDTH
        val height = TEXTURE_HEIGHT
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f)
        val depth = room.backZ - room.frontZ
        val weights = FloatArray(width)
        val xWorlds = FloatArray(width) { x -> stripWorldX(stripIndex, x, width) }
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val z = (y + 0.5f) * depth / height
            val zFromScreen = z + room.frontZ - room.screenZ
            GrandCinemaLightMask.row(zFromScreen, weights)
            val areaTotal = GrandCinemaLightMask.totalEnergyAtDepth(zFromScreen)
            val rib = architecturalRibModulation(z, depth, ceiling)
            val screenBevel = smooth((zFromScreen - 0.01f) / 0.06f)
            val backFade = smooth((depth - z) / 2.8f)
            val ggxRatio =
                if (!ceiling && areaTotal > 1e-5f) floorGrazingSpecular(zFromScreen) / areaTotal
                else 0f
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
                val canopy = GrandCinemaLightMask.ellipticalCanopyEnvelope(xWorlds[x], zFromScreen)
                if (canopy <= 1e-6f) {
                    pixels[y * width + x] = 0xff000000.toInt()
                    continue
                }
                val matteGrain =
                    if (ceiling) 1f
                    else 1f - 0.005f * interleavedGradientNoise(x + stripIndex * 13, y)
                val energy = (baseWeight * rowFinish * canopy * matteGrain).coerceIn(0f, 1f)
                pixels[y * width + x] = packNeutralPixel(energy, x, y)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Soft 4-edge feathered mask (`64 × 128`) for the ultra-subtle curved charcoal side curtain
     * wings: `u = 0` hugs the screen side bezel, `u -> 1` dissolves smoothly into `#000000` over
     * `4.6 m` depth (`2.4 m` open outward flare), and `v` feathers softly at floor & ceiling junctions
     * with zero hard polygon creases. Linear peak `~0.86` utilizes full 8-bit texture precision while
     * pairing with `sideWallBounce (0.18) * CINEMA_SIDE_WING_LIGHT_GAIN (0.24)` for restrained
     * `rgb(10..16)` post-tonemap dark charcoal contours on bright scenes and exact `#000000` on black.
     */
    fun sideWingMask(): Bitmap {
        val width = SIDE_WING_WIDTH
        val height = SIDE_WING_HEIGHT
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val v = (y + 0.5f) / height
            val verticalFeather = smooth(v / 0.14f) * smooth((1f - v) / 0.14f)
            val verticalVelvet = 0.96f + 0.04f * sin(v * PI.toFloat())
            for (x in 0 until width) {
                val u = (x + 0.5f) / width
                val frontRamp = smooth((u - 0.01f) / 0.07f)
                val depthDecay = exp(-(u / 0.48f).pow(1.55f))
                val tailCut = 1f - smooth((u - 0.65f) / 0.35f)
                val energy = (0.92f * frontRamp * depthDecay * tailCut * verticalFeather * verticalVelvet).coerceIn(0f, 1f)
                pixels[y * width + x] = packNeutralPixel(energy, x, y)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Static cinema surface (`256 × 1024`): shares the exact same differentiated ceiling/floor
     * velvet texture, semi-elliptical canopy envelope, GGX near-screen floor sheen, and smooth
     * fade into pure `#000000` (zero grey-box wash).
     */
    fun surface(
        ceiling: Boolean,
        dynamic: Boolean,
        geometry: GrandCinemaRoomGeometry = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f),
    ): Bitmap {
        if (dynamic) return strip(ceiling = ceiling, stripIndex = DYNAMIC_SYMMETRIC_PAIRS - 1)
        val width = STATIC_WIDTH
        val height = TEXTURE_HEIGHT
        val depth = geometry.backZ - geometry.frontZ
        val halfRoomW = geometry.halfRoomWidth
        val pixels = IntArray(width * height)
        for (row in 0 until height) {
            val z = (row + 0.5f) * depth / height
            val zFromScreen = z + geometry.frontZ - geometry.screenZ
            val areaTotal = GrandCinemaLightMask.totalEnergyAtDepth(zFromScreen)
            val ggx = if (ceiling) 0f else floorGrazingSpecular(zFromScreen)
            val screenBevel = smooth((zFromScreen - 0.01f) / 0.06f)
            val backFade = smooth((depth - z) / 2.8f)
            val rib = architecturalRibModulation(z, depth, ceiling)
            val rowEnergy =
                (if (ceiling) areaTotal * 0.94f else areaTotal * 0.88f + ggx) * rib * screenBevel * backFade
            for (col in 0 until width) {
                if (rowEnergy <= 1e-6f) {
                    pixels[row * width + col] = 0xff000000.toInt()
                    continue
                }
                val wx = (2f * col / (width - 1) - 1f) * halfRoomW
                val canopy = GrandCinemaLightMask.ellipticalCanopyEnvelope(wx, zFromScreen)
                val outerEdgeFade = 1f - smooth((abs(wx) - halfRoomW * 0.72f) / (halfRoomW * 0.26f))
                val combined = canopy * outerEdgeFade
                if (combined <= 1e-6f) {
                    pixels[row * width + col] = 0xff000000.toInt()
                    continue
                }
                val light = (rowEnergy * combined).coerceIn(0f, 1f)
                pixels[row * width + col] = packStaticPixel(light, col, row)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
