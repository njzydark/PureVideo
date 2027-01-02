package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaTexturesTest {
    @Test
    fun highPrecision2DResolutionAndPitchMatchAppleCinemaFinish() {
        assertEquals(2048, GrandCinemaTextures.TEXTURE_HEIGHT)
        assertEquals(384, GrandCinemaTextures.DYNAMIC_WIDTH)
        assertEquals(384, GrandCinemaTextures.STATIC_WIDTH)
        assertEquals(GrandCinemaLightMask.SPAN * GrandCinemaTextures.STRIP_STRIDE, GrandCinemaTextures.DYNAMIC_WIDTH)
        assertTrue(GrandCinemaTextures.CEILING_PITCH_METERS in 0.055f..0.070f)
        assertTrue(GrandCinemaTextures.FLOOR_PITCH_METERS in 0.040f..0.050f)
    }

    @Test
    fun architecturalRibModulation_providesAsymmetricFloorBevelAndQuietMatteCeiling() {
        val depth = 13.9f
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

            // Smooth C∞ profile with zero harsh stair-step aliasing
            assertTrue("Ceiling step too harsh at i=$i: delta=${abs(c - prevCeil)}", abs(c - prevCeil) < 0.14f)
            assertTrue("Floor step too harsh at i=$i: delta=${abs(f - prevFloor)}", abs(f - prevFloor) < 0.14f)
            prevCeil = c
            prevFloor = f
        }

        // Ceiling: refined asymmetric architectural acoustic groove 0.76..1.00 near screen
        assertTrue("Ceiling min $ceilMin out of [0.76, 0.80]", ceilMin in 0.76f..0.80f)
        assertTrue("Ceiling max $ceilMax should reach >= 0.99", ceilMax >= 0.99f)

        // Floor: tactile asymmetric micro-bevel 0.80..1.00 near screen
        assertTrue("Floor min $floorMin out of [0.80, 0.84]", floorMin in 0.80f..0.84f)
        assertTrue("Floor max $floorMax should reach >= 0.99", floorMax >= 0.99f)
    }

    @Test
    fun antiMoireDampingAndPeriodic2DGrainAndGgxFloorSheenArePhysicallyConsistent() {
        val depth = 13.9f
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

        val (nearCeilLo, nearCeilHi) = rangeAt(0.4f, 1.8f, ceiling = true)
        val (farCeilLo, farCeilHi) = rangeAt(8.5f, 10.5f, ceiling = true)
        assertTrue("Far ceiling must damp vs near", (farCeilHi - farCeilLo) < (nearCeilHi - nearCeilLo) * 0.55f)
        assertTrue("Far ceiling settles >= 0.88, got $farCeilLo", farCeilLo >= 0.88f)

        val (nearFloorLo, nearFloorHi) = rangeAt(0.4f, 1.8f, ceiling = false)
        val (farFloorLo, farFloorHi) = rangeAt(8.5f, 10.5f, ceiling = false)
        assertTrue("Far floor must damp vs near", (farFloorHi - farFloorLo) < (nearFloorHi - nearFloorLo) * 0.55f)
        assertTrue("Far floor settles >= 0.90, got $farFloorLo", farFloorLo >= 0.90f)

        // 2D acoustic grain must be strictly periodic per STRIP_STRIDE so overlapping additive strips align pixel-for-pixel
        val stride = GrandCinemaTextures.STRIP_STRIDE
        var grainMin = Float.POSITIVE_INFINITY
        var grainMax = Float.NEGATIVE_INFINITY
        for (x in 0 until stride) {
            val g0 = GrandCinemaTextures.microGrain2D(x, 0.85f, ceiling = false)
            val g1 = GrandCinemaTextures.microGrain2D(x + stride, 0.85f, ceiling = false)
            val g2 = GrandCinemaTextures.microGrain2D(x + 3 * stride, 0.85f, ceiling = false)
            assertEquals(g0, g1, 1e-6f)
            assertEquals(g0, g2, 1e-6f)
            grainMin = minOf(grainMin, g0)
            grainMax = maxOf(grainMax, g0)
        }
        assertTrue("2D floor grain must break plastic smoothness (span >= 0.04), got ${grainMax - grainMin}", grainMax - grainMin >= 0.04f)

        // Floor GGX grazing sheen peaks near screen (0.45 m) and vanishes far from screen
        val peakSpec = GrandCinemaTextures.floorGrazingSpecular(0.45f)
        val farSpec = GrandCinemaTextures.floorGrazingSpecular(4.5f)
        assertTrue("Peak GGX floor specular ($peakSpec) should be in [0.18, 0.28]", peakSpec in 0.18f..0.28f)
        assertTrue("Far GGX floor specular ($farSpec) must decay < 0.005", farSpec < 0.005f)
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
        val darkSamples = (0 until 64).map { GrandCinemaTextures.quantizeSrgbChannel(0.01246f, it % 8, it / 8) }.toSet()
        assertTrue("Expected triangular dither to span adjacent codes in dark ramp, got $darkSamples", darkSamples.size >= 2)
    }

    @Test
    fun horizontalZoneDiffusionAndLinearToUnlitSrgb_smoothSeamlessly() {
        assertEquals(0f, linearToUnlitSrgb(0f), 0f)
        assertEquals(0f, linearToUnlitSrgb(-0.5f), 0f)
        assertEquals(0f, linearToUnlitSrgb(Float.NaN), 0f)
        assertEquals(1f, linearToUnlitSrgb(1f), 1e-5f)
        assertEquals(1f, linearToUnlitSrgb(2.5f), 1e-5f)

        val floorSrgb = linearToUnlitSrgb(0.35f * CINEMA_FLOOR_LIGHT_GAIN)
        val ceilSrgb = linearToUnlitSrgb(0.35f * CINEMA_CEILING_LIGHT_GAIN)
        assertTrue("Floor gain ($floorSrgb) should slightly exceed ceiling ($ceilSrgb)", floorSrgb > ceilSrgb)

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
