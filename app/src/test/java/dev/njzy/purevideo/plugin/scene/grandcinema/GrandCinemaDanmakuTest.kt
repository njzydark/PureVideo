package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.scene.STAGE_CAPTION_MIN_Z_CLEARANCE_METERS
import dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_GAP_METERS
import dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE
import dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS
import dev.njzy.purevideo.core.scene.computeSingleRowAboveDanmakuHeightDp
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuMinTopClearanceMeters
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuStripLayout
import dev.njzy.purevideo.core.source.Dan
import dev.njzy.purevideo.ui.DanmakuScheduler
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
                    assertTrue(strip.heightDp >= 12f)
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

    @Test
    fun singleRowAboveScreenClearance_preservesDefaultAndLiftsCeilingCleanlyWithinCap() {
        val plugin = GrandCinemaScenePlugin()
        assertTrue(plugin.metadata.prefersSingleRowAboveDanmaku)
        val presenter = checkNotNull(plugin.createStagePresenter())
        assertTrue(presenter.prefersSingleRowAboveDanmaku)

        // 1. Without above-screen danmaku (aboveDanmakuDmScale == null), ceiling clearance stays exact 0.26 m
        for (aspect in listOf(16f / 9f, 2.39f, 4f / 3f)) {
            val pDefault = presenter.computePlacement(emptyMap(), aspect, aboveDanmakuDmScale = null)
            val topReveal = pDefault.ceilingY - (pDefault.screenY + pDefault.screenHeight * 0.5f)
            assertEquals("Default top clearance must stay exact 0.26 m for aspect=$aspect", CINEMA_TOP_CLEARANCE, topReveal, 1e-5f)
        }

        // 2. With above-screen danmaku enabled: 16:9 ~0.58 m, 2.39:1 ~0.55 m, dmScale=1.6 clamped <= 0.72 m
        val hd = presenter.computePlacement(emptyMap(), 16f / 9f, aboveDanmakuDmScale = 1.0f)
        val hdTop = hd.ceilingY - (hd.screenY + hd.screenHeight * 0.5f)
        assertTrue("16:9 dmScale=1.0 clearance should be ~0.58 m, got $hdTop", hdTop in 0.55f..0.60f)

        val scope = presenter.computePlacement(emptyMap(), 2.39f, aboveDanmakuDmScale = 1.0f)
        val scopeTop = scope.ceilingY - (scope.screenY + scope.screenHeight * 0.5f)
        assertTrue("2.39:1 dmScale=1.0 clearance should be ~0.55 m, got $scopeTop", scopeTop in 0.52f..0.58f)

        val hugeScale = presenter.computePlacement(emptyMap(), 16f / 9f, aboveDanmakuDmScale = 1.6f)
        val hugeTop = hugeScale.ceilingY - (hugeScale.screenY + hugeScale.screenHeight * 0.5f)
        assertTrue("dmScale=1.6 clearance must clamp <= 0.72 m, got $hugeTop", hugeTop <= STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS + 1e-5f)
        // dmScale=1.6 must match dmScale=1.25 cap identically
        val cappedScale = presenter.computePlacement(emptyMap(), 16f / 9f, aboveDanmakuDmScale = STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE)
        assertEquals(cappedScale.ceilingY, hugeScale.ceilingY, 1e-5f)

        // 3. Single-row strip height is >= 38 dp (zero glyph clipping) with 4 cm gaps below & above
        for (aspect in listOf(16f / 9f, 2.39f)) {
            val placement = presenter.computePlacement(emptyMap(), aspect, aboveDanmakuDmScale = 1.0f)
            val videoH = minOf(1280f, 1280f * aspect) / aspect
            val strip =
                computeStageAboveDanmakuStripLayout(
                    placement = placement,
                    videoHeightDp = videoH,
                    p = above.copy(dmScale = 1.0f, area = 1f),
                    singleRowOnly = true,
                )
            val metersPerDp = placement.screenHeight / videoH
            assertEquals(computeSingleRowAboveDanmakuHeightDp(videoH, 1.0f), strip.heightDp, 1e-4f)
            assertTrue("Single-row strip heightDp must be >= 38 dp, got ${strip.heightDp}", strip.heightDp >= 38f)
            val bottomY = strip.y + placement.floorY
            assertEquals(placement.screenY + placement.screenHeight * 0.5f + STAGE_SINGLE_ROW_DANMAKU_GAP_METERS, bottomY, 1e-5f)
            assertEquals(
                placement.ceilingY - STAGE_SINGLE_ROW_DANMAKU_GAP_METERS,
                bottomY + strip.heightDp * metersPerDp,
                1e-4f,
            )
            // Helper directly matches clearance calculation
            assertEquals(
                placement.ceilingY - (placement.screenY + placement.screenHeight * 0.5f),
                computeStageAboveDanmakuMinTopClearanceMeters(placement.screenWidth, placement.screenHeight, 1.0f),
                1e-5f,
            )
        }
    }

    @Test
    fun danmakuScheduler_singleRowCapRestrictsToLaneZeroWithoutOverlapOrOutOfBounds() {
        val scheduler = DanmakuScheduler()
        // Dense burst of 20 simultaneous comments (scroll + top + bottom modes)
        val burst =
            (0 until 20).map { idx ->
                Dan(
                    at = 1_000L + idx * 10L,
                    mode = if (idx % 3 == 0) 5 else if (idx % 3 == 1) 4 else 1,
                    color = 0xFFFFFF,
                    size = 25,
                    text = "高能弹幕测试 #$idx",
                )
            }
        scheduler.setDanmakuList(burst, resetActive = true)
        val videoH = 720f
        val stripH = computeSingleRowAboveDanmakuHeightDp(videoH, dmScale = 1.6f) * 2f // @2x px
        val refH = videoH * 2f

        scheduler.step(
            nowMs = 1_500.0,
            videoW = 2560f,
            videoH = stripH,
            areaRatio = 1f,
            speed = 1f,
            dmScale = 1.6f,
            measureWidthAtFontPx = { text, fontPx -> text.length * fontPx * 0.9f },
            fontRefHeightPx = refH,
            alignBottomUp = true,
            maxLanes = 1,
            dmScaleCap = STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE,
        )

        assertTrue("Expected at least 1 active danmaku in single-row lane", scheduler.activeScrollItems.isNotEmpty())
        assertTrue("Top static track must remain empty in alignBottomUp mode", scheduler.activeTopItems.isEmpty())
        assertTrue("Bottom static track must remain empty in alignBottomUp mode", scheduler.activeBottomItems.isEmpty())
        val expectedMaxLaneH = refH * (36f / 720f) * STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE
        for (item in scheduler.activeScrollItems) {
            assertEquals("Every item must stay strictly on lane 0", 0, item.lane)
            assertEquals("dmScaleCap must clamp lane height to 1.25x", expectedMaxLaneH, item.laneHeight, 0.5f)
            assertTrue("topY must stay >= 0", item.topY >= 0f)
            assertTrue("Item bottom must fit inside strip height", item.topY + item.laneHeight <= stripH + 0.5f)
        }
    }

    @Test
    fun danmakuScheduler_maxLanesOneRoutesStaticTopAndBottomToCollisionFreeSingleScrollLane() {
        val scheduler = DanmakuScheduler()
        // Mixed simultaneous burst + staggered comments (scroll=1, top=5, bottom=4) with alignBottomUp=false
        val items =
            listOf(
                Dan(at = 1_000L, mode = 1, color = 0xFFFFFF, size = 25, text = "滚动弹幕A"),
                Dan(at = 1_020L, mode = 5, color = 0xFF0000, size = 25, text = "顶部固定防重叠B"),
                Dan(at = 1_040L, mode = 4, color = 0x00FF00, size = 25, text = "底部固定防重叠C"),
                Dan(at = 2_800L, mode = 5, color = 0x00FFFF, size = 25, text = "间隔后顶部固定转滚动D"),
                Dan(at = 4_600L, mode = 4, color = 0xFFFF00, size = 25, text = "间隔后底部固定转滚动E"),
            )
        scheduler.setDanmakuList(items, resetActive = true)
        val videoW = 2560f
        val measure: (String, Float) -> Float = { text, fontPx -> text.length * fontPx * 0.9f }

        // Step across live playback timestamps including both simultaneous collision and spaced spawns
        for (t in listOf(1_050.0, 1_500.0, 2_850.0, 3_600.0, 4_650.0, 5_500.0)) {
            scheduler.step(
                nowMs = t,
                videoW = videoW,
                videoH = 120f,
                areaRatio = 1f,
                speed = 1f,
                dmScale = 1f,
                measureWidthAtFontPx = measure,
                fontRefHeightPx = 1440f,
                alignBottomUp = false,
                maxLanes = 1,
            )
            assertTrue("TOP static track must stay empty when maxLanes == 1 (t=$t)", scheduler.activeTopItems.isEmpty())
            assertTrue("BOTTOM static track must stay empty when maxLanes == 1 (t=$t)", scheduler.activeBottomItems.isEmpty())
            val active = scheduler.activeScrollItems
            assertTrue("Every item must stay strictly on lane 0 (t=$t)", active.all { it.lane == 0 })
            // Pairwise horizontal non-overlap check on lane 0
            val sorted = active.sortedBy { it.computeX(t, videoW) }
            for (i in 1 until sorted.size) {
                val leftItem = sorted[i - 1]
                val rightItem = sorted[i]
                val leftEnd = leftItem.computeX(t, videoW) + leftItem.widthPx
                val rightStart = rightItem.computeX(t, videoW)
                assertTrue(
                    "Overlap on single scroll lane at t=$t: '${leftItem.dan.text}' ends at $leftEnd, '${rightItem.dan.text}' starts at $rightStart",
                    rightStart >= leftEnd + 35f,
                )
            }
        }
        // Verify spaced TOP (mode=5) & BOTTOM (mode=4) comments actually spawned as SCROLL on lane 0
        val textsAtEnd = scheduler.activeScrollItems.map { it.dan.text }
        assertTrue("Expected spaced TOP/BOTTOM static comments to spawn as scroll items, got $textsAtEnd", textsAtEnd.contains("间隔后底部固定转滚动E"))
    }
}
