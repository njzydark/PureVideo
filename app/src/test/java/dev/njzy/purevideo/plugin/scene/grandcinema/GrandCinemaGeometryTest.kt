package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.SceneControlSpec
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
    fun hybridLargeFormatEnvelopeHasTightFloorAndCeilingReveals() {
        val scope = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 2.39f)
        assertEquals(15.6f, scope.screenWidth, 1e-5f)
        assertEquals(15.6f / 2.39f, scope.screenHeight, 1e-5f)
        assertEquals(0.55f, scope.screenY, 1e-5f)
        assertEquals(0.55f - scope.screenHeight * 0.5f - 0.30f, scope.floorY, 1e-5f)
        assertEquals(0.30f, scope.screenY - scope.screenHeight * 0.5f - scope.floorY, 1e-5f)
        assertEquals(0.26f, scope.ceilingY - scope.screenY - scope.screenHeight * 0.5f, 1e-5f)

        // 16:9 unfolds to 13.24 m × 7.45 m (+61% area vs legacy 10.42 m × 5.86 m), centered at exact +0.55 m eye-relative
        val hd = grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f)
        assertEquals(7.45f, hd.screenHeight, 1e-5f)
        assertEquals(7.45f * 16f / 9f, hd.screenWidth, 1e-4f)
        assertTrue(hd.screenWidth * hd.screenHeight > 98f)
        assertEquals(0.55f, hd.screenY, 1e-5f)
        assertEquals(0.55f - 7.45f * 0.5f - 0.30f, hd.floorY, 1e-5f)
        assertEquals(0.30f, hd.screenY - hd.screenHeight * 0.5f - hd.floorY, 1e-5f)
        assertEquals(0.26f, hd.ceilingY - hd.screenY - hd.screenHeight * 0.5f, 1e-5f)
    }

    @Test
    fun seatChangeTranslatesBothWallsWithTheScreen() {
        val seats =
            listOf(
                GrandCinemaSeat.FRONT to 12.0f,
                GrandCinemaSeat.MIDDLE to 16.5f,
                GrandCinemaSeat.BACK to 21.5f,
            )
        for ((seat, distance) in seats) {
            val room = grandCinemaRoom(seat, 2.39f)
            assertEquals(-distance, room.screenZ, 1e-5f)
            assertEquals(-distance - 0.1f, room.frontZ, 1e-5f)
            assertEquals(24.5f - distance, room.backZ, 1e-5f)
            assertEquals(24.6f, room.backZ - room.frontZ, 1e-5f)
            assertEquals(maxOf(14.5f, room.screenWidth * 0.5f + 5.5f), room.halfRoomWidth, 1e-5f)
            assertTrue("halfRoomWidth must stay >= 14.5 m to avoid trapezoid clipping", room.halfRoomWidth >= 14.5f)
        }
    }

    @Test
    fun balconyLowersTheWholeRoomWithoutChangingRowOrScreenSize() {
        val levelDelta = GrandCinemaLevel.FLOOR.screenCenterOffsetY - GrandCinemaLevel.BALCONY.screenCenterOffsetY
        assertEquals(1.10f, levelDelta, 1e-5f)
        assertEquals(+0.55f, GrandCinemaLevel.FLOOR.screenCenterOffsetY, 1e-5f)
        assertEquals(-0.55f, GrandCinemaLevel.BALCONY.screenCenterOffsetY, 1e-5f)
        assertEquals(0f, GrandCinemaStagePresenter().originEyeHeightOffsetMeters, 0f)
        for (seat in GrandCinemaSeat.entries) {
            for (aspect in listOf(16f / 9f, 2.39f, 2.76f)) {
                val floor = grandCinemaRoom(seat, aspect, GrandCinemaLevel.FLOOR)
                assertEquals(floor, grandCinemaRoom(seat, aspect))
                assertEquals(+0.55f, floor.screenY, 1e-5f)
                val balcony = grandCinemaRoom(seat, aspect, GrandCinemaLevel.BALCONY)
                assertEquals(-0.55f, balcony.screenY, 1e-5f)
                assertEquals(floor.screenWidth, balcony.screenWidth, 0f)
                assertEquals(floor.screenHeight, balcony.screenHeight, 0f)
                assertEquals(floor.screenZ, balcony.screenZ, 0f)
                assertEquals(floor.halfRoomWidth, balcony.halfRoomWidth, 0f)
                assertEquals(floor.frontZ, balcony.frontZ, 0f)
                assertEquals(floor.backZ, balcony.backZ, 0f)
                assertEquals(floor.screenY - levelDelta, balcony.screenY, 1e-5f)
                assertEquals(floor.floorY - levelDelta, balcony.floorY, 1e-5f)
                assertEquals(floor.ceilingY - levelDelta, balcony.ceilingY, 1e-5f)
            }
        }
    }

    @Test
    fun imageFitsHybridEnvelopeWithoutStretchAndTightlyWrapsCeiling() {
        val kneeAspect = CINEMA_FRAME_WIDTH / CINEMA_MAX_HEIGHT
        for (aspect in listOf(9f / 16f, 4f / 3f, 16f / 9f, 2.39f, 2.76f, 4f)) {
            val room = grandCinemaRoom(GrandCinemaSeat.FRONT, aspect)
            assertEquals(aspect, room.screenWidth / room.screenHeight, 1e-5f)
            assertTrue(room.screenWidth <= CINEMA_FRAME_WIDTH + 1e-5f)
            assertTrue(room.screenHeight <= CINEMA_MAX_HEIGHT + 1e-5f)
            assertEquals(CINEMA_BOTTOM_CLEARANCE, room.screenY - room.screenHeight * 0.5f - room.floorY, 1e-5f)
            assertEquals(CINEMA_TOP_CLEARANCE, room.ceilingY - room.screenY - room.screenHeight * 0.5f, 1e-5f)
            if (aspect < kneeAspect) assertEquals(CINEMA_MAX_HEIGHT, room.screenHeight, 1e-5f)
            else assertEquals(CINEMA_FRAME_WIDTH, room.screenWidth, 1e-5f)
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
        assertEquals(38f, CINEMA_DOME_RADIUS, 1e-5f)
        for (seat in GrandCinemaSeat.entries) {
            for (level in GrandCinemaLevel.entries) {
                for (aspect in listOf(16f / 9f, 2.39f)) {
                    val room = grandCinemaRoom(seat, aspect, level, minTopClearance = 0.72f)
                    val farZ = maxOf(abs(room.frontZ), abs(room.backZ))
                    val farY = maxOf(abs(room.floorY), abs(room.ceilingY)) + 1.5f
                    val cornerDist = hypot(hypot(room.halfRoomWidth, farZ), farY)
                    assertTrue(
                        "Corner dist $cornerDist must leave >= 10 m safety margin inside dome radius $CINEMA_DOME_RADIUS",
                        cornerDist < CINEMA_DOME_RADIUS - 10f,
                    )
                }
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

    @Test
    fun grandCinemaControlsMatchVisionProOfficialSimplifiedChineseLabels() {
        val segmented = GrandCinemaScenePlugin().metadata.controls.filterIsInstance<SceneControlSpec.Segmented>()
        assertEquals(2, segmented.size)
        assertEquals("排", segmented[0].sectionHeader)
        assertEquals("排", segmented[0].title)
        assertEquals(listOf("前", "中", "后"), segmented[0].options.map { it.label })
        assertEquals(listOf("front", "middle", "back"), segmented[0].options.map { it.value })
        assertEquals("高度", segmented[1].sectionHeader)
        assertEquals("高度", segmented[1].title)
        assertEquals(listOf("一楼", "包厢"), segmented[1].options.map { it.label })
        assertEquals(listOf("floor", "balcony"), segmented[1].options.map { it.value })
    }
}
