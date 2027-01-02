package dev.njzy.purevideo.ui

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.AutoNextCandidate
import dev.njzy.purevideo.core.model.AutoNextKind
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SQUARE_CORNER_LEVEL
import dev.njzy.purevideo.core.model.SkipSegmentKind
import dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.HdrBadgeKind
import dev.njzy.purevideo.player.HdrColorInfo
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.resolveToneMapPipeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCornerTest {
    @Test
    fun squareSelectionSurvivesReopenWithoutChangingRoundedPresets() {
        val prefs = Prefs(corner = SQUARE_CORNER_LEVEL, feather = 2)
        val json = Gson().toJson(extractGlobalCinemaPrefs(prefs))
        val reopened = applyGlobalCinemaPrefs(Prefs(), checkNotNull(parseGlobalCinemaPrefsJson(json)))
        assertEquals(SQUARE_CORNER_LEVEL, reopened.corner)
        assertEquals(0f, cornerNormForLevel(reopened.corner), 0f)
        assertEquals(2, reopened.feather)
        assertEquals(0f, mvcFeatherNorm(reopened), 0f)
        assertEquals(featherNormForLevel(2), mvcFeatherNorm(reopened.copy(corner = 0)), 0f)
        assertEquals(0, checkNotNull(parseGlobalCinemaPrefsJson("{}")).corner)
        assertEquals(listOf(0.046f, 0.028f, 0.068f), (0..2).map(::cornerNormForLevel))
    }

    @Test
    fun squareMeshVignetteAndGlowAlignWithAndWithoutFeather() {
        val square = cornerNormForLevel(SQUARE_CORNER_LEVEL)
        for (level in 0..2) {
            val feather = featherNormForLevel(level)
            assertEquals(0f, computeVideoPanelCornerRadiusMeter(2f, 1f, 0f, feather, square), 0f)
            assertEquals(0f, computePhotonGlowRoundedOutDist(0f, 0f, 0.1f, 0.1f, 2f, square, feather), 0f)
            val corner = evaluateRoundedFeatherAlpha(0.01f, 0.02f, feather, square, 2f)
            val edge = evaluateRoundedFeatherAlpha(0.5f, 0.02f, feather, square, 2f)
            assertEquals(edge, corner, 1e-5f)
            if (level > 0) {
                assertTrue(corner > 0f && corner < 1f)
                assertTrue(corner > evaluateRoundedFeatherAlpha(0.01f, 0.02f, feather, cornerNormForLevel(0), 2f))
            }
        }
    }

    @Test
    fun fixedScreenTheaterForcesSharpZeroFeatherWithoutMutatingPersistedPrefs() {
        val userPrefs = Prefs(corner = 2, feather = 2, pureBlack = true)

        // Inside any fixed-screen theater (`sceneOwnsScreenGeometry = true`): sharp 90° corners, zero feather, zero vignette, 0-copy HDR!
        val inTheater = resolveEffectiveScreenFrameStyle(userPrefs, sceneOwnsScreenGeometry = true)
        assertTrue(inTheater.lockedSharpTheaterScreen)
        assertEquals(SQUARE_CORNER_LEVEL, inTheater.effectiveCornerLevel)
        assertEquals(0, inTheater.effectiveFeatherLevel)
        assertEquals(0f, inTheater.cornerNorm, 0f)
        assertEquals(0f, inTheater.featherNorm, 0f)
        assertEquals(0f, inTheater.mvcFeatherNorm, 0f)
        assertFalse(inTheater.featherActive)
        assertEquals(0f, computeVideoPanelCornerRadiusMeter(14f, 5.86f, 0f, inTheater.featherNorm, inTheater.cornerNorm), 0f)

        val hdr10 = HdrColorInfo(isHdr = true, effectiveTransfer = ShaderTransfer.PQ, effectiveBt2020 = true)
        val passthroughTm = resolveToneMapPipeline(hdr10, ColorMappingMode.PASSTHROUGH, false, false)
        val pipeline =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = false,
                featherActive = inTheater.featherActive,
                featherLevel = inTheater.effectiveFeatherLevel,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        assertFalse("4K HDR10/DV in fixed-screen theater must keep zero-copy passthrough", pipeline.needsMedia3Processor)
        assertFalse("Fixed-screen theater must not mount vignette overlay", pipeline.usePureBlackZeroCopyVignette)
        assertTrue("Fixed-screen theater dynamic lighting still uses NativeLightSampler", pipeline.readNativeLight)

        // Persisted user prefs remain untouched; exiting theater restores rounded corners & feathering losslessly!
        assertEquals(2, userPrefs.corner)
        assertEquals(2, userPrefs.feather)
        val restored = resolveEffectiveScreenFrameStyle(userPrefs, sceneOwnsScreenGeometry = false)
        assertFalse(restored.lockedSharpTheaterScreen)
        assertEquals(2, restored.effectiveCornerLevel)
        assertEquals(2, restored.effectiveFeatherLevel)
        assertEquals(cornerNormForLevel(2), restored.cornerNorm, 1e-6f)
        assertEquals(featherNormForLevel(2), restored.featherNorm, 1e-6f)
        assertEquals(featherNormForLevel(2), restored.mvcFeatherNorm, 1e-6f)
        assertTrue(restored.featherActive)
    }

    @Test
    fun stageScreenOverlayPanelMountsForEveryHudOverlayEvenWithoutSubtitles() {
        val empty = ScreenOverlayHudState()
        assertFalse(empty.hasAnyVisibleOverlay)
        assertFalse(shouldMountStageScreenOverlayPanel(hasSubtitles = false, onScreenDanmaku = false, hasVisibleScreenHud = empty.hasAnyVisibleOverlay))

        // 1. Top-right Dolby Vision | Atmos activation badge
        val dvAtmos =
            ScreenOverlayHudState(
                toastSpec = PlaybackActivationToast(hdrKind = HdrBadgeKind.DOLBY_VISION, hasAtmos = true, isMvc3d = false),
                toastAlpha = 1f,
            )
        assertTrue(dvAtmos.hasAnyVisibleOverlay)
        assertTrue(shouldMountStageScreenOverlayPanel(hasSubtitles = false, onScreenDanmaku = false, hasVisibleScreenHud = dvAtmos.hasAnyVisibleOverlay))
        assertFalse(dvAtmos.copy(toastAlpha = 0f).hasAnyVisibleOverlay)

        // 2. Skip intro/outro micro-capsule
        val skipIntro =
            ScreenOverlayHudState(
                skipSegment = SkipSegment(id = "intro-1", label = "跳过片头", startMs = 0L, targetMs = 90_000L, kind = SkipSegmentKind.INTRO),
            )
        assertTrue(skipIntro.hasAnyVisibleOverlay)
        assertTrue(shouldMountStageScreenOverlayPanel(hasSubtitles = false, onScreenDanmaku = false, hasVisibleScreenHud = skipIntro.hasAnyVisibleOverlay))

        // 3. Center buffering capsule
        val buffering = ScreenOverlayHudState(bufferingAlpha = 0.8f, bufferingLabel = "正在缓冲 · 12 MB/s")
        assertTrue(buffering.hasAnyVisibleOverlay)
        assertTrue(shouldMountStageScreenOverlayPanel(hasSubtitles = false, onScreenDanmaku = false, hasVisibleScreenHud = buffering.hasAnyVisibleOverlay))

        // 4. Seek / shortcut capsule (respecting gesture HUD suppression)
        assertTrue(ScreenOverlayHudState(skipDeltaMs = 10_000L).hasAnyVisibleOverlay)
        assertTrue(ScreenOverlayHudState(shortcutHudText = "已恢复静态光影").hasAnyVisibleOverlay)
        assertFalse(ScreenOverlayHudState(shortcutHudText = "已恢复静态光影", suppressCenterShortcutHud = true).hasAnyVisibleOverlay)

        // 5. Auto-next countdown card
        val autoNext =
            ScreenOverlayHudState(
                autoNextCountdownSec = 8,
                autoNextCandidate =
                    AutoNextCandidate(
                        entry = Entry(id = "ep2", name = "Episode 2"),
                        kind = AutoNextKind.EPISODE_QUEUE,
                        countdownTitlePrefix = "即将播放下一集",
                        preserveEpisodeQueue = true,
                    ),
            )
        assertTrue(autoNext.hasAnyVisibleOverlay)
        assertTrue(shouldMountStageScreenOverlayPanel(hasSubtitles = false, onScreenDanmaku = false, hasVisibleScreenHud = autoNext.hasAnyVisibleOverlay))
    }
}
