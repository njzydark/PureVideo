package dev.njzy.purevideo.plugin.scene.grandcinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightMaskTest {
    private fun row(z: Float) = FloatArray(96).also { GrandCinemaLightMask.row(z, it) }

    @Test
    fun uniformScreenHasNoSeamsOrOverbrightOverlap() {
        for (z in listOf(-0.1f, 0f, 0.01f, 0.6f, 1.2f, 2.5f, 5f, 8f, 14f, 16f)) {
            val weights = row(z)
            val stride = weights.size / GrandCinemaLightMask.SPAN
            fun sum(i: Int) = weights[i] + weights[i + stride] + weights[i + 2 * stride]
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
    fun lightSoftensAndFallsOffAsItReachesTheSeats() {
        val near = row(1f)
        val middle = row(4f)
        val far = row(10f)
        assertEquals(0f, row(0f).sum(), 0f)
        assertTrue(near.sum() > middle.sum() && middle.sum() > far.sum() * 4)
        assertTrue(near[48] > 2f * near[16])
        assertTrue(far[16] / far[48] > near[16] / near[48])
    }
}
