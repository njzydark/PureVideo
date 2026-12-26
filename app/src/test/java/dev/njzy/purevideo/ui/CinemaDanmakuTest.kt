package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaDanmakuTest {
    private val above = Prefs(dm = true, dmPosition = DanmakuPosition.ABOVE_SCREEN.prefValue)

    @Test
    fun onlyEnabledBiliOverlaysNeedAStagePanel() {
        assertNull(danmakuOverlayPosition(Kind.OFFLINE, above))
        assertNull(danmakuOverlayPosition(Kind.BILI, above.copy(dm = false)))
        assertNull(danmakuOverlayPosition(Kind.BILI, above.copy(dmMode = DanmakuDisplayMode.SIDEBAR.prefValue)))
        for (mode in listOf(DanmakuDisplayMode.OVERLAY, DanmakuDisplayMode.BOTH)) {
            for (pos in DanmakuPosition.entries) {
                val p = above.copy(dmMode = mode.prefValue, dmPosition = pos.prefValue)
                assertEquals(pos, danmakuOverlayPosition(Kind.BILI, p))
            }
        }
    }

    @Test
    fun stripStaysBetweenScreenAndCeilingInEverySeat() {
        for (aspect in listOf(9f / 16f, 16f / 9f, 2.39f, 2.76f, 4f)) {
            val h = minOf(1280f, 1280f / aspect)
            for (seat in CinemaSeat.entries) for (level in CinemaLevel.entries) {
                val room = cinemaRoom(seat, aspect, level)
                val strip = room.danmakuStrip(h, above.copy(area = 1f))
                val bottom = strip.y + room.floorY
                assertEquals(room.screenY + room.screenHeight / 2f + 0.05f, bottom, 1e-5f)
                assertEquals(-seat.distance + 0.02f, strip.z + room.screenZ, 1e-5f)
                assertTrue(strip.heightDp >= 36f * h / 720f)
                assertTrue(bottom + strip.heightDp * room.screenHeight / h < room.ceilingY)
            }
        }
    }

    @Test
    fun depthAndTiltKeepTheBottomEdgeAtTheSameHeight() {
        val room = cinemaRoom(CinemaSeat.FRONT, 16f / 9f)
        val base = room.danmakuStrip(720f, above)
        val tilted = room.danmakuStrip(720f, above.copy(dmTilt = 45f, dmDepth = 80f))
        assertEquals(base.y, tilted.y, 0f)
        assertEquals(35f, tilted.tiltDegrees, 0f)
        assertEquals(room.screenHeight * 24f / 720f, tilted.z - base.z, 1e-5f)
    }
}
