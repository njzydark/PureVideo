package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.computeStageOrigin
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaGeometryTest {
    @Test
    fun screenIsDirectlyAheadOfTheAdmissionPoseInEveryRow() {
        for (degrees in listOf(-174, -90, -27, 0, 15, 90, 166)) {
            val yaw = Math.toRadians(degrees.toDouble()).toFloat()
            val dx = -sin(yaw)
            val dz = -cos(yaw)
            val origin = checkNotNull(computeStageOrigin(0.45f, -0.22f, dx * 0.7f, dz * 0.7f))
            for (seat in GrandCinemaSeat.entries) {
                val room = grandCinemaRoom(seat, 2.39f)
                assertEquals(0.45f + dx * seat.distance, origin.x + sin(origin.yaw) * room.screenZ, 1e-5f)
                assertEquals(-0.22f + dz * seat.distance, origin.z + cos(origin.yaw) * room.screenZ, 1e-5f)
            }
        }
    }

    @Test
    fun unreliableHeadDirectionsDoNotRotateTheHall() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(null, computeStageOrigin(bad, 0f, 0f, -1f))
            assertEquals(null, computeStageOrigin(0f, bad, 0f, -1f))
            assertEquals(null, computeStageOrigin(0f, 0f, bad, -1f))
            assertEquals(null, computeStageOrigin(0f, 0f, 0f, bad))
        }
        assertEquals(null, computeStageOrigin(0f, 0f, 0.02f, 0.01f))
    }

    @Test
    fun wideScreenHasEqualFloorAndCeilingClearance() {
        val room = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        assertEquals(14f, room.screenWidth, 1e-5f)
        assertEquals(14f / 2.39f, room.screenHeight, 1e-5f)
        assertEquals(0f, room.floorY, 1e-5f)
        assertEquals(0.6f, room.screenY - room.screenHeight * 0.5f, 1e-5f)
        assertEquals(0.6f, room.ceilingY - room.screenY - room.screenHeight * 0.5f, 1e-5f)
    }

    @Test
    fun seatChangeTranslatesBothWallsWithTheScreen() {
        val seats =
            listOf(
                GrandCinemaSeat.FRONT to 7f,
                GrandCinemaSeat.MIDDLE to 10f,
                GrandCinemaSeat.BACK to 13f,
            )
        for ((seat, distance) in seats) {
            val room = grandCinemaRoom(seat, 2.39f)
            assertEquals(-distance, room.screenZ, 1e-5f)
            assertEquals(-distance - 0.1f, room.frontZ, 1e-5f)
            assertEquals(16f - distance, room.backZ, 1e-5f)
            assertEquals(16.1f, room.backZ - room.frontZ, 1e-5f)
            assertEquals(11f, room.halfRoomWidth, 1e-5f)
        }
    }

    @Test
    fun balconyLowersTheWholeRoomWithoutChangingRowOrScreenSize() {
        for (seat in GrandCinemaSeat.entries) {
            for (aspect in listOf(16f / 9f, 2.39f, 2.76f)) {
                val floor = grandCinemaRoom(seat, aspect, GrandCinemaLevel.FLOOR)
                assertEquals(floor, grandCinemaRoom(seat, aspect))
                val expected =
                    floor.copy(
                        screenY = floor.screenY - 2f,
                        floorY = floor.floorY - 2f,
                        ceilingY = floor.ceilingY - 2f,
                    )
                assertEquals(expected, grandCinemaRoom(seat, aspect, GrandCinemaLevel.BALCONY))
            }
        }
    }

    @Test
    fun imageFitsFrameWithoutStretchOrVerticalShift() {
        val frame = grandCinemaRoom(GrandCinemaSeat.FRONT, 2.39f)
        for (aspect in listOf(9f / 16f, 4f / 3f, 16f / 9f, 2.76f, 4f)) {
            val room = grandCinemaRoom(GrandCinemaSeat.FRONT, aspect)
            assertEquals(aspect, room.screenWidth / room.screenHeight, 1e-5f)
            assertEquals(frame.screenY, room.screenY, 1e-5f)
            assertTrue(room.screenWidth <= frame.screenWidth && room.screenHeight <= frame.screenHeight)
            if (aspect < 2.39f) assertEquals(frame.screenHeight, room.screenHeight, 1e-5f)
            else assertEquals(frame.screenWidth, room.screenWidth, 1e-5f)
        }
    }

    @Test
    fun unavailableAspectUsesPlayerDefault() {
        val fallback = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f)
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, 0f, -1f)) {
            assertEquals(fallback, grandCinemaRoom(GrandCinemaSeat.MIDDLE, bad))
        }
    }

    @Test
    fun allRoomCornersStayInsideDomeCenteredAtEyeHeight() {
        for (seat in GrandCinemaSeat.entries) {
            for (level in GrandCinemaLevel.entries) {
                val room = grandCinemaRoom(seat, 2.39f, level)
                val farZ = maxOf(abs(room.frontZ), abs(room.backZ))
                val farY = maxOf(abs(room.floorY - 1.5f), abs(room.ceilingY - 1.5f))
                assertTrue(hypot(hypot(room.halfRoomWidth, farZ), farY) < CINEMA_DOME_RADIUS)
            }
        }
    }

    @Test
    fun seatTravelIsContinuousAndStopsAtTheRequestedSeat() {
        for (duration in listOf(340L, 440L)) {
            assertEquals(0f, seatProgress(0, duration), 0f)
            assertEquals(0.5f, seatProgress(duration / 2, duration), 1e-6f)
            assertEquals(1f, seatProgress(duration + 80, duration), 0f)
            var previous = 0f
            for (i in 1..duration) {
                val t = seatProgress(i, duration)
                assertTrue(t in previous..1f)
                assertTrue(t - previous < 0.005f)
                previous = t
            }
            assertTrue(seatProgress(20, duration) < 0.02f)
            assertTrue(seatProgress(duration - 20, duration) > 0.98f)
        }
    }
}
