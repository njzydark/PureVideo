package dev.njzy.purevideo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaRoomLightTest {
    private val warm = Rgb(0.9f, 0.4f, 0.1f)
    private val cool = Rgb(0.1f, 0.4f, 0.9f)
    private val white = Rgb(1f, 1f, 1f)
    private val dark = List(ROOM_ZONES) { Rgb() }

    private fun light(pixel: (Int, Int) -> Rgb): CinemaRoomLight {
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
        assertEquals(CinemaRoomLight(dark, dark), roomLight(AmbientField.Black))
        var previous = 0f
        for (i in 0..20) {
            val gray = i / 20f
            val result = light { _, _ -> Rgb(gray, gray, gray) }
            val c = result.floor.first()
            assertEquals(List(6) { c }, result.floor)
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
            val result = light { x, y ->
                if (x in bar until AmbientField.GRID_W - bar && y in 2..11) warm else Rgb(0.015f, 0.02f, 0.01f)
            }
            for (i in 0 until ROOM_ZONES) {
                assertEquals(reference.ceiling[i].r, result.ceiling[i].r, 1e-5f)
                assertEquals(reference.floor[i].b, result.floor[i].b, 1e-5f)
            }
        }
    }

    @Test
    fun sparksAndOneLineOfSubtitlesDoNotLightABlackFrame() {
        val result = light { x, y ->
            if ((x == 11 && y == 2) || (y == 11 && x in 3..20)) white else Rgb()
        }
        assertEquals(CinemaRoomLight(dark, dark), result)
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
}
