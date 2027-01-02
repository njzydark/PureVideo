package dev.njzy.purevideo.core.scene

import dev.njzy.purevideo.core.model.CinemaEnvMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

const val STAGE_SPRING_MAX_DT_SEC = 0.05f
const val STAGE_SPRING_FIRST_FRAME_DT_SEC = 1f / 90f
const val STAGE_SEAT_NEAR_DURATION_SEC = 0.82f
const val STAGE_SEAT_FAR_DURATION_SEC = 1.10f
const val STAGE_SEAT_FAR_SPAN_METERS = 6.5f
const val STAGE_ENTER_DURATION_SEC = 0.62f
const val STAGE_EXIT_DURATION_SEC = 0.46f
const val STAGE_EXIT_AWAIT_TIMEOUT_MS = 950L
const val STAGE_SETTLE_POS_EPS_METERS = 0.008f
const val STAGE_SETTLE_VEL_EPS_MPS = 0.04f
const val STAGE_SETTLE_ROT_EPS_RAD = 0.006f
const val STAGE_SPRING_MAX_ELAPSED_FACTOR = 1.35f

/**
 * Scalar 1D state `(value, velocity)` for analytical critically damped spring integration.
 */
data class SpringAxisState(
    val value: Float = 0f,
    val velocity: Float = 0f,
)

/**
 * Analytical closed-form critically damped 2nd-order spring (`ζ = 1.0`, `ω = 2π / durationSec`),
 * matching Apple visionOS `.spring(duration, bounce: 0.0)`:
 * - Zero overshoot from rest (VR comfort, zero nausea)
 * - Unconditionally stable & frame-rate independent across 60/90/120 Hz
 * - Clamps per-frame `dt` to `[0, 0.05] s` to resist GC stalls
 * - Preserves live velocity `v0` across mid-flight target changes for C² continuity
 */
fun stepCriticallyDampedSpring(
    current: SpringAxisState,
    target: Float,
    durationSec: Float,
    dtSec: Float,
): SpringAxisState {
    if (!target.isFinite()) return current
    if (!current.value.isFinite()) return SpringAxisState(target, 0f)
    if (!dtSec.isFinite() || dtSec <= 0f) return current

    val safeDt = dtSec.coerceIn(0f, STAGE_SPRING_MAX_DT_SEC)
    val safeDur = if (durationSec.isFinite()) durationSec.coerceAtLeast(0.05f) else STAGE_SEAT_NEAR_DURATION_SEC
    val omega = (2.0 * PI / safeDur).toFloat()
    val d0 = current.value - target
    val v0 = if (current.velocity.isFinite()) current.velocity else 0f
    val expTerm = exp((-omega * safeDt).toDouble()).toFloat()
    val c2 = v0 + omega * d0
    val dNext = (d0 + c2 * safeDt) * expTerm
    val vNext = (v0 - omega * c2 * safeDt) * expTerm
    return SpringAxisState(
        value = target + dNext,
        velocity = vNext,
    )
}

fun isSpringAxisSettled(
    state: SpringAxisState,
    target: Float,
    posEps: Float = STAGE_SETTLE_POS_EPS_METERS,
    velEps: Float = STAGE_SETTLE_VEL_EPS_MPS,
): Boolean =
    abs(state.value - target) <= posEps && abs(state.velocity) <= velEps

/** Relative scale position tolerance (`>= 0.008`, `0.4%` of target scale) avoiding tail drag at 10× scale. */
fun stageScalePosTolerance(targetScale: Float): Float =
    maxOf(0.008f, abs(targetScale) * 0.004f)

/** Relative scale velocity tolerance (`>= 0.04/s`, `2.5%/s` of target scale). */
fun stageScaleVelTolerance(targetScale: Float): Float =
    maxOf(0.04f, abs(targetScale) * 0.025f)

fun isScaleAxisSettled(state: SpringAxisState, targetScale: Float): Boolean =
    isSpringAxisSettled(
        state = state,
        target = targetScale,
        posEps = stageScalePosTolerance(targetScale),
        velEps = stageScaleVelTolerance(targetScale),
    )

/** Pure JVM 3D vector for Stage pose math & unit testing. */
data class StageVec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
) {
    operator fun plus(other: StageVec3): StageVec3 = StageVec3(x + other.x, y + other.y, z + other.z)

    operator fun minus(other: StageVec3): StageVec3 = StageVec3(x - other.x, y - other.y, z - other.z)

    operator fun times(scale: Float): StageVec3 = StageVec3(x * scale, y * scale, z * scale)

    fun length(): Float = sqrt(x * x + y * y + z * z)

    fun distanceTo(other: StageVec3): Float = (this - other).length()

    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite()

    companion object {
        val Zero = StageVec3(0f, 0f, 0f)
    }
}

/** Pure JVM unit quaternion `(x, y, z, w)` with shortest-path `slerp` and vector rotation. */
data class StageQuat(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
    val w: Float = 1f,
) {
    fun isFinite(): Boolean = x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()

    fun normalized(): StageQuat {
        if (!isFinite()) return Identity
        val len = sqrt(x * x + y * y + z * z + w * w)
        if (!len.isFinite() || len < 1e-6f) return Identity
        val inv = 1f / len
        return StageQuat(x * inv, y * inv, z * inv, w * inv)
    }

    fun conjugate(): StageQuat = StageQuat(-x, -y, -z, w)

    operator fun times(other: StageQuat): StageQuat =
        StageQuat(
            x = w * other.x + x * other.w + y * other.z - z * other.y,
            y = w * other.y - x * other.z + y * other.w + z * other.x,
            z = w * other.z + x * other.y - y * other.x + z * other.w,
            w = w * other.w - x * other.x - y * other.y - z * other.z,
        )

    fun rotate(v: StageVec3): StageVec3 {
        val tx = 2f * (y * v.z - z * v.y)
        val ty = 2f * (z * v.x - x * v.z)
        val tz = 2f * (x * v.y - y * v.x)
        return StageVec3(
            x = v.x + w * tx + (y * tz - z * ty),
            y = v.y + w * ty + (z * tx - x * tz),
            z = v.z + w * tz + (x * ty - y * tx),
        )
    }

    companion object {
        val Identity = StageQuat(0f, 0f, 0f, 1f)

        fun fromYawRad(yawRad: Float): StageQuat {
            if (!yawRad.isFinite()) return Identity
            val half = yawRad * 0.5f
            return StageQuat(0f, sin(half), 0f, cos(half))
        }
    }
}

/**
 * Shortest-path spherical linear interpolation between [from] and [to]. Automatically flips the
 * sign of [to] when `dot < 0` so rotation never spins the long way (> 180°), and uses `nlerp`
 * when nearly collinear (`dot > 0.9995`) for numerical stability.
 */
fun slerpStageQuat(from: StageQuat, to: StageQuat, t: Float): StageQuat {
    val a = from.normalized()
    var b = to.normalized()
    val tc = if (t.isFinite()) t.coerceIn(0f, 1f) else 1f
    if (tc <= 0f) return a
    if (tc >= 1f) return b

    var dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w
    if (dot < 0f) {
        dot = -dot
        b = StageQuat(-b.x, -b.y, -b.z, -b.w)
    }
    if (dot > 0.9995f) {
        return StageQuat(
            x = a.x + (b.x - a.x) * tc,
            y = a.y + (b.y - a.y) * tc,
            z = a.z + (b.z - a.z) * tc,
            w = a.w + (b.w - a.w) * tc,
        ).normalized()
    }
    val theta = acos(dot.coerceIn(-1f, 1f))
    val sinTheta = sin(theta)
    if (abs(sinTheta) < 1e-6f) return b
    val w1 = sin((1f - tc) * theta) / sinTheta
    val w2 = sin(tc * theta) / sinTheta
    return StageQuat(
        x = a.x * w1 + b.x * w2,
        y = a.y * w1 + b.y * w2,
        z = a.z * w1 + b.z * w2,
        w = a.w * w1 + b.w * w2,
    ).normalized()
}

/** Shortest unsigned angular separation in radians `[0, π]` without small-angle `acos(1)` loss. */
fun stageQuatAngleRad(a: StageQuat, b: StageQuat): Float {
    val rel = a.normalized().conjugate() * b.normalized()
    val vecLen = sqrt(rel.x.toDouble() * rel.x + rel.y.toDouble() * rel.y + rel.z.toDouble() * rel.z)
    val absW = abs(rel.w.toDouble())
    return (2.0 * atan2(vecLen, absW)).toFloat()
}

data class StagePose(
    val position: StageVec3,
    val rotation: StageQuat,
)

/**
 * Guards against PICO OS 6 returning stale `0.0 m` for cross-container `windowAnchor.convertPositionTo`
 * Y when a Stage re-opens around an already-laid-out `WindowContainer` while `originY` holds the real
 * HMD eye height (`~1.1–1.8 m`). Without this guard, Enter Glide would launch from floor level (`-eyeY`).
 */
fun sanitizeStageWindowY(sampledWindowY: Float, originY: Float): Float {
    if (!sampledWindowY.isFinite()) return if (originY.isFinite()) originY else 0f
    if (abs(sampledWindowY) < 0.05f && originY.isFinite() && abs(originY) > 0.5f) {
        return originY
    }
    return sampledWindowY
}

/**
 * Converts a pose sampled in the Stage root space (`base`) into the aligned theater `reference`
 * space anchored at `(origin.x, origin.y, origin.z)` with horizontal yaw `origin.yaw`.
 */
fun baseToReferencePose(
    posInBase: StageVec3,
    rotInBase: StageQuat,
    origin: StageOrigin,
): StagePose {
    val invRefRot = StageQuat.fromYawRad(-origin.yaw)
    val delta = StageVec3(posInBase.x - origin.x, posInBase.y - origin.y, posInBase.z - origin.z)
    val posInRef = invRefRot.rotate(delta)
    val rotInRef = (invRefRot * rotInBase.normalized()).normalized()
    return StagePose(posInRef, rotInRef)
}

/** Hermite smoothstep mapping `[edge0, edge1]` -> `[0, 1]`. */
fun stageSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (!x.isFinite()) return 0f
    val span = edge1 - edge0
    if (abs(span) < 1e-6f) return if (x >= edge1) 1f else 0f
    val u = ((x - edge0) / span).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/** Enter-glide additive scenery bloom: stays dark while curtain veils `-Z`, blooms smoothly `0.35 -> 0.95`. */
fun computeEnterSceneryAlpha(progress: Float): Float =
    stageSmoothstep(0.35f, 0.95f, progress)

/** Exit-glide additive scenery fade: extinguishes smoothly before passthrough clears ahead. */
fun computeExitSceneryAlpha(progress: Float): Float =
    1f - stageSmoothstep(0.0f, 0.55f, progress)

/**
 * Selects visionOS-aligned weightless critically damped spring duration for seat/level/box switches:
 * - Adjacent rows or floor ↔ balcony (`<= 6.5 m` 3D span): `0.82 s` (~1.0 s real settle)
 * - Large spans (`> 6.5 m`, e.g. front ↔ back 9.5 m): `1.10 s` (~1.35–1.48 s real settle)
 */
fun resolveStageSeatTransitionDurationSec(
    from: StageScreenPlacement,
    to: StageScreenPlacement,
): Float {
    val dx = to.screenX - from.screenX
    val dy = to.floorY - from.floorY
    val dz = to.screenZ - from.screenZ
    val span = sqrt(dx * dx + dy * dy + dz * dz)
    return if (span.isFinite() && span > STAGE_SEAT_FAR_SPAN_METERS) {
        STAGE_SEAT_FAR_DURATION_SEC
    } else {
        STAGE_SEAT_NEAR_DURATION_SEC
    }
}

/**
 * Pure JVM enter/exit/holding state coordinator ensuring race-free coordination between
 * `CinemaSceneHost.Present`, `Screen.kt`, and `Ambient.kt` (`CinemaEnvironmentStageController`):
 * - Keeps the Stage handle & `Present` alive during Exit Glide even on the exact frame
 *   `ownsScreenGeometry` flips `true -> false` and `targetMode` flips to `PASSTHROUGH`.
 * - Makes `awaitExitComplete(timeoutMs)` return immediately when idle, wait cleanly for
 *   `releaseBridge(...)` during an active/pending exit, and unblock synchronously on player close
 *   or disposal without leaking or hanging.
 * - Supports mid-exit reversal (`cancelExit`) when the user re-enters a theater mid-flight.
 */
internal class StageTransitionCoordinator<SessionT : Any, BridgeT : Any>(
    private val onStateChanged: () -> Unit = {},
) {
    private val lock = Any()
    private var settledDeferred: CompletableDeferred<Unit>? = null

    @Volatile var borrowing: BridgeT? = null
        private set

    @Volatile var activeBridge: BridgeT? = null
        private set

    @Volatile var activeSession: SessionT? = null
        private set

    @Volatile var exitingBridge: BridgeT? = null
        private set

    @Volatile var exitingSession: SessionT? = null
        private set

    val isExiting: Boolean
        get() = exitingBridge != null

    val hasLiveBinding: Boolean
        get() = borrowing != null || activeBridge != null || exitingBridge != null

    fun isHoldingStage(
        session: SessionT?,
        hasStageHandle: Boolean,
        wantsStageScene: Boolean,
    ): Boolean {
        if (session == null || !hasStageHandle) return false
        if (wantsStageScene) return true
        return activeSession === session || exitingSession === session
    }

    fun shouldKeepStageHost(
        stageBackdropReady: Boolean,
        targetMode: CinemaEnvMode,
    ): Boolean {
        if (stageBackdropReady && targetMode != CinemaEnvMode.PASSTHROUGH) return true
        return hasLiveBinding
    }

    private fun ensurePendingDeferredLocked() {
        val current = settledDeferred
        if (current == null || current.isCompleted) {
            settledDeferred = CompletableDeferred()
        }
    }

    fun beginBorrow(bridge: BridgeT) {
        synchronized(lock) {
            borrowing = bridge
            ensurePendingDeferredLocked()
        }
        onStateChanged()
    }

    fun markActive(bridge: BridgeT, session: SessionT) {
        synchronized(lock) {
            borrowing = bridge
            activeBridge = bridge
            activeSession = session
            if (exitingBridge === bridge) {
                exitingBridge = null
                exitingSession = null
            }
            ensurePendingDeferredLocked()
        }
        onStateChanged()
    }

    fun markExiting(bridge: BridgeT, session: SessionT) {
        synchronized(lock) {
            exitingBridge = bridge
            exitingSession = session
            ensurePendingDeferredLocked()
        }
        onStateChanged()
    }

    fun cancelExit(bridge: BridgeT) {
        val changed =
            synchronized(lock) {
                if (exitingBridge === bridge) {
                    exitingBridge = null
                    exitingSession = null
                    true
                } else {
                    false
                }
            }
        if (changed) onStateChanged()
    }

    fun releaseBridge(bridge: BridgeT): Boolean {
        var toComplete: CompletableDeferred<Unit>? = null
        val changed =
            synchronized(lock) {
                var didChange = false
                if (borrowing === bridge) {
                    borrowing = null
                    didChange = true
                }
                if (activeBridge === bridge) {
                    activeBridge = null
                    activeSession = null
                    didChange = true
                }
                if (exitingBridge === bridge) {
                    exitingBridge = null
                    exitingSession = null
                    didChange = true
                }
                if (!hasLiveBinding) {
                    toComplete = settledDeferred
                    settledDeferred = null
                }
                didChange
            }
        toComplete?.complete(Unit)
        if (changed) onStateChanged()
        return changed
    }

    /**
     * Suspends until all active/exiting Stage video bindings have returned cleanly to the window,
     * returning `true` if settled cleanly and `false` if [timeoutMs] elapsed first.
     */
    suspend fun awaitExitComplete(timeoutMs: Long = STAGE_EXIT_AWAIT_TIMEOUT_MS): Boolean {
        val deferred =
            synchronized(lock) {
                if (!hasLiveBinding) return true
                settledDeferred ?: CompletableDeferred<Unit>().also { settledDeferred = it }
            }
        return withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            deferred.await()
            true
        } ?: false
    }
}
