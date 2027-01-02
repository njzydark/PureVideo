package dev.njzy.purevideo.plugin.scene.grandcinema

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaTexturesTest {
    @Test
    fun nyquistSafeDepthResolutionAndPitchSurviveIsotropicMipmapping() {
        assertEquals(1024, GrandCinemaTextures.TEXTURE_HEIGHT)
        assertEquals(128, GrandCinemaTextures.DYNAMIC_WIDTH)
        assertEquals(6, GrandCinemaTextures.DYNAMIC_SYMMETRIC_PAIRS)
        assertEquals(256, GrandCinemaTextures.STATIC_WIDTH)
        assertEquals(64, GrandCinemaTextures.SIDE_WING_WIDTH)
        assertEquals(128, GrandCinemaTextures.SIDE_WING_HEIGHT)
        assertEquals(0.16f, GrandCinemaTextures.CEILING_PITCH_METERS, 1e-5f)
        assertEquals(0.15f, GrandCinemaTextures.FLOOR_PITCH_METERS, 1e-5f)
    }

    @Test
    fun architecturalRibModulation_differentiatesFineCeilingWeaveFromNearSmoothVelvetFloor() {
        val depth = 24.6f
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

            // Silky C∞ velvet wave (no harsh corrugated / Venetian-blind steps)
            assertTrue("Ceiling step too harsh at i=$i: delta=${abs(c - prevCeil)}", abs(c - prevCeil) < 0.10f)
            assertTrue("Floor step too harsh at i=$i: delta=${abs(f - prevFloor)}", abs(f - prevFloor) < 0.04f)
            prevCeil = c
            prevFloor = f
        }

        // Ceiling: refined 14% fine acoustic louver weave (0.86..1.00 near screen)
        assertTrue("Ceiling min $ceilMin out of [0.858, 0.875]", ceilMin in 0.858f..0.875f)
        assertTrue("Ceiling max $ceilMax should reach >= 0.99", ceilMax >= 0.99f)

        // Floor: near-smooth matte velvet ground (4.5% whisper relief, 0.955..1.00 near screen)
        assertTrue("Floor min $floorMin out of [0.954, 0.965]", floorMin in 0.954f..0.965f)
        assertTrue("Floor max $floorMax should reach >= 0.99", floorMax >= 0.99f)

        // Clear visual material differentiation: ceiling weave relief > 2.5× floor velvet relief
        val ceilSpan = ceilMax - ceilMin
        val floorSpan = floorMax - floorMin
        assertTrue(
            "Ceiling relief ($ceilSpan) must be > 2.5x floor velvet relief ($floorSpan)",
            ceilSpan > floorSpan * 2.5f,
        )
    }

    @Test
    fun antiMoireDampingAndGgxFloorSheenArePhysicallyConsistent() {
        val depth = 24.6f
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

        val (nearCeilLo, nearCeilHi) = rangeAt(0.4f, 4.5f, ceiling = true)
        val (farCeilLo, farCeilHi) = rangeAt(15.0f, 18.0f, ceiling = true)
        assertTrue("Far ceiling must damp vs near", (farCeilHi - farCeilLo) < (nearCeilHi - nearCeilLo) * 0.55f)
        assertTrue("Far ceiling settles >= 0.92, got $farCeilLo", farCeilLo >= 0.92f)

        val (nearFloorLo, nearFloorHi) = rangeAt(0.4f, 4.5f, ceiling = false)
        val (farFloorLo, farFloorHi) = rangeAt(15.0f, 18.0f, ceiling = false)
        assertTrue("Far floor must damp vs near", (farFloorHi - farFloorLo) < (nearFloorHi - nearFloorLo) * 0.55f)
        assertTrue("Far floor settles >= 0.975, got $farFloorLo", farFloorLo >= 0.975f)

        // Focused near-screen GGX floor sheen peaks at 0.65 m, tapers smoothly by 3.2 m, vanishes far
        val peakSpec = GrandCinemaTextures.floorGrazingSpecular(0.65f)
        val midSpec = GrandCinemaTextures.floorGrazingSpecular(2.2f)
        val farSpec = GrandCinemaTextures.floorGrazingSpecular(9.5f)
        assertTrue("Peak GGX floor specular ($peakSpec) should be in [0.12, 0.17]", peakSpec in 0.12f..0.17f)
        assertTrue("Mid GGX floor specular ($midSpec) should remain visible (> 0.015)", midSpec > 0.015f)
        assertTrue("Far GGX floor specular ($farSpec) must decay < 0.002", farSpec < 0.002f)

        // Auditorium-scale 11.5 m bounce sweeps smoothly across 1..15 m and tapers softly toward 21.5 m
        val e1 = GrandCinemaLightMask.totalEnergyAtDepth(1.0f)
        val e5 = GrandCinemaLightMask.totalEnergyAtDepth(5.0f)
        val e9 = GrandCinemaLightMask.totalEnergyAtDepth(9.0f)
        val e12 = GrandCinemaLightMask.totalEnergyAtDepth(12.0f)
        val e21 = GrandCinemaLightMask.totalEnergyAtDepth(21.5f)
        assertTrue("Expected smooth auditorium progression e1($e1)>e5($e5)>e9($e9)>e12($e12)>e21($e21)", e1 > e5 && e5 > e9 && e9 > e12 && e12 > e21)
        assertTrue("Mid auditorium (z=6 m) must retain substantial bounce (> 0.28)", GrandCinemaLightMask.totalEnergyAtDepth(6.0f) > 0.28f)
        assertTrue("Far auditorium (z=12 m) must remain visible (> 0.05), got $e12", e12 > 0.05f)
        assertTrue("Back row (z=21.5 m) must taper near black (< 0.008), got $e21", e21 < 0.008f)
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

        assertEquals(0.52f, CINEMA_FLOOR_LIGHT_GAIN, 1e-5f)
        assertEquals(0.68f, CINEMA_CEILING_LIGHT_GAIN, 1e-5f)
        assertEquals(0.24f, CINEMA_SIDE_WING_LIGHT_GAIN, 1e-5f)

        val floorSrgb = linearToUnlitSrgb(0.35f * CINEMA_FLOOR_LIGHT_GAIN)
        val ceilSrgb = linearToUnlitSrgb(0.35f * CINEMA_CEILING_LIGHT_GAIN)
        assertTrue("Ceiling gain ($ceilSrgb) must exceed dark matte floor ($floorSrgb)", ceilSrgb > floorSrgb)

        val uniform = List(ROOM_ZONES) { dev.njzy.purevideo.ui.Rgb(0.3f, 0.2f, 0.1f) }
        val diffusedUniform = diffuseHorizontalZones(uniform)
        for (i in uniform.indices) {
            assertEquals(uniform[i].r, diffusedUniform[i].r, 1e-5f)
            assertEquals(uniform[i].g, diffusedUniform[i].g, 1e-5f)
            assertEquals(uniform[i].b, diffusedUniform[i].b, 1e-5f)
        }
        val spike = List(ROOM_ZONES) { if (it == 3) dev.njzy.purevideo.ui.Rgb(1f, 1f, 1f) else dev.njzy.purevideo.ui.Rgb() }
        val diffusedSpike = diffuseHorizontalZones(spike)
        assertEquals(0.06f, diffusedSpike[2].r, 1e-5f)
        assertEquals(0.88f, diffusedSpike[3].r, 1e-5f)
        assertEquals(0.06f, diffusedSpike[4].r, 1e-5f)
        assertEquals(0f, diffusedSpike[8].r, 1e-6f)
    }
}
