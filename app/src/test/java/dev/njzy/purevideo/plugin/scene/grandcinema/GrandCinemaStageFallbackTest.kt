package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.scene.*
import dev.njzy.purevideo.ui.ActiveStageKind
import dev.njzy.purevideo.ui.CinemaEnvTarget
import dev.njzy.purevideo.ui.formatCinemaEnvDiag
import dev.njzy.purevideo.ui.isMissingSceneStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaStageFallbackTest {
    private val registry = CinemaSceneRegistry.default
    private val hall: Prefs =
        updateSceneParamInPrefs(
            applySceneSelectionToPrefs(Prefs(envDim = 0.6f), SCENE_ID_GRAND_CINEMA, registry),
            SCENE_ID_GRAND_CINEMA,
            PARAM_GRAND_CINEMA_ROW,
            GrandCinemaSeat.BACK.paramValue,
            registry,
        )
    private val black = CinemaEnvTarget(inPlayer = true, pureBlack = true)

    @Test
    fun onlyAnUnattachedRequestedHallAfterItsTransitionCanFallBack() {
        assertTrue(isMissingSceneStage(ownsScreenGeometry = true, target = black, transitioning = false, attached = false))
        assertFalse(isMissingSceneStage(ownsScreenGeometry = true, target = black, transitioning = true, attached = false))
        assertFalse(isMissingSceneStage(ownsScreenGeometry = true, target = black, transitioning = false, attached = true))
        assertFalse(isMissingSceneStage(ownsScreenGeometry = false, target = black, transitioning = false, attached = false))
        assertFalse(isMissingSceneStage(ownsScreenGeometry = true, target = CinemaEnvTarget.Off, transitioning = false, attached = false))
        assertFalse(isMissingSceneStage(ownsScreenGeometry = true, target = black.copy(pureBlack = false, dim = 0f), transitioning = false, attached = false))
    }

    @Test
    fun stageFailureShowsPassthroughAndRetryRetainsThePreferredSeat() {
        val unavailable = resolveEffectiveSceneState(hall, registry, stageUnavailable = true)
        val visible = projectSceneFallbackPrefs(hall, unavailable)
        assertEquals(CinemaEnvMode.PASSTHROUGH, unavailable.envMode)
        assertFalse(visible.pureBlack)
        assertEquals("透视", formatCinemaEnvDiag(visible, ActiveStageKind.NONE, unavailable).substringBefore(" ("))

        val retry = resolveEffectiveSceneState(hall, registry, stageUnavailable = false)
        assertEquals(SCENE_ID_GRAND_CINEMA, retry.sceneId)
        assertSame(hall, projectSceneFallbackPrefs(hall, retry))
        assertEquals(GrandCinemaSeat.BACK.paramValue, retry.params[PARAM_GRAND_CINEMA_ROW])
        assertTrue(retry.ownsScreenGeometry)
    }

    @Test
    fun otherSourcesAndOrdinaryScenesIgnoreAHallFailure() {
        val nativeHall = hall.copy(native = true)
        val pureBlack = applySceneSelectionToPrefs(Prefs(), SCENE_ID_PURE_BLACK, registry)
        val dimmed = applySceneSelectionToPrefs(Prefs(), SCENE_ID_DIMMED, registry)
        for (other in listOf(nativeHall, pureBlack, dimmed)) {
            val resolved = resolveEffectiveSceneState(other, registry, stageUnavailable = true)
            assertFalse(resolved.ownsScreenGeometry)
            assertEquals(
                resolveEffectiveSceneState(other, registry, stageUnavailable = false).sceneId,
                resolved.sceneId,
            )
        }
    }
}
