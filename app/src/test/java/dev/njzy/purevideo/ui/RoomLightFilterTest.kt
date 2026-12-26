package dev.njzy.purevideo.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomLightFilterTest {
    private fun uniform(value: Float) = AmbientField.fromFloatArray(FloatArray(AmbientField.FLOAT_COUNT) { value })

    @Test
    fun ignoresPreviousFilmAndHoldsDuringPauseThenFadesIfFeedStops() {
        val old = uniform(0.75f)
        val filter = RoomLightFilter(old, false)
        assertNull(filter.update(old, 5000, true))
        val white = uniform(1f)
        val start = filter.update(white, 5040, true)!!
        val end = roomLight(white)
        for (i in 0 until ROOM_ZONES) {
            assertTrue(start.floor[i].r > RoomLightFilter.idle.floor[i].r && start.floor[i].r < end.floor[i].r)
        }
        var last = start
        repeat(50) { last = filter.update(white, 5080L + 40 * it, false) ?: last }
        assertEquals(end, last)
        assertNull(filter.update(white, 8000, false))
        val stale = filter.update(white, 8040, true)!!
        val resumed = filter.update(uniform(1f), 8080, true)!!
        for (i in 0 until ROOM_ZONES) {
            assertTrue(stale.floor[i].r < resumed.floor[i].r && resumed.floor[i].r < end.floor[i].r)
        }
    }

    @Test
    fun blackFramesDimToBlackWithoutRelightingTheRoom() {
        val filter = RoomLightFilter(AmbientField.Black, false)
        val black = uniform(0f)
        var light = RoomLightFilter.idle
        repeat(60) {
            val next = filter.update(black, 40L * it, true) ?: return@repeat
            for (i in 0 until ROOM_ZONES) assertTrue(next.ceiling[i].r < light.ceiling[i].r)
            light = next
        }
        val dark = List(ROOM_ZONES) { Rgb() }
        assertEquals(CinemaRoomLight(dark, dark), light)
        assertNull(filter.update(black, 5000, true))
    }

    @Test
    fun changingOneSideFadesOnlyThatSideWithoutOvershoot() {
        fun field(redLeft: Boolean) = AmbientField.fromFloatArray(
            FloatArray(AmbientField.FLOAT_COUNT) { i ->
                val left = (i / 3) % AmbientField.GRID_W < AmbientField.GRID_W / 2
                val channel = if (left && redLeft) 0 else 2
                if (i % 3 == channel) 1f else 0f
            }
        )
        val filter = RoomLightFilter(AmbientField.Black, false)
        val blue = field(false)
        val redBlue = field(true)
        repeat(50) { filter.update(blue, 40L * it, false) }
        val before = roomLight(blue)
        val after = roomLight(redBlue)
        var last = before
        repeat(50) {
            val next = filter.update(redBlue, 2000L + 40 * it, false) ?: return@repeat
            val left = next.ceiling.first()
            assertTrue(left.r in last.ceiling.first().r..after.ceiling.first().r)
            assertTrue(left.b in after.ceiling.first().b..last.ceiling.first().b)
            if (it == 0) {
                assertTrue(left.r > before.ceiling.first().r && left.r < after.ceiling.first().r)
            }
            assertEquals(before.ceiling.last(), next.ceiling.last())
            assertEquals(before.floor.last(), next.floor.last())
            last = next
        }
        assertEquals(after, last)
    }

    @Test
    fun aiReadbackReversesRows() {
        val data = FloatArray(AmbientField.FLOAT_COUNT) { if (it < AmbientField.FLOAT_COUNT / 2) 1f else 0f }
        val field = AmbientField.fromFloatArray(data)
        val regular = RoomLightFilter(AmbientField.Black, false).update(field, 40, true)!!
        val ai = RoomLightFilter(AmbientField.Black, true).update(field, 40, true)!!
        for (i in 0 until ROOM_ZONES) assertTrue(regular.ceiling[i].r > regular.floor[i].r)
        assertEquals(regular.ceiling, ai.floor)
        assertEquals(regular.floor, ai.ceiling)
    }
}
