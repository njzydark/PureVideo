package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.scene.STAGE_CAPTION_MIN_Z_CLEARANCE_METERS
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuStripLayout
import dev.njzy.purevideo.ui.danmakuOverlayPosition
import dev.njzy.purevideo.ui.resolveDanmakuOverlayPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaDanmakuTest {
    private val above = Prefs(dm = true, dmPosition = DanmakuPosition.ABOVE_SCREEN.prefValue)

    @Test
    fun onlyEnabledSpatialDanmakuOverlaysNeedAStagePanel() {
        assertNull(danmakuOverlayPosition(Kind.OFFLINE, above))
        assertNull(danmakuOverlayPosition(Kind.BILI, above.copy(dm = false)))
        assertNull(danmakuOverlayPosition(Kind.BILI, above.copy(dmMode = DanmakuDisplayMode.SIDEBAR.prefValue)))
        for (mode in listOf(DanmakuDisplayMode.OVERLAY, DanmakuDisplayMode.BOTH)) {
            for (pos in DanmakuPosition.entries) {
                val p = above.copy(dmMode = mode.prefValue, dmPosition = pos.prefValue)
                assertEquals(pos, danmakuOverlayPosition(Kind.BILI, p))
                // Plugin live-chat spatial danmaku also resolves cleanly through supportsSpatialDanmaku
                assertEquals(pos, resolveDanmakuOverlayPosition(supportsSpatialDanmaku = true, p = p))
            }
        }
    }

    @Test
    fun stripStaysBetweenScreenAndCeilingWithAntiZFightingClearanceInEverySeat() {
        for (aspect in listOf(9f / 16f, 16f / 9f, 2.39f, 2.76f, 4f)) {
            val h = minOf(1280f, 1280f / aspect)
            for (seat in GrandCinemaSeat.entries) {
                for (level in GrandCinemaLevel.entries) {
                    val room = grandCinemaRoom(seat, aspect, level)
                    val placement = room.toStagePlacement()
                    val strip = computeStageAboveDanmakuStripLayout(placement, h, above.copy(area = 1f))
                    val metersPerDp = room.screenHeight / h
                    val bottom = strip.y + room.floorY
                    val expectedMinZ =
                        maxOf(
                            STAGE_CAPTION_MIN_Z_CLEARANCE_METERS,
                            ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP * metersPerDp,
                        )
                    assertEquals(room.screenY + room.screenHeight / 2f + 0.05f, bottom, 1e-5f)
                    assertEquals(-seat.distance + expectedMinZ, strip.z + room.screenZ, 1e-5f)
                    assertTrue(strip.heightDp >= 36f * h / 720f)
                    assertTrue(bottom + strip.heightDp * metersPerDp < room.ceilingY)
                }
            }
        }
    }

    @Test
    fun depthAndTiltKeepTheBottomEdgeAtTheSameHeight() {
        val room = grandCinemaRoom(GrandCinemaSeat.FRONT, 16f / 9f)
        val placement = room.toStagePlacement()
        val base = computeStageAboveDanmakuStripLayout(placement, 720f, above)
        val tilted =
            computeStageAboveDanmakuStripLayout(
                placement,
                720f,
                above.copy(dmTilt = 45f, dmDepth = 80f),
            )
        assertEquals(base.y, tilted.y, 0f)
        assertEquals(35f, tilted.tiltDegrees, 0f)
        assertEquals(room.screenHeight * 24f / 720f, tilted.z - base.z, 1e-5f)
    }
}
