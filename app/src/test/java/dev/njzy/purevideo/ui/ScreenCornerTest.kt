package dev.njzy.purevideo.ui

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SQUARE_CORNER_LEVEL
import dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import org.junit.Assert.assertEquals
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
}
