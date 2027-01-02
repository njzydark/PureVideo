package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb
import dev.njzy.purevideo.ui.extractAmbientFieldFromRgba
import dev.njzy.purevideo.ui.lightFrameRgba
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightTest {
    private val warm = Rgb(0.9f, 0.4f, 0.1f)
    private val cool = Rgb(0.1f, 0.4f, 0.9f)
    private val white = Rgb(1f, 1f, 1f)
    private val dark = List(ROOM_ZONES) { Rgb() }

    private fun light(pixel: (Int, Int) -> Rgb): GrandCinemaRoomLight {
        val rgb = FloatArray(AmbientField.FLOAT_COUNT)
        var i = 0
        for (y in 0 until AmbientField.GRID_H) {
            for (x in 0 until AmbientField.GRID_W) {
                val c = pixel(x, y)
                rgb[i++] = c.r
                rgb[i++] = c.g
                rgb[i++] = c.b
            }
        }
        return roomLight(AmbientField(rgb, Rgb()))
    }

    @Test
    fun verticalFlipSwapsTheTwoSoftTintsWithZeroVerticalCrosstalk() {
        val a = light { _, y -> if (y < 7) warm else cool }
        val b = light { _, y -> if (y < 7) cool else warm }
        assertEquals(a.ceiling, b.floor)
        assertEquals(a.floor, b.ceiling)
        assertTrue(a.ceiling.all { it.r > it.g && it.g > it.b })
        assertTrue(a.floor.all { it.b > it.g && it.g > it.r })
        assertTrue(a.ceiling.all { it.r / it.b > 4f })
        // Zero artificial vertical crosstalk: upper-half white lights ONLY ceiling, floor stays exact #000000
        val halfLit = light { _, y -> if (y < 7) white else Rgb() }
        for (i in 0 until ROOM_ZONES) {
            assertTrue(halfLit.ceiling[i].r > 0.55f)
            assertEquals(Rgb(), halfLit.floor[i])
        }
    }

    @Test
    fun reversingWarmAndCoolHalvesMirrorsBothSurfaces() {
        val a = light { x, _ -> if (x < 12) warm else cool }
        val b = light { x, _ -> if (x < 12) cool else warm }
        assertEquals(a.ceiling.reversed(), b.ceiling)
        assertEquals(a.floor.reversed(), b.floor)
        for (surface in listOf(a.ceiling, a.floor)) {
            assertTrue(surface.first().r > surface.first().b)
            assertTrue(surface.last().b > surface.last().r)
        }
    }

    @Test
    fun aPatchOfLightStaysNearItsSource() {
        val result = light { x, y -> if (x in 0..3 && y in 1..5) white else Rgb() }
        assertTrue(result.ceiling.first().r > 0.15f)
        assertEquals(Rgb(), result.floor.first())
        assertEquals(Rgb(), result.ceiling.last())
        assertEquals(Rgb(), result.floor.last())
    }

    @Test
    fun neutralRampStaysBalancedAndMonotonic() {
        assertEquals(GrandCinemaRoomLight(dark, dark), roomLight(AmbientField.Black))
        var previous = 0f
        for (i in 0..20) {
            val gray = i / 20f
            val result = light { _, _ -> Rgb(gray, gray, gray) }
            val c = result.floor.first()
            assertEquals(List(ROOM_ZONES) { c }, result.floor)
            assertEquals(result.ceiling, result.floor)
            assertEquals(c.r, c.g, 1e-6f)
            assertEquals(c.r, c.b, 1e-6f)
            assertTrue(c.r >= previous)
            if (i <= 1) assertEquals(0f, c.r, 0f)
            if (i == 2) assertTrue("sRGB 0.10 should stay deep dark (< 0.03), got ${c.r}", c.r < 0.03f)
            if (i == 10) assertTrue("sRGB 0.50 linear mid bounce in [0.18, 0.28], got ${c.r}", c.r in 0.18f..0.28f)
            if (i == 20) assertTrue("sRGB 1.00 white highlight punch in [0.58, 0.65], got ${c.r}", c.r in 0.58f..0.65f)
            previous = c.r
        }
    }

    @Test
    fun symmetricNearBlackBarsLeaveTheActivePictureUnchanged() {
        val reference = light { _, _ -> warm }
        for (bar in 1..6) {
            val result =
                light { x, y ->
                    if (x in bar until AmbientField.GRID_W - bar && y in 2..11) warm
                    else Rgb(0.015f, 0.02f, 0.01f)
                }
            for (i in 0 until ROOM_ZONES) {
                assertEquals(reference.ceiling[i].r, result.ceiling[i].r, 1e-5f)
                assertEquals(reference.floor[i].b, result.floor[i].b, 1e-5f)
            }
        }
    }

    @Test
    fun tinyBottomRightWhiteCorner_00_07_5_lightsOnlyLocalFloorWithZeroCeilingCrosstalk() {
        // Exact bottom row rightmost 2 cells pure white (1,1,1), rest pitch black
        val corner2 =
            light { x, y ->
                if (y == AmbientField.GRID_H - 1 && x in (AmbientField.GRID_W - 2) until AmbientField.GRID_W) white
                else Rgb()
            }
        assertTrue("Bottom-right zone 11 must ignite brightly (> 0.35), got ${corner2.floor[11].luma()}", corner2.floor[11].luma() > 0.35f)
        for (i in 0..6) assertEquals("Left/mid floor zone $i must remain exact 0", Rgb(), corner2.floor[i])
        for (i in 0 until ROOM_ZONES) assertEquals("Ceiling zone $i must stay exact 0 (zero crosstalk)", Rgb(), corner2.ceiling[i])

        // Straddling zones 10..11 (bottom row cols 21..22): BOTH floor[10] and floor[11] ignite > 0.15
        val cornerStraddle =
            light { x, y ->
                if (y == AmbientField.GRID_H - 1 && x in 21..22) white else Rgb()
            }
        assertTrue("floor[10] must ignite (> 0.15), got ${cornerStraddle.floor[10].luma()}", cornerStraddle.floor[10].luma() > 0.15f)
        assertTrue("floor[11] must ignite (> 0.15), got ${cornerStraddle.floor[11].luma()}", cornerStraddle.floor[11].luma() > 0.15f)
        for (i in 0..6) assertEquals(Rgb(), cornerStraddle.floor[i])
        for (i in 0 until ROOM_ZONES) assertEquals(Rgb(), cornerStraddle.ceiling[i])
    }

    @Test
    fun dualVerticalWhiteBars_00_12_5_D_and_I_preserveCrispDarkValleyAfterDiffusion() {
        // Left bar "D" (cols 2..5) + Right bar "I" (cols 18..21) with pure black center (cols 6..17)
        val dualBars =
            light { x, _ ->
                when {
                    x in 2..5 || x in 18..21 -> white
                    x == 0 || x == AmbientField.GRID_W - 1 -> Rgb(0.04f, 0.04f, 0.04f) // active bounds
                    else -> Rgb()
                }
            }
        val diffusedFloor = diffuseHorizontalZones(dualBars.floor)
        val diffusedCeiling = diffuseHorizontalZones(dualBars.ceiling)
        // Both peaks remain razor-bright while the center forms a true deep dark valley
        for (surface in listOf(diffusedFloor, diffusedCeiling)) {
            val leftPeak = maxOf(surface[1].luma(), surface[2].luma())
            val rightPeak = maxOf(surface[9].luma(), surface[10].luma())
            val centerValley = (4..7).maxOf { surface[it].luma() }
            assertTrue("Left peak must be bright (> 0.50), got $leftPeak", leftPeak > 0.50f)
            assertTrue("Right peak must be bright (> 0.50), got $rightPeak", rightPeak > 0.50f)
            assertEquals("Center dark valley between D and I must stay pitch dark", 0f, centerValley, 1e-6f)
        }
    }

    @Test
    fun srgbToLinearDecodingAndReflectance_yieldTrueHdrContrastAndBrighterCeilingThanFloor() {
        assertEquals(0f, srgbChannelToLinear(0f), 0f)
        assertEquals(0f, srgbChannelToLinear(Float.NaN), 0f)
        assertEquals(1f, srgbChannelToLinear(1f), 1e-6f)
        assertTrue("sRGB 0.14 linear energy (~0.0174)", srgbChannelToLinear(0.14f) in 0.016f..0.019f)

        val darkShadow = light { _, _ -> Rgb(0.12f, 0.12f, 0.12f) }.floor.first().luma()
        val brightWhite = light { _, _ -> white }.floor.first().luma()
        assertTrue(
            "White highlight / dark bar shadow linear ratio must exceed 10x (got ${brightWhite / darkShadow})",
            brightWhite / darkShadow > 10f,
        )
        // True auditorium reflectance: ceiling brighter than light-absorbing dark cinema floor
        assertTrue("Ceiling gain ($CINEMA_CEILING_LIGHT_GAIN) must exceed floor gain ($CINEMA_FLOOR_LIGHT_GAIN)", CINEMA_CEILING_LIGHT_GAIN > CINEMA_FLOOR_LIGHT_GAIN)
    }

    @Test
    fun malformedSamplesCannotProduceInvalidMaterialColors() {
        assertEquals(roomLight(AmbientField.Black), roomLight(AmbientField(FloatArray(5), white)))
        val result = light { _, _ -> Rgb(Float.NaN, Float.POSITIVE_INFINITY, 3f) }
        for (c in result.ceiling) {
            assertTrue(c.r in 0f..0.64f && c.g in 0f..0.64f && c.b in 0f..0.64f)
        }
        assertEquals(result.ceiling, result.floor)
    }

    @Test
    fun nativeLightSamplerBitmapTopLightsCeilingAndBottomLightsFloor() {
        val width = AmbientField.GRID_W * 4
        val height = AmbientField.GRID_H * 4
        val pixels =
            IntArray(width * height) {
                if (it < width * height / 2) 0xffff0000.toInt() else 0xff0000ff.toInt()
            }
        val bytes = ByteArray(pixels.size * 4)
        lightFrameRgba(pixels, width, height, bytes)
        val field = extractAmbientFieldFromRgba(bytes, width, height)
        val lights = roomLight(field)
        assertTrue(lights.ceiling.all { it.r > it.b })
        assertTrue(lights.floor.all { it.b > it.r })

        val blackPixels = IntArray(width * height) { 0xff000000.toInt() }
        lightFrameRgba(blackPixels, width, height, bytes)
        assertEquals(
            GrandCinemaRoomLight.uniform(Rgb()),
            roomLight(extractAmbientFieldFromRgba(bytes, width, height)),
        )
    }

    @Test
    fun twelveZonesAndSideWallBounceGiveHighContrastLocalSeparation() {
        assertEquals(12, ROOM_ZONES)
        // Bright white vertical stroke on left third (like Apple Vision Pro "D") inside active frame, right side dark
        val dStroke =
            light { x, _ ->
                when {
                    x in 4..7 -> white
                    x == 0 || x == AmbientField.GRID_W - 1 -> Rgb(0.04f, 0.04f, 0.04f) // active frame bounds (not pillarboxed)
                    else -> Rgb()
                }
            }
        assertTrue(dStroke.floor[2].r > 0.35f)
        assertTrue(dStroke.floor[3].r > 0.35f)
        assertEquals(Rgb(), dStroke.floor[1])
        assertEquals(Rgb(), dStroke.floor[8])

        // Outer edge light illuminates only the matching minimalist matte side wall at restrained gain
        val leftEdge = light { x, _ -> if (x in 0..3) white else Rgb() }
        val leftWall = sideWallBounce(leftEdge, rightSide = false)
        val rightWall = sideWallBounce(leftEdge, rightSide = true)
        assertTrue(leftWall.r in 0.05f..0.15f)
        assertEquals(Rgb(), rightWall)
    }

    @Test
    fun bouncePreserves76PercentChromaticFidelityAndSideWingStaysRestrainedCharcoal() {
        val fullWarm = light { _, _ -> warm }
        val fullCool = light { _, _ -> cool }
        val w = fullWarm.floor.first()
        val c = fullCool.floor.first()
        // Physical linear decoding + 0.24 neutral / 0.76 color yields vivid film warm/cool hues
        assertTrue("Expected rich warm saturation ratio r/b > 5.0, got ${w.r / w.b}", w.r / w.b > 5.0f)
        assertTrue("Expected rich cool saturation ratio b/r > 5.0, got ${c.b / c.r}", c.b / c.r > 5.0f)
        // Deep near-black input (sRGB <= 0.05 -> linear <= 0.004) stays bit-exact #000000 including side wings
        val nearBlack = light { _, _ -> Rgb(0.045f, 0.040f, 0.035f) }
        assertEquals(GrandCinemaRoomLight(dark, dark), nearBlack)
        assertEquals(Rgb(), sideWallBounce(nearBlack, rightSide = false))
        assertEquals(Rgb(), sideWallBounce(nearBlack, rightSide = true))

        // Full white frame produces ultra-restrained dark charcoal side-wing linear radiance (~0.023 linear)
        val fullWhite = light { _, _ -> white }
        val wingLinearPeak = sideWallBounce(fullWhite, rightSide = false).r * CINEMA_SIDE_WING_LIGHT_GAIN * 0.86f
        assertTrue("Side-wing bright-white linear peak ($wingLinearPeak) must stay restrained in [0.015, 0.028]", wingLinearPeak in 0.015f..0.028f)
        val wingPreTonemapSrgb255 = linearToUnlitSrgb(wingLinearPeak) * 255f
        assertTrue("Side-wing pre-tonemap sRGB ($wingPreTonemapSrgb255) must stay in [32, 48]", wingPreTonemapSrgb255 in 32f..48f)
    }
}
