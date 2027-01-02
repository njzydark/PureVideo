package dev.njzy.purevideo.plugin.scene.grandcinema

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaLightMaskTest {
    private fun row(z: Float) = FloatArray(GrandCinemaLightMask.SPAN * 16).also { GrandCinemaLightMask.row(z, it) }

    @Test
    fun uniformScreenHasNoSeamsOrOverbrightOverlap() {
        assertEquals(8, GrandCinemaLightMask.SPAN)
        assertEquals(128, GrandCinemaTextures.DYNAMIC_WIDTH)
        for (z in listOf(-0.1f, 0f, 0.01f, 0.6f, 1.2f, 2.5f, 5f, 9f, 14f, 17f)) {
            val weights = row(z)
            val stride = weights.size / GrandCinemaLightMask.SPAN
            assertEquals(16, stride)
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

    @Test
    fun ellipticalCanopyEnvelope_isWideOblateBorderlessGaussianAndZeroSeamAcrossMirroredStrips() {
        assertEquals(16.5f, GrandCinemaLightMask.CANOPY_ELLIPSE_RX_METERS, 1e-5f)
        assertEquals(13.8f, GrandCinemaLightMask.CANOPY_ELLIPSE_RZ_METERS, 1e-5f)
        assertTrue(
            "Horizontal canopy semi-axis must be wider than depth semi-axis to avoid saucer pinching",
            GrandCinemaLightMask.CANOPY_ELLIPSE_RX_METERS > GrandCinemaLightMask.CANOPY_ELLIPSE_RZ_METERS,
        )

        // Core (r <= 0.45) holds flat 1.0f; giant screen corners (±7.8 m, z=1 m) must NOT pinch (< 0.5% drop)
        assertEquals(1f, GrandCinemaLightMask.ellipticalCanopyEnvelope(0f, 0f), 1e-6f)
        assertEquals(1f, GrandCinemaLightMask.ellipticalCanopyEnvelope(6.0f, 2.0f), 1e-6f)
        val screenCorner = GrandCinemaLightMask.ellipticalCanopyEnvelope(CINEMA_FRAME_WIDTH * 0.5f, 1.0f)
        assertTrue("Screen corner (±7.8 m, z=1 m) must stay >= 0.99 without pinching, got $screenCorner", screenCorner >= 0.99f)
        assertEquals(0f, GrandCinemaLightMask.ellipticalCanopyEnvelope(Float.NaN, 2.0f), 0f)
        assertEquals(0f, GrandCinemaLightMask.ellipticalCanopyEnvelope(2.0f, Float.POSITIVE_INFINITY), 0f)

        // Exact mirror symmetry in xWorld & smooth Mach-band-free monotonic Gaussian decay (no steep cliff)
        var prev = 1f
        var maxStepDrop = 0f
        for (step in 45..220) {
            val r = step / 100f
            val x = r * GrandCinemaLightMask.CANOPY_ELLIPSE_RX_METERS * 0.70710677f
            val z = r * GrandCinemaLightMask.CANOPY_ELLIPSE_RZ_METERS * 0.70710677f
            val ePos = GrandCinemaLightMask.ellipticalCanopyEnvelope(x, z)
            val eNeg = GrandCinemaLightMask.ellipticalCanopyEnvelope(-x, z)
            assertEquals("Symmetric xWorld at r=$r", ePos, eNeg, 1e-6f)
            assertTrue("Monotonic decay at r=$r: $ePos <= $prev", ePos <= prev + 1e-6f)
            maxStepDrop = maxOf(maxStepDrop, prev - ePos)
            prev = ePos
        }
        assertTrue("Gaussian tail must never have a steep saucer cliff (maxStepDrop=$maxStepDrop)", maxStepDrop < 0.015f)
        assertTrue("Extreme outer radius (r=2.2) settles near 0 (< 0.005), got $prev", prev < 0.005f)

        // Mid-auditorium wide diagonal (x=10 m, z=5 m) retains generous open bounce (> 0.80)
        val midOpen = GrandCinemaLightMask.ellipticalCanopyEnvelope(10.0f, 5.0f)
        assertTrue("Mid auditorium off-axis must stay open (> 0.80), got $midOpen", midOpen > 0.80f)

        // Verify 6 mirrored strip pairs (0..5 left, 11..6 mirrored UV right) match exact stripWorldX symmetry
        // and sum cleanly to ellipticalCanopyEnvelope(xWorld, z) * totalEnergyAtDepth(z) with 0 vertical seams
        val width = GrandCinemaTextures.DYNAMIC_WIDTH
        val stride = width / GrandCinemaLightMask.SPAN
        for (pair in 0 until GrandCinemaTextures.DYNAMIC_SYMMETRIC_PAIRS) {
            val mirrorIdx = ROOM_ZONES - 1 - pair
            for (x in 0 until width) {
                val leftX = GrandCinemaTextures.stripWorldX(pair, x, width)
                val rightX = GrandCinemaTextures.stripWorldX(mirrorIdx, width - 1 - x, width)
                assertEquals("Mirror X symmetry for pair $pair col $x", -leftX, rightX, 1e-4f)
            }
        }

        val pitch = CINEMA_FRAME_WIDTH / ROOM_ZONES
        val dx = pitch / stride
        for (z in listOf(1.5f, 6.0f, 10.5f)) {
            val weights = row(z)
            val totalEnergy = GrandCinemaLightMask.totalEnergyAtDepth(z)
            // Sample interior columns where all SPAN = 8 overlapping strips cover xWorld
            for (col in -32..32) {
                val xWorld = (col + 0.5f) * dx
                var sum = 0f
                for (strip in 0 until ROOM_ZONES) {
                    val xCenter = (strip + 0.5f - ROOM_ZONES * 0.5f) * pitch
                    val localU = (xWorld - xCenter) / (GrandCinemaLightMask.SPAN * pitch) + 0.5f
                    val px = kotlin.math.floor(localU * width).toInt()
                    if (px in 0 until width) {
                        val isRight = strip >= ROOM_ZONES / 2
                        val sampleStrip = if (isRight) ROOM_ZONES - 1 - strip else strip
                        val samplePx = if (isRight) width - 1 - px else px
                        val sampleXWorld = GrandCinemaTextures.stripWorldX(sampleStrip, samplePx, width)
                        sum += weights[samplePx] * GrandCinemaLightMask.ellipticalCanopyEnvelope(sampleXWorld, z)
                    }
                }
                val expected = totalEnergy * GrandCinemaLightMask.ellipticalCanopyEnvelope(xWorld, z)
                assertEquals("Zero-seam mirrored elliptical sum at x=$xWorld z=$z", expected, sum, 1e-4f)
            }
        }
    }
}
