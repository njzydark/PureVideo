package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.Prefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CinemaSceneSelectionTest {
    @Test
    fun mainAndDrawerChoicesIncludeOneFixedScreenToTheRightOfBlack() {
        val scenes = playerScenes(native = false)
        assertEquals(listOf("透视", "柔暗", "纯黑影院", "巨幕影厅"), scenes.map { it.title })
        assertEquals(scenes.take(3), playerScenes(native = true))
        val black = Prefs(pureBlack = true)
        assertEquals(scenes[2], currentPlayerScene(black, null))
        assertEquals(scenes[2], currentPlayerScene(black.copy(native = true), CinemaSeat.MIDDLE))
        assertEquals(scenes[3], currentPlayerScene(black, CinemaSeat.MIDDLE))
    }

    @Test
    fun diagnosticsFollowTheActiveSeatEvenWhenTheSavedHallFallsBack() {
        val p = Prefs(pureBlack = true, grandCinema = true)
        val stage = ActiveStageKind.FULL
        assertEquals("巨幕影厅", formatCinemaEnvDiag(p, stage, CinemaSeat.MIDDLE).substringBefore(" ("))
        assertEquals("纯黑影院", formatCinemaEnvDiag(p, stage, null).substringBefore(" ("))
    }

    @Test
    fun onlyTheFixedScreenKeepsASeat() {
        val scenes = playerScenes(native = false)
        val hall = scenes.last()
        assertEquals(CinemaSeat.MIDDLE, hall.selectedSeat(null))
        assertEquals(CinemaSeat.FRONT, hall.selectedSeat(CinemaSeat.FRONT))
        scenes.dropLast(1).forEach { assertNull(it.selectedSeat(CinemaSeat.BACK)) }
        assertEquals(scenes[0], currentPlayerScene(Prefs(), CinemaSeat.FRONT))
        assertEquals(scenes[1], currentPlayerScene(Prefs(envDim = 0.5f), CinemaSeat.FRONT))
    }
}
