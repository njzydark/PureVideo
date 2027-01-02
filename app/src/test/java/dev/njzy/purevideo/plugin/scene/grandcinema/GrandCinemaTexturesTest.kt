package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaTexturesTest {
    @Test
    fun nyquistSafeDepthResolutionAndPitchSurviveIsotropicMipmapping() {
        assertEquals(1024, GrandCinemaTextures.TEXTURE_HEIGHT)
        assertEquals(256, GrandCinemaTextures.DYNAMIC_WIDTH)
        assertEquals(256, GrandCinemaTextures.STATIC_WIDTH)
        assertEquals(0.20f, GrandCinemaTextures.CEILING_PITCH_METERS, 1e-5f)
        assertEquals(0.16f, GrandCinemaTextures.FLOOR_PITCH_METERS, 1e-5f)
    }

    @Test
    fun architecturalRibModulation_providesCrispAsymmetricCeilingAndFloorGrooves() {
        val depth = 20.6f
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

            // Smooth C∞ bevel across ~8-10 texels/groove (no harsh 4-texel staircase)
            assertTrue("Ceiling step too harsh at i=$i: delta=${abs(c - prevCeil)}", abs(c - prevCeil) < 0.25f)
            assertTrue("Floor step too harsh at i=$i: delta=${abs(f - prevFloor)}", abs(f - prevFloor) < 0.25f)
            prevCeil = c
            prevFloor = f
        }

        // Ceiling: crisp asymmetric acoustic ribs 0.56..1.00 near screen
        assertTrue("Ceiling min $ceilMin out of [0.56, 0.60]", ceilMin in 0.56f..0.60f)
        assertTrue("Ceiling max $ceilMax should reach >= 0.99", ceilMax >= 0.99f)

        // Floor: crisp asymmetric architectural micro-grooves 0.64..1.00 near screen
        assertTrue("Floor min $floorMin out of [0.64, 0.68]", floorMin in 0.64f..0.68f)
        assertTrue("Floor max $floorMax should reach >= 0.99", floorMax >= 0.99f)
    }

    @Test
    fun antiMoireDampingAndGgxFloorSheenArePhysicallyConsistent() {
        val depth = 20.6f
        fun rangeAt(zStart: Float, zEnd: Float, ceiling: Boolean): Pair<Float, Float> {
            var lo = Float.POSITIVE_INFINITY
            var hi = Float.NEGATIVE_INFINITY
            var z = zStart
            while (z <= zEnd) {
                val v = GrandCinemaTextures.architecturalRibModulation(z, depth, ceiling)
                lo = minOf(lo, v)
                hi = maxOf(hi, v)
                z += 0.005f
            }
            return lo to hi
        }

        val (nearCeilLo, nearCeilHi) = rangeAt(0.4f, 4.0f, ceiling = true)
        val (farCeilLo, farCeilHi) = rangeAt(13.5f, 16.5f, ceiling = true)
        assertTrue("Far ceiling must damp vs near", (farCeilHi - farCeilLo) < (nearCeilHi - nearCeilLo) * 0.55f)
        assertTrue("Far ceiling settles >= 0.79, got $farCeilLo", farCeilLo >= 0.79f)

        val (nearFloorLo, nearFloorHi) = rangeAt(0.4f, 4.0f, ceiling = false)
        val (farFloorLo, farFloorHi) = rangeAt(13.5f, 16.5f, ceiling = false)
        assertTrue("Far floor must damp vs near", (farFloorHi - farFloorLo) < (nearFloorHi - nearFloorLo) * 0.55f)
        assertTrue("Far floor settles >= 0.83, got $farFloorLo", farFloorLo >= 0.83f)

        // Floor GGX grazing sheen peaks near screen (0.85 m), stays lush through ~3 m, and vanishes far
        val peakSpec = GrandCinemaTextures.floorGrazingSpecular(0.85f)
        val midSpec = GrandCinemaTextures.floorGrazingSpecular(2.5f)
        val farSpec = GrandCinemaTextures.floorGrazingSpecular(9.5f)
        assertTrue("Peak GGX floor specular ($peakSpec) should be in [0.18, 0.28]", peakSpec in 0.18f..0.28f)
        assertTrue("Mid GGX floor specular ($midSpec) should remain visible (> 0.05)", midSpec > 0.05f)
        assertTrue("Far GGX floor specular ($farSpec) must decay < 0.005", farSpec < 0.005f)

        // Auditorium-scale bounce carries luminous energy across z=1..9 m and tapers softly toward 18 m
        val e1 = GrandCinemaLightMask.totalEnergyAtDepth(1.0f)
        val e5 = GrandCinemaLightMask.totalEnergyAtDepth(5.0f)
        val e9 = GrandCinemaLightMask.totalEnergyAtDepth(9.0f)
        val e18 = GrandCinemaLightMask.totalEnergyAtDepth(18.0f)
        assertTrue("Expected smooth auditorium progression e1($e1)>e5($e5)>e9($e9)>e18($e18)", e1 > e5 && e5 > e9 && e9 > e18)
        assertTrue("Mid auditorium (z=6 m) must retain substantial bounce (> 0.22)", GrandCinemaLightMask.totalEnergyAtDepth(6.0f) > 0.22f)
        assertTrue("Rear tail (z=18 m) must taper near black (< 0.008), got $e18", e18 < 0.008f)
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
