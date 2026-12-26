package dev.njzy.purevideo.ui

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaRoomPrefsTest {
    private val gson = Gson()

    @Test
    fun legacyBlackCinemaDoesNotBecomeGrandCinema() {
        for (raw in listOf(
            """{"pureBlack":true}""",
            """{"pureBlack":true,"dynamicCinemaLight":null,"cinemaRow":null}""",
            """{"pureBlack":true,"cinemaRow":9}""",
        )) {
            val p = applyGlobalCinemaPrefs(Prefs(), checkNotNull(parseGlobalCinemaPrefsJson(raw)))
            assertTrue(p.pureBlack)
            assertFalse(p.grandCinema)
            assertEquals(CinemaSeat.MIDDLE.ordinal, p.cinemaRow)
            assertFalse(p.cinemaBalcony)
            assertTrue(p.dynamicCinemaLight)
        }
        assertTrue(Prefs().dynamicCinemaLight)
    }

    @Test
    fun roomAndExplicitLightChoiceSurviveOpeningAnotherVideo() {
        for (row in CinemaSeat.entries) for (dynamic in listOf(true, false)) {
            val first = Prefs(
                pureBlack = true, grandCinema = true, cinemaRow = row.ordinal,
                cinemaBalcony = true, dynamicCinemaLight = dynamic, pos = 1000L, text = "first",
            )
            val saved = gson.toJson(extractGlobalCinemaPrefs(first))
            val second = resolveOpenedVideoPrefs(
                savedVideo = PersistedVideoPrefs(pos = 500L, text = "second"),
                global = parseGlobalCinemaPrefsJson(saved), isBili = true, defaultPos = 0L,
                detectedStereo = detectStereoOnOpen(isMvc3d = false, name = "second.mp4"),
            )
            assertTrue(second.pureBlack && second.grandCinema && second.cinemaBalcony)
            assertEquals(row.ordinal, second.cinemaRow)
            assertEquals(dynamic, second.dynamicCinemaLight)
            assertEquals(500L, second.pos)
            assertEquals("second", second.text)
        }
    }

    @Test
    fun leavingGrandCinemaRetainsSeatButDoesNotReenterIt() {
        val selected = Prefs(
            pureBlack = true, grandCinema = true, cinemaRow = CinemaSeat.BACK.ordinal,
            cinemaBalcony = true, dynamicCinemaLight = false,
        )
        for (other in listOf(selected.copy(grandCinema = false), selected.copy(pureBlack = false))) {
            val restored = applyGlobalCinemaPrefs(Prefs(), extractGlobalCinemaPrefs(other))
            assertFalse(restored.grandCinema)
            assertEquals(other.pureBlack, restored.pureBlack)
            assertEquals(CinemaSeat.BACK.ordinal, restored.cinemaRow)
            assertTrue(restored.cinemaBalcony)
            assertFalse(restored.dynamicCinemaLight)
        }
    }
}
