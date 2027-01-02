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
    fun verticalFlipSwapsTheTwoSoftTints() {
        val a = light { _, y -> if (y < 7) warm else cool }
        val b = light { _, y -> if (y < 7) cool else warm }
        assertEquals(a.ceiling, b.floor)
        assertEquals(a.floor, b.ceiling)
        assertTrue(a.ceiling.all { it.r > it.g && it.g > it.b })
        assertTrue(a.floor.all { it.b > it.g && it.g > it.r })
        assertTrue(a.ceiling.all { it.r / it.b in 1.2f..3f })
        val halfLit = light { _, y -> if (y < 7) white else Rgb() }
        for (i in 0 until ROOM_ZONES) {
            assertTrue(halfLit.floor[i].r > 0f && halfLit.floor[i].r < halfLit.ceiling[i].r)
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
        assertTrue(result.ceiling.first().r > result.floor.first().r)
        assertTrue(result.floor.first().r > 0f)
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
            if (i == 0) assertEquals(0f, c.r, 0f)
            if (i == 2) assertTrue(c.r < 0.1f)
            if (i == 10) assertTrue(c.r in 0.25f..0.34f)
            if (i >= 16) assertTrue(c.r in 0.40f..0.48f)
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
    fun sparksAndOneLineOfSubtitlesDoNotLightABlackFrame() {
        val result =
            light { x, y ->
                if ((x == 11 && y == 2) || (y == 11 && x in 3..20)) white else Rgb()
            }
        assertEquals(GrandCinemaRoomLight(dark, dark), result)
    }

    @Test
    fun malformedSamplesCannotProduceInvalidMaterialColors() {
        assertEquals(roomLight(AmbientField.Black), roomLight(AmbientField(FloatArray(5), white)))
        val result = light { _, _ -> Rgb(Float.NaN, Float.POSITIVE_INFINITY, 3f) }
        for (c in result.ceiling) {
            assertTrue(c.r in 0f..0.48f && c.g in 0f..0.48f && c.b in 0f..0.48f)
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
    fun bouncePreserves74PercentChromaticFidelityAndSideWingStaysRestrainedCharcoal() {
        val fullWarm = light { _, _ -> warm }
        val fullCool = light { _, _ -> cool }
        val w = fullWarm.floor.first()
        val c = fullCool.floor.first()
        // 0.26 neutral + 0.74 color gives ~4.03x dominant/minor channel ratio (calm, rich film palette)
        assertTrue("Expected rich warm saturation ratio r/b > 3.8, got ${w.r / w.b}", w.r / w.b > 3.8f)
        assertTrue("Expected rich cool saturation ratio b/r > 3.8, got ${c.b / c.r}", c.b / c.r > 3.8f)
        // Near-black input (<= 0.02) stays bit-exact #000000 including side curtain wings
        val nearBlack = light { _, _ -> Rgb(0.019f, 0.015f, 0.010f) }
        assertEquals(GrandCinemaRoomLight(dark, dark), nearBlack)
        assertEquals(Rgb(), sideWallBounce(nearBlack, rightSide = false))
        assertEquals(Rgb(), sideWallBounce(nearBlack, rightSide = true))

        // Full white frame produces ultra-restrained dark charcoal side-wing linear radiance (~0.017 linear -> ~rgb 10-16 post-tonemap)
        val fullWhite = light { _, _ -> white }
        val wingLinearPeak = sideWallBounce(fullWhite, rightSide = false).r * CINEMA_SIDE_WING_LIGHT_GAIN * 0.86f
        assertTrue("Side-wing bright-white linear peak ($wingLinearPeak) must stay restrained in [0.012, 0.024]", wingLinearPeak in 0.012f..0.024f)
        val wingPreTonemapSrgb255 = linearToUnlitSrgb(wingLinearPeak) * 255f
        assertTrue("Side-wing pre-tonemap sRGB ($wingPreTonemapSrgb255) must stay in [28, 42]", wingPreTonemapSrgb255 in 28f..42f)
    }
}
