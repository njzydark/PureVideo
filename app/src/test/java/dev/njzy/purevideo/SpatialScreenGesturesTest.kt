package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_SPEED
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_SCRUB_SENSITIVITY
import dev.njzy.purevideo.core.model.GESTURE_LONG_PRESS_SPEED_OPTIONS
import dev.njzy.purevideo.core.model.GestureDoubleTapWindow
import dev.njzy.purevideo.core.model.GestureHudPosition
import dev.njzy.purevideo.core.model.GestureScrubMode
import dev.njzy.purevideo.core.model.GestureSpeedBreakoutMode
import dev.njzy.purevideo.core.model.GlobalCinemaPrefs
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.hasCustomGestureFeel
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import dev.njzy.purevideo.core.model.resolveEffectivePlaybackSpeed
import dev.njzy.purevideo.core.model.sanitizeGestureDoubleTapWindowMs
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressDelayMs
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressSpeed
import dev.njzy.purevideo.core.model.sanitizeGestureScrubSensitivity
import dev.njzy.purevideo.core.model.sanitizeGestureSpeedBreakoutMode
import dev.njzy.purevideo.ui.GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA
import dev.njzy.purevideo.ui.GESTURE_DOUBLE_TAP_WINDOW_MS
import dev.njzy.purevideo.ui.GESTURE_DRAG_DEADZONE_DP
import dev.njzy.purevideo.ui.GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.GESTURE_POST_ACTION_COOLDOWN_MS
import dev.njzy.purevideo.ui.GESTURE_SCRUB_CANCEL_ENTER_UPWARD_DP
import dev.njzy.purevideo.ui.GESTURE_SCRUB_CANCEL_EXIT_UPWARD_DP
import dev.njzy.purevideo.ui.GESTURE_SPEED_BREAKOUT_DRAG_DP
import dev.njzy.purevideo.ui.GESTURE_SPEED_BREAKOUT_HORIZONTAL_DOMINANCE
import dev.njzy.purevideo.ui.GESTURE_VERTICAL_CANCEL_TAP_DP
import dev.njzy.purevideo.ui.GESTURE_WINDOW_FOCUS_LOSS_DEBOUNCE_MS
import dev.njzy.purevideo.ui.GestureDemoCapsuleKind
import dev.njzy.purevideo.ui.GestureDemoMode
import dev.njzy.purevideo.ui.GestureHudAnchor
import dev.njzy.purevideo.ui.GestureHudAvoidance
import dev.njzy.purevideo.ui.GestureInputChannel
import dev.njzy.purevideo.ui.GestureMicroSound
import dev.njzy.purevideo.ui.ScreenPointerFrameAction
import dev.njzy.purevideo.ui.ScrubTickThrottle
import dev.njzy.purevideo.ui.SpatialGestureAction
import dev.njzy.purevideo.ui.SpatialGestureConfig
import dev.njzy.purevideo.ui.SpatialGestureGuards
import dev.njzy.purevideo.ui.SpatialGestureHudState
import dev.njzy.purevideo.ui.SpatialGesturePhase
import dev.njzy.purevideo.ui.SpatialPointerCoordinateTracker
import dev.njzy.purevideo.ui.SpatialScreenGestureArbiter
import dev.njzy.purevideo.ui.SpatialSoundKind
import dev.njzy.purevideo.ui.classifyScreenPointerFrame
import dev.njzy.purevideo.ui.computeFittedVideoRect
import dev.njzy.purevideo.ui.computeGestureArmingStartMs
import dev.njzy.purevideo.ui.computeGestureMaxTapHoldMs
import dev.njzy.purevideo.ui.computePlayerAugmentOffsets
import dev.njzy.purevideo.ui.evaluateGestureDemoFrame
import dev.njzy.purevideo.ui.formatGestureDelaySeconds
import dev.njzy.purevideo.ui.formatGestureDemoSpeedStatus
import dev.njzy.purevideo.ui.formatGestureLongPressDelayLabel
import dev.njzy.purevideo.ui.formatGestureSensitivityLabel
import dev.njzy.purevideo.ui.formatGestureSettingsSummary
import dev.njzy.purevideo.ui.formatGestureSpeedLabel
import dev.njzy.purevideo.ui.formatSpatialScrubDelta
import dev.njzy.purevideo.ui.generateSpatialSoundPcm
import dev.njzy.purevideo.ui.mapSpatialScrubDeltaMs
import dev.njzy.purevideo.ui.resolveEffectiveGestureHudState
import dev.njzy.purevideo.ui.resolveGestureDemoCapsuleOffsetYDp
import dev.njzy.purevideo.ui.resolveGestureDemoCycleDurationMs
import dev.njzy.purevideo.ui.resolveGestureDemoDisabledLabel
import dev.njzy.purevideo.ui.resolveGestureHudPlacement
import dev.njzy.purevideo.ui.resolveOnScreenDanmakuAlphaMultiplier
import dev.njzy.purevideo.ui.resolveSpatialGestureCapabilities
import dev.njzy.purevideo.ui.shouldWakeGestureTimer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialScreenGesturesTest {
    private val defaultConfig = SpatialGestureConfig()
    private val vodGuards =
        SpatialGestureGuards(
            locked = false,
            hasBlockingOverlay = false,
            isLive = false,
            isMvc3d = false,
            durationMs = 3_600_000L, // 1h
            currentPositionMs = 600_000L, // 10m
        )

    // -----------------------------------------------------------------------
    // 1. Single-tap (0ms instant vs 230ms deferred) & Double-tap Play/Pause
    // -----------------------------------------------------------------------

    @Test
    fun singleTapIsZeroMsInstantWhenDoubleTapDisabled() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(doubleTapEnabled = false)

        assertTrue(arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 100L, cfg, vodGuards).isEmpty())
        val upActions = arbiter.onUp(1L, 175L)

        assertEquals(listOf(SpatialGestureAction.SingleTap), upActions)
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
        assertNull(arbiter.nextScheduledTickDelayMs(175L))
    }

    @Test
    fun singleTapWaits230msWindowWhenDoubleTapEnabled() {
        val arbiter = SpatialScreenGestureArbiter()

        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 100L, defaultConfig, vodGuards)
        assertTrue(arbiter.onUp(1L, 160L).isEmpty())
        assertEquals(SpatialGesturePhase.PENDING_SINGLE_TAP, arbiter.phase)
        assertEquals(GESTURE_DOUBLE_TAP_WINDOW_MS, arbiter.nextScheduledTickDelayMs(160L))

        // 1ms before deadline: still pending
        assertTrue(arbiter.onTick(160L + 229L, defaultConfig, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.PENDING_SINGLE_TAP, arbiter.phase)

        // Exactly at 230ms deadline: emits SingleTap
        val tickActions = arbiter.onTick(160L + 230L, defaultConfig, vodGuards)
        assertEquals(listOf(SpatialGestureAction.SingleTap), tickActions)
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
    }

    @Test
    fun doubleTapWithin230msTogglesPlayPauseWithoutSingleTap() {
        val arbiter = SpatialScreenGestureArbiter()

        // Tap 1
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 1_000L, defaultConfig, vodGuards)
        assertTrue(arbiter.onUp(1L, 1_060L).isEmpty())
        assertEquals(SpatialGesturePhase.PENDING_SINGLE_TAP, arbiter.phase)

        // Tap 2 starts 190ms after Tap 1 UP (within 230ms window, anywhere on screen)
        assertTrue(arbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 1_250L, defaultConfig, vodGuards).isEmpty())
        // Even if Tap 2 UP arrives slightly past Tap 1's 230ms mark (1_250 + 70 = 1_320 > 1_290), it's a valid double-tap
        val up2Actions = arbiter.onUp(2L, 1_320L)
        assertEquals(listOf(SpatialGestureAction.DoubleTapTogglePlayPause), up2Actions)
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // Notify UI toggle HUD and confirm 850ms auto-hide
        arbiter.notifyPlayPauseToggled(nowPlaying = false, nowMs = 1_320L)
        val hud = arbiter.hudState as SpatialGestureHudState.PlayPauseToggle
        assertFalse(hud.playing)
        assertEquals(GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS, arbiter.nextScheduledTickDelayMs(1_320L))

        arbiter.onTick(1_320L + 849L, defaultConfig, vodGuards)
        assertTrue(arbiter.hudState is SpatialGestureHudState.PlayPauseToggle)

        arbiter.onTick(1_320L + 850L, defaultConfig, vodGuards)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)
    }

    @Test
    fun secondTapHeldPromotesToLongPressInsteadOfDoubleTap() {
        val arbiter = SpatialScreenGestureArbiter()

        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        arbiter.onUp(1L, 50L)
        arbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 180L, defaultConfig, vodGuards)

        // Hold past 350ms -> locks temp speed instead of double-tap
        val actions = arbiter.onTick(180L + 350L, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertTrue(actions.contains(SpatialGestureAction.StartTempSpeed(2.0f)))
        assertFalse(actions.contains(SpatialGestureAction.DoubleTapTogglePlayPause))
    }

    // -----------------------------------------------------------------------
    // 2. Long-Press Temporary Speed (0-150 silent, 150-350 arming, >=350 lock)
    // -----------------------------------------------------------------------

    @Test
    fun longPressTimelineArmingLockWobbleImmunityAndUnconditionalRestore() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(longPressSpeed = 3.0f)

        arbiter.onDown(10L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)

        // 0..149ms completely silent
        assertTrue(arbiter.onTick(1_149L, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)

        // 150ms enters ARMING (progress 0.0)
        assertTrue(arbiter.onTick(1_150L, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.ARMING, arbiter.phase)
        val arm0 = arbiter.hudState as SpatialGestureHudState.Arming
        assertEquals(3.0f, arm0.targetSpeed, 0.001f)
        assertEquals(0f, arm0.progress, 0.001f)

        // 250ms halfway through 200ms arming ramp (progress 0.5)
        arbiter.onTick(1_250L, cfg, vodGuards)
        val armMid = arbiter.hudState as SpatialGestureHudState.Arming
        assertEquals(0.5f, armMid.progress, 0.01f)

        // 350ms locks into LONG_PRESS_SPEED
        val lockActions = arbiter.onTick(1_350L, cfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertEquals(SpatialGestureHudState.TempSpeed(3.0f), arbiter.hudState)
        assertEquals(
            listOf(
                SpatialGestureAction.StartTempSpeed(3.0f),
                SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_START),
            ),
            lockActions,
        )

        // Once locked, small hand wobble (< 52dp breakout) MUST NOT switch to scrub!
        val wobbleActions = arbiter.onMove(10L, 1_500L, dxDp = 35f, upwardDp = 5f, cfg, vodGuards)
        assertTrue(wobbleActions.isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // Release restores speed immediately and starts 200ms cooldown
        val upActions = arbiter.onUp(10L, 2_000L)
        assertEquals(
            listOf(
                SpatialGestureAction.StopTempSpeed,
                SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_END),
            ),
            upActions,
        )
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)

        // Stray residual pinch within 200ms cooldown is strictly ignored
        assertTrue(arbiter.onDown(11L, GestureInputChannel.SPATIAL_ECS, 2_120L, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // After 200ms cooldown, input works normally again
        arbiter.onDown(12L, GestureInputChannel.SPATIAL_ECS, 2_000L + GESTURE_POST_ACTION_COOLDOWN_MS, cfg, vodGuards)
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)
    }

    @Test
    fun longPressRestoresSpeedUnconditionallyOnCancelOrGuardFlip() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(longPressSpeed = 1.5f)

        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, cfg, vodGuards)
        arbiter.onTick(350L, cfg, vodGuards)
        assertTrue(arbiter.isTempSpeedActive)

        // System CANCEL / window blur / pause unconditionally emits StopTempSpeed
        val cancelActions = arbiter.onCancel(pointerId = null, nowMs = 600L)
        assertTrue(cancelActions.contains(SpatialGestureAction.StopTempSpeed))
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
        assertFalse(arbiter.isTempSpeedActive)

        // Lock flipping mid-hold also unconditionally restores speed
        arbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)
        arbiter.onTick(1_350L, cfg, vodGuards)
        assertTrue(arbiter.isTempSpeedActive)
        val guardCancel = arbiter.onTick(1_400L, cfg, vodGuards.copy(locked = true))
        assertTrue(guardCancel.contains(SpatialGestureAction.StopTempSpeed))
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
    }

    // -----------------------------------------------------------------------
    // 3. Nonlinear Spatial Scrubbing, Arming Morph, Cancel Zone, UP vs CANCEL
    // -----------------------------------------------------------------------

    @Test
    fun nonlinearScrubCurveFineToMinutePrecisionAndClamping() {
        val dur = 3_600_000L // 1 hour
        val origin = 600_000L // 10:00

        // Inside deadzone (18dp) -> 0s
        assertEquals(0L, mapSpatialScrubDeltaMs(15f, origin, dur).deltaMs)
        assertEquals(0L, mapSpatialScrubDeltaMs(-GESTURE_DRAG_DEADZONE_DP, origin, dur).deltaMs)

        // Fine region: small drag (+15dp..+60dp past 18dp deadzone) -> ~5s..30s
        val fineSmall = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 15f, origin, dur)
        assertTrue("Expected +5..+8s, got ${fineSmall.deltaMs}", fineSmall.deltaMs in 5_000L..8_000L)
        val fineMedium = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 60f, origin, dur)
        assertTrue("Expected +24..+32s, got ${fineMedium.deltaMs}", fineMedium.deltaMs in 24_000L..32_000L)

        // Minute-scale acceleration at wide sweep (+260dp past deadzone) exceeds legacy 5-min cap cleanly
        val wideSweep = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 260f, origin, dur)
        assertTrue("Wide sweep on 1h movie must exceed 5 min cap, got ${wideSweep.deltaMs}", wideSweep.deltaMs > 600_000L)
        assertEquals(origin + wideSweep.deltaMs, wideSweep.targetMs)

        // Full comfortable sweep (+395dp past deadzone) reaches end of 1h movie with zero ±5 min cap
        val fullSweep = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 395f, origin, dur)
        assertEquals(dur, fullSweep.targetMs)
        assertEquals(dur - origin, fullSweep.deltaMs)

        // Strict monotonic acceleration (farther sweep moves faster per dp than fine zone)
        val slopeFine = fineMedium.deltaMs / 60.0
        val slopeWide = (wideSweep.deltaMs - fineMedium.deltaMs) / 200.0
        assertTrue("Curve must accelerate smoothly ($slopeWide > $slopeFine)", slopeWide > slopeFine * 2.0)

        // Clamped cleanly to [0, durationMs]
        val clampedZero = mapSpatialScrubDeltaMs(-400f, originMs = 15_000L, durationMs = dur)
        assertEquals(0L, clampedZero.targetMs)
        assertEquals(-15_000L, clampedZero.deltaMs)

        val clampedEnd = mapSpatialScrubDeltaMs(400f, originMs = dur - 20_000L, durationMs = dur)
        assertEquals(dur, clampedEnd.targetMs)
        assertEquals(20_000L, clampedEnd.deltaMs)
    }

    @Test
    fun adaptiveAndFullDurationScrubReachFullEndsWithoutFiveMinuteCapAcrossAllDurations() {
        val durations = listOf(180_000L, 2_700_000L, 7_200_000L) // 3 min, 45 min, 2 hours

        for (dur in durations) {
            // 1. ADAPTIVE @ 1.0x: fine 50dp stays ~20s, strictly monotonic & smooth across 90dp tail knee,
            // and reaches both 00:00 and exact durationMs within <= 400dp effective sweep!
            val fine50 =
                mapSpatialScrubDeltaMs(
                    dxDp = GESTURE_DRAG_DEADZONE_DP + 50f,
                    originMs = 0L,
                    durationMs = dur,
                    mode = GestureScrubMode.ADAPTIVE,
                    sensitivity = 1.0f,
                )
            assertTrue("50dp fine micro-scrub should stay ~18..24s, got ${fine50.deltaMs}", fine50.deltaMs in 18_000L..24_000L)

            // Monotonicity & C¹ smoothness check around 90dp tail-boost threshold
            var prevMs = 0L
            for (stepDp in 1..400) {
                val cur =
                    mapSpatialScrubDeltaMs(
                        dxDp = GESTURE_DRAG_DEADZONE_DP + stepDp.toFloat(),
                        originMs = 0L,
                        durationMs = dur,
                        mode = GestureScrubMode.ADAPTIVE,
                        sensitivity = 1.0f,
                    )
                assertTrue("ADAPTIVE must be monotonically non-decreasing at ${stepDp}dp (dur=$dur)", cur.deltaMs >= prevMs)
                if (stepDp in 88..95) {
                    assertTrue(
                        "No discontinuity across 90dp knee at ${stepDp}dp: jump=${cur.deltaMs - prevMs}ms",
                        cur.deltaMs - prevMs <= 3_000L,
                    )
                }
                prevMs = cur.deltaMs
            }

            // Full forward sweep reaches exact end; full backward sweep from end reaches exact 00:00
            val toEnd =
                mapSpatialScrubDeltaMs(
                    dxDp = GESTURE_DRAG_DEADZONE_DP + 400f,
                    originMs = 0L,
                    durationMs = dur,
                    mode = GestureScrubMode.ADAPTIVE,
                    sensitivity = 1.0f,
                )
            assertEquals("ADAPTIVE 1.0x must reach end for dur=$dur", dur, toEnd.targetMs)
            assertEquals(dur, toEnd.deltaMs)

            val toStart =
                mapSpatialScrubDeltaMs(
                    dxDp = -(GESTURE_DRAG_DEADZONE_DP + 400f),
                    originMs = dur,
                    durationMs = dur,
                    mode = GestureScrubMode.ADAPTIVE,
                    sensitivity = 1.0f,
                )
            assertEquals("ADAPTIVE 1.0x must reach 00:00 for dur=$dur", 0L, toStart.targetMs)
            assertEquals(-dur, toStart.deltaMs)

            // 2. FULL_DURATION @ 1.0x: linear 0% -> 50% at 140dp -> 100% at 280dp
            val linearMid =
                mapSpatialScrubDeltaMs(
                    dxDp = GESTURE_DRAG_DEADZONE_DP + 140f,
                    originMs = 0L,
                    durationMs = dur,
                    mode = GestureScrubMode.FULL_DURATION,
                    sensitivity = 1.0f,
                )
            assertEquals(dur / 2L, linearMid.targetMs)

            val linearFull =
                mapSpatialScrubDeltaMs(
                    dxDp = GESTURE_DRAG_DEADZONE_DP + 280f,
                    originMs = 0L,
                    durationMs = dur,
                    mode = GestureScrubMode.FULL_DURATION,
                    sensitivity = 1.0f,
                )
            assertEquals(dur, linearFull.targetMs)

            val linearBackFull =
                mapSpatialScrubDeltaMs(
                    dxDp = -(GESTURE_DRAG_DEADZONE_DP + 280f),
                    originMs = dur,
                    durationMs = dur,
                    mode = GestureScrubMode.FULL_DURATION,
                    sensitivity = 1.0f,
                )
            assertEquals(0L, linearBackFull.targetMs)
        }

        // 3. Sensitivity scaling (0.5x < 1.0x < 2.0x < 3.0x) on 2h movie
        val twoHours = 7_200_000L
        val adp05 = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 120f, 0L, twoHours, mode = GestureScrubMode.ADAPTIVE, sensitivity = 0.5f)
        val adp10 = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 120f, 0L, twoHours, mode = GestureScrubMode.ADAPTIVE, sensitivity = 1.0f)
        val adp20 = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 120f, 0L, twoHours, mode = GestureScrubMode.ADAPTIVE, sensitivity = 2.0f)
        val adp30 = mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 120f, 0L, twoHours, mode = GestureScrubMode.ADAPTIVE, sensitivity = 3.0f)
        assertTrue(adp05.deltaMs < adp10.deltaMs)
        assertTrue(adp10.deltaMs < adp20.deltaMs)
        assertTrue(adp20.deltaMs < adp30.deltaMs)

        // FULL_DURATION sensitivity scaling: 2.0x reaches 100% in 140dp; 0.5x reaches 50% in 280dp & 100% in 560dp
        assertEquals(
            twoHours,
            mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 140f, 0L, twoHours, mode = GestureScrubMode.FULL_DURATION, sensitivity = 2.0f).targetMs,
        )
        assertEquals(
            twoHours / 2L,
            mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 280f, 0L, twoHours, mode = GestureScrubMode.FULL_DURATION, sensitivity = 0.5f).targetMs,
        )
        assertEquals(
            twoHours,
            mapSpatialScrubDeltaMs(GESTURE_DRAG_DEADZONE_DP + 560f, 0L, twoHours, mode = GestureScrubMode.FULL_DURATION, sensitivity = 0.5f).targetMs,
        )
    }

    @Test
    fun scrubBoundaryTickFiresOnceOnEdgeContactAndDoesNotSpamWhilePinned() {
        val arbiter = SpatialScreenGestureArbiter()
        // Start 6s before the end of a 60s clip (so hitting durationMs stays in detent bucket 0 without boundary tracking)
        val nearEndGuards = vodGuards.copy(durationMs = 60_000L, currentPositionMs = 54_000L)
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, nearEndGuards)
        arbiter.onMove(1L, 40L, dxDp = 24f, upwardDp = 0f, defaultConfig, nearEndGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)

        // First arrival at durationMs emits exactly one SCRUB_TICK
        val hitEnd = arbiter.onMove(1L, 120L, dxDp = 120f, upwardDp = 0f, defaultConfig, nearEndGuards)
        assertEquals(60_000L, (arbiter.hudState as SpatialGestureHudState.HorizontalScrub).targetMs)
        assertEquals(1, hitEnd.count { it == SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK) })

        // Continuing to push past durationMs MUST NOT spam ticks
        val pinned1 = arbiter.onMove(1L, 250L, dxDp = 180f, upwardDp = 0f, defaultConfig, nearEndGuards)
        val pinned2 = arbiter.onMove(1L, 400L, dxDp = 260f, upwardDp = 0f, defaultConfig, nearEndGuards)
        assertFalse(pinned1.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))
        assertFalse(pinned2.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))

        // Sweep all the way back to 0L -> emits one boundary tick on first contact, zero while pinned at 0L
        val hitStart = arbiter.onMove(1L, 520L, dxDp = -220f, upwardDp = 0f, defaultConfig, nearEndGuards)
        assertEquals(0L, (arbiter.hudState as SpatialGestureHudState.HorizontalScrub).targetMs)
        assertEquals(1, hitStart.count { it == SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK) })

        val pinnedStart = arbiter.onMove(1L, 650L, dxDp = -320f, upwardDp = 0f, defaultConfig, nearEndGuards)
        assertFalse(pinnedStart.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))
    }

    @Test
    fun horizontalScrubMorphsFromArmingSupportsCancelZoneHysteresisAndCommitsOnlyOnUp() {
        val arbiter = SpatialScreenGestureArbiter()

        arbiter.onDown(5L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        // Enter ARMING at 200ms
        arbiter.onTick(200L, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, arbiter.phase)

        // Diagonal drag fails 1.45x horizontal dominance (dx=24, dy=18 -> 24 <= 26.1)
        arbiter.onMove(5L, 210L, dxDp = 24f, upwardDp = 18f, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, arbiter.phase)

        // Clean horizontal drag (<350ms, dx=40, dy=6 -> 40 > 8.7) seamlessly morphs ARMING -> HORIZONTAL_SCRUB!
        val enterActions = arbiter.onMove(5L, 230L, dxDp = 40f, upwardDp = 6f, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertTrue(enterActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)))
        assertFalse(enterActions.any { it is SpatialGestureAction.CommitSeek }) // NEVER seeks while dragging!

        val scrub1 = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertFalse(scrub1.isCancelZone)
        assertTrue(scrub1.deltaMs > 0L)

        // Pull upward into cancel zone (>= 96dp)
        val cancelZoneActions =
            arbiter.onMove(
                5L,
                360L,
                dxDp = 90f,
                upwardDp = GESTURE_SCRUB_CANCEL_ENTER_UPWARD_DP + 4f,
                defaultConfig,
                vodGuards,
            )
        assertTrue(cancelZoneActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)))
        assertTrue((arbiter.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)

        // Hysteresis: still in cancel zone at 82dp (> 76dp exit threshold)
        arbiter.onMove(
            5L,
            420L,
            dxDp = 90f,
            upwardDp = GESTURE_SCRUB_CANCEL_EXIT_UPWARD_DP + 6f,
            defaultConfig,
            vodGuards,
        )
        assertTrue((arbiter.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)

        // Pull back down into horizontal band (<= 76dp) -> resumes preview
        arbiter.onMove(
            5L,
            480L,
            dxDp = 90f,
            upwardDp = GESTURE_SCRUB_CANCEL_EXIT_UPWARD_DP - 16f,
            defaultConfig,
            vodGuards,
        )
        val resumed = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertFalse(resumed.isCancelZone)
        val expectedTarget = resumed.targetMs
        val expectedDelta = resumed.deltaMs

        // Normal UP commits exactly one seekTo!
        val upActions = arbiter.onUp(5L, 540L)
        assertEquals(
            listOf(SpatialGestureAction.CommitSeek(targetMs = expectedTarget, deltaMs = expectedDelta)),
            upActions,
        )
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)
    }

    @Test
    fun releasingInCancelZoneDoesNotSeek() {
        val arbiter = SpatialScreenGestureArbiter()
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        arbiter.onMove(1L, 80L, dxDp = 80f, upwardDp = 4f, defaultConfig, vodGuards)
        arbiter.onMove(1L, 140L, dxDp = 80f, upwardDp = 96f, defaultConfig, vodGuards)
        assertTrue((arbiter.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)

        val upActions = arbiter.onUp(1L, 200L)
        assertTrue("Releasing in cancel zone must NOT seek", upActions.isEmpty())
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
    }

    @Test
    fun systemCancelDuringScrubNeverSeeksAndShowsInterruptedToastFor900ms() {
        val arbiter = SpatialScreenGestureArbiter()
        arbiter.onDown(7L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        arbiter.onMove(7L, 100L, dxDp = 120f, upwardDp = 0f, defaultConfig, vodGuards)
        assertTrue(arbiter.isScrubbing)

        // Tracking lost / system CANCEL -> MUST NOT emit CommitSeek!
        val cancelActions = arbiter.onCancel(pointerId = 7L, nowMs = 260L, showInterruptToast = true)
        assertFalse(cancelActions.any { it is SpatialGestureAction.CommitSeek })
        assertTrue(cancelActions.contains(SpatialGestureAction.ShowInterrupted))
        assertTrue(cancelActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)))
        assertTrue(arbiter.hudState is SpatialGestureHudState.Interrupted)
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // 200ms cooldown suppresses residual tap right after interrupt
        assertTrue(arbiter.onDown(8L, GestureInputChannel.SPATIAL_ECS, 350L, defaultConfig, vodGuards).isEmpty())

        // Interrupted capsule auto-hides at 900ms
        arbiter.onTick(260L + GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS - 1L, defaultConfig, vodGuards)
        assertTrue(arbiter.hudState is SpatialGestureHudState.Interrupted)
        arbiter.onTick(260L + GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS, defaultConfig, vodGuards)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)
    }

    @Test
    fun crownRatchetScrubTickFiresPer10sAndRespectsThrottle() {
        val arbiter = SpatialScreenGestureArbiter()
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        // Enter scrub at small delta (+5s -> bucket 0)
        arbiter.onMove(1L, 60L, dxDp = 36f, upwardDp = 0f, defaultConfig, vodGuards)

        // Cross +10s boundary -> emits SCRUB_TICK
        val tick1 = arbiter.onMove(1L, 150L, dxDp = 55f, upwardDp = 0f, defaultConfig, vodGuards)
        assertTrue(tick1.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))

        // Jump rapidly within 20ms (< 55ms throttle) -> suppressed to prevent crackle
        val throttled = arbiter.onMove(1L, 170L, dxDp = 110f, upwardDp = 0f, defaultConfig, vodGuards)
        assertFalse(throttled.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))

        // After 60ms -> next 10s step emits SCRUB_TICK again
        val tick2 = arbiter.onMove(1L, 230L, dxDp = 150f, upwardDp = 0f, defaultConfig, vodGuards)
        assertTrue(tick2.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)))

        val throttle = ScrubTickThrottle(55L)
        assertTrue(throttle.tryAcquire(100L))
        assertFalse(throttle.tryAcquire(140L))
        assertTrue(throttle.tryAcquire(155L))
    }

    // -----------------------------------------------------------------------
    // 4. Boundary Guards (Locked, Blocking Drawer, Live, 3D MVC, Zero Duration)
    // -----------------------------------------------------------------------

    @Test
    fun stateBoundaryGuardsRestrictCapabilitiesAccurately() {
        // Locked: disables double-tap, long-press, horizontal scrub; single-tap is 0ms instant
        val lockedCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(locked = true))
        assertFalse(lockedCaps.canDoubleTap)
        assertFalse(lockedCaps.canLongPressSpeed)
        assertFalse(lockedCaps.canHorizontalScrub)

        val lockedArbiter = SpatialScreenGestureArbiter()
        lockedArbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards.copy(locked = true))
        assertEquals(listOf(SpatialGestureAction.SingleTap), lockedArbiter.onUp(1L, 50L))

        // Blocking overlay (settings drawer / temp left wing / bottom popover): 0ms single-tap dismiss
        val overlayCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(hasBlockingOverlay = true))
        assertFalse(overlayCaps.canDoubleTap)
        assertFalse(overlayCaps.canLongPressSpeed)
        assertFalse(overlayCaps.canHorizontalScrub)

        // Live stream: disables long-press & horizontal scrub, keeps double-tap play/pause
        val liveCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(isLive = true, durationMs = 0L))
        assertTrue(liveCaps.canDoubleTap)
        assertFalse(liveCaps.canLongPressSpeed)
        assertFalse(liveCaps.canHorizontalScrub)

        // 3D MVC Blu-ray: disables long-press speed, keeps double-tap + horizontal scrub
        val mvcCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(isMvc3d = true))
        assertTrue(mvcCaps.canDoubleTap)
        assertFalse(mvcCaps.canLongPressSpeed)
        assertTrue(mvcCaps.canHorizontalScrub)

        // Zero duration: disables horizontal scrub, keeps double-tap + long-press
        val zeroDurCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(durationMs = 0L))
        assertTrue(zeroDurCaps.canDoubleTap)
        assertTrue(zeroDurCaps.canLongPressSpeed)
        assertFalse(zeroDurCaps.canHorizontalScrub)

        // Paused playback: disables long-press speed, keeps double-tap resume & horizontal scrub
        val pausedCaps = resolveSpatialGestureCapabilities(defaultConfig, vodGuards.copy(isPlaying = false))
        assertTrue(pausedCaps.canDoubleTap)
        assertFalse(pausedCaps.canLongPressSpeed)
        assertTrue(pausedCaps.canHorizontalScrub)
    }

    // -----------------------------------------------------------------------
    // 4b. Paused Long-Press Suppression & Bidirectional Speed-to-Scrub Breakout
    // -----------------------------------------------------------------------

    @Test
    fun pausedStateDisablesLongPressSpeedWhileKeepingDoubleTapAndBidirectionalScrub() {
        val pausedGuards = vodGuards.copy(isPlaying = false)
        val arbiter = SpatialScreenGestureArbiter()

        // 1. Long press while paused never arms, never locks speed, and emits zero actions
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 1_000L, defaultConfig, pausedGuards)
        assertNull(arbiter.nextScheduledTickDelayMs(1_000L))
        assertTrue(arbiter.onTick(1_160L, defaultConfig, pausedGuards).isEmpty())
        assertTrue(arbiter.onTick(1_360L, defaultConfig, pausedGuards).isEmpty())
        assertTrue(arbiter.onTick(1_800L, defaultConfig, pausedGuards).isEmpty())
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)
        assertFalse(arbiter.isTempSpeedActive)
        assertTrue(arbiter.onUp(1L, 1_850L).isEmpty())
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // 2. Double-tap while paused resumes playback normally
        arbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 2_000L, defaultConfig, pausedGuards)
        assertTrue(arbiter.onUp(2L, 2_050L).isEmpty())
        assertEquals(SpatialGesturePhase.PENDING_SINGLE_TAP, arbiter.phase)
        arbiter.onDown(3L, GestureInputChannel.SPATIAL_ECS, 2_180L, defaultConfig, pausedGuards)
        assertEquals(listOf(SpatialGestureAction.DoubleTapTogglePlayPause), arbiter.onUp(3L, 2_230L))
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // 3. Horizontal scrub forward (+) while paused works and commits exact seek on UP
        arbiter.onDown(4L, GestureInputChannel.SPATIAL_ECS, 3_000L, defaultConfig, pausedGuards)
        val fwdEnter = arbiter.onMove(4L, 3_090L, dxDp = 50f, upwardDp = 4f, defaultConfig, pausedGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertTrue(fwdEnter.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)))
        val fwdHud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertTrue("Expected positive forward delta while paused, got ${fwdHud.deltaMs}", fwdHud.deltaMs > 0L)
        val fwdCommit = arbiter.onUp(4L, 3_180L)
        assertEquals(
            listOf(SpatialGestureAction.CommitSeek(targetMs = fwdHud.targetMs, deltaMs = fwdHud.deltaMs)),
            fwdCommit,
        )

        // 4. Horizontal scrub backward (-) while paused works even if user pauses >350ms before dragging
        arbiter.onDown(5L, GestureInputChannel.SPATIAL_ECS, 4_000L, defaultConfig, pausedGuards)
        assertTrue(arbiter.onTick(4_500L, defaultConfig, pausedGuards).isEmpty())
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)
        val rewEnter = arbiter.onMove(5L, 4_560L, dxDp = -64f, upwardDp = -5f, defaultConfig, pausedGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertTrue(rewEnter.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)))
        val rewHud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertTrue("Expected negative rewind delta while paused, got ${rewHud.deltaMs}", rewHud.deltaMs < 0L)
        val rewCommit = arbiter.onUp(5L, 4_650L)
        assertEquals(
            listOf(SpatialGestureAction.CommitSeek(targetMs = rewHud.targetMs, deltaMs = rewHud.deltaMs)),
            rewCommit,
        )

        // 5. Playback pausing mid-LONG_PRESS_SPEED immediately restores speed
        arbiter.onDown(6L, GestureInputChannel.SPATIAL_ECS, 6_000L, defaultConfig, vodGuards)
        arbiter.onTick(6_350L, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        val pauseCancel = arbiter.onMove(6L, 6_450L, dxDp = 5f, upwardDp = 0f, defaultConfig, pausedGuards)
        assertTrue(pauseCancel.contains(SpatialGestureAction.StopTempSpeed))
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
    }

    @Test
    fun longPressSpeedIgnoresSmallHorizontalWobbleAndVerticalDrift() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(longPressSpeed = 2.0f)

        // Pre-lock micro-drift anchors speed lock at (dx = +8dp, upward = -6dp)
        arbiter.onDown(10L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)
        arbiter.onMove(10L, 1_120L, dxDp = 8f, upwardDp = -6f, cfg, vodGuards)
        arbiter.onTick(1_350L, cfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // ±35dp horizontal wobble relative to lock anchor stays firmly in LONG_PRESS_SPEED
        assertTrue(arbiter.onMove(10L, 1_450L, dxDp = 8f + 35f, upwardDp = -6f, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertTrue(arbiter.onMove(10L, 1_550L, dxDp = 8f - 35f, upwardDp = -6f, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // Just below 52dp threshold (51dp) stays locked
        assertTrue(arbiter.onMove(10L, 1_650L, dxDp = 8f + 51f, upwardDp = -6f, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // ±60dp vertical drift (pure vertical & diagonal) stays firmly in LONG_PRESS_SPEED
        assertTrue(arbiter.onMove(10L, 1_750L, dxDp = 8f, upwardDp = -6f + 60f, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertTrue(arbiter.onMove(10L, 1_850L, dxDp = 8f - 30f, upwardDp = -6f - 60f, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // Exact 2.0x horizontal dominance boundary (|relDx| == 2.0 * |relDy|) is NOT strictly greater -> stays locked
        val boundaryDy = GESTURE_SPEED_BREAKOUT_DRAG_DP / GESTURE_SPEED_BREAKOUT_HORIZONTAL_DOMINANCE
        assertTrue(
            arbiter.onMove(
                10L,
                1_950L,
                dxDp = 8f + GESTURE_SPEED_BREAKOUT_DRAG_DP,
                upwardDp = -6f + boundaryDy,
                cfg,
                vodGuards,
            ).isEmpty(),
        )
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertEquals(SpatialGestureHudState.TempSpeed(2.0f), arbiter.hudState)

        // Normal UP still restores speed cleanly
        val upActions = arbiter.onUp(10L, 2_050L)
        assertEquals(
            listOf(
                SpatialGestureAction.StopTempSpeed,
                SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_END),
            ),
            upActions,
        )
    }

    @Test
    fun longPressSpeedBreakoutRightwardReanchorsLivePositionCommitsForwardAndNeverRevertsToSpeed() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(longPressSpeed = 2.0f)

        // Start at 10:00 (600s) with small pre-lock drift (dx = +6dp, upward = -8dp)
        arbiter.onDown(20L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)
        arbiter.onMove(20L, 1_120L, dxDp = 6f, upwardDp = -8f, cfg, vodGuards)
        arbiter.onTick(1_350L, cfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)

        // Video plays forward at 2x to 10:12 (612s) before user sweeps right by +52dp
        val livePosMs = 612_000L
        val liveGuards = vodGuards.copy(currentPositionMs = livePosMs)
        val breakoutDx = 6f + GESTURE_SPEED_BREAKOUT_DRAG_DP
        val breakoutUpward = -8f + 10f // |relDy| = 10 -> 52 > 2.0 * 10
        val breakoutActions =
            arbiter.onMove(20L, 4_000L, dxDp = breakoutDx, upwardDp = breakoutUpward, cfg, liveGuards)

        assertEquals(
            listOf(
                SpatialGestureAction.StopTempSpeed,
                SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER),
            ),
            breakoutActions,
        )
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertFalse(arbiter.isTempSpeedActive)
        assertTrue(arbiter.isScrubbing)

        // Re-anchored to live position with 0s delta (zero jump from the 52dp breakout motion!)
        val entryHud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertEquals(livePosMs, entryHud.originMs)
        assertEquals(livePosMs, entryHud.targetMs)
        assertEquals(0L, entryHud.deltaMs)
        assertFalse(entryHud.isCancelZone)

        // Continuing right by +30dp smoothly scrubs from 0s with 0dp active deadzone
        val expectedForward =
            mapSpatialScrubDeltaMs(
                dxDp = 30f,
                originMs = livePosMs,
                durationMs = vodGuards.durationMs,
                deadzoneDp = 0f,
            )
        assertTrue(expectedForward.deltaMs > 0L)
        arbiter.onMove(20L, 4_120L, dxDp = breakoutDx + 30f, upwardDp = breakoutUpward, cfg, liveGuards)
        val forwardHud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertEquals(livePosMs, forwardHud.originMs)
        assertEquals(expectedForward.targetMs, forwardHud.targetMs)
        assertEquals(expectedForward.deltaMs, forwardHud.deltaMs)

        // Holding hand completely still in HORIZONTAL_SCRUB must NEVER revert to LONG_PRESS_SPEED
        assertNull(arbiter.nextScheduledTickDelayMs(4_120L))
        assertTrue(arbiter.onTick(4_600L, cfg, liveGuards).isEmpty())
        assertTrue(arbiter.onTick(5_500L, cfg, liveGuards).isEmpty())
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertFalse(arbiter.isTempSpeedActive)

        // Normal UP commits exact forward seek
        val commitActions = arbiter.onUp(20L, 5_600L)
        assertEquals(
            listOf(
                SpatialGestureAction.CommitSeek(
                    targetMs = expectedForward.targetMs,
                    deltaMs = expectedForward.deltaMs,
                ),
            ),
            commitActions,
        )
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)
        assertEquals(SpatialGestureHudState.Hidden, arbiter.hudState)
    }

    @Test
    fun longPressSpeedBreakoutLeftwardRewindsCleanlyAndSupportsUpwardAndSystemCancel() {
        val cfg = defaultConfig.copy(longPressSpeed = 2.0f)

        // 1. Leftward (-52dp) breakout re-anchors live position, rewinds continuously from 0s, commits on UP
        val arbiter1 = SpatialScreenGestureArbiter()
        arbiter1.onDown(30L, GestureInputChannel.SPATIAL_ECS, 0L, cfg, vodGuards)
        arbiter1.onMove(30L, 100L, dxDp = -4f, upwardDp = 5f, cfg, vodGuards)
        arbiter1.onTick(350L, cfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter1.phase)

        val livePosMs = 618_000L
        val liveGuards = vodGuards.copy(currentPositionMs = livePosMs)
        val breakoutDx = -4f - GESTURE_SPEED_BREAKOUT_DRAG_DP
        val breakoutUpward = 5f - 8f // |relDy| = 8 -> 52 > 16
        val breakoutActions =
            arbiter1.onMove(30L, 3_000L, dxDp = breakoutDx, upwardDp = breakoutUpward, cfg, liveGuards)
        assertEquals(
            listOf(
                SpatialGestureAction.StopTempSpeed,
                SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER),
            ),
            breakoutActions,
        )
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter1.phase)
        val entryHud = arbiter1.hudState as SpatialGestureHudState.HorizontalScrub
        assertEquals(livePosMs, entryHud.originMs)
        assertEquals(livePosMs, entryHud.targetMs)
        assertEquals(0L, entryHud.deltaMs)

        // Continue sliding left by -40dp -> continuous negative rewind from 0s
        val expectedRewind =
            mapSpatialScrubDeltaMs(
                dxDp = -40f,
                originMs = livePosMs,
                durationMs = vodGuards.durationMs,
                deadzoneDp = 0f,
            )
        assertTrue(expectedRewind.deltaMs < 0L)
        arbiter1.onMove(30L, 3_120L, dxDp = breakoutDx - 40f, upwardDp = breakoutUpward, cfg, liveGuards)
        val rewindHud = arbiter1.hudState as SpatialGestureHudState.HorizontalScrub
        assertEquals(expectedRewind.targetMs, rewindHud.targetMs)
        assertEquals(expectedRewind.deltaMs, rewindHud.deltaMs)

        val commitRewind = arbiter1.onUp(30L, 3_240L)
        assertEquals(
            listOf(
                SpatialGestureAction.CommitSeek(
                    targetMs = expectedRewind.targetMs,
                    deltaMs = expectedRewind.deltaMs,
                ),
            ),
            commitRewind,
        )

        // 2. Breakout followed by upward lift into cancel zone (relative to breakout anchor) commits ZERO seek
        val arbiter2 = SpatialScreenGestureArbiter()
        arbiter2.onDown(31L, GestureInputChannel.SPATIAL_ECS, 0L, cfg, vodGuards)
        arbiter2.onMove(31L, 100L, dxDp = 0f, upwardDp = -20f, cfg, vodGuards)
        arbiter2.onTick(350L, cfg, vodGuards)
        arbiter2.onMove(31L, 2_000L, dxDp = -GESTURE_SPEED_BREAKOUT_DRAG_DP, upwardDp = -20f, cfg, liveGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter2.phase)
        arbiter2.onMove(31L, 2_100L, dxDp = -GESTURE_SPEED_BREAKOUT_DRAG_DP - 35f, upwardDp = -20f, cfg, liveGuards)
        assertTrue((arbiter2.hudState as SpatialGestureHudState.HorizontalScrub).deltaMs < 0L)

        // Lift +96dp relative to breakout upward anchor (-20 + 96 = 76dp) -> enters cancel zone
        val cancelZoneActions =
            arbiter2.onMove(
                31L,
                2_220L,
                dxDp = -GESTURE_SPEED_BREAKOUT_DRAG_DP - 35f,
                upwardDp = -20f + GESTURE_SCRUB_CANCEL_ENTER_UPWARD_DP,
                cfg,
                liveGuards,
            )
        assertTrue(cancelZoneActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)))
        assertTrue((arbiter2.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)
        assertTrue("Releasing in cancel zone after breakout must NOT seek", arbiter2.onUp(31L, 2_300L).isEmpty())
        assertEquals(SpatialGesturePhase.IDLE, arbiter2.phase)

        // 3. Breakout followed by system CANCEL emits ZERO seek and shows Interrupted toast
        val arbiter3 = SpatialScreenGestureArbiter()
        arbiter3.onDown(32L, GestureInputChannel.SPATIAL_ECS, 0L, cfg, vodGuards)
        arbiter3.onTick(350L, cfg, vodGuards)
        arbiter3.onMove(32L, 2_000L, dxDp = GESTURE_SPEED_BREAKOUT_DRAG_DP, upwardDp = 0f, cfg, liveGuards)
        arbiter3.onMove(32L, 2_120L, dxDp = GESTURE_SPEED_BREAKOUT_DRAG_DP + 45f, upwardDp = 0f, cfg, liveGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter3.phase)

        val sysCancel = arbiter3.onCancel(pointerId = 32L, nowMs = 2_250L, showInterruptToast = true)
        assertFalse(sysCancel.any { it is SpatialGestureAction.CommitSeek })
        assertTrue(sysCancel.contains(SpatialGestureAction.ShowInterrupted))
        assertTrue(sysCancel.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)))
        assertTrue(arbiter3.hudState is SpatialGestureHudState.Interrupted)
        assertEquals(SpatialGesturePhase.IDLE, arbiter3.phase)
    }

    // -----------------------------------------------------------------------
    // 5. Dual-Channel Deduplication & Physical Hand-Pose Coordinate Tracker
    // -----------------------------------------------------------------------

    @Test
    fun dualChannelDedupPreventsDoubleTriggerBetweenSpatialAndFallback2d() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(doubleTapEnabled = false)

        arbiter.onDown(100L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)
        // Simultaneous 2D fallback DOWN is ignored while spatial pointer owns stream
        assertTrue(arbiter.onDown(200L, GestureInputChannel.FALLBACK_2D, 1_002L, cfg, vodGuards).isEmpty())
        assertEquals(listOf(SpatialGestureAction.SingleTap), arbiter.onUp(100L, 1_060L))

        // Immediate trailing 2D fallback DOWN within dedup window is also suppressed
        assertTrue(arbiter.onDown(201L, GestureInputChannel.FALLBACK_2D, 1_100L, cfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // Pure 2D fallback works cleanly once dedup window passes (emulator / mouse)
        arbiter.onDown(202L, GestureInputChannel.FALLBACK_2D, 1_300L, cfg, vodGuards)
        assertEquals(listOf(SpatialGestureAction.SingleTap), arbiter.onUp(202L, 1_350L))
    }

    @Test
    fun coordinateTrackerPrefersHandPoseOverGazeDriftAndFallsBackTo2d() {
        val tracker = SpatialPointerCoordinateTracker()
        // GazePinch with valid hand pose in meters (+X right, +Y up)
        tracker.begin(
            viewXPx = 640f,
            viewYPx = 360f,
            density = 2f,
            preferDevicePose = true,
            poseX = 0.10f,
            poseY = -0.25f,
            poseZ = -0.45f,
            dpPerMeter = 1200f,
        )
        // Hand moves +5cm right and +8cm up, while eye gaze jitters wildly to the left
        val poseDelta =
            tracker.computeDelta(
                viewXPx = 200f,
                viewYPx = 700f,
                poseX = 0.15f,
                poseY = -0.17f,
                poseZ = -0.45f,
            )
        assertTrue(poseDelta.usedDevicePose)
        assertEquals(60f, poseDelta.dxDp, 0.5f)
        assertEquals(96f, poseDelta.upwardDp, 0.5f)

        // 2D fallback (emulator / mouse): view +Y down inverts to upward positive
        tracker.begin(viewXPx = 500f, viewYPx = 400f, density = 2f, preferDevicePose = false)
        val mouseDelta = tracker.computeDelta(viewXPx = 620f, viewYPx = 240f)
        assertFalse(mouseDelta.usedDevicePose)
        assertEquals(60f, mouseDelta.dxDp, 0.1f)
        assertEquals(80f, mouseDelta.upwardDp, 0.1f)
    }

    // -----------------------------------------------------------------------
    // 5b. Real-Hardware B3110 Regression Guards (90Hz Hold, Hover Isolation, 18dp/1.45x Scrub)
    // -----------------------------------------------------------------------

    @Test
    fun highFrequency90HzMoveWith40dpVerticalDipArmsAt150msAndLocks2xWithoutRestartingTimer() {
        val arbiter = SpatialScreenGestureArbiter()
        val cfg = defaultConfig.copy(longPressSpeed = 2.0f)

        var prevPhase = arbiter.phase
        var prevHud = arbiter.hudState
        arbiter.onDown(42L, GestureInputChannel.SPATIAL_ECS, 1_000L, cfg, vodGuards)
        assertTrue(
            "Initial DOWN must wake timer for 150ms arming deadline",
            shouldWakeGestureTimer(
                prevPhase = prevPhase,
                nextPhase = arbiter.phase,
                prevHud = prevHud,
                nextHud = arbiter.hudState,
                nextTickDelayMs = arbiter.nextScheduledTickDelayMs(1_000L),
            ),
        )
        prevPhase = arbiter.phase
        prevHud = arbiter.hudState

        var sawArmingAtOrAfter150 = false
        var lockAtMs = -1L
        var steadyStateTimerWakeups = 0
        var totalTimerWakeupsDuringMoves = 0

        // Simulate 90 Hz (~11ms) pinch jitter with gradual 40dp wrist dip (far below 110dp suppress gate)
        var t = 1_011L
        var frame = 1
        while (t <= 1_400L) {
            val frac = ((t - 1_000L).toFloat() / 350f).coerceIn(0f, 1f)
            val dxDp = if (frame % 2 == 0) 4.5f else -3.5f
            val upwardDp = -40f * frac // natural 40dp downward hand settle while pinching
            val actions = arbiter.onMove(42L, t, dxDp, upwardDp, cfg, vodGuards)

            val nextPhase = arbiter.phase
            val nextHud = arbiter.hudState
            val woke =
                shouldWakeGestureTimer(
                    prevPhase = prevPhase,
                    nextPhase = nextPhase,
                    prevHud = prevHud,
                    nextHud = nextHud,
                    nextTickDelayMs = arbiter.nextScheduledTickDelayMs(t),
                )
            if (woke) {
                totalTimerWakeupsDuringMoves++
                if (prevPhase == nextPhase) {
                    steadyStateTimerWakeups++
                }
            }

            assertFalse(
                "40dp natural vertical wrist dip must NEVER suppress long-press at t=$t",
                nextPhase == SpatialGesturePhase.SUPPRESSED_VERTICAL,
            )
            if (t - 1_000L in 150L..349L) {
                assertEquals(SpatialGesturePhase.ARMING, nextPhase)
                sawArmingAtOrAfter150 = true
            }
            if (actions.contains(SpatialGestureAction.StartTempSpeed(2.0f))) {
                lockAtMs = t - 1_000L
            }

            prevPhase = nextPhase
            prevHud = nextHud
            t += 11L
            frame++
        }

        assertTrue("Expected ARMING between 150ms and 350ms", sawArmingAtOrAfter150)
        assertTrue("Expected 2.0x lock right at ~350ms, got $lockAtMs", lockAtMs in 350L..365L)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
        assertEquals(SpatialGestureHudState.TempSpeed(2.0f), arbiter.hudState)
        assertEquals(
            "90Hz steady-state MOVE / ARMING progress updates must NEVER restart LaunchedEffect timer",
            0,
            steadyStateTimerWakeups,
        )
        assertTrue(
            "At most 1 phase-boundary wakeup (POINTER_DOWN->ARMING) during 36 frames, got $totalTimerWakeupsDuringMoves",
            totalTimerWakeupsDuringMoves <= 1,
        )

        // Release cleanly restores speed
        val upActions = arbiter.onUp(42L, 1_900L)
        assertTrue(upActions.contains(SpatialGestureAction.StopTempSpeed))
        assertEquals(SpatialGesturePhase.IDLE, arbiter.phase)

        // Unmistakable large vertical swipe (>= 110dp) still suppresses cleanly
        val verticalArbiter = SpatialScreenGestureArbiter()
        verticalArbiter.onDown(43L, GestureInputChannel.SPATIAL_ECS, 3_000L, cfg, vodGuards)
        verticalArbiter.onMove(
            43L,
            3_120L,
            dxDp = 8f,
            upwardDp = -GESTURE_VERTICAL_CANCEL_TAP_DP,
            cfg,
            vodGuards,
        )
        assertEquals(SpatialGesturePhase.SUPPRESSED_VERTICAL, verticalArbiter.phase)
    }

    @Test
    fun hoverAndAuxiliaryPointerFramesNeverCancelActiveGesture() {
        // 1. Enter / Exit hover frames from eye gaze or opposite hand are strictly ignored
        assertEquals(
            ScreenPointerFrameAction.IGNORE,
            classifyScreenPointerFrame(
                isEnterOrExit = true,
                isReleaseEvent = false,
                trackedPointerPresent = false,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = false,
            ),
        )
        assertEquals(
            ScreenPointerFrameAction.IGNORE,
            classifyScreenPointerFrame(
                isEnterOrExit = true,
                isReleaseEvent = false,
                trackedPointerPresent = true,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = false,
            ),
        )

        // 2. Unrelated hover MOVE (second hand / eye gaze moving with different pointerId) -> IGNORE
        assertEquals(
            ScreenPointerFrameAction.IGNORE,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = false,
                trackedPointerPresent = false,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = false,
            ),
        )

        // 3. Unrelated second pointer Press / Move / Release while another pointer is still pressed -> IGNORE
        assertEquals(
            ScreenPointerFrameAction.IGNORE,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = true,
                trackedPointerPresent = false,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = true,
            ),
        )

        // 4. Only missing-pointer Release with ZERO pressed pointers terminates safely
        assertEquals(
            ScreenPointerFrameAction.END_MISSING_RELEASE,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = true,
                trackedPointerPresent = false,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = false,
            ),
        )

        // 5. Tracked pointer Move / real UP / synthetic Compose ACTION_CANCEL (!pressed && consumed)
        assertEquals(
            ScreenPointerFrameAction.MOVE,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = false,
                trackedPointerPresent = true,
                trackedPointerPressed = true,
                trackedPointerConsumed = false,
                anyPointerPressed = true,
            ),
        )
        assertEquals(
            ScreenPointerFrameAction.UP,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = true,
                trackedPointerPresent = true,
                trackedPointerPressed = false,
                trackedPointerConsumed = false,
                anyPointerPressed = false,
            ),
        )
        assertEquals(
            ScreenPointerFrameAction.CANCEL,
            classifyScreenPointerFrame(
                isEnterOrExit = false,
                isReleaseEvent = true,
                trackedPointerPresent = true,
                trackedPointerPressed = false,
                trackedPointerConsumed = true,
                anyPointerPressed = false,
            ),
        )

        // 6. End-to-end simulation: interleaved hover frames during hold never cancel 2.0x lock
        val arbiter = SpatialScreenGestureArbiter()
        arbiter.onDown(7L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        val hoverFrames =
            listOf(
                Triple(true, false, false), // Enter
                Triple(false, false, false), // Aux hover Move (no tracked pointer)
                Triple(true, false, false), // Exit
                Triple(false, true, true), // Aux Release while primary still pressed
            )
        for ((idx, frame) in hoverFrames.withIndex()) {
            val action =
                classifyScreenPointerFrame(
                    isEnterOrExit = frame.first,
                    isReleaseEvent = frame.second,
                    trackedPointerPresent = false,
                    trackedPointerPressed = false,
                    trackedPointerConsumed = false,
                    anyPointerPressed = frame.third,
                )
            assertEquals("Hover/aux frame #$idx must be ignored", ScreenPointerFrameAction.IGNORE, action)
        }
        // Gesture remains uninterrupted and locks cleanly at 350ms
        val lockActions = arbiter.onTick(350L, defaultConfig, vodGuards)
        assertTrue(lockActions.contains(SpatialGestureAction.StartTempSpeed(2.0f)))
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, arbiter.phase)
    }

    @Test
    fun relaxed18dpAnd145xHorizontalDominanceSmoothlyEntersMiniScrubBar() {
        val arbiter = SpatialScreenGestureArbiter()
        val tracker = SpatialPointerCoordinateTracker()
        // Default window-local coordinate tracking (preferDevicePose = false)
        tracker.begin(viewXPx = 800f, viewYPx = 450f, density = 2f)

        arbiter.onDown(9L, GestureInputChannel.SPATIAL_ECS, 1_000L, defaultConfig, vodGuards)

        // 17dp horizontal is still within 18dp deadzone
        val d17 = tracker.computeDelta(viewXPx = 834f, viewYPx = 450f)
        assertFalse(d17.usedDevicePose)
        arbiter.onMove(9L, 1_040L, d17.dxDp, d17.upwardDp, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)

        // 18dp horizontal with 13dp vertical (18 <= 1.45 * 13 = 18.85) stays out of scrub
        val dSteep = tracker.computeDelta(viewXPx = 836f, viewYPx = 476f)
        arbiter.onMove(9L, 1_070L, dSteep.dxDp, dSteep.upwardDp, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.POINTER_DOWN, arbiter.phase)

        // 18dp horizontal with 12dp vertical (18 > 1.45 * 12 = 17.4) smoothly enters HORIZONTAL_SCRUB!
        val dEnter = tracker.computeDelta(viewXPx = 836f, viewYPx = 474f)
        val enterActions = arbiter.onMove(9L, 1_100L, dEnter.dxDp, dEnter.upwardDp, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertTrue(enterActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)))
        assertTrue(arbiter.hudState is SpatialGestureHudState.HorizontalScrub)

        // Continue sliding right to +78dp (60dp past 18dp deadzone) -> previews ~+28s forward
        val dSweep = tracker.computeDelta(viewXPx = 956f, viewYPx = 460f)
        arbiter.onMove(9L, 1_220L, dSweep.dxDp, dSweep.upwardDp, defaultConfig, vodGuards)
        val scrubHud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertFalse(scrubHud.isCancelZone)
        assertTrue("Expected +24..+32s preview, got ${scrubHud.deltaMs}", scrubHud.deltaMs in 24_000L..32_000L)

        // Release commits single seekTo
        val commit = arbiter.onUp(9L, 1_300L)
        assertEquals(
            listOf(SpatialGestureAction.CommitSeek(targetMs = scrubHud.targetMs, deltaMs = scrubHud.deltaMs)),
            commit,
        )

        // Double-tap remains tolerant of 28dp micro-drift under 30dp tap slop
        val tapArbiter = SpatialScreenGestureArbiter()
        tapArbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 5_000L, defaultConfig, vodGuards)
        tapArbiter.onMove(1L, 5_030L, dxDp = 16f, upwardDp = -22f, defaultConfig, vodGuards) // dist = 27.2dp <= 30dp
        tapArbiter.onUp(1L, 5_060L)
        assertEquals(SpatialGesturePhase.PENDING_SINGLE_TAP, tapArbiter.phase)
        tapArbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 5_180L, defaultConfig, vodGuards)
        tapArbiter.onMove(2L, 5_210L, dxDp = -14f, upwardDp = 24f, defaultConfig, vodGuards) // dist = 27.8dp <= 30dp
        val dtActions = tapArbiter.onUp(2L, 5_240L)
        assertEquals(listOf(SpatialGestureAction.DoubleTapTogglePlayPause), dtActions)
    }

    @Test
    fun timerWakeupGateWakesOnlyOnPhaseTransitionsAndNewTransientCapsules() {
        // Quiescent / no scheduled delay -> never wakes
        assertFalse(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.ARMING,
                nextPhase = SpatialGesturePhase.LONG_PRESS_SPEED,
                prevHud = SpatialGestureHudState.Arming(2.0f, 1f),
                nextHud = SpatialGestureHudState.TempSpeed(2.0f),
                nextTickDelayMs = null,
            ),
        )
        // Steady-state POINTER_DOWN or ARMING progress updates -> never wakes
        assertFalse(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.POINTER_DOWN,
                nextPhase = SpatialGesturePhase.POINTER_DOWN,
                prevHud = SpatialGestureHudState.Hidden,
                nextHud = SpatialGestureHudState.Hidden,
                nextTickDelayMs = 120L,
            ),
        )
        assertFalse(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.ARMING,
                nextPhase = SpatialGesturePhase.ARMING,
                prevHud = SpatialGestureHudState.Arming(2.0f, 0.2f),
                nextHud = SpatialGestureHudState.Arming(2.0f, 0.25f),
                nextTickDelayMs = 16L,
            ),
        )
        // Phase transitions into timer-driven states -> wakes once
        assertTrue(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.POINTER_DOWN,
                nextPhase = SpatialGesturePhase.PENDING_SINGLE_TAP,
                prevHud = SpatialGestureHudState.Hidden,
                nextHud = SpatialGestureHudState.Hidden,
                nextTickDelayMs = GESTURE_DOUBLE_TAP_WINDOW_MS,
            ),
        )
        // New transient PlayPauseToggle / Interrupted seq -> wakes once even within IDLE phase
        assertTrue(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.IDLE,
                nextPhase = SpatialGesturePhase.IDLE,
                prevHud = SpatialGestureHudState.PlayPauseToggle(playing = false, seq = 1),
                nextHud = SpatialGestureHudState.PlayPauseToggle(playing = true, seq = 2),
                nextTickDelayMs = GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS,
            ),
        )
        assertTrue(
            shouldWakeGestureTimer(
                prevPhase = SpatialGesturePhase.HORIZONTAL_SCRUB,
                nextPhase = SpatialGesturePhase.IDLE,
                prevHud = SpatialGestureHudState.HorizontalScrub(0L, 10_000L, 60_000L, 10_000L, false),
                nextHud = SpatialGestureHudState.Interrupted(seq = 3),
                nextTickDelayMs = GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS,
            ),
        )
        assertTrue(
            "Focus-loss debounce must outlast transient Augment creation (~60ms) while aborting promptly",
            GESTURE_WINDOW_FOCUS_LOSS_DEBOUNCE_MS in 150L..350L,
        )
    }

    // -----------------------------------------------------------------------
    // 6. 3-Position HUD Placement & Danmaku / Bottom-Bar Spatial Avoidance
    // -----------------------------------------------------------------------

    @Test
    fun gestureHudPlacementAvoidsBottomBarAndAboveAndOnScreenDanmaku() {
        val fitted = computeFittedVideoRect(1600f, 900f, 16f / 9f)
        val offsets = computePlayerAugmentOffsets(1600f, 900f, fitted)

        // 1a. BELOW_SCREEN with bottom bar hidden -> below screen outside edge
        val belowHidden =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.BELOW_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
            )
        assertEquals(GestureHudAnchor.BELOW_SCREEN, belowHidden.anchor)
        assertEquals(offsets.bottomBarOffsetY, belowHidden.offsetYDp, 0.01f)
        assertEquals(GestureHudAvoidance.NONE, belowHidden.avoidance)

        // 1b. BELOW_SCREEN with bottom bar expanded -> auto-shifts above bottom bar
        val belowExpanded =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.BELOW_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = true,
            )
        assertEquals(GestureHudAnchor.ABOVE_BOTTOM_BAR, belowExpanded.anchor)
        assertEquals(offsets.bottomBarOffsetY - 12f, belowExpanded.offsetYDp, 0.01f)
        assertEquals(GestureHudAvoidance.SHIFTED_ABOVE_BOTTOM_BAR, belowExpanded.avoidance)

        // 2a. ABOVE_SCREEN without above-screen danmaku -> top edge outside screen
        val aboveClean =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
                showAboveScreenDanmaku = false,
            )
        assertEquals(GestureHudAnchor.ABOVE_SCREEN, aboveClean.anchor)
        assertEquals(offsets.topDanmakuOffsetY, aboveClean.offsetYDp, 0.01f)

        // 2b. ABOVE_SCREEN with above-screen danmaku & bottom bar hidden -> hugs top screen edge
        // directly in front of dimmed overhead 3D danmaku (NEVER floats onto ceiling or drops below!)
        val stripH = 180f
        val dmDepth = 10f
        val dmTilt = 25f
        val expectedZ = maxOf(24f, dmDepth + (stripH * sin(dmTilt * PI / 180.0)).toFloat() + 14f)
        val aboveLiftedBarHidden =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
                showAboveScreenDanmaku = true,
                aboveDanmakuStripHeightDp = stripH,
                dmDepthDp = dmDepth,
                dmTiltDeg = dmTilt,
            )
        assertEquals(GestureHudAnchor.ABOVE_SCREEN, aboveLiftedBarHidden.anchor)
        assertEquals(offsets.topDanmakuOffsetY, aboveLiftedBarHidden.offsetYDp, 0.01f)
        assertEquals(expectedZ, aboveLiftedBarHidden.zOffsetDp, 0.05f)
        assertEquals(GestureHudAvoidance.LIFTED_OVER_ABOVE_DANMAKU, aboveLiftedBarHidden.avoidance)

        // 2c. ABOVE_SCREEN with above-screen danmaku & bottom bar visible -> identical ABOVE_SCREEN lifted clearance
        val aboveLiftedBarVisible =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = true,
                showAboveScreenDanmaku = true,
                aboveDanmakuStripHeightDp = stripH,
                dmDepthDp = dmDepth,
                dmTiltDeg = dmTilt,
            )
        assertEquals(aboveLiftedBarHidden, aboveLiftedBarVisible)

        // 3. CENTER_SCREEN -> zOffset = max(16f, dmDepthDp + 12f)
        val centerZeroDepth =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.CENTER_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
                onScreenDanmakuActive = true,
                dmDepthDp = 0f,
            )
        assertEquals(GestureHudAnchor.CENTER_SCREEN, centerZeroDepth.anchor)
        assertEquals(16f, centerZeroDepth.zOffsetDp, 0.01f)
        assertEquals(GestureHudAvoidance.ELEVATED_OVER_ON_SCREEN_DANMAKU, centerZeroDepth.avoidance)

        val centerDeepDm =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.CENTER_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
                onScreenDanmakuActive = true,
                dmDepthDp = 20f,
            )
        assertEquals(32f, centerDeepDm.zOffsetDp, 0.01f)

        // On-screen danmaku dims to 0.35f ONLY for CENTER_SCREEN during LONG_PRESS_SPEED / HORIZONTAL_SCRUB
        assertEquals(
            GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA,
            resolveOnScreenDanmakuAlphaMultiplier(
                GestureHudPosition.CENTER_SCREEN,
                SpatialGesturePhase.LONG_PRESS_SPEED,
                onScreenDanmakuActive = true,
            ),
            0.001f,
        )
        assertEquals(
            GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA,
            resolveOnScreenDanmakuAlphaMultiplier(
                GestureHudPosition.CENTER_SCREEN,
                SpatialGesturePhase.HORIZONTAL_SCRUB,
                onScreenDanmakuActive = true,
            ),
            0.001f,
        )
        assertEquals(
            1f,
            resolveOnScreenDanmakuAlphaMultiplier(
                GestureHudPosition.CENTER_SCREEN,
                SpatialGesturePhase.IDLE,
                onScreenDanmakuActive = true,
            ),
            0.001f,
        )
        assertEquals(
            1f,
            resolveOnScreenDanmakuAlphaMultiplier(
                GestureHudPosition.BELOW_SCREEN,
                SpatialGesturePhase.HORIZONTAL_SCRUB,
                onScreenDanmakuActive = true,
            ),
            0.001f,
        )
    }

    // -----------------------------------------------------------------------
    // 7. Procedural Gesture Micro-SFX & Formatting & Prefs Persistence
    // -----------------------------------------------------------------------

    @Test
    fun proceduralGestureSoundsGenerateValidBounded48kPcm() {
        val gestureSounds =
            listOf(
                SpatialSoundKind.GESTURE_PAUSE,
                SpatialSoundKind.GESTURE_PLAY,
                SpatialSoundKind.GESTURE_SPEED_START,
                SpatialSoundKind.GESTURE_SPEED_END,
                SpatialSoundKind.GESTURE_SCRUB_ENTER,
                SpatialSoundKind.GESTURE_SCRUB_TICK,
                SpatialSoundKind.GESTURE_CANCEL,
            )
        for (kind in gestureSounds) {
            val pcm = generateSpatialSoundPcm(kind)
            assertTrue("$kind PCM should be non-empty", pcm.size > 500)
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$kind PCM should have audible waveform (peak=$peak)", peak in 100..31_000)
        }
    }

    @Test
    fun globalCinemaPrefsLegacyBackwardCompatibilityAndRoundTrip() {
        // Legacy JSON from v1.0.55 without any gesture fields -> safe defaults preserved (including breakout=STANDARD & persistentPauseHud=true)
        val legacyJson = """{"pureBlack":true,"autoPauseOnDoff":false,"separateCinemaWindow":true}"""
        val parsed = parseGlobalCinemaPrefsJson(legacyJson)
        assertNotNull(parsed)
        assertEquals(GestureHudPosition.BELOW_SCREEN.prefValue, parsed!!.gestureHudPosition)
        assertTrue(parsed.gestureDoubleTapPlayPause)
        assertEquals(DEFAULT_GESTURE_LONG_PRESS_SPEED, parsed.gestureLongPressSpeed, 0.001f)
        assertTrue(parsed.gestureHorizontalScrub)
        assertEquals(DEFAULT_GESTURE_LONG_PRESS_DELAY_MS, parsed.gestureLongPressDelayMs)
        assertEquals(GestureScrubMode.ADAPTIVE.prefValue, parsed.gestureScrubMode)
        assertEquals(DEFAULT_GESTURE_SCRUB_SENSITIVITY, parsed.gestureScrubSensitivity, 0.001f)
        assertEquals(GestureDoubleTapWindow.STANDARD.windowMs, parsed.gestureDoubleTapWindowMs)
        assertEquals(GestureSpeedBreakoutMode.STANDARD.prefValue, parsed.gestureSpeedBreakoutMode)
        assertTrue(parsed.gesturePersistentPauseHud)

        // Explicit custom settings including OFF / 2.5x / full-duration / sensitivity / relaxed / guarded / persistent=false round-trip cleanly
        val custom =
            GlobalCinemaPrefs(
                gestureHudPosition = GestureHudPosition.CENTER_SCREEN.prefValue,
                gestureDoubleTapPlayPause = false,
                gestureLongPressSpeed = 2.5f,
                gestureHorizontalScrub = false,
                gestureLongPressDelayMs = 600,
                gestureScrubMode = GestureScrubMode.FULL_DURATION.prefValue,
                gestureScrubSensitivity = 2.3f,
                gestureDoubleTapWindowMs = GestureDoubleTapWindow.RELAXED.windowMs,
                gestureSpeedBreakoutMode = GestureSpeedBreakoutMode.OFF.prefValue,
                gesturePersistentPauseHud = false,
            )
        val encoded = com.google.gson.Gson().toJson(custom)
        val decoded = parseGlobalCinemaPrefsJson(encoded)!!
        assertEquals(GestureHudPosition.CENTER_SCREEN.prefValue, decoded.gestureHudPosition)
        assertFalse(decoded.gestureDoubleTapPlayPause)
        assertEquals(2.5f, decoded.gestureLongPressSpeed, 0.001f)
        assertFalse(decoded.gestureHorizontalScrub)
        assertEquals(600, decoded.gestureLongPressDelayMs)
        assertEquals(GestureScrubMode.FULL_DURATION.prefValue, decoded.gestureScrubMode)
        assertEquals(2.3f, decoded.gestureScrubSensitivity, 0.001f)
        assertEquals(GestureDoubleTapWindow.RELAXED.windowMs, decoded.gestureDoubleTapWindowMs)
        assertEquals(GestureSpeedBreakoutMode.OFF.prefValue, decoded.gestureSpeedBreakoutMode)
        assertFalse(decoded.gesturePersistentPauseHud)

        // Extract -> Apply preserves all Tier 3 gesture settings onto opened video Prefs
        val applied = applyGlobalCinemaPrefs(Prefs(pos = 42_000L), decoded, isBili = false)
        assertEquals(42_000L, applied.pos)
        assertEquals(GestureHudPosition.CENTER_SCREEN.prefValue, applied.gestureHudPosition)
        assertFalse(applied.gestureDoubleTapPlayPause)
        assertEquals(2.5f, applied.gestureLongPressSpeed, 0.001f)
        assertFalse(applied.gestureHorizontalScrub)
        assertEquals(600, applied.gestureLongPressDelayMs)
        assertEquals(GestureScrubMode.FULL_DURATION.prefValue, applied.gestureScrubMode)
        assertEquals(2.3f, applied.gestureScrubSensitivity, 0.001f)
        assertEquals(GestureDoubleTapWindow.RELAXED.windowMs, applied.gestureDoubleTapWindowMs)
        assertEquals(GestureSpeedBreakoutMode.OFF.prefValue, applied.gestureSpeedBreakoutMode)
        assertFalse(applied.gesturePersistentPauseHud)
        val reExtracted = extractGlobalCinemaPrefs(applied)
        assertEquals(decoded.gestureHudPosition, reExtracted.gestureHudPosition)
        assertEquals(decoded.gestureDoubleTapPlayPause, reExtracted.gestureDoubleTapPlayPause)
        assertEquals(decoded.gestureLongPressSpeed, reExtracted.gestureLongPressSpeed, 0.001f)
        assertEquals(decoded.gestureHorizontalScrub, reExtracted.gestureHorizontalScrub)
        assertEquals(decoded.gestureLongPressDelayMs, reExtracted.gestureLongPressDelayMs)
        assertEquals(decoded.gestureScrubMode, reExtracted.gestureScrubMode)
        assertEquals(decoded.gestureScrubSensitivity, reExtracted.gestureScrubSensitivity, 0.001f)
        assertEquals(decoded.gestureDoubleTapWindowMs, reExtracted.gestureDoubleTapWindowMs)
        assertEquals(decoded.gestureSpeedBreakoutMode, reExtracted.gestureSpeedBreakoutMode)
        assertEquals(decoded.gesturePersistentPauseHud, reExtracted.gesturePersistentPauseHud)

        // Sanitizers (including 2.5x option, delay 200..700 step 50, sensitivity 0.5..3.0 step 0.1, window, breakout)
        assertEquals(listOf(0f, 1.5f, 2.0f, 2.5f, 3.0f), GESTURE_LONG_PRESS_SPEED_OPTIONS)
        assertEquals(0f, sanitizeGestureLongPressSpeed(0f), 0.001f)
        assertEquals(1.5f, sanitizeGestureLongPressSpeed(1.5f), 0.001f)
        assertEquals(2.0f, sanitizeGestureLongPressSpeed(2.0f), 0.001f)
        assertEquals(2.5f, sanitizeGestureLongPressSpeed(2.5f), 0.001f)
        assertEquals(3.0f, sanitizeGestureLongPressSpeed(3.0f), 0.001f)
        assertEquals(2.0f, sanitizeGestureLongPressSpeed(Float.NaN), 0.001f)
        assertEquals(3.0f, resolveEffectivePlaybackSpeed(1.0f, 3.0f), 0.001f)
        assertEquals(2.5f, resolveEffectivePlaybackSpeed(1.0f, 2.5f), 0.001f)
        assertEquals(1.25f, resolveEffectivePlaybackSpeed(1.25f, null), 0.001f)

        assertEquals(350, sanitizeGestureLongPressDelayMs(0))
        assertEquals(200, sanitizeGestureLongPressDelayMs(120))
        assertEquals(250, sanitizeGestureLongPressDelayMs(230))
        assertEquals(700, sanitizeGestureLongPressDelayMs(900))
        assertEquals(1.0f, sanitizeGestureScrubSensitivity(0f), 0.001f)
        assertEquals(1.0f, sanitizeGestureScrubSensitivity(Float.NaN), 0.001f)
        assertEquals(0.5f, sanitizeGestureScrubSensitivity(0.2f), 0.001f)
        assertEquals(1.3f, sanitizeGestureScrubSensitivity(1.26f), 0.001f)
        assertEquals(3.0f, sanitizeGestureScrubSensitivity(5.0f), 0.001f)
        assertEquals(180, sanitizeGestureDoubleTapWindowMs(180))
        assertEquals(230, sanitizeGestureDoubleTapWindowMs(0))
        assertEquals(320, sanitizeGestureDoubleTapWindowMs(320))
        assertEquals(GestureSpeedBreakoutMode.STANDARD.prefValue, sanitizeGestureSpeedBreakoutMode(99))
        assertFalse(
            hasCustomGestureFeel(
                longPressDelayMs = 350,
                scrubMode = GestureScrubMode.ADAPTIVE,
                scrubSensitivity = 1.0f,
                doubleTapWindow = GestureDoubleTapWindow.STANDARD,
                speedBreakoutMode = GestureSpeedBreakoutMode.STANDARD,
                persistentPauseHud = true,
            ),
        )
        assertTrue(
            hasCustomGestureFeel(
                longPressDelayMs = 350,
                scrubMode = GestureScrubMode.ADAPTIVE,
                scrubSensitivity = 1.0f,
                doubleTapWindow = GestureDoubleTapWindow.STANDARD,
                speedBreakoutMode = GestureSpeedBreakoutMode.STANDARD,
                persistentPauseHud = false,
            ),
        )

        // Formatting helpers
        assertEquals("+00:15", formatSpatialScrubDelta(15_000L))
        assertEquals("-00:10", formatSpatialScrubDelta(-10_000L))
        assertEquals("+05:00", formatSpatialScrubDelta(300_000L))
        assertEquals("+1:00:00", formatSpatialScrubDelta(3_600_000L))
        assertEquals("00:00", formatSpatialScrubDelta(0L))
        assertEquals("关闭", formatGestureSpeedLabel(0f))
        assertEquals("1.5×", formatGestureSpeedLabel(1.5f))
        assertEquals("2.0×", formatGestureSpeedLabel(2.0f))
        assertEquals("2.5×", formatGestureSpeedLabel(2.5f))
        assertEquals("3.0×", formatGestureSpeedLabel(3.0f))
        assertEquals("0.35", formatGestureDelaySeconds(350))
        assertEquals("0.20s", formatGestureLongPressDelayLabel(200))
        assertEquals("0.60s", formatGestureLongPressDelayLabel(600))
        assertEquals("1.0×", formatGestureSensitivityLabel(1.0f))
        assertEquals("2.4×", formatGestureSensitivityLabel(2.4f))
        assertEquals(
            "双击暂停 · 2.5× 长按 · 水平滑动 · 银幕下方",
            formatGestureSettingsSummary(GestureHudPosition.BELOW_SCREEN, true, 2.5f, true),
        )
    }

    @Test
    fun gestureDemoFrame_doubleTap_coversTapsPauseResumeAndDisabled() {
        // Approach: playing smoothly with visible open pinch halo
        val intro = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.04f)
        assertTrue(intro.enabled)
        assertTrue(intro.cursorVisible)
        assertTrue(intro.screenPlaying)
        assertEquals(1f, intro.screenMotionSpeed, 0.001f)
        assertEquals(GestureDemoCapsuleKind.NONE, intro.capsuleKind)
        assertEquals(0f, intro.pinchAmount, 0.001f)

        // First & second taps contract pinch ring and emit concentric ripples
        val tap1 = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.115f)
        val tap2 = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.195f)
        assertTrue("Tap 1 should pinch", tap1.pinchAmount > 0.6f)
        assertTrue("Tap 1 should emit ripple", tap1.rippleAlpha > 0.2f)
        assertTrue("Tap 2 should pinch", tap2.pinchAmount > 0.6f)
        assertTrue("Tap 2 should emit ripple", tap2.rippleAlpha > 0.2f)

        // Paused phase: screen frozen + "已暂停" capsule visible, flow phase remains completely frozen
        val pausedEarly = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.30f)
        val pausedLate = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.45f)
        assertFalse(pausedEarly.screenPlaying)
        assertEquals(0f, pausedEarly.screenMotionSpeed, 0.001f)
        assertEquals(GestureDemoCapsuleKind.PAUSED, pausedEarly.capsuleKind)
        assertEquals("已暂停", pausedEarly.capsuleText)
        assertEquals(1f, pausedEarly.capsuleAlpha, 0.001f)
        assertEquals(pausedEarly.screenFlowPhase, pausedLate.screenFlowPhase, 0.0001f)
        assertTrue(pausedEarly.screenDimFactor > 0.15f)

        // Resume double-tap pulses then resumes playing with "继续播放" capsule
        val resumeTap = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.655f)
        assertTrue(resumeTap.pinchAmount > 0.6f)
        val resumed = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.80f)
        assertTrue(resumed.screenPlaying)
        assertEquals(1f, resumed.screenMotionSpeed, 0.001f)
        assertEquals(GestureDemoCapsuleKind.PLAYING, resumed.capsuleKind)
        assertEquals("继续播放", resumed.capsuleText)
        assertEquals(1f, resumed.capsuleAlpha, 0.001f)

        // Seamless loop wrap: flow phase maps [0 -> 1]
        val startWrap = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0f)
        val endWrap = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 1f)
        assertEquals(0f, startWrap.screenFlowPhase, 0.0001f)
        assertEquals(1f, endWrap.screenFlowPhase, 0.0001f)

        // Disabled state gently dims screen and renders "双击已关闭"
        val disabled = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.40f, doubleTapEnabled = false)
        assertFalse(disabled.enabled)
        assertFalse(disabled.cursorVisible)
        assertFalse(disabled.screenPlaying)
        assertTrue(disabled.screenDimFactor >= 0.5f)
        assertEquals(GestureDemoCapsuleKind.DISABLED, disabled.capsuleKind)
        assertEquals("双击已关闭", disabled.capsuleText)
        assertEquals(1f, disabled.capsuleAlpha, 0.001f)
    }

    @Test
    fun gestureDemoFrame_longPress_coversArmingArcBoostSpeedsReboundAndDisabled() {
        // 0.15..0.35 arming phase fills clockwise charge arc and displays arming capsule
        val armEarly = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.19f, longPressSpeed = 2.0f)
        val armMid = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.25f, longPressSpeed = 2.0f)
        val armLate = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.33f, longPressSpeed = 2.0f)
        assertEquals(1f, armMid.pinchAmount, 0.001f)
        assertTrue(armEarly.chargeArcProgress < armMid.chargeArcProgress)
        assertTrue(armMid.chargeArcProgress < armLate.chargeArcProgress)
        assertEquals(GestureDemoCapsuleKind.SPEED_ARMING, armMid.capsuleKind)
        assertTrue(armMid.capsuleArmingProgress in 0.35f..0.65f)
        assertEquals("2.0×", armMid.capsuleSpeedLabel)
        assertEquals(1f, armMid.screenMotionSpeed, 0.001f)

        // Locked boost phase responds live to 1.5x / 2.0x / 3.0x speed selection
        val boost15 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.55f, longPressSpeed = 1.5f)
        val boost20 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.55f, longPressSpeed = 2.0f)
        val boost30 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.55f, longPressSpeed = 3.0f)
        assertEquals(GestureDemoCapsuleKind.SPEED_ACTIVE, boost15.capsuleKind)
        assertEquals("1.5× 倍速中", boost15.capsuleText)
        assertEquals(1.5f, boost15.screenMotionSpeed, 0.001f)
        assertEquals("2.0× 倍速中", boost20.capsuleText)
        assertEquals(2.0f, boost20.screenMotionSpeed, 0.001f)
        assertEquals("3.0× 倍速中", boost30.capsuleText)
        assertEquals(3.0f, boost30.screenMotionSpeed, 0.001f)
        assertTrue("Active boost should illuminate breathing glow", boost20.activeGlow >= 0.55f)
        assertTrue("3.0x flow phase should cover more total cycles than 1.5x", boost30.screenFlowPhase > boost15.screenFlowPhase)

        // Smooth release rebound returns pinch & motion speed to normal 1x
        val releasing = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.84f, longPressSpeed = 2.0f)
        assertTrue(releasing.pinchAmount in 0.05f..0.95f)
        assertTrue(releasing.screenMotionSpeed in 1.05f..1.95f)
        val calm = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.95f, longPressSpeed = 2.0f)
        assertEquals(0f, calm.pinchAmount, 0.001f)
        assertEquals(1f, calm.screenMotionSpeed, 0.001f)
        assertEquals(GestureDemoCapsuleKind.NONE, calm.capsuleKind)

        // Disabled (0f) dims stage and displays "长按已关闭"; non-finite falls back safely to 2.0x
        val disabled = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.55f, longPressSpeed = 0f)
        assertFalse(disabled.enabled)
        assertFalse(disabled.cursorVisible)
        assertEquals(GestureDemoCapsuleKind.DISABLED, disabled.capsuleKind)
        assertEquals("长按已关闭", disabled.capsuleText)
        assertEquals("长按已关闭", formatGestureDemoSpeedStatus(0f))
        assertEquals("2.0× 倍速中", formatGestureDemoSpeedStatus(Float.NaN))
    }

    @Test
    fun gestureDemoFrame_horizontalScrub_coversDragTrailMiniBarConfirmAndDisabled() {
        val beforeDrag = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.12f)
        val midDrag = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.38f)
        val endHold = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.66f)
        val releaseConfirm = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.76f)

        // Cursor slides smoothly left -> right with luminous drag trail
        assertTrue(beforeDrag.cursorXNorm < midDrag.cursorXNorm)
        assertTrue(midDrag.cursorXNorm < endHold.cursorXNorm)
        assertTrue("Drag trail should glow during scrub", midDrag.dragTrailAlpha > 0.7f)

        // Mini progress bar tracks origin anchor, advancing target fraction, and "+00:25" live delta
        assertEquals(GestureDemoCapsuleKind.SCRUB_PREVIEW, midDrag.capsuleKind)
        assertEquals(GestureDemoCapsuleKind.SCRUB_PREVIEW, endHold.capsuleKind)
        assertTrue(midDrag.scrubTargetFraction > midDrag.scrubOriginFraction)
        assertTrue(endHold.scrubTargetFraction > midDrag.scrubTargetFraction)
        assertTrue(midDrag.scrubDeltaMs in 1_000L..24_000L)
        assertEquals(25_000L, endHold.scrubDeltaMs)
        assertEquals("+00:25", endHold.scrubDeltaText)
        assertEquals(endHold.scrubOriginMs + 25_000L, endHold.scrubTargetMs)

        // Release emits subtle confirm ripple
        assertTrue("Release should emit confirm ripple", releaseConfirm.rippleAlpha > 0.2f)
        assertTrue(releaseConfirm.pinchAmount < 1f)

        // Disabled horizontal scrub dims stage and shows "滑动已关闭"
        val disabled =
            evaluateGestureDemoFrame(
                GestureDemoMode.HORIZONTAL_SCRUB,
                0.50f,
                horizontalScrubEnabled = false,
            )
        assertFalse(disabled.enabled)
        assertFalse(disabled.cursorVisible)
        assertEquals(GestureDemoCapsuleKind.DISABLED, disabled.capsuleKind)
        assertEquals("滑动已关闭", disabled.capsuleText)

        // Non-finite progress is safely clamped without crashing
        val nanFrame = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, Float.NaN)
        assertEquals(0f, nanFrame.progress, 0.0001f)
    }

    @Test
    fun gestureDemoCapsulePlacement_syncsWithHudPositionAndKeepsDisabledCentered() {
        val above = resolveGestureDemoCapsuleOffsetYDp(GestureHudPosition.ABOVE_SCREEN, GestureDemoCapsuleKind.SPEED_ACTIVE)
        val center = resolveGestureDemoCapsuleOffsetYDp(GestureHudPosition.CENTER_SCREEN, GestureDemoCapsuleKind.SPEED_ACTIVE)
        val below = resolveGestureDemoCapsuleOffsetYDp(GestureHudPosition.BELOW_SCREEN, GestureDemoCapsuleKind.SPEED_ACTIVE)

        assertTrue("ABOVE_SCREEN should offset above mini screen", above < -40f)
        assertEquals(0f, center, 0.001f)
        assertTrue("BELOW_SCREEN should offset below mini screen", below > 40f)
        assertEquals(-above, below, 0.001f)

        // Disabled status pill always stays centered over dimmed mini screen
        GestureHudPosition.entries.forEach { pos ->
            assertEquals(
                0f,
                resolveGestureDemoCapsuleOffsetYDp(pos, GestureDemoCapsuleKind.DISABLED),
                0.001f,
            )
        }

        // All modes expose positive finite cycle durations and non-blank labels
        GestureDemoMode.entries.forEach { mode ->
            assertTrue(resolveGestureDemoCycleDurationMs(mode) in 2500..5000)
            assertTrue(mode.label.isNotBlank())
            assertTrue(resolveGestureDemoDisabledLabel(mode).endsWith("已关闭"))
        }
    }

    // -----------------------------------------------------------------------
    // 8. Dynamic Feel Tuning (2.5x, Delay, Double-Tap Window, Breakout, Persistent Pause HUD)
    // -----------------------------------------------------------------------

    @Test
    fun dynamicLongPressDelayAnd25xSpeedAdjustArmingLockAndMaxTapHold() {
        // 1. Fast 200ms trigger + 2.5x speed: arming at 90ms, lock at 200ms, maxTapHold = 190ms
        assertEquals(90L, computeGestureArmingStartMs(200L))
        assertEquals(190L, computeGestureMaxTapHoldMs(200L))

        val fastCfg = defaultConfig.copy(longPressSpeed = 2.5f, longPressDelayMs = 200L)
        val fastArbiter = SpatialScreenGestureArbiter()
        fastArbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 1_000L, fastCfg, vodGuards)
        assertEquals(90L, fastArbiter.nextScheduledTickDelayMs(1_000L))
        assertTrue(fastArbiter.onTick(1_089L, fastCfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.POINTER_DOWN, fastArbiter.phase)

        fastArbiter.onTick(1_090L, fastCfg, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, fastArbiter.phase)
        assertEquals(2.5f, (fastArbiter.hudState as SpatialGestureHudState.Arming).targetSpeed, 0.001f)

        val lockFast = fastArbiter.onTick(1_200L, fastCfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, fastArbiter.phase)
        assertEquals(SpatialGestureHudState.TempSpeed(2.5f), fastArbiter.hudState)
        assertTrue(lockFast.contains(SpatialGestureAction.StartTempSpeed(2.5f)))
        assertTrue(fastArbiter.onUp(1L, 1_500L).contains(SpatialGestureAction.StopTempSpeed))

        // Tap held 185ms (< 190ms) commits; tap held 195ms (>= 190ms) does not fire tap
        val tapCfg = fastCfg.copy(doubleTapEnabled = false)
        val tapArbiter = SpatialScreenGestureArbiter()
        tapArbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 2_000L, tapCfg, vodGuards)
        assertEquals(listOf(SpatialGestureAction.SingleTap), tapArbiter.onUp(2L, 2_185L))
        tapArbiter.onDown(3L, GestureInputChannel.SPATIAL_ECS, 3_000L, tapCfg, vodGuards)
        assertTrue(tapArbiter.onUp(3L, 3_195L).isEmpty())

        // 2. Deliberate 600ms trigger: arming at 258ms, lock at 600ms, maxTapHold = 590ms
        assertEquals(258L, computeGestureArmingStartMs(600L))
        assertEquals(590L, computeGestureMaxTapHoldMs(600L))

        val slowCfg = defaultConfig.copy(longPressSpeed = 2.5f, longPressDelayMs = 600L)
        val slowArbiter = SpatialScreenGestureArbiter()
        slowArbiter.onDown(4L, GestureInputChannel.SPATIAL_ECS, 0L, slowCfg, vodGuards)
        assertEquals(258L, slowArbiter.nextScheduledTickDelayMs(0L))
        slowArbiter.onTick(257L, slowCfg, vodGuards)
        assertEquals(SpatialGesturePhase.POINTER_DOWN, slowArbiter.phase)
        slowArbiter.onTick(258L, slowCfg, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, slowArbiter.phase)
        slowArbiter.onTick(599L, slowCfg, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, slowArbiter.phase)
        val lockSlow = slowArbiter.onTick(600L, slowCfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, slowArbiter.phase)
        assertTrue(lockSlow.contains(SpatialGestureAction.StartTempSpeed(2.5f)))
    }

    @Test
    fun dynamicDoubleTapWindowAdjustsSingleTapLatencyAndDoubleTapAcceptance() {
        // FAST (180ms): fires SingleTap at 180ms; a second tap at 190ms starts a fresh tap instead of double-tap
        val fastCfg = defaultConfig.copy(doubleTapWindowMs = GestureDoubleTapWindow.FAST.windowMs.toLong())
        val fastArbiter = SpatialScreenGestureArbiter()
        fastArbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, fastCfg, vodGuards)
        assertTrue(fastArbiter.onUp(1L, 50L).isEmpty())
        assertEquals(180L, fastArbiter.nextScheduledTickDelayMs(50L))
        assertTrue(fastArbiter.onTick(50L + 179L, fastCfg, vodGuards).isEmpty())
        assertEquals(listOf(SpatialGestureAction.SingleTap), fastArbiter.onTick(50L + 180L, fastCfg, vodGuards))

        // Second tap at 170ms within 180ms succeeds as DoubleTap
        fastArbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 1_000L, fastCfg, vodGuards)
        fastArbiter.onUp(2L, 1_040L)
        fastArbiter.onDown(3L, GestureInputChannel.SPATIAL_ECS, 1_210L, fastCfg, vodGuards)
        assertEquals(listOf(SpatialGestureAction.DoubleTapTogglePlayPause), fastArbiter.onUp(3L, 1_250L))

        // RELAXED (320ms): stays pending through 319ms, accepts double-tap at 300ms, commits single tap at 320ms
        val relaxedCfg = defaultConfig.copy(doubleTapWindowMs = GestureDoubleTapWindow.RELAXED.windowMs.toLong())
        val relaxedArbiter = SpatialScreenGestureArbiter()
        relaxedArbiter.onDown(10L, GestureInputChannel.SPATIAL_ECS, 2_000L, relaxedCfg, vodGuards)
        relaxedArbiter.onUp(10L, 2_050L)
        assertEquals(320L, relaxedArbiter.nextScheduledTickDelayMs(2_050L))
        assertTrue(relaxedArbiter.onTick(2_050L + 319L, relaxedCfg, vodGuards).isEmpty())
        assertEquals(listOf(SpatialGestureAction.SingleTap), relaxedArbiter.onTick(2_050L + 320L, relaxedCfg, vodGuards))

        relaxedArbiter.onDown(11L, GestureInputChannel.SPATIAL_ECS, 3_000L, relaxedCfg, vodGuards)
        relaxedArbiter.onUp(11L, 3_040L)
        relaxedArbiter.onDown(12L, GestureInputChannel.SPATIAL_ECS, 3_340L, relaxedCfg, vodGuards) // 300ms after UP <= 320ms
        assertEquals(listOf(SpatialGestureAction.DoubleTapTogglePlayPause), relaxedArbiter.onUp(12L, 3_380L))
    }

    @Test
    fun speedBreakoutModesControlOffStandardAndGuardedThresholds() {
        // 1. OFF: never breaks out of LONG_PRESS_SPEED regardless of horizontal sweep
        val offCfg = defaultConfig.copy(speedBreakoutMode = GestureSpeedBreakoutMode.OFF)
        val offArbiter = SpatialScreenGestureArbiter()
        offArbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, offCfg, vodGuards)
        offArbiter.onTick(350L, offCfg, vodGuards)
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, offArbiter.phase)
        assertTrue(offArbiter.onMove(1L, 800L, dxDp = 150f, upwardDp = 0f, offCfg, vodGuards).isEmpty())
        assertTrue(offArbiter.onMove(1L, 900L, dxDp = -160f, upwardDp = 0f, offCfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, offArbiter.phase)

        // 2. STANDARD (52dp): 51dp stays locked, 52dp breaks out
        val stdCfg = defaultConfig.copy(speedBreakoutMode = GestureSpeedBreakoutMode.STANDARD)
        val stdArbiter = SpatialScreenGestureArbiter()
        stdArbiter.onDown(2L, GestureInputChannel.SPATIAL_ECS, 0L, stdCfg, vodGuards)
        stdArbiter.onTick(350L, stdCfg, vodGuards)
        assertTrue(stdArbiter.onMove(2L, 600L, dxDp = 51f, upwardDp = 0f, stdCfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, stdArbiter.phase)
        val stdBreak = stdArbiter.onMove(2L, 660L, dxDp = 52f, upwardDp = 0f, stdCfg, vodGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, stdArbiter.phase)
        assertTrue(stdBreak.contains(SpatialGestureAction.StopTempSpeed))

        // 3. GUARDED (80dp): 79dp stays locked (even past 52dp), 80dp cleanly breaks out
        val guardedCfg = defaultConfig.copy(speedBreakoutMode = GestureSpeedBreakoutMode.GUARDED)
        val guardedArbiter = SpatialScreenGestureArbiter()
        guardedArbiter.onDown(3L, GestureInputChannel.SPATIAL_ECS, 0L, guardedCfg, vodGuards)
        guardedArbiter.onTick(350L, guardedCfg, vodGuards)
        assertTrue(guardedArbiter.onMove(3L, 600L, dxDp = 64f, upwardDp = 0f, guardedCfg, vodGuards).isEmpty())
        assertTrue(guardedArbiter.onMove(3L, 660L, dxDp = 79f, upwardDp = 0f, guardedCfg, vodGuards).isEmpty())
        assertEquals(SpatialGesturePhase.LONG_PRESS_SPEED, guardedArbiter.phase)
        val guardedBreak = guardedArbiter.onMove(3L, 720L, dxDp = 80f, upwardDp = 0f, guardedCfg, vodGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, guardedArbiter.phase)
        assertTrue(guardedBreak.contains(SpatialGestureAction.StopTempSpeed))
    }

    @Test
    fun arbiterRespectsDynamicScrubModeAndSensitivityEndToEnd() {
        val twoHourGuards = vodGuards.copy(durationMs = 7_200_000L, currentPositionMs = 0L)
        val cfg =
            defaultConfig.copy(
                scrubMode = GestureScrubMode.FULL_DURATION,
                scrubSensitivity = 2.0f,
            )
        val arbiter = SpatialScreenGestureArbiter()
        arbiter.onDown(1L, GestureInputChannel.SPATIAL_ECS, 0L, cfg, twoHourGuards)
        // FULL_DURATION @ 2.0x -> 140dp past 18dp deadzone reaches full 2-hour duration
        arbiter.onMove(1L, 120L, dxDp = GESTURE_DRAG_DEADZONE_DP + 140f, upwardDp = 0f, cfg, twoHourGuards)
        val hud = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertEquals(7_200_000L, hud.targetMs)
        assertEquals(7_200_000L, hud.deltaMs)
        assertEquals(
            listOf(SpatialGestureAction.CommitSeek(targetMs = 7_200_000L, deltaMs = 7_200_000L)),
            arbiter.onUp(1L, 200L),
        )
    }

    @Test
    fun aboveScreenGestureHudNeverFallsBackBelowWhenBottomBarHides() {
        val fitted = computeFittedVideoRect(1600f, 900f, 16f / 9f)
        val offsets = computePlayerAugmentOffsets(1600f, 900f, fitted)

        for (barVisible in listOf(true, false)) {
            val clean =
                resolveGestureHudPlacement(
                    preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                    augmentOffsets = offsets,
                    bottomBarVisible = barVisible,
                    showAboveScreenDanmaku = false,
                )
            assertEquals(GestureHudAnchor.ABOVE_SCREEN, clean.anchor)
            assertEquals(offsets.topDanmakuOffsetY, clean.offsetYDp, 0.01f)
            assertEquals(24f, clean.zOffsetDp, 0.01f)
            assertEquals(GestureHudAvoidance.NONE, clean.avoidance)

            val overDanmaku =
                resolveGestureHudPlacement(
                    preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                    augmentOffsets = offsets,
                    bottomBarVisible = barVisible,
                    showAboveScreenDanmaku = true,
                    aboveDanmakuStripHeightDp = 198f,
                    dmDepthDp = 8f,
                    dmTiltDeg = 15f,
                )
            assertEquals(GestureHudAnchor.ABOVE_SCREEN, overDanmaku.anchor)
            assertEquals(offsets.topDanmakuOffsetY, overDanmaku.offsetYDp, 0.01f)
            assertTrue(overDanmaku.zOffsetDp >= 24f)
            assertEquals(GestureHudAvoidance.LIFTED_OVER_ABOVE_DANMAKU, overDanmaku.avoidance)
        }
    }

    @Test
    fun resolveEffectiveGestureHudStateCoversFullPersistentPauseMatrix() {
        val persistentPaused = SpatialGestureHudState.PlayPauseToggle(playing = false, seq = 0)

        // 1. Toggle ON + paused + bottom bar hidden + clean state -> shows persistent "已暂停"
        assertEquals(
            persistentPaused,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )

        // 2. Toggle OFF -> stays Hidden even when paused with bottom bar hidden
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = false,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )

        // 3. Actively playing -> never shows persistent pause
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = true,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )

        // 4. Bottom bar open -> immediately hides BOTH persistent and transient PlayPauseToggle(playing = false)
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = true,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.PlayPauseToggle(playing = false, seq = 7),
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = true,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )

        // 5. Blocking overlay / error / buffering / screen lock suppress persistent pause HUD
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = true,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = true,
                isBuffering = false,
                isLocked = false,
            ),
        )
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = true,
                isLocked = false,
            ),
        )
        assertEquals(
            SpatialGestureHudState.Hidden,
            resolveEffectiveGestureHudState(
                rawHudState = SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = true,
            ),
        )

        // 6. Active gestures while paused take strict priority (scrub / arming / speed / interrupted / resume)
        val scrubState =
            SpatialGestureHudState.HorizontalScrub(
                originMs = 60_000L,
                targetMs = 95_000L,
                durationMs = 3_600_000L,
                deltaMs = 35_000L,
                isCancelZone = false,
            )
        assertEquals(
            scrubState,
            resolveEffectiveGestureHudState(
                rawHudState = scrubState,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = false,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
        val resumeState = SpatialGestureHudState.PlayPauseToggle(playing = true, seq = 9)
        assertEquals(
            resumeState,
            resolveEffectiveGestureHudState(
                rawHudState = resumeState,
                persistentPauseHudEnabled = true,
                isPlaying = true,
                bottomBarVisuallyOpen = true,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
        val tempSpeed = SpatialGestureHudState.TempSpeed(2.5f)
        assertEquals(
            tempSpeed,
            resolveEffectiveGestureHudState(
                rawHudState = tempSpeed,
                persistentPauseHudEnabled = true,
                isPlaying = true,
                bottomBarVisuallyOpen = true,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
        val interrupted = SpatialGestureHudState.Interrupted(seq = 3)
        assertEquals(
            interrupted,
            resolveEffectiveGestureHudState(
                rawHudState = interrupted,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = true,
                hasBlockingOverlay = false,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )
    }

    @Test
    fun gestureDemoFrame_respondsLiveToFeelSettingsAndPersistentPause() {
        // 1. 2.5x speed renders cleanly in LONG_PRESS demo
        val boost25 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.55f, longPressSpeed = 2.5f)
        assertEquals(GestureDemoCapsuleKind.SPEED_ACTIVE, boost25.capsuleKind)
        assertEquals("2.5× 倍速中", boost25.capsuleText)
        assertEquals(2.5f, boost25.screenMotionSpeed, 0.001f)

        // 2. Dynamic longPressDelayMs scales arming duration (200ms locks earlier than 350ms, 600ms later)
        val fastAt30 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.30f, longPressDelayMs = 200)
        val stdAt30 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.30f, longPressDelayMs = 350)
        val slowAt42 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.42f, longPressDelayMs = 600)
        val stdAt42 = evaluateGestureDemoFrame(GestureDemoMode.LONG_PRESS, 0.42f, longPressDelayMs = 350)
        assertEquals(GestureDemoCapsuleKind.SPEED_ACTIVE, fastAt30.capsuleKind)
        assertEquals(GestureDemoCapsuleKind.SPEED_ARMING, stdAt30.capsuleKind)
        assertEquals(GestureDemoCapsuleKind.SPEED_ARMING, slowAt42.capsuleKind)
        assertEquals(GestureDemoCapsuleKind.SPEED_ACTIVE, stdAt42.capsuleKind)

        // 3. HORIZONTAL_SCRUB demo responds live to scrubMode & scrubSensitivity
        val adp05 = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.66f, scrubMode = GestureScrubMode.ADAPTIVE, scrubSensitivity = 0.5f)
        val adp10 = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.66f, scrubMode = GestureScrubMode.ADAPTIVE, scrubSensitivity = 1.0f)
        val adp25 = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.66f, scrubMode = GestureScrubMode.ADAPTIVE, scrubSensitivity = 2.5f)
        val full10 = evaluateGestureDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, 0.66f, scrubMode = GestureScrubMode.FULL_DURATION, scrubSensitivity = 1.0f)
        assertTrue(adp05.scrubDeltaMs < adp10.scrubDeltaMs)
        assertTrue(adp10.scrubDeltaMs < adp25.scrubDeltaMs)
        assertTrue(full10.scrubDeltaMs > adp10.scrubDeltaMs)
        assertTrue(adp25.scrubTargetFraction > adp10.scrubTargetFraction)

        // 4. DOUBLE_TAP demo reflects persistentPauseHud ON (stays visible late in pause) vs OFF (fades midway)
        val latePausePersistent = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.58f, persistentPauseHud = true)
        val latePauseTransient = evaluateGestureDemoFrame(GestureDemoMode.DOUBLE_TAP, 0.58f, persistentPauseHud = false)
        assertEquals(GestureDemoCapsuleKind.PAUSED, latePausePersistent.capsuleKind)
        assertEquals(1f, latePausePersistent.capsuleAlpha, 0.001f)
        assertEquals(GestureDemoCapsuleKind.NONE, latePauseTransient.capsuleKind)
        assertEquals(0f, latePauseTransient.capsuleAlpha, 0.001f)
    }
}
