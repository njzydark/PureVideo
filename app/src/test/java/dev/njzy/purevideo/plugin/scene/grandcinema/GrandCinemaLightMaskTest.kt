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
        val tail = row(16.5f)
        val rear = row(21.5f)
        val center = near.size / 2
        val wing = near.size / 6

        // Pure black / behind-screen strictly 0; tight 0.16 m near emitter avoids dark trench right at screen edge
        assertEquals(0f, row(0f).sum(), 0f)
        assertEquals(0f, GrandCinemaLightMask.totalEnergyAtDepth(0f), 0f)
        assertEquals(0f, GrandCinemaLightMask.totalEnergyAtDepth(-0.5f), 0f)
        assertTrue(
            "Tight 0.16 m emitter must illuminate screen-adjacent z=0.10 m without harsh dark trench",
            GrandCinemaLightMask.totalEnergyAtDepth(0.10f) > 0.50f,
        )

        // Smooth monotonic 11.5 m auditorium falloff: z=1m > z=5m > z=9m > z=12m > z=16.5m > z=21.5m
        val e1 = GrandCinemaLightMask.totalEnergyAtDepth(1.0f)
        val e5 = GrandCinemaLightMask.totalEnergyAtDepth(5.0f)
        val e6 = GrandCinemaLightMask.totalEnergyAtDepth(6.0f)
        val e9 = GrandCinemaLightMask.totalEnergyAtDepth(9.0f)
        val e12 = GrandCinemaLightMask.totalEnergyAtDepth(12.0f)
        val e165 = GrandCinemaLightMask.totalEnergyAtDepth(16.5f)
        val e215 = GrandCinemaLightMask.totalEnergyAtDepth(21.5f)
        assertTrue("Expected monotonic falloff e1>e5>e9>e12>e16.5>e21.5", e1 > e5 && e5 > e9 && e9 > e12 && e12 > e165 && e165 > e215)

        // Mid-to-far auditorium (6–12 m) retains sweeping architectural light; 21.5 m back row settles softly to velvet
        assertTrue("z=6 m must retain substantial auditorium bounce (> 0.28), got $e6", e6 > 0.28f)
        assertTrue("z=9 m must remain visibly illuminated (> 0.12), got $e9", e9 > 0.12f)
        assertTrue("z=12 m must retain far cone visibility (> 0.05), got $e12", e12 > 0.05f)
        assertTrue("z=16.5 m must taper softly (< 0.03), got $e165", e165 < 0.03f)
        assertTrue("z=21.5 m must settle near pure black (< 0.008), got $e215", e215 < 0.008f)

        // Near screen remains tightly focused on bright zones; far field widens smoothly into trapezoid cone
        assertTrue(near.sum() > mid.sum() * 1.8f)
        assertTrue(mid.sum() > far.sum() * 2.2f)
        assertTrue(far.sum() > tail.sum() * 5f)
        assertTrue(tail.sum() > rear.sum() * 2.5f)
        assertTrue(near[center] > 2f * near[wing])
        assertTrue(far[wing] / far[center] > near[wing] / near[center])
    }
}
