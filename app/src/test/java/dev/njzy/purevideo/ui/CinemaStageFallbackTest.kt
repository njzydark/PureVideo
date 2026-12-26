package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaStageFallbackTest {
    private val hall = Prefs(pureBlack = true, grandCinema = true, envDim = 0.6f, cinemaRow = 2)
    private val black = CinemaEnvTarget(inPlayer = true, pureBlack = true)

    @Test
    fun onlyAnUnattachedRequestedHallAfterItsTransitionCanFallBack() {
        val seat = CinemaSeat.BACK
        assertTrue(missingCinemaStage(seat, black, transitioning = false, attached = false))
        assertFalse(missingCinemaStage(seat, black, transitioning = true, attached = false))
        assertFalse(missingCinemaStage(seat, black, transitioning = false, attached = true))
        assertFalse(missingCinemaStage(null, black, transitioning = false, attached = false))
        assertFalse(missingCinemaStage(seat, CinemaEnvTarget.Off, transitioning = false, attached = false))
        assertFalse(missingCinemaStage(seat, black.copy(pureBlack = false, dim = 0.6f), false, false))
    }

    @Test
    fun stageFailureShowsPassthroughAndRetryRetainsThePreferredSeat() {
        val visible = hall.sceneForCinemaStage(unavailable = true)
        assertEquals(CinemaEnvMode.PASSTHROUGH, currentPlayerScene(visible, null).mode)
        assertFalse(visible.grandCinema)
        assertEquals("透视", formatCinemaEnvDiag(visible, ActiveStageKind.NONE).substringBefore(" ("))
        val retry = hall.sceneForCinemaStage(unavailable = false)
        assertSame(hall, retry)
        assertEquals(0.6f, retry.envDim, 0f)
        assertEquals(CinemaSeat.BACK.ordinal, retry.cinemaRow)
        assertTrue(retry.grandCinema)
    }

    @Test
    fun otherSourcesAndOrdinaryScenesIgnoreAHallFailure() {
        for (other in listOf(hall.copy(native = true), hall.copy(grandCinema = false), hall.copy(pureBlack = false))) {
            assertSame(other, other.sceneForCinemaStage(unavailable = true))
        }
    }
}
