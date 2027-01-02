package dev.njzy.purevideo.plugin.scene.grandcinema

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.scene.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrandCinemaPrefsTest {
    private val gson = Gson()
    private val registry = CinemaSceneRegistry.default

    @Test
    fun legacyBlackCinemaDoesNotBecomeGrandCinema() {
        for (
            raw in listOf(
                """{"pureBlack":true}""",
                """{"pureBlack":true,"dynamicCinemaLight":null,"cinemaRow":null}""",
                """{"pureBlack":true,"cinemaRow":9}""",
            )
        ) {
            val p = applyGlobalCinemaPrefs(Prefs(), checkNotNull(parseGlobalCinemaPrefsJson(raw)), sceneRegistry = registry)
            assertTrue(p.pureBlack)
            assertEquals(SCENE_ID_PURE_BLACK, p.activeSceneId)
            val resolved = resolveEffectiveSceneState(p, registry = registry)
            assertEquals(SCENE_ID_PURE_BLACK, resolved.sceneId)
            assertFalse(resolved.ownsScreenGeometry)
        }
        // GrandCinema default params retain middle row, floor level, and dynamic light ON
        val defaults = GrandCinemaScenePlugin().metadata.defaultParams
        assertEquals(GrandCinemaSeat.MIDDLE.paramValue, defaults[PARAM_GRAND_CINEMA_ROW])
        assertEquals(GrandCinemaLevel.FLOOR.paramValue, defaults[PARAM_GRAND_CINEMA_LEVEL])
        assertEquals("true", defaults[PARAM_GRAND_CINEMA_DYNAMIC_LIGHT])
    }

    @Test
    fun roomAndExplicitLightChoiceSurviveOpeningAnotherVideo() {
        for (row in GrandCinemaSeat.entries) {
            for (dynamic in listOf(true, false)) {
                var first =
                    applySceneSelectionToPrefs(
                        Prefs(pos = 1000L, text = "first"),
                        SCENE_ID_GRAND_CINEMA,
                        registry = registry,
                    )
                first = updateSceneParamInPrefs(first, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_ROW, row.paramValue, registry = registry)
                first = updateSceneParamInPrefs(first, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_LEVEL, GrandCinemaLevel.BALCONY.paramValue, registry = registry)
                first = updateSceneParamInPrefs(first, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_DYNAMIC_LIGHT, dynamic.toString(), registry = registry)

                val saved = gson.toJson(extractGlobalCinemaPrefs(first))
                val second =
                    resolveOpenedVideoPrefs(
                        savedVideo = PersistedVideoPrefs(pos = 500L, text = "second"),
                        global = parseGlobalCinemaPrefsJson(saved),
                        isBili = true,
                        defaultPos = 0L,
                        detectedStereo = detectStereoOnOpen(isMvc3d = false, name = "second.mp4"),
                    )
                val resolved = resolveEffectiveSceneState(second, registry = registry)
                assertTrue(second.pureBlack)
                assertEquals(SCENE_ID_GRAND_CINEMA, resolved.sceneId)
                assertEquals(row.paramValue, resolved.params[PARAM_GRAND_CINEMA_ROW])
                assertEquals(GrandCinemaLevel.BALCONY.paramValue, resolved.params[PARAM_GRAND_CINEMA_LEVEL])
                assertEquals(dynamic, resolved.dynamicLightingActive)
                assertEquals(500L, second.pos)
                assertEquals("second", second.text)
            }
        }
    }

    @Test
    fun leavingGrandCinemaRetainsSeatAndLightParamsButDoesNotReenterIt() {
        var selected = applySceneSelectionToPrefs(Prefs(), SCENE_ID_GRAND_CINEMA, registry = registry)
        selected = updateSceneParamInPrefs(selected, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_ROW, GrandCinemaSeat.BACK.paramValue, registry = registry)
        selected = updateSceneParamInPrefs(selected, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_LEVEL, GrandCinemaLevel.BALCONY.paramValue, registry = registry)
        selected = updateSceneParamInPrefs(selected, SCENE_ID_GRAND_CINEMA, PARAM_GRAND_CINEMA_DYNAMIC_LIGHT, "false", registry = registry)

        val switchedToBlack = applySceneSelectionToPrefs(selected, SCENE_ID_PURE_BLACK, registry = registry)
        val switchedToPass = applySceneSelectionToPrefs(selected, SCENE_ID_PASSTHROUGH, registry = registry)
        for (other in listOf(switchedToBlack, switchedToPass)) {
            val restored = applyGlobalCinemaPrefs(Prefs(), extractGlobalCinemaPrefs(other), sceneRegistry = registry)
            val resolved = resolveEffectiveSceneState(restored, registry = registry)
            assertFalse(resolved.ownsScreenGeometry)
            assertEquals(other.pureBlack, restored.pureBlack)
            assertEquals(other.activeSceneId, restored.activeSceneId)
            val retainedHallParams = restored.sceneParams[SCENE_ID_GRAND_CINEMA]
            assertEquals(GrandCinemaSeat.BACK.paramValue, retainedHallParams?.get(PARAM_GRAND_CINEMA_ROW))
            assertEquals(GrandCinemaLevel.BALCONY.paramValue, retainedHallParams?.get(PARAM_GRAND_CINEMA_LEVEL))
            assertEquals("false", retainedHallParams?.get(PARAM_GRAND_CINEMA_DYNAMIC_LIGHT))
        }
    }
}
