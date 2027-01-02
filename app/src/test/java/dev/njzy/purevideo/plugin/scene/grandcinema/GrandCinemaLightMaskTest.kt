package dev.njzy.purevideo.plugin.scene.grandcinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightMaskTest {
    private fun row(z: Float) = FloatArray(GrandCinemaLightMask.SPAN * 32).also { GrandCinemaLightMask.row(z, it) }

    @Test
    fun uniformScreenHasNoSeamsOrOverbrightOverlap() {
        assertEquals(8, GrandCinemaLightMask.SPAN)
        for (z in listOf(-0.1f, 0f, 0.01f, 0.6f, 1.2f, 2.5f, 5f, 9f, 14f, 17f)) {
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
    fun auditoriumScaleDepthBounceSpreadsIntoTrapezoidConeAndTapersGentlyToBlack() {
        val near = row(1.0f)
        val mid = row(5.0f)
        val far = row(9.0f)
        val tail = row(16.0f)
        val rear = row(18.0f)
        val center = near.size / 2
        val wing = near.size / 6

        // Pure black / behind-screen strictly 0
        assertEquals(0f, row(0f).sum(), 0f)
        assertEquals(0f, GrandCinemaLightMask.totalEnergyAtDepth(0f), 0f)
        assertEquals(0f, GrandCinemaLightMask.totalEnergyAtDepth(-0.5f), 0f)

        // Smooth monotonic auditorium falloff: z=1m > z=5m > z=9m > z=16m > z=18m
        val e1 = GrandCinemaLightMask.totalEnergyAtDepth(1.0f)
        val e5 = GrandCinemaLightMask.totalEnergyAtDepth(5.0f)
        val e6 = GrandCinemaLightMask.totalEnergyAtDepth(6.0f)
        val e9 = GrandCinemaLightMask.totalEnergyAtDepth(9.0f)
        val e16 = GrandCinemaLightMask.totalEnergyAtDepth(16.0f)
        val e18 = GrandCinemaLightMask.totalEnergyAtDepth(18.0f)
        assertTrue("Expected monotonic falloff e1($e1)>e5($e5)>e9($e9)>e16($e16)>e18($e18)", e1 > e5 && e5 > e9 && e9 > e16 && e16 > e18)

        // Mid-auditorium (z=6 m) retains substantial architectural bounce; far (z=9 m) stays visible
        assertTrue("z=6 m must retain substantial auditorium bounce (> 0.22), got $e6", e6 > 0.22f)
        assertTrue("z=9 m must remain visibly illuminated (> 0.08), got $e9", e9 > 0.08f)
        // Rear boundary (16–18 m) tapers gently into deep velvet black
        assertTrue("z=16 m must taper softly (< 0.02), got $e16", e16 < 0.02f)
        assertTrue("z=18 m must settle near pure black (< 0.008), got $e18", e18 < 0.008f)

        // Near screen remains tightly focused on bright zones; far field widens smoothly into trapezoid cone
        assertTrue(near.sum() > mid.sum() * 1.8f)
        assertTrue(mid.sum() > far.sum() * 2.2f)
        assertTrue(far.sum() > tail.sum() * 6f)
        assertTrue(tail.sum() > rear.sum())
        assertTrue(near[center] > 2f * near[wing])
        assertTrue(far[wing] / far[center] > near[wing] / near[center])
    }
}
