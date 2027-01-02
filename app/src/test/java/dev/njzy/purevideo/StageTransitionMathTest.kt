package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.scene.*
import dev.njzy.purevideo.core.scene.external.parseSceneManifestJson
import dev.njzy.purevideo.core.scene.external.validateSceneManifest
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.HdrColorInfo
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.resolveToneMapPipeline
import dev.njzy.purevideo.ui.resolveScreenLightingPipeline
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StageTransitionMathTest {

    @Test
    fun criticallyDampedSpring_isStrictlyMonotonicZeroOvershootAndFrameRateIndependent() {
        val duration = STAGE_SEAT_NEAR_DURATION_SEC
        val start = -12.0f
        val target = -21.5f

        // 1. Simulate at 90 Hz: strictly monotonic toward target with 0.000% overshoot
        var state90 = SpringAxisState(start, 0f)
        var prev = start
        repeat(180) { step ->
            state90 = stepCriticallyDampedSpring(state90, target, duration, 1f / 90f)
            assertTrue("Must not move backwards at step $step", state90.value <= prev + 1e-6f)
            assertTrue("Must NEVER overshoot target ($target), got ${state90.value}", state90.value >= target - 1e-6f)
            prev = state90.value
        }
        assertEquals(target, state90.value, 0.002f)

        // 2. Frame-rate independence: closed-form analytical solution matches across 60 Hz, 90 Hz, and 120 Hz
        fun simulate(hz: Int, totalSec: Float): SpringAxisState {
            var s = SpringAxisState(start, 0f)
            val steps = (hz * totalSec).toInt()
            val dt = 1f / hz
            repeat(steps) { s = stepCriticallyDampedSpring(s, target, duration, dt) }
            return s
        }
        val atHalf60 = simulate(60, 0.5f)
        val atHalf90 = simulate(90, 0.5f)
        val atHalf120 = simulate(120, 0.5f)
        assertEquals(atHalf90.value, atHalf60.value, 1e-4f)
        assertEquals(atHalf90.value, atHalf120.value, 1e-4f)
        assertEquals(atHalf90.velocity, atHalf60.velocity, 1e-3f)
        assertEquals(atHalf90.velocity, atHalf120.velocity, 1e-3f)
    }

    @Test
    fun criticallyDampedSpring_preservesVelocityOnMidFlightInterruptionAndClampsGcStallDt() {
        // 1. Rapid spam click: Front (-12.0) -> Middle (-16.5) interrupted at 180 ms -> Back (-21.5)
        var state = SpringAxisState(-12.0f, 0f)
        repeat(16) { // ~178 ms @ 90 Hz
            state = stepCriticallyDampedSpring(state, -16.5f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
        }
        val vBeforeRetarget = state.velocity
        assertTrue("Expected negative velocity moving from -12.0 to -16.5, got $vBeforeRetarget", vBeforeRetarget < -2.0f)

        // Retarget to Back (-21.5) carrying exact live position & velocity -> C² continuous, no kink
        val firstAfterRetarget = stepCriticallyDampedSpring(state, -21.5f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
        assertTrue("Position must keep moving smoothly toward -21.5", firstAfterRetarget.value < state.value)
        assertTrue("Velocity remains continuous on first frame after retarget", firstAfterRetarget.velocity < -2.0f)

        // Reverse mid-flight back toward Front (-12.0): decelerates smoothly without snapping or overshooting -12.0
        var rev = state
        repeat(200) {
            rev = stepCriticallyDampedSpring(rev, -12.0f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
            assertTrue("Reversal must never overshoot -12.0f, got ${rev.value}", rev.value <= -12.0f + 1e-5f)
        }
        assertEquals(-12.0f, rev.value, 0.002f)

        // 2. GC stall protection: huge dt (2.5 s) MUST be clamped to STAGE_SPRING_MAX_DT_SEC (0.05 s)
        val stalled = stepCriticallyDampedSpring(SpringAxisState(0f, 0f), 10f, STAGE_ENTER_DURATION_SEC, 2.5f)
        val clampedRef = stepCriticallyDampedSpring(SpringAxisState(0f, 0f), 10f, STAGE_ENTER_DURATION_SEC, STAGE_SPRING_MAX_DT_SEC)
        assertEquals(clampedRef.value, stalled.value, 1e-6f)
        assertEquals(clampedRef.velocity, stalled.velocity, 1e-6f)
        assertTrue("Clamped single-frame step must not teleport to target", stalled.value < 2.0f)

        // Non-finite / negative dt safely leaves state unchanged
        val initial = SpringAxisState(3.5f, -1.2f)
        assertEquals(initial, stepCriticallyDampedSpring(initial, 8f, STAGE_SEAT_NEAR_DURATION_SEC, -0.1f))
        assertEquals(initial, stepCriticallyDampedSpring(initial, 8f, STAGE_SEAT_NEAR_DURATION_SEC, Float.NaN))
        assertEquals(initial, stepCriticallyDampedSpring(initial, Float.NaN, STAGE_SEAT_NEAR_DURATION_SEC, 0.016f))
    }

    @Test
    fun relativeScaleConvergenceAndSnappyExitMargin_settleCleanlyBeforeCurtainAndTimeout() {
        // 1. Relative scale tolerance scales proportionally for 10.35x giant screen and holds floor at 1.0x
        assertEquals(0.008f, stageScalePosTolerance(1.0f), 1e-6f)
        assertEquals(10.35f * 0.004f, stageScalePosTolerance(10.35f), 1e-5f)
        assertTrue(isScaleAxisSettled(SpringAxisState(10.33f, 0.08f), targetScale = 10.35f))
        assertFalse(isScaleAxisSettled(SpringAxisState(10.20f, 0.08f), targetScale = 10.35f))
        assertTrue(isScaleAxisSettled(SpringAxisState(1.005f, -0.02f), targetScale = 1.0f))

        // 2. Simulate full Back Balcony (-21.5 m, scale 10.35) -> Window (-1.68 m, scale 1.0) Exit Glide @ 90 Hz
        var z = SpringAxisState(-21.50f, 0f)
        var s = SpringAxisState(10.35f, 0f)
        var elapsed = 0f
        val dt = 1f / 90f
        val maxCap = STAGE_EXIT_DURATION_SEC * STAGE_SPRING_MAX_ELAPSED_FACTOR
        while (elapsed < maxCap) {
            z = stepCriticallyDampedSpring(z, -1.68f, STAGE_EXIT_DURATION_SEC, dt)
            s = stepCriticallyDampedSpring(s, 1.0f, STAGE_EXIT_DURATION_SEC, dt)
            elapsed += dt
            if (isSpringAxisSettled(z, -1.68f) && isScaleAxisSettled(s, 1.0f)) break
        }
        val exitMs = (elapsed * 1000f).toLong()
        assertTrue("Exit glide must settle well below 650 ms (got ${exitMs}ms)", exitMs <= 650L)
        assertTrue(
            "Exit glide must retain >= 300 ms safety margin before 950 ms await timeout (got ${exitMs}ms)",
            STAGE_EXIT_AWAIT_TIMEOUT_MS - exitMs >= 300L,
        )
        assertEquals(-1.68f, z.value, 0.05f)
        assertEquals(1.0f, s.value, 0.03f)

        // 3. Vision Pro composed weightless seat glide pacing (0.82 s near -> ~1.0 s settle; 1.10 s far -> ~1.4 s)
        assertEquals(0.82f, STAGE_SEAT_NEAR_DURATION_SEC, 1e-5f)
        assertEquals(1.10f, STAGE_SEAT_FAR_DURATION_SEC, 1e-5f)
        assertEquals(0.62f, STAGE_ENTER_DURATION_SEC, 1e-5f)
        assertEquals(0.46f, STAGE_EXIT_DURATION_SEC, 1e-5f)

        fun simulateSeatSettleMs(fromZ: Float, toZ: Float, durationSec: Float): Long {
            var axis = SpringAxisState(fromZ, 0f)
            var t = 0f
            val cap = durationSec * STAGE_SPRING_MAX_ELAPSED_FACTOR
            while (t < cap) {
                axis = stepCriticallyDampedSpring(axis, toZ, durationSec, dt)
                t += dt
                if (isSpringAxisSettled(axis, toZ)) break
            }
            return (t * 1000f).toLong()
        }
        val midToFrontMs = simulateSeatSettleMs(-16.5f, -12.0f, STAGE_SEAT_NEAR_DURATION_SEC)
        val frontToBackMs = simulateSeatSettleMs(-12.0f, -21.5f, STAGE_SEAT_FAR_DURATION_SEC)
        assertTrue("Mid->Front settle (${midToFrontMs}ms) should feel composed in [850, 1150] ms", midToFrontMs in 850L..1150L)
        assertTrue("Front->Back settle (${frontToBackMs}ms) should feel composed in [1200, 1550] ms", frontToBackMs in 1200L..1550L)
    }

    @Test
    fun slerpStageQuat_takesShortestArcAcrossSignFlipAndRoundTripsBaseToReferencePose() {
        val q0 = StageQuat.fromYawRad(0f)
        val q40 = StageQuat.fromYawRad(Math.toRadians(40.0).toFloat())
        // Antiparallel representation of the exact same +40° orientation (dot < 0)
        val q40Flipped = StageQuat(-q40.x, -q40.y, -q40.z, -q40.w)

        val midNormal = slerpStageQuat(q0, q40, 0.5f)
        val midFlipped = slerpStageQuat(q0, q40Flipped, 0.5f)
        val expected20 = StageQuat.fromYawRad(Math.toRadians(20.0).toFloat())
        assertEquals(0f, stageQuatAngleRad(midNormal, expected20), 1e-4f)
        assertEquals(0f, stageQuatAngleRad(midFlipped, expected20), 1e-4f)

        // Near-identical quaternions exercise nlerp branch cleanly
        val qTiny = StageQuat.fromYawRad(0.0005f)
        val midTiny = slerpStageQuat(q0, qTiny, 0.5f)
        assertEquals(0.00025f, stageQuatAngleRad(q0, midTiny), 1e-4f)

        // baseToReferencePose exact round-trip across arbitrary room yaw angles AND non-zero eye heights (origin.y)
        for (eyeY in listOf(0f, 1.25f, 1.65f)) {
            for (deg in listOf(-120.0, -90.0, -30.0, 0.0, 45.0, 90.0, 180.0)) {
                val yaw = Math.toRadians(deg).toFloat()
                val origin = StageOrigin(x = 0.65f, z = -0.45f, yaw = yaw, y = eyeY)
                val fx = -sin(yaw)
                val fz = -cos(yaw)
                val seatDist = 1.9f
                val winPosBase = StageVec3(origin.x + fx * seatDist, eyeY + 0.08f, origin.z + fz * seatDist)
                val winRotBase = StageQuat.fromYawRad(yaw)
                val inRef = baseToReferencePose(winPosBase, winRotBase, origin)
                assertEquals("x at $deg deg eyeY=$eyeY", 0f, inRef.position.x, 1e-4f)
                assertEquals("y at $deg deg eyeY=$eyeY", 0.08f, inRef.position.y, 1e-4f)
                assertEquals("z at $deg deg eyeY=$eyeY", -seatDist, inRef.position.z, 1e-4f)
                assertEquals("rot at $deg deg eyeY=$eyeY", 0f, stageQuatAngleRad(inRef.rotation, StageQuat.Identity), 1e-4f)
            }
        }

        // Guard stale 0.0 m window Y on Stage re-open against real eye height while preserving valid non-zero Y
        assertEquals(1.65f, sanitizeStageWindowY(0.0f, 1.65f), 1e-6f)
        assertEquals(1.24f, sanitizeStageWindowY(0.01f, 1.24f), 1e-6f)
        assertEquals(1.12f, sanitizeStageWindowY(1.12f, 1.24f), 1e-6f)
        assertEquals(0.0f, sanitizeStageWindowY(0.0f, 0.0f), 1e-6f)
    }

    @Test
    fun screenXSeatManifestDurationAndSceneryAlphaCurves_behaveAccurately() {
        val json =
            """
            {
              "id": "community.box_hall",
              "type": "scene",
              "name": "包厢影厅",
              "version": "1.0.0",
              "apiVersion": 1,
              "model": "hall.glb",
              "screen": { "width": 14.0, "aspect": 2.39, "centerY": 3.5, "frontZ": -0.1, "domeRadius": 20.0 },
              "seats": [
                { "id": "center_mid", "row": "middle", "rowLabel": "中", "level": "floor", "levelLabel": "一楼", "screenZ": -16.5, "floorY": -0.75, "screenX": 0.0 },
                { "id": "right_box", "row": "box_r", "rowLabel": "右包厢", "level": "balcony", "levelLabel": "包厢", "screenZ": -21.5, "floorY": -2.10, "screenX": -5.0 }
              ]
            }
            """.trimIndent()
        val manifest = parseSceneManifestJson(json)
        assertNull(validateSceneManifest(manifest))
        assertEquals(0f, manifest.seats[0].screenX, 1e-6f)
        assertEquals(-5.0f, manifest.seats[1].screenX, 1e-6f)

        val pCenter = manifest.screen.computePlacement(manifest.seats[0], 16f / 9f)
        val pBox = manifest.screen.computePlacement(manifest.seats[1], 16f / 9f)
        assertEquals(0f, pCenter.screenX, 1e-6f)
        assertEquals(-5.0f, pBox.screenX, 1e-6f)

        // Adjacent rows (4.5 m & 5.0 m <= 6.5 m) -> 0.82 s; front<->back (9.5 m) & far lateral box (7.20 m > 6.5 m) -> 1.10 s
        assertEquals(6.5f, STAGE_SEAT_FAR_SPAN_METERS, 1e-5f)
        val pFront = pCenter.copy(screenZ = -12.0f)
        val pBack = pCenter.copy(screenZ = -21.5f)
        assertEquals(STAGE_SEAT_NEAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pFront, pCenter), 1e-5f)
        assertEquals(STAGE_SEAT_NEAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pCenter, pBack), 1e-5f)
        assertEquals(STAGE_SEAT_FAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pFront, pBack), 1e-5f)
        assertEquals(STAGE_SEAT_FAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pCenter, pBox), 1e-5f)

        // Out-of-bounds screenX rejected by manifest validator
        val badManifest =
            manifest.copy(
                seats = listOf(manifest.seats[0].copy(screenX = 35f)),
            )
        assertNotNull(validateSceneManifest(badManifest))

        // Enter bloom stays 0 while curtain veils front (0..0.35), then rises smoothly to 1 by 0.95
        assertEquals(0f, computeEnterSceneryAlpha(0f), 1e-6f)
        assertEquals(0f, computeEnterSceneryAlpha(0.34f), 1e-6f)
        assertTrue(computeEnterSceneryAlpha(0.65f) in 0.45f..0.55f)
        assertEquals(1f, computeEnterSceneryAlpha(0.96f), 1e-6f)

        assertEquals(1f, computeExitSceneryAlpha(0f), 1e-6f)
        assertTrue(computeExitSceneryAlpha(0.275f) in 0.40f..0.60f)
        assertEquals(0f, computeExitSceneryAlpha(0.56f), 1e-6f)
        assertEquals(0f, computeExitSceneryAlpha(1f), 1e-6f)
    }

    @Test
    fun exitFromGrandCinemaToDimmedWithEnvTint_neverTriggersScreenSurfaceRebuild() {
        val hdr10 = HdrColorInfo(isHdr = true, effectiveTransfer = ShaderTransfer.PQ, effectiveBt2020 = true)
        val passthroughTm = resolveToneMapPipeline(hdr10, ColorMappingMode.PASSTHROUGH, false, false)

        // Settled inside Grand Cinema (pureBlack=true, sceneOwnsScreenGeometry=true, dynamicLight=true)
        val inTheater =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )

        // Frame 0 of exiting to Dimmed (envTint=true!) while holdingStageScene keeps sceneOwnsScreenGeometry=true:
        // Even if envTintActive=true is passed in, sceneOwnsScreenGeometry MUST suppress it so
        // needsMedia3Processor stays FALSE and Screen.kt key(...) NEVER destroys videoEntity mid-exit!
        val exitingToDimmedWithTint =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = true,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        assertFalse(inTheater.needsMedia3Processor)
        assertFalse("Exiting to Dimmed with envTint=true must NOT flip needsMedia3Processor!", exitingToDimmedWithTint.needsMedia3Processor)
        assertEquals(inTheater.usePureBlackZeroCopyVignette, exitingToDimmedWithTint.usePureBlackZeroCopyVignette)
        assertEquals(inTheater.bypassEyesForHdrPassthrough, exitingToDimmedWithTint.bypassEyesForHdrPassthrough)
    }

    @Test
    fun stageTransitionCoordinator_protectsUnifiedParallelEnterExitRacesReEnterAndPlayerDispose() = runBlocking {
        var tick = 0
        val coord = StageTransitionCoordinator<String, String>(onStateChanged = { tick++ })
        val session = "session-1"
        val bridge = "bridge-1"

        // 1. Unified parallel enter: Stage host is accepted as soon as dome is ready & target != PASSTHROUGH
        assertTrue(coord.shouldKeepStageHost(stageBackdropReady = true, targetMode = CinemaEnvMode.PURE_BLACK))
        assertTrue(coord.shouldKeepStageHost(stageBackdropReady = true, targetMode = CinemaEnvMode.DIMMED))
        assertFalse(coord.shouldKeepStageHost(stageBackdropReady = false, targetMode = CinemaEnvMode.PASSTHROUGH))
        assertFalse(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = false))
        assertTrue(coord.awaitExitComplete(timeoutMs = 50L))

        // 2. Active presentation -> user clicks Passthrough (frame 0 BEFORE markExiting fires!)
        coord.beginBorrow(bridge)
        coord.markActive(bridge, session)
        assertTrue(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = false))
        assertTrue(
            "Stage host MUST stay alive on frame 0 when target flips to PASSTHROUGH while active",
            coord.shouldKeepStageHost(stageBackdropReady = false, targetMode = CinemaEnvMode.PASSTHROUGH),
        )

        // 3. awaitExitComplete called immediately before markExiting still waits until releaseBridge!
        val waiter = async { coord.awaitExitComplete(timeoutMs = 500L) }
        delay(25L)
        assertFalse("Waiter must stay suspended while active/exiting", waiter.isCompleted)
        coord.markExiting(bridge, session)
        assertTrue(coord.isExiting)
        assertTrue(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = false))
        delay(25L)
        assertFalse("Waiter must stay suspended during exit glide", waiter.isCompleted)

        // Releasing bridge unblocks waiter cleanly and drops stage hold
        assertTrue(coord.releaseBridge(bridge))
        assertTrue("Waiter must complete cleanly with true on bridge release", waiter.await())
        assertFalse(coord.isExiting)
        assertFalse(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = false))
        assertFalse(coord.shouldKeepStageHost(stageBackdropReady = false, targetMode = CinemaEnvMode.PASSTHROUGH))

        // 4. Mid-exit reversal (user re-clicks Grand Cinema): cancelExit keeps active presentation alive
        val bridge2 = "bridge-2"
        coord.markActive(bridge2, session)
        coord.markExiting(bridge2, session)
        assertTrue(coord.isExiting)
        coord.cancelExit(bridge2)
        assertFalse(coord.isExiting)
        assertTrue(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = true))

        // 5. Player dispose mid-exit synchronously unblocks awaitExitComplete; stuck bridge times out safely
        coord.markExiting(bridge2, session)
        val timedOut = coord.awaitExitComplete(timeoutMs = 30L)
        assertFalse("Stuck exit must time out cleanly without deadlock", timedOut)
        val disposeWaiter = async { coord.awaitExitComplete(timeoutMs = 500L) }
        delay(15L)
        coord.releaseBridge(bridge2) // mimics DisposableEffect.onDispose
        assertTrue(disposeWaiter.await())
        assertTrue("State tick must have notified Compose observers", tick >= 6)
    }
}
