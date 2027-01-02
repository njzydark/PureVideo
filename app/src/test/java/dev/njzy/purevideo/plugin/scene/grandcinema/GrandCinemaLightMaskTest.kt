package dev.njzy.purevideo.plugin.scene.grandcinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightMaskTest {
    private fun row(z: Float) = FloatArray(GrandCinemaLightMask.SPAN * 32).also { GrandCinemaLightMask.row(z, it) }

    @Test
    fun uniformScreenHasNoSeamsOrOverbrightOverlap() {
        assertEquals(6, GrandCinemaLightMask.SPAN)
        for (z in listOf(-0.1f, 0f, 0.01f, 0.6f, 1.2f, 2.5f, 5f, 8f, 14f, 16f)) {
            val weights = row(z)
            val stride = weights.size / GrandCinemaLightMask.SPAN
            fun sum(i: Int): Float {
                var acc = 0f
                for (j in 0 until GrandCinemaLightMask.SPAN) acc += weights[i + j * stride]
                return acc
            }
            for (i in weights.indices) {
                assertTrue(weights[i] in 0f..1f)
                assertEquals(weights[i], weights[weights.lastIndex - i], 1e-5f)
                assertEquals(sum(0), sum(i % stride), 1e-5f)
            }
            assertTrue(sum(0) in 0f..1f)
            assertTrue(weights[0] < 0.001f)
        }
    }

    @Test
    fun lightSoftensAndFallsOffSwiftlyIntoVelvetBlackTowardSeats() {
        val near = row(0.9f)
        val middle = row(2.8f)
        val far = row(5.0f)
        val center = near.size / 2
        val wing = near.size / 6
        assertEquals(0f, row(0f).sum(), 0f)
        assertTrue(near.sum() > middle.sum() * 4f)
        assertTrue(middle.sum() > far.sum() * 10f)
        assertTrue("Far floor energy at 5 m must decay near pure black (< 0.01), got ${GrandCinemaLightMask.totalEnergyAtDepth(5.0f)}", GrandCinemaLightMask.totalEnergyAtDepth(5.0f) < 0.01f)
        assertTrue(near[center] > 2f * near[wing])
        assertTrue(far[wing] / far[center] > near[wing] / near[center])
    }
}
