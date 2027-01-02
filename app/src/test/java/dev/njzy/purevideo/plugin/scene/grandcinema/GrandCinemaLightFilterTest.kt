package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightFilterTest {
    private fun uniform(value: Float) =
        AmbientField.fromFloatArray(FloatArray(AmbientField.FLOAT_COUNT) { value })

    @Test
    fun ignoresPreviousFilmAndHoldsDuringPauseThenFadesIfFeedStops() {
        val old = uniform(0.75f)
        val filter = GrandCinemaLightFilter(old, false)
        assertNull(filter.update(old, 5000, true))
        val white = uniform(1f)
        val start = filter.update(white, 5040, true)!!
        val end = roomLight(white)
        for (i in 0 until ROOM_ZONES) {
            assertTrue(
                start.floor[i].r > GrandCinemaLightFilter.idle.floor[i].r &&
                    start.floor[i].r < end.floor[i].r
            )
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
        val filter = GrandCinemaLightFilter(AmbientField.Black, false)
        val black = uniform(0f)
        var light = GrandCinemaLightFilter.idle
        repeat(60) {
            val next = filter.update(black, 40L * it, true) ?: return@repeat
            for (i in 0 until ROOM_ZONES) assertTrue(next.ceiling[i].r < light.ceiling[i].r)
            light = next
        }
        val dark = List(ROOM_ZONES) { Rgb() }
        assertEquals(GrandCinemaRoomLight(dark, dark), light)
        assertNull(filter.update(black, 5000, true))
    }

    @Test
    fun changingOneSideFadesOnlyThatSideWithoutOvershoot() {
        fun field(redLeft: Boolean) =
            AmbientField.fromFloatArray(
                FloatArray(AmbientField.FLOAT_COUNT) { i ->
                    val left = (i / 3) % AmbientField.GRID_W < AmbientField.GRID_W / 2
                    val channel = if (left && redLeft) 0 else 2
                    if (i % 3 == channel) 1f else 0f
                }
            )
        val filter = GrandCinemaLightFilter(AmbientField.Black, false)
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
        val regular = GrandCinemaLightFilter(AmbientField.Black, false).update(field, 40, true)!!
        val ai = GrandCinemaLightFilter(AmbientField.Black, true).update(field, 40, true)!!
        for (i in 0 until ROOM_ZONES) assertTrue(regular.ceiling[i].r > regular.floor[i].r)
        assertEquals(regular.ceiling, ai.floor)
        assertEquals(regular.floor, ai.ceiling)
    }

    @Test
    fun fastZeroLagFilter_tracksBlackoutAndTinyWhiteCornerWithin60To90ms() {
        val filter = GrandCinemaLightFilter(AmbientField.Black, false)
        val white = uniform(1f)
        val black = uniform(0f)

        // Settle onto full white first
        var now = 16L
        var settled = filter.update(white, now, true)!!
        repeat(20) {
            now += 16L
            settled = filter.update(white, now, true) ?: settled
        }
        val peak = settled.floor[0].luma()
        assertTrue(peak > 0.58f)

        // 1. Cut to pitch black (tau = 28 ms): drops > 85% within 64 ms (4 × 16 ms frames)
        var afterBlack = settled
        repeat(4) {
            now += 16L
            afterBlack = filter.update(black, now, true) ?: afterBlack
        }
        assertTrue(
            "Cut-to-black must drop > 85% within 64 ms (left=${afterBlack.floor[0].luma()} vs peak=$peak)",
            afterBlack.floor[0].luma() < peak * 0.15f,
        )
        // Finish settling to exact black
        repeat(10) {
            now += 16L
            afterBlack = filter.update(black, now, true) ?: afterBlack
        }
        assertEquals(0f, afterBlack.floor[11].luma(), 0f)

        // 2. Tiny bottom-right white corner appears (tau = 42 ms): locks > 80% of target within 80 ms (5 × 16 ms)
        val cornerData = FloatArray(AmbientField.FLOAT_COUNT)
        for (x in (AmbientField.GRID_W - 2) until AmbientField.GRID_W) {
            val base = ((AmbientField.GRID_H - 1) * AmbientField.GRID_W + x) * 3
            cornerData[base] = 1f; cornerData[base + 1] = 1f; cornerData[base + 2] = 1f
        }
        val cornerField = AmbientField.fromFloatArray(cornerData)
        val cornerTarget = roomLight(cornerField).floor[11].luma()
        assertTrue(cornerTarget > 0.35f)
        var afterCorner = afterBlack
        repeat(5) {
            now += 16L
            afterCorner = filter.update(cornerField, now, true) ?: afterCorner
        }
        assertTrue(
            "Tiny white corner must lock > 80% within 80 ms (got ${afterCorner.floor[11].luma()} / $cornerTarget)",
            afterCorner.floor[11].luma() >= cornerTarget * 0.80f,
        )
        assertEquals("Ceiling must stay exact 0 on bottom white corner", 0f, afterCorner.ceiling[11].luma(), 0f)
    }
}
