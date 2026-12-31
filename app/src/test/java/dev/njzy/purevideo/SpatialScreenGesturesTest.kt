package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_SPEED
import dev.njzy.purevideo.core.model.GestureHudPosition
import dev.njzy.purevideo.core.model.GlobalCinemaPrefs
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import dev.njzy.purevideo.core.model.resolveEffectivePlaybackSpeed
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressSpeed
import dev.njzy.purevideo.ui.GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA
import dev.njzy.purevideo.ui.GESTURE_DOUBLE_TAP_WINDOW_MS
import dev.njzy.purevideo.ui.GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS
import dev.njzy.purevideo.ui.GESTURE_POST_ACTION_COOLDOWN_MS
import dev.njzy.purevideo.ui.GestureHudAnchor
import dev.njzy.purevideo.ui.GestureHudAvoidance
import dev.njzy.purevideo.ui.GestureInputChannel
import dev.njzy.purevideo.ui.GestureMicroSound
import dev.njzy.purevideo.ui.ScrubTickThrottle
import dev.njzy.purevideo.ui.SpatialGestureAction
import dev.njzy.purevideo.ui.SpatialGestureConfig
import dev.njzy.purevideo.ui.SpatialGestureGuards
import dev.njzy.purevideo.ui.SpatialGestureHudState
import dev.njzy.purevideo.ui.SpatialGesturePhase
import dev.njzy.purevideo.ui.SpatialPointerCoordinateTracker
import dev.njzy.purevideo.ui.SpatialScreenGestureArbiter
import dev.njzy.purevideo.ui.SpatialSoundKind
import dev.njzy.purevideo.ui.computeFittedVideoRect
import dev.njzy.purevideo.ui.computePlayerAugmentOffsets
import dev.njzy.purevideo.ui.formatGestureSettingsSummary
import dev.njzy.purevideo.ui.formatGestureSpeedLabel
import dev.njzy.purevideo.ui.formatSpatialScrubDelta
import dev.njzy.purevideo.ui.generateSpatialSoundPcm
import dev.njzy.purevideo.ui.mapSpatialScrubDeltaMs
import dev.njzy.purevideo.ui.resolveGestureHudPlacement
import dev.njzy.purevideo.ui.resolveOnScreenDanmakuAlphaMultiplier
import dev.njzy.purevideo.ui.resolveSpatialGestureCapabilities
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

        // Once locked, large horizontal hand wobble MUST NOT switch to scrub!
        val wobbleActions = arbiter.onMove(10L, 1_500L, dxDp = 120f, upwardDp = 5f, cfg, vodGuards)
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

        // Inside deadzone -> 0s
        assertEquals(0L, mapSpatialScrubDeltaMs(18f, origin, dur).deltaMs)
        assertEquals(0L, mapSpatialScrubDeltaMs(-22f, origin, dur).deltaMs)

        // Fine region: small drag (+15dp..+60dp past 22dp deadzone) -> ~5s..30s
        val fineSmall = mapSpatialScrubDeltaMs(22f + 15f, origin, dur)
        assertTrue("Expected +5..+8s, got ${fineSmall.deltaMs}", fineSmall.deltaMs in 5_000L..8_000L)
        val fineMedium = mapSpatialScrubDeltaMs(22f + 60f, origin, dur)
        assertTrue("Expected +24..+32s, got ${fineMedium.deltaMs}", fineMedium.deltaMs in 24_000L..32_000L)

        // Minute-scale acceleration at wide sweep (+260dp past deadzone) -> ~+5 min (300s)
        val fullSweep = mapSpatialScrubDeltaMs(22f + 260f, origin, dur)
        assertEquals(300_000L, fullSweep.deltaMs)
        assertEquals(origin + 300_000L, fullSweep.targetMs)

        // Strict monotonic acceleration (farther sweep moves faster per dp than fine zone)
        val slopeFine = fineMedium.deltaMs / 60.0
        val slopeWide = (fullSweep.deltaMs - fineMedium.deltaMs) / 200.0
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
    fun horizontalScrubMorphsFromArmingSupportsCancelZoneHysteresisAndCommitsOnlyOnUp() {
        val arbiter = SpatialScreenGestureArbiter()

        arbiter.onDown(5L, GestureInputChannel.SPATIAL_ECS, 0L, defaultConfig, vodGuards)
        // Enter ARMING at 200ms
        arbiter.onTick(200L, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, arbiter.phase)

        // Diagonal drag fails 1.8x horizontal dominance (dx=24, dy=15 -> 24 <= 27)
        arbiter.onMove(5L, 210L, dxDp = 24f, upwardDp = 15f, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.ARMING, arbiter.phase)

        // Clean horizontal drag (<350ms, dx=40, dy=6 -> 40 > 10.8) seamlessly morphs ARMING -> HORIZONTAL_SCRUB!
        val enterActions = arbiter.onMove(5L, 230L, dxDp = 40f, upwardDp = 6f, defaultConfig, vodGuards)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        assertTrue(enterActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)))
        assertFalse(enterActions.any { it is SpatialGestureAction.CommitSeek }) // NEVER seeks while dragging!

        val scrub1 = arbiter.hudState as SpatialGestureHudState.HorizontalScrub
        assertFalse(scrub1.isCancelZone)
        assertTrue(scrub1.deltaMs > 0L)

        // Pull upward into cancel zone (>= 84dp)
        val cancelZoneActions = arbiter.onMove(5L, 360L, dxDp = 90f, upwardDp = 88f, defaultConfig, vodGuards)
        assertTrue(cancelZoneActions.contains(SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)))
        assertTrue((arbiter.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)

        // Hysteresis: still in cancel zone at 74dp (> 68dp exit threshold)
        arbiter.onMove(5L, 420L, dxDp = 90f, upwardDp = 74f, defaultConfig, vodGuards)
        assertTrue((arbiter.hudState as SpatialGestureHudState.HorizontalScrub).isCancelZone)

        // Pull back down into horizontal band (<= 68dp) -> resumes preview
        arbiter.onMove(5L, 480L, dxDp = 90f, upwardDp = 50f, defaultConfig, vodGuards)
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

        // 2b. ABOVE_SCREEN with above-screen danmaku & bottom bar hidden -> smart reroute below screen
        val aboveRerouted =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = false,
                showAboveScreenDanmaku = true,
                aboveDanmakuStripHeightDp = 198f,
            )
        assertEquals(GestureHudAnchor.BELOW_SCREEN, aboveRerouted.anchor)
        assertEquals(offsets.bottomBarOffsetY, aboveRerouted.offsetYDp, 0.01f)
        assertEquals(GestureHudAvoidance.REROUTED_BELOW_ABOVE_DANMAKU, aboveRerouted.avoidance)

        // 2c. ABOVE_SCREEN with above-screen danmaku & bottom bar visible -> lift over strip + tilted Z clearance
        val stripH = 180f
        val dmDepth = 10f
        val dmTilt = 25f
        val aboveLifted =
            resolveGestureHudPlacement(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                augmentOffsets = offsets,
                bottomBarVisible = true,
                showAboveScreenDanmaku = true,
                aboveDanmakuStripHeightDp = stripH,
                dmDepthDp = dmDepth,
                dmTiltDeg = dmTilt,
            )
        val expectedZ = dmDepth + (stripH * sin(dmTilt * PI / 180.0)).toFloat() + 12f
        assertEquals(GestureHudAnchor.ABOVE_SCREEN, aboveLifted.anchor)
        assertEquals(offsets.topDanmakuOffsetY - stripH - 12f, aboveLifted.offsetYDp, 0.01f)
        assertEquals(expectedZ, aboveLifted.zOffsetDp, 0.05f)
        assertEquals(GestureHudAvoidance.LIFTED_OVER_ABOVE_DANMAKU, aboveLifted.avoidance)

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
        // Legacy JSON from v1.0.55 without any gesture fields -> safe defaults preserved
        val legacyJson = """{"pureBlack":true,"autoPauseOnDoff":false,"separateCinemaWindow":true}"""
        val parsed = parseGlobalCinemaPrefsJson(legacyJson)
        assertNotNull(parsed)
        assertEquals(GestureHudPosition.BELOW_SCREEN.prefValue, parsed!!.gestureHudPosition)
        assertTrue(parsed.gestureDoubleTapPlayPause)
        assertEquals(DEFAULT_GESTURE_LONG_PRESS_SPEED, parsed.gestureLongPressSpeed, 0.001f)
        assertTrue(parsed.gestureHorizontalScrub)

        // Explicit custom settings including OFF (false / 0f) round-trip cleanly
        val custom =
            GlobalCinemaPrefs(
                gestureHudPosition = GestureHudPosition.CENTER_SCREEN.prefValue,
                gestureDoubleTapPlayPause = false,
                gestureLongPressSpeed = 0f,
                gestureHorizontalScrub = false,
            )
        val encoded = com.google.gson.Gson().toJson(custom)
        val decoded = parseGlobalCinemaPrefsJson(encoded)!!
        assertEquals(GestureHudPosition.CENTER_SCREEN.prefValue, decoded.gestureHudPosition)
        assertFalse(decoded.gestureDoubleTapPlayPause)
        assertEquals(0f, decoded.gestureLongPressSpeed, 0.001f)
        assertFalse(decoded.gestureHorizontalScrub)

        // Extract -> Apply preserves Tier 3 gesture settings onto opened video Prefs
        val applied = applyGlobalCinemaPrefs(Prefs(pos = 42_000L), decoded, isBili = false)
        assertEquals(42_000L, applied.pos)
        assertEquals(GestureHudPosition.CENTER_SCREEN.prefValue, applied.gestureHudPosition)
        assertFalse(applied.gestureDoubleTapPlayPause)
        assertEquals(0f, applied.gestureLongPressSpeed, 0.001f)
        assertFalse(applied.gestureHorizontalScrub)
        val reExtracted = extractGlobalCinemaPrefs(applied)
        assertEquals(decoded.gestureHudPosition, reExtracted.gestureHudPosition)
        assertEquals(decoded.gestureDoubleTapPlayPause, reExtracted.gestureDoubleTapPlayPause)
        assertEquals(decoded.gestureLongPressSpeed, reExtracted.gestureLongPressSpeed, 0.001f)
        assertEquals(decoded.gestureHorizontalScrub, reExtracted.gestureHorizontalScrub)

        // Sanitizer & effective playback speed (allows 3.0x temp boost without mutating 2.5x normal cap)
        assertEquals(0f, sanitizeGestureLongPressSpeed(0f), 0.001f)
        assertEquals(1.5f, sanitizeGestureLongPressSpeed(1.5f), 0.001f)
        assertEquals(2.0f, sanitizeGestureLongPressSpeed(2.0f), 0.001f)
        assertEquals(3.0f, sanitizeGestureLongPressSpeed(3.0f), 0.001f)
        assertEquals(2.0f, sanitizeGestureLongPressSpeed(Float.NaN), 0.001f)
        assertEquals(3.0f, resolveEffectivePlaybackSpeed(1.0f, 3.0f), 0.001f)
        assertEquals(1.25f, resolveEffectivePlaybackSpeed(1.25f, null), 0.001f)

        // Formatting helpers
        assertEquals("+00:15", formatSpatialScrubDelta(15_000L))
        assertEquals("-00:10", formatSpatialScrubDelta(-10_000L))
        assertEquals("+05:00", formatSpatialScrubDelta(300_000L))
        assertEquals("00:00", formatSpatialScrubDelta(0L))
        assertEquals("关闭", formatGestureSpeedLabel(0f))
        assertEquals("1.5×", formatGestureSpeedLabel(1.5f))
        assertEquals("2.0×", formatGestureSpeedLabel(2.0f))
        assertEquals("3.0×", formatGestureSpeedLabel(3.0f))
        assertEquals(
            "双击暂停 · 2.0× 长按 · 水平滑动 · 银幕下方",
            formatGestureSettingsSummary(GestureHudPosition.BELOW_SCREEN, true, 2.0f, true),
        )
    }
}
