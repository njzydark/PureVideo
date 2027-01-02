package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaTexturesTest {
    @Test
    fun highPrecisionDepthResolutionAndPitchMatchAppleTvCinemaSilkyMatte() {
        assertEquals(2048, GrandCinemaTextures.TEXTURE_HEIGHT)
        assertTrue(GrandCinemaTextures.CEILING_PITCH_METERS in 0.055f..0.075f)
        assertTrue(GrandCinemaTextures.FLOOR_PITCH_METERS in 0.040f..0.055f)
    }

    @Test
    fun architecturalRibModulation_isSilkyMatteWithZeroCoarseStripes() {
        val depth = 16.1f
        val step = depth / GrandCinemaTextures.TEXTURE_HEIGHT

        var ceilMin = Float.POSITIVE_INFINITY
        var ceilMax = Float.NEGATIVE_INFINITY
        var floorMin = Float.POSITIVE_INFINITY
        var floorMax = Float.NEGATIVE_INFINITY
        var prevCeil = GrandCinemaTextures.architecturalRibModulation(0f, depth, ceiling = true)
        var prevFloor = GrandCinemaTextures.architecturalRibModulation(0f, depth, ceiling = false)

        for (i in 1 until GrandCinemaTextures.TEXTURE_HEIGHT) {
            val z = (i + 0.5f) * step
            val c = GrandCinemaTextures.architecturalRibModulation(z, depth, ceiling = true)
            val f = GrandCinemaTextures.architecturalRibModulation(z, depth, ceiling = false)
            ceilMin = minOf(ceilMin, c)
            ceilMax = maxOf(ceilMax, c)
            floorMin = minOf(floorMin, f)
            floorMax = maxOf(floorMax, f)

            // Completely silky per-texel transition (no zebra blinds or harsh steps)
            assertTrue("Ceiling step too harsh at i=$i: delta=${abs(c - prevCeil)}", abs(c - prevCeil) < 0.045f)
            assertTrue("Floor step too harsh at i=$i: delta=${abs(f - prevFloor)}", abs(f - prevFloor) < 0.075f)
            prevCeil = c
            prevFloor = f
        }

        // Ceiling: serene matte micro-texture 0.91..1.00 near screen
        assertTrue("Ceiling min $ceilMin out of [0.91, 0.94]", ceilMin in 0.91f..0.94f)
        assertTrue("Ceiling max $ceilMax should reach >= 0.995", ceilMax >= 0.995f)

        // Floor: fine matte auditorium micro-groove 0.86..1.00 near screen
        assertTrue("Floor min $floorMin out of [0.86, 0.90]", floorMin in 0.86f..0.90f)
        assertTrue("Floor max $floorMax should reach >= 0.995", floorMax >= 0.995f)
    }

    @Test
    fun antiMoireDamping_attenuatesMicroTextureSmoothlyAtFarGrazingDepths() {
        val depth = 16.1f
        fun rangeAt(zStart: Float, zEnd: Float, ceiling: Boolean): Pair<Float, Float> {
            var lo = Float.POSITIVE_INFINITY
            var hi = Float.NEGATIVE_INFINITY
            var z = zStart
            while (z <= zEnd) {
                val v = GrandCinemaTextures.architecturalRibModulation(z, depth, ceiling)
                lo = minOf(lo, v)
                hi = maxOf(hi, v)
                z += 0.004f
            }
            return lo to hi
        }

        val (nearCeilLo, nearCeilHi) = rangeAt(0.5f, 2.0f, ceiling = true)
        val (farCeilLo, farCeilHi) = rangeAt(11.0f, 13.0f, ceiling = true)
        val nearCeilSpan = nearCeilHi - nearCeilLo
        val farCeilSpan = farCeilHi - farCeilLo
        assertTrue("Far ceiling micro-texture ($farCeilSpan) must damp vs near ($nearCeilSpan)", farCeilSpan < nearCeilSpan * 0.50f)
        assertTrue("Far ceiling floor ($farCeilLo) should settle >= 0.965", farCeilLo >= 0.965f)

        val (nearFloorLo, nearFloorHi) = rangeAt(0.5f, 2.0f, ceiling = false)
        val (farFloorLo, farFloorHi) = rangeAt(11.0f, 13.0f, ceiling = false)
        val nearFloorSpan = nearFloorHi - nearFloorLo
        val farFloorSpan = farFloorHi - farFloorLo
        assertTrue("Far floor micro-texture ($farFloorSpan) must damp vs near ($nearFloorSpan)", farFloorSpan < nearFloorSpan * 0.50f)
        assertTrue("Far floor floor ($farFloorLo) should settle >= 0.945", farFloorLo >= 0.945f)
    }

    @Test
    fun triangularDitherAndQuantization_eliminateDarkBandingWhilePreservingExactBlack() {
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                assertEquals(0, GrandCinemaTextures.quantizeSrgbChannel(0f, x, y))
                assertEquals(0, GrandCinemaTextures.quantizeSrgbChannel(-0.1f, x, y))
                val d = GrandCinemaTextures.triangularDitherLsb(x, y)
                assertTrue("Dither $d out of [-0.4, 0.4]", d in -0.4f..0.4f)
            }
        }
        // Half-integer dark luminance (~29.5 / 255 sRGB) must dither cleanly across both 29 and 30
        val darkSamples = (0 until 64).map { GrandCinemaTextures.quantizeSrgbChannel(0.01246f, it % 8, it / 8) }.toSet()
        assertTrue("Expected triangular dither to span adjacent codes in dark ramp, got $darkSamples", darkSamples.size >= 2)
    }

    @Test
    fun horizontalZoneDiffusionAndLinearToUnlitSrgb_smoothSeamlesslyWithoutCrushingMidtones() {
        assertEquals(0f, linearToUnlitSrgb(0f), 0f)
        assertEquals(0f, linearToUnlitSrgb(-0.5f), 0f)
        assertEquals(0f, linearToUnlitSrgb(Float.NaN), 0f)
        assertEquals(1f, linearToUnlitSrgb(1f), 1e-5f)
        assertEquals(1f, linearToUnlitSrgb(2.5f), 1e-5f)

        // Broad bounce lifts cleanly into sRGB without dark crush
        val broadSrgb = linearToUnlitSrgb(0.18f * CINEMA_BROAD_CEILING_GAIN)
        assertTrue("Expected broad sRGB in [0.18, 0.28], got $broadSrgb", broadSrgb in 0.18f..0.28f)

        // Side wall stays much darker than ceiling/floor so architectural creases stay crisp
        val wallSrgb = linearToUnlitSrgb(0.18f * 0.18f * CINEMA_SIDE_WALL_LIGHT_GAIN)
        val ceilSrgb = linearToUnlitSrgb(0.18f * CINEMA_CEILING_LIGHT_GAIN)
        assertTrue("Side wall ($wallSrgb) must stay subtle vs ceiling ($ceilSrgb)", wallSrgb < ceilSrgb * 0.30f)

        // Horizontal diffusion [0.18, 0.64, 0.18] preserves uniform fields & pure black while feathering isolated peaks
        val uniform = List(ROOM_ZONES) { dev.njzy.purevideo.ui.Rgb(0.3f, 0.2f, 0.1f) }
        val diffusedUniform = diffuseHorizontalZones(uniform)
        for (i in uniform.indices) {
            assertEquals(uniform[i].r, diffusedUniform[i].r, 1e-5f)
            assertEquals(uniform[i].g, diffusedUniform[i].g, 1e-5f)
            assertEquals(uniform[i].b, diffusedUniform[i].b, 1e-5f)
        }
        val spike = List(ROOM_ZONES) { if (it == 3) dev.njzy.purevideo.ui.Rgb(1f, 1f, 1f) else dev.njzy.purevideo.ui.Rgb() }
        val diffusedSpike = diffuseHorizontalZones(spike)
        assertEquals(0.18f, diffusedSpike[2].r, 1e-5f)
        assertEquals(0.64f, diffusedSpike[3].r, 1e-5f)
        assertEquals(0.18f, diffusedSpike[4].r, 1e-5f)
        assertEquals(0f, diffusedSpike[8].r, 1e-6f)
    }
}
