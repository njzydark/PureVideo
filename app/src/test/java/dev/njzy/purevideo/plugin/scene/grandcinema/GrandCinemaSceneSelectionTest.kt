package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.scene.*
import dev.njzy.purevideo.ui.ActiveStageKind
import dev.njzy.purevideo.ui.formatCinemaEnvDiag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaSceneSelectionTest {
    private val registry = CinemaSceneRegistry.default

    @Test
    fun mainAndDrawerChoicesIncludeGrandCinemaToTheRightOfPureBlackViaSpi() {
        val scenes = registry.listForSurface(nativeSurface = false)
        assertEquals(listOf("透视", "柔暗", "纯黑影院", "巨幕影厅"), scenes.map { it.metadata.title })
        assertEquals(scenes.take(3).map { it.id }, registry.listForSurface(nativeSurface = true).map { it.id })

        val black = Prefs(pureBlack = true)
        assertEquals(SCENE_ID_PURE_BLACK, resolveEffectiveSceneState(black, registry).sceneId)

        val hallPrefs = applySceneSelectionToPrefs(Prefs(), SCENE_ID_GRAND_CINEMA, registry)
        assertEquals(SCENE_ID_GRAND_CINEMA, resolveEffectiveSceneState(hallPrefs, registry).sceneId)
        assertEquals(SCENE_ID_PURE_BLACK, resolveEffectiveSceneState(hallPrefs.copy(native = true), registry).sceneId)
    }

    @Test
    fun diagnosticsFollowActiveSceneEvenWhenSavedHallFallsBack() {
        val hallPrefs = applySceneSelectionToPrefs(Prefs(), SCENE_ID_GRAND_CINEMA, registry)
        val stage = ActiveStageKind.FULL
        val active = resolveEffectiveSceneState(hallPrefs, registry)
        val fellBack = resolveEffectiveSceneState(hallPrefs, registry, sceneryUnavailable = true)

        assertEquals("巨幕影厅", formatCinemaEnvDiag(hallPrefs, stage, active).substringBefore(" ("))
        assertEquals("纯黑影院", formatCinemaEnvDiag(hallPrefs, stage, fellBack).substringBefore(" ("))
    }

    @Test
    fun onlyStageOwningSceneDeclaresScreenGeometryAndSeatControls() {
        val scenes = registry.listForSurface(nativeSurface = false)
        val hall = scenes.last()
        assertEquals(SCENE_ID_GRAND_CINEMA, hall.id)
        assertTrue(hall.metadata.ownsScreenGeometry)
        assertTrue(hall.metadata.supportsDynamicLighting)
        assertTrue(hall.metadata.controls.any { it.key == PARAM_GRAND_CINEMA_ROW })
        assertTrue(hall.metadata.controls.any { it.key == PARAM_GRAND_CINEMA_LEVEL })
        assertTrue(hall.metadata.controls.any { it.key == PARAM_GRAND_CINEMA_DYNAMIC_LIGHT })

        scenes.dropLast(1).forEach { backdrop ->
            assertFalse(backdrop.metadata.ownsScreenGeometry)
            assertFalse(backdrop.metadata.supportsDynamicLighting)
        }
    }
}
