package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.scene.*
import dev.njzy.purevideo.core.scene.external.parseSceneManifestJson
import dev.njzy.purevideo.core.scene.external.validateSceneManifest
import kotlin.math.PI
import kotlin.math.abs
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
        val start = -6.2f
        val target = -10.8f

        // 1. Simulate at 90 Hz: strictly monotonic toward target with 0.000% overshoot
        var state90 = SpringAxisState(start, 0f)
        var prev = start
        repeat(120) { step ->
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
        // 1. Rapid spam click: Front (-6.2) -> Middle (-8.4) interrupted at 200 ms -> Back (-10.8)
        var state = SpringAxisState(-6.2f, 0f)
        repeat(18) { // 200 ms @ 90 Hz
            state = stepCriticallyDampedSpring(state, -8.4f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
        }
        val vBeforeRetarget = state.velocity
        assertTrue("Expected negative velocity moving from -6.2 to -8.4, got $vBeforeRetarget", vBeforeRetarget < -2.0f)

        // Retarget to Back (-10.8) carrying exact live position & velocity -> C² continuous, no kink
        val firstAfterRetarget = stepCriticallyDampedSpring(state, -10.8f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
        assertTrue("Position must keep moving smoothly toward -10.8", firstAfterRetarget.value < state.value)
        assertTrue("Velocity remains continuous on first frame after retarget", firstAfterRetarget.velocity < -2.0f)

        // Reverse mid-flight back toward Front (-6.2): decelerates smoothly without snapping or overshooting -6.2
        var rev = state
        repeat(150) {
            rev = stepCriticallyDampedSpring(rev, -6.2f, STAGE_SEAT_NEAR_DURATION_SEC, 1f / 90f)
            assertTrue("Reversal must never overshoot -6.2f, got ${rev.value}", rev.value <= -6.2f + 1e-5f)
        }
        assertEquals(-6.2f, rev.value, 0.002f)

        // 2. GC stall protection: huge dt (2.5 s) MUST be clamped to STAGE_SPRING_MAX_DT_SEC (0.05 s)
        val stalled = stepCriticallyDampedSpring(SpringAxisState(0f, 0f), 10f, 0.72f, 2.5f)
        val clampedRef = stepCriticallyDampedSpring(SpringAxisState(0f, 0f), 10f, 0.72f, STAGE_SPRING_MAX_DT_SEC)
        assertEquals(clampedRef.value, stalled.value, 1e-6f)
        assertEquals(clampedRef.velocity, stalled.velocity, 1e-6f)
        assertTrue("Clamped single-frame step must not teleport to target", stalled.value < 2.0f)

        // Non-finite / negative dt safely leaves state unchanged
        val initial = SpringAxisState(3.5f, -1.2f)
        assertEquals(initial, stepCriticallyDampedSpring(initial, 8f, 0.72f, -0.1f))
        assertEquals(initial, stepCriticallyDampedSpring(initial, 8f, 0.72f, Float.NaN))
        assertEquals(initial, stepCriticallyDampedSpring(initial, Float.NaN, 0.72f, 0.016f))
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

        // baseToReferencePose exact round-trip across arbitrary room yaw angles
        for (deg in listOf(-120.0, -90.0, -30.0, 0.0, 45.0, 90.0, 180.0)) {
            val yaw = Math.toRadians(deg).toFloat()
            val origin = StageOrigin(x = 0.65f, z = -0.45f, yaw = yaw)
            val fx = -sin(yaw)
            val fz = -cos(yaw)
            val seatDist = 1.9f
            // Window positioned 1.9m straight ahead of origin at eye height 1.48m, facing origin
            val winPosBase = StageVec3(origin.x + fx * seatDist, 1.48f, origin.z + fz * seatDist)
            val winRotBase = StageQuat.fromYawRad(yaw)
            val inRef = baseToReferencePose(winPosBase, winRotBase, origin)
            assertEquals("x at $deg deg", 0f, inRef.position.x, 1e-4f)
            assertEquals("y at $deg deg", 1.48f, inRef.position.y, 1e-4f)
            assertEquals("z at $deg deg", -seatDist, inRef.position.z, 1e-4f)
            assertEquals("rot at $deg deg", 0f, stageQuatAngleRad(inRef.rotation, StageQuat.Identity), 1e-4f)
        }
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
                { "id": "center_mid", "row": "middle", "rowLabel": "中排", "level": "floor", "levelLabel": "池座", "screenZ": -8.4, "floorY": -0.75, "screenX": 0.0 },
                { "id": "right_box", "row": "box_r", "rowLabel": "右包厢", "level": "balcony", "levelLabel": "楼座", "screenZ": -9.0, "floorY": -1.75, "screenX": -3.5 }
              ]
            }
            """.trimIndent()
        val manifest = parseSceneManifestJson(json)
        assertNull(validateSceneManifest(manifest))
        assertEquals(0f, manifest.seats[0].screenX, 1e-6f)
        assertEquals(-3.5f, manifest.seats[1].screenX, 1e-6f)

        val pCenter = manifest.screen.computePlacement(manifest.seats[0], 16f / 9f)
        val pBox = manifest.screen.computePlacement(manifest.seats[1], 16f / 9f)
        assertEquals(0f, pCenter.screenX, 1e-6f)
        assertEquals(-3.5f, pBox.screenX, 1e-6f)

        // Adjacent row (2.4 m <= 3 m) -> 0.72 s; lateral box (> 3 m 3D span) & front<->back (4.6 m) -> 0.82 s
        val pNear = pCenter.copy(screenZ = -10.8f)
        val pFar = pCenter.copy(screenZ = -12.0f)
        assertEquals(STAGE_SEAT_NEAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pCenter, pNear), 1e-5f)
        assertEquals(STAGE_SEAT_FAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pCenter, pFar), 1e-5f)
        assertEquals(STAGE_SEAT_FAR_DURATION_SEC, resolveStageSeatTransitionDurationSec(pCenter, pBox), 1e-5f)

        // Out-of-bounds screenX rejected by manifest validator
        val badManifest =
            manifest.copy(
                seats = listOf(manifest.seats[0].copy(screenX = 35f)),
            )
        assertNotNull(validateSceneManifest(badManifest))

        // Enter & exit scenery alpha curves stay strictly bounded in [0, 1] with smooth endpoints
        assertEquals(0f, computeEnterSceneryAlpha(0f), 1e-6f)
        assertEquals(0f, computeEnterSceneryAlpha(0.10f), 1e-6f)
        assertTrue(computeEnterSceneryAlpha(0.55f) in 0.40f..0.65f)
        assertEquals(1f, computeEnterSceneryAlpha(0.96f), 1e-6f)

        assertEquals(1f, computeExitSceneryAlpha(0f), 1e-6f)
        assertTrue(computeExitSceneryAlpha(0.275f) in 0.40f..0.60f)
        assertEquals(0f, computeExitSceneryAlpha(0.56f), 1e-6f)
        assertEquals(0f, computeExitSceneryAlpha(1f), 1e-6f)
    }

    @Test
    fun stageTransitionCoordinator_protectsExitGlideRacesReEnterAndPlayerDispose() = runBlocking {
        var tick = 0
        val coord = StageTransitionCoordinator<String, String>(onStateChanged = { tick++ })
        val session = "session-1"
        val bridge = "bridge-1"

        // 1. Idle state: awaitExitComplete returns immediately without waiting
        assertFalse(coord.isHoldingStage(session, hasStageHandle = true, wantsStageScene = false))
        assertFalse(coord.shouldKeepStageHost(stageBackdropReady = false, targetMode = CinemaEnvMode.PASSTHROUGH))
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
