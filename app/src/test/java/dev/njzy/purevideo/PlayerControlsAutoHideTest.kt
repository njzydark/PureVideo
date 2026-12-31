package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.GestureHudPosition
import dev.njzy.purevideo.ui.GestureHudAnchor
import dev.njzy.purevideo.ui.PLAYER_CONTROLS_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.PLAYER_LOCK_PILL_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.PlayerControlsAutoHideDecision
import dev.njzy.purevideo.ui.PlayerScreenTapAction
import dev.njzy.purevideo.ui.computeFittedVideoRect
import dev.njzy.purevideo.ui.computePlayerAugmentOffsets
import dev.njzy.purevideo.ui.hasBlockingPlayerDrawer
import dev.njzy.purevideo.ui.resolveGestureHudPlacement
import dev.njzy.purevideo.ui.resolvePlayerCaptionBarVisible
import dev.njzy.purevideo.ui.resolvePlayerControlsAutoHide
import dev.njzy.purevideo.ui.resolvePlayerScreenTapAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlayerControlsAutoHideTest {
    @Test
    fun normalPlaybackAutoHidesDeterministicallyAt4500ms() {
        assertEquals(4_500L, PLAYER_CONTROLS_AUTO_HIDE_MS)

        // Just before 4.5s -> keep visible
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 4_499L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // At and past 4.5s -> deterministic AUTO_HIDE
        assertEquals(
            PlayerControlsAutoHideDecision.AUTO_HIDE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 4_500L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // Already hidden -> KEEP_VISIBLE (no-op)
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = false,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )
    }

    @Test
    fun lockPillAutoHidesDeterministicallyAt3000msEvenWhenPaused() {
        assertEquals(3_000L, PLAYER_LOCK_PILL_AUTO_HIDE_MS)

        // 2.999s -> keep unlock pill visible
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = true,
                activePlaying = false,
                elapsedSinceLastTouchMs = 2_999L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // 3.0s -> auto-hide unlock pill even when paused
        assertEquals(
            PlayerControlsAutoHideDecision.AUTO_HIDE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = true,
                activePlaying = false,
                elapsedSinceLastTouchMs = 3_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // Once locked pill unmounts (`visible = false`), CaptionBar also hides and single tap re-wakes
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = false,
                locked = true,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertEquals(
            PlayerScreenTapAction.TOUCH_LOCKED,
            resolvePlayerScreenTapAction(
                panel = "",
                leftPanel = "",
                persistentBiliDualWings = false,
                locked = true,
                visible = false,
                barIdle = false,
                elapsedSinceLastTouchMs = 3_500L,
            ),
        )
    }

    @Test
    fun persistentBiliDualWingsAllowAutoHideWhileBlockingStatesKeepBarPinned() {
        // Persistent Bilibili Dual Wings do NOT block auto-hide
        val dualWingsBlocking =
            hasBlockingPlayerDrawer(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = true,
            )
        assertFalse(dualWingsBlocking)
        assertEquals(
            PlayerControlsAutoHideDecision.AUTO_HIDE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 5_000L,
                hasBlockingDrawer = dualWingsBlocking,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // Paused playback keeps controls visible
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = false,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )

        // Blocking drawer, bottom popover, timeline scrubbing, countdown, and error all block auto-hide
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = true,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = true,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = true,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 4,
                hasError = false,
            ),
        )
        assertEquals(
            PlayerControlsAutoHideDecision.KEEP_VISIBLE,
            resolvePlayerControlsAutoHide(
                visible = true,
                locked = true,
                activePlaying = false,
                elapsedSinceLastTouchMs = 10_000L,
                hasBlockingDrawer = false,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = true,
            ),
        )
    }

    @Test
    fun autoHiddenControlsSyncCleanlyWithCaptionBarSingleTapWakeAndMiniGestureHud() {
        // After real auto-hide (`visible = false`), CaptionBar is hidden, single-tap wakes in 1 tap,
        // and BELOW_SCREEN gesture HUD anchors cleanly below the video edge (not shifted upward!)
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = false,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertEquals(
            PlayerScreenTapAction.SHOW_CONTROLS,
            resolvePlayerScreenTapAction(
                panel = "",
                leftPanel = "",
                persistentBiliDualWings = false,
                locked = false,
                visible = false,
                barIdle = false,
                elapsedSinceLastTouchMs = 5_000L,
            ),
        )
        val fitted = computeFittedVideoRect(1600f, 900f, 16f / 9f)
        val offsets = computePlayerAugmentOffsets(1600f, 900f, fitted)
        val hudPlacement =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.BELOW_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
            )
        assertEquals(GestureHudAnchor.BELOW_SCREEN, hudPlacement.anchor)
        assertEquals(offsets.bottomBarOffsetY, hudPlacement.offsetYDp, 0.01f)
    }
}
