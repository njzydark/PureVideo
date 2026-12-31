package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_SPEED
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_SCRUB_SENSITIVITY
import dev.njzy.purevideo.core.model.GestureDoubleTapWindow
import dev.njzy.purevideo.core.model.GestureHudPosition
import dev.njzy.purevideo.core.model.GestureScrubMode
import dev.njzy.purevideo.core.model.GestureSpeedBreakoutMode
import dev.njzy.purevideo.core.model.MAX_GESTURE_LONG_PRESS_DELAY_MS
import dev.njzy.purevideo.core.model.MAX_GESTURE_SCRUB_SENSITIVITY
import dev.njzy.purevideo.core.model.MIN_GESTURE_LONG_PRESS_DELAY_MS
import dev.njzy.purevideo.core.model.MIN_GESTURE_SCRUB_SENSITIVITY
import dev.njzy.purevideo.core.model.sanitizeGestureDoubleTapWindowMs
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressDelayMs
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressSpeed
import dev.njzy.purevideo.core.model.sanitizeGestureScrubSensitivity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sign

// ---------------------------------------------------------------------------
// Unified Spatial Cinema Screen Gesture Arbitration (Pure JVM, Zero Android/Compose)
// ---------------------------------------------------------------------------

const val GESTURE_DOUBLE_TAP_WINDOW_MS = 230L
const val GESTURE_ARMING_START_MS = 150L
const val GESTURE_LONG_PRESS_LOCK_MS = 350L
const val GESTURE_MAX_TAP_HOLD_MS = 340L
const val GESTURE_POST_ACTION_COOLDOWN_MS = 200L

const val GESTURE_DRAG_DEADZONE_DP = 18f
const val GESTURE_DRAG_HORIZONTAL_DOMINANCE = 1.45f
const val GESTURE_SPEED_BREAKOUT_DRAG_DP = 52f
const val GESTURE_SPEED_BREAKOUT_HORIZONTAL_DOMINANCE = 2.0f
const val GESTURE_TAP_SLOP_DP = 30f
const val GESTURE_VERTICAL_CANCEL_TAP_DP = 110f

const val GESTURE_SCRUB_CANCEL_ENTER_UPWARD_DP = 96f
const val GESTURE_SCRUB_CANCEL_EXIT_UPWARD_DP = 76f
const val GESTURE_SCRUB_CANCEL_ENTER_DOWNWARD_DP = -125f
const val GESTURE_SCRUB_CANCEL_EXIT_DOWNWARD_DP = -105f

const val GESTURE_SCRUB_ADAPTIVE_REF_DP = 260.0
const val GESTURE_SCRUB_FULL_DURATION_SWEEP_DP = 280.0
const val GESTURE_SCRUB_STEP_DETENT_MS = 10_000L
const val GESTURE_SCRUB_TICK_MIN_INTERVAL_MS = 55L

const val GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS = 850L
const val GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS = 900L
const val GESTURE_WINDOW_FOCUS_LOSS_DEBOUNCE_MS = 220L

const val GESTURE_DUAL_CHANNEL_DEDUP_MS = 140L
const val GESTURE_DEFAULT_HAND_DP_PER_METER = 1200f
const val GESTURE_POSE_ACTIVATION_METERS = 0.0005f

enum class GestureInputChannel {
    SPATIAL_ECS,
    FALLBACK_2D,
}

enum class GestureMicroSound {
    PAUSE,
    PLAY,
    SPEED_START,
    SPEED_END,
    SCRUB_ENTER,
    SCRUB_TICK,
    CANCEL,
}

enum class SpatialGesturePhase {
    IDLE,
    PENDING_SINGLE_TAP,
    POINTER_DOWN,
    ARMING,
    LONG_PRESS_SPEED,
    HORIZONTAL_SCRUB,
    SUPPRESSED_VERTICAL,
}

data class SpatialGestureConfig(
    val doubleTapEnabled: Boolean = true,
    val longPressSpeed: Float = DEFAULT_GESTURE_LONG_PRESS_SPEED,
    val horizontalScrubEnabled: Boolean = true,
    val longPressDelayMs: Long = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
    val scrubMode: GestureScrubMode = GestureScrubMode.ADAPTIVE,
    val scrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
    val doubleTapWindowMs: Long = GestureDoubleTapWindow.STANDARD.windowMs.toLong(),
    val speedBreakoutMode: GestureSpeedBreakoutMode = GestureSpeedBreakoutMode.STANDARD,
) {
    val sanitizedLongPressSpeed: Float
        get() = sanitizeGestureLongPressSpeed(longPressSpeed)

    val sanitizedLongPressDelayMs: Long
        get() =
            if (longPressDelayMs <= 0L) DEFAULT_GESTURE_LONG_PRESS_DELAY_MS.toLong()
            else longPressDelayMs.coerceIn(
                MIN_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
                MAX_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
            )

    val sanitizedScrubSensitivity: Float
        get() =
            if (scrubSensitivity.isFinite() && scrubSensitivity > 0f) {
                scrubSensitivity.coerceIn(MIN_GESTURE_SCRUB_SENSITIVITY, MAX_GESTURE_SCRUB_SENSITIVITY)
            } else {
                DEFAULT_GESTURE_SCRUB_SENSITIVITY
            }

    val sanitizedDoubleTapWindowMs: Long
        get() =
            if (doubleTapWindowMs <= 0L) GESTURE_DOUBLE_TAP_WINDOW_MS
            else doubleTapWindowMs.coerceIn(120L, 600L)
}

fun computeGestureArmingStartMs(longPressDelayMs: Long): Long {
    val delayMs =
        longPressDelayMs.coerceIn(
            MIN_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
            MAX_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
        )
    if (delayMs == GESTURE_LONG_PRESS_LOCK_MS) return GESTURE_ARMING_START_MS
    return (delayMs * 0.43f).roundToLong().coerceIn(90L, (delayMs - 100L).coerceAtLeast(90L))
}

fun computeGestureMaxTapHoldMs(longPressDelayMs: Long): Long {
    val delayMs =
        longPressDelayMs.coerceIn(
            MIN_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
            MAX_GESTURE_LONG_PRESS_DELAY_MS.toLong(),
        )
    return (delayMs - 10L).coerceAtLeast(180L)
}

data class SpatialGestureGuards(
    val locked: Boolean = false,
    val hasBlockingOverlay: Boolean = false,
    val isLive: Boolean = false,
    val isMvc3d: Boolean = false,
    val durationMs: Long = 0L,
    val currentPositionMs: Long = 0L,
    val isPlaying: Boolean = true,
)

data class SpatialGestureCapabilities(
    val canDoubleTap: Boolean,
    val canLongPressSpeed: Boolean,
    val longPressTargetSpeed: Float,
    val canHorizontalScrub: Boolean,
)

fun resolveSpatialGestureCapabilities(
    config: SpatialGestureConfig,
    guards: SpatialGestureGuards,
): SpatialGestureCapabilities {
    val blocked = guards.locked || guards.hasBlockingOverlay
    val speedTarget = config.sanitizedLongPressSpeed
    return SpatialGestureCapabilities(
        canDoubleTap = !blocked && config.doubleTapEnabled,
        canLongPressSpeed = !blocked && guards.isPlaying && !guards.isLive && !guards.isMvc3d && speedTarget > 0.1f,
        longPressTargetSpeed = speedTarget,
        canHorizontalScrub = !blocked && !guards.isLive && config.horizontalScrubEnabled && guards.durationMs > 0L,
    )
}

/**
 * Pure JVM displacement output in unified screen-centric dp coordinates:
 * - `dxDp > 0`: rightward (forward scrub)
 * - `upwardDp > 0`: upward (toward scrub cancel zone)
 */
data class SpatialPointerDelta(
    val dxDp: Float,
    val upwardDp: Float,
    val usedDevicePose: Boolean,
)

/**
 * Pure JVM displacement tracker converting window-local Compose pointer coordinates (`(x, y)` px,
 * `+X` right / `+Y` down) into unified screen-centric dp (`dxDp > 0` right, `upwardDp > 0` up).
 *
 * Defaults to window-local coordinates (`preferDevicePose = false`): on PICO OS 6 (B3110),
 * `change.position` is already projected into the viewer's window plane regardless of room facing
 * or reclined posture, matching `SpatialTimelineRail`. Optional 3D device-pose mode remains
 * available only when explicitly requested.
 */
class SpatialPointerCoordinateTracker {
    private var active = false
    private var preferDevicePose = false
    private var poseLockedActive = false
    private var poseIsMeters = true
    private var dpPerMeter = GESTURE_DEFAULT_HAND_DP_PER_METER
    private var density = 1f

    private var downViewX = 0f
    private var downViewY = 0f
    private var downPoseX = 0f
    private var downPoseY = 0f
    private var downPoseZ = 0f

    fun begin(
        viewXPx: Float,
        viewYPx: Float,
        density: Float,
        preferDevicePose: Boolean = false,
        poseX: Float = 0f,
        poseY: Float = 0f,
        poseZ: Float = 0f,
        dpPerMeter: Float = GESTURE_DEFAULT_HAND_DP_PER_METER,
    ) {
        this.active = true
        this.density = if (density.isFinite() && density > 0.1f) density else 1f
        this.dpPerMeter = if (dpPerMeter.isFinite() && dpPerMeter > 100f) dpPerMeter.coerceIn(800f, 2000f) else GESTURE_DEFAULT_HAND_DP_PER_METER
        this.downViewX = if (viewXPx.isFinite()) viewXPx else 0f
        this.downViewY = if (viewYPx.isFinite()) viewYPx else 0f

        val poseValid =
            preferDevicePose &&
                poseX.isFinite() &&
                poseY.isFinite() &&
                poseZ.isFinite() &&
                (abs(poseX) > 1e-5f || abs(poseY) > 1e-5f || abs(poseZ) > 1e-5f)
        this.preferDevicePose = poseValid
        this.poseLockedActive = false
        this.poseIsMeters = poseValid && maxOf(abs(poseX), abs(poseY), abs(poseZ)) <= 20f
        this.downPoseX = if (poseValid) poseX else 0f
        this.downPoseY = if (poseValid) poseY else 0f
        this.downPoseZ = if (poseValid) poseZ else 0f
    }

    fun computeDelta(
        viewXPx: Float,
        viewYPx: Float,
        poseX: Float = 0f,
        poseY: Float = 0f,
        poseZ: Float = 0f,
    ): SpatialPointerDelta {
        if (!active) return SpatialPointerDelta(0f, 0f, false)

        val viewDxDp = if (viewXPx.isFinite()) (viewXPx - downViewX) / density else 0f
        // View-space +Y is down; invert so upward drag is positive
        val viewUpwardDp = if (viewYPx.isFinite()) -(viewYPx - downViewY) / density else 0f

        if (preferDevicePose && poseX.isFinite() && poseY.isFinite() && poseZ.isFinite()) {
            val poseNonZero = abs(poseX) > 1e-5f || abs(poseY) > 1e-5f || abs(poseZ) > 1e-5f
            if (poseNonZero) {
                val rawDx = poseX - downPoseX
                val rawDy = poseY - downPoseY
                val rawDz = poseZ - downPoseZ
                val moved3d = hypot(hypot(rawDx.toDouble(), rawDy.toDouble()), rawDz.toDouble()).toFloat()
                val activation = if (poseIsMeters) GESTURE_POSE_ACTIVATION_METERS else 0.5f
                if (moved3d >= activation) {
                    poseLockedActive = true
                }
                if (poseLockedActive) {
                    return if (poseIsMeters) {
                        // Right-handed 3D space: +X is right, +Y is UP
                        SpatialPointerDelta(
                            dxDp = rawDx * dpPerMeter,
                            upwardDp = rawDy * dpPerMeter,
                            usedDevicePose = true,
                        )
                    } else {
                        SpatialPointerDelta(
                            dxDp = rawDx / density,
                            upwardDp = -rawDy / density,
                            usedDevicePose = true,
                        )
                    }
                }
            }
        }
        return SpatialPointerDelta(
            dxDp = viewDxDp,
            upwardDp = viewUpwardDp,
            usedDevicePose = false,
        )
    }

    fun reset() {
        active = false
        preferDevicePose = false
        poseLockedActive = false
    }
}

data class SpatialScrubMapping(
    val targetMs: Long,
    val deltaMs: Long,
    val rawDeltaMs: Long,
)

/**
 * Full-duration C¹-continuous spatial scrubbing mapper with zero ±5 min / 364 dp cap:
 * - Always bounded strictly by `[0, durationMs]`, allowing any video (3 min, 45 min, 2 h+) to
 *   scrub smoothly all the way to `00:00` or the end in a single comfortable sweep.
 * - [GestureScrubMode.ADAPTIVE] (default): fine second-level precision in `0..60 dp` (`±1s..±25s`)
 *   combined with a duration-adaptive C¹ tail boost past `90 dp` (`tTail^2.6`).
 * - [GestureScrubMode.FULL_DURATION]: direct linear `0% -> 100%` proportional sweep across
 *   `280 / sensitivity` dp.
 */
fun mapSpatialScrubDeltaMs(
    dxDp: Float,
    originMs: Long,
    durationMs: Long,
    deadzoneDp: Float = GESTURE_DRAG_DEADZONE_DP,
    mode: GestureScrubMode = GestureScrubMode.ADAPTIVE,
    sensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
): SpatialScrubMapping {
    val safeDur = durationMs.coerceAtLeast(0L)
    val safeOrigin = originMs.coerceIn(0L, safeDur)
    if (!dxDp.isFinite() || safeDur <= 0L) {
        return SpatialScrubMapping(targetMs = safeOrigin, deltaMs = 0L, rawDeltaMs = 0L)
    }
    val safeDeadzone = deadzoneDp.coerceAtLeast(0f)
    val mag = abs(dxDp)
    if (mag <= safeDeadzone) {
        return SpatialScrubMapping(targetMs = safeOrigin, deltaMs = 0L, rawDeltaMs = 0L)
    }
    val safeSensitivity =
        if (sensitivity.isFinite() && sensitivity > 0f) {
            sensitivity.coerceIn(MIN_GESTURE_SCRUB_SENSITIVITY, MAX_GESTURE_SCRUB_SENSITIVITY)
        } else {
            DEFAULT_GESTURE_SCRUB_SENSITIVITY
        }
    val effDp = (mag - safeDeadzone).coerceAtLeast(0f).toDouble()
    val durSec = safeDur / 1000.0
    val rawSeconds =
        when (mode) {
            GestureScrubMode.ADAPTIVE -> {
                val scaledDp = effDp * safeSensitivity.toDouble()
                val u = scaledDp / GESTURE_SCRUB_ADAPTIVE_REF_DP
                val baseSec = 0.35 * scaledDp + 150.0 * u.pow(2.2)
                val tTail = ((scaledDp - 90.0) / 310.0).coerceAtLeast(0.0)
                val tailBoostSec = max(0.0, durSec - 300.0) * tTail.pow(2.6)
                (baseSec + tailBoostSec).coerceIn(0.0, durSec)
            }

            GestureScrubMode.FULL_DURATION -> {
                val fullSweepDp = GESTURE_SCRUB_FULL_DURATION_SWEEP_DP / safeSensitivity.toDouble()
                (durSec * (effDp / fullSweepDp)).coerceIn(0.0, durSec)
            }
        }
    val quantizedSec = if (rawSeconds < 0.5) 0L else rawSeconds.roundToLong()
    val dir = sign(dxDp).toLong()
    val signedMs =
        if (rawSeconds >= durSec && durSec > 0.0) {
            dir * safeDur
        } else {
            dir * quantizedSec * 1000L
        }
    val targetMs = (safeOrigin + signedMs).coerceIn(0L, safeDur)
    val effectiveDelta = targetMs - safeOrigin
    return SpatialScrubMapping(
        targetMs = targetMs,
        deltaMs = effectiveDelta,
        rawDeltaMs = signedMs,
    )
}

/** Formats signed scrub offset with tabular numerals, e.g. `+00:15`, `-00:10`, `+02:30`, `00:00`. */
fun formatSpatialScrubDelta(deltaMs: Long): String {
    val totalSec = abs(deltaMs) / 1000L
    val prefix =
        when {
            deltaMs > 0L && totalSec > 0L -> "+"
            deltaMs < 0L && totalSec > 0L -> "-"
            else -> ""
        }
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        "$prefix${"%d:%02d:%02d".format(Locale.US, hours, mins, secs)}"
    } else {
        "$prefix${"%02d:%02d".format(Locale.US, mins, secs)}"
    }
}

fun formatGestureSpeedLabel(speed: Float): String {
    val s = sanitizeGestureLongPressSpeed(speed)
    if (s <= 0.1f) return "关闭"
    return if (abs(s - s.toInt()) < 0.01f) "${s.toInt()}.0×" else "${"%.1f".format(Locale.US, s)}×"
}

fun formatGestureDelaySeconds(delayMs: Int): String =
    "%.2f".format(Locale.US, sanitizeGestureLongPressDelayMs(delayMs) / 1000f)

fun formatGestureLongPressDelayLabel(delayMs: Int): String =
    "${formatGestureDelaySeconds(delayMs)}s"

fun formatGestureSensitivityLabel(sensitivity: Float): String =
    "${"%.1f".format(Locale.US, sanitizeGestureScrubSensitivity(sensitivity))}×"

fun formatGestureScrubModeDescription(mode: GestureScrubMode): String =
    when (mode) {
        GestureScrubMode.ADAPTIVE -> "小幅精准微调秒数，大幅滑行自动平滑加速至片头片尾"
        GestureScrubMode.FULL_DURATION -> "单次横滑按比例精确映射 0%–100% 完整片长，线性直达"
    }

fun formatGestureSettingsSummary(
    hudPosition: GestureHudPosition,
    doubleTapPlayPause: Boolean,
    longPressSpeed: Float,
    horizontalScrub: Boolean,
): String {
    val parts = ArrayList<String>(4)
    parts += if (doubleTapPlayPause) "双击暂停" else "双击关"
    val spd = sanitizeGestureLongPressSpeed(longPressSpeed)
    parts += if (spd > 0.1f) "${formatGestureSpeedLabel(spd)} 长按" else "长按关"
    if (horizontalScrub) parts += "水平滑动"
    parts += hudPosition.label
    return parts.joinToString(" · ")
}

/** Pure JVM HUD visual state emitted by [SpatialScreenGestureArbiter]. */
sealed class SpatialGestureHudState {
    data object Hidden : SpatialGestureHudState()

    data class Arming(
        val targetSpeed: Float,
        val progress: Float,
    ) : SpatialGestureHudState()

    data class TempSpeed(
        val speed: Float,
    ) : SpatialGestureHudState()

    data class HorizontalScrub(
        val originMs: Long,
        val targetMs: Long,
        val durationMs: Long,
        val deltaMs: Long,
        val isCancelZone: Boolean,
    ) : SpatialGestureHudState()

    data class PlayPauseToggle(
        val playing: Boolean,
        val seq: Int,
    ) : SpatialGestureHudState()

    data class Interrupted(
        val seq: Int,
    ) : SpatialGestureHudState()
}

/**
 * Pure JVM resolver computing the effective HUD capsule state rendered by `SpatialGestureHudOverlay`:
 * - Active continuous or transient gesture states (`HorizontalScrub`, `TempSpeed`, `Arming`,
 *   `Interrupted`, `PlayPauseToggle(playing = true)`) always pass through with top priority so
 *   scrubbing or resuming while paused morphs cleanly in place.
 * - Any paused toggle capsule (`PlayPauseToggle(playing = false)`) immediately hides when
 *   [bottomBarVisuallyOpen] is `true`, avoiding duplication with the bottom control bar.
 * - When [rawHudState] is [SpatialGestureHudState.Hidden] and [persistentPauseHudEnabled] is ON,
 *   keeps `PlayPauseToggle(playing = false, seq = 0)` persistently visible while paused with the
 *   bottom bar hidden and no blocking overlay, error, buffering, or screen lock.
 */
fun resolveEffectiveGestureHudState(
    rawHudState: SpatialGestureHudState,
    persistentPauseHudEnabled: Boolean,
    isPlaying: Boolean,
    bottomBarVisuallyOpen: Boolean,
    hasBlockingOverlay: Boolean,
    hasError: Boolean,
    isBuffering: Boolean,
    isLocked: Boolean,
): SpatialGestureHudState {
    if (rawHudState !is SpatialGestureHudState.Hidden) {
        if (
            rawHudState is SpatialGestureHudState.PlayPauseToggle &&
                !rawHudState.playing &&
                bottomBarVisuallyOpen
        ) {
            return SpatialGestureHudState.Hidden
        }
        return rawHudState
    }
    return if (
        persistentPauseHudEnabled &&
            !isPlaying &&
            !bottomBarVisuallyOpen &&
            !hasBlockingOverlay &&
            !hasError &&
            !isBuffering &&
            !isLocked
    ) {
        SpatialGestureHudState.PlayPauseToggle(playing = false, seq = 0)
    } else {
        SpatialGestureHudState.Hidden
    }
}

/** Pure JVM side-effect actions emitted by [SpatialScreenGestureArbiter]. */
sealed class SpatialGestureAction {
    data object SingleTap : SpatialGestureAction()

    data object DoubleTapTogglePlayPause : SpatialGestureAction()

    data class StartTempSpeed(val speed: Float) : SpatialGestureAction()

    data object StopTempSpeed : SpatialGestureAction()

    data class CommitSeek(val targetMs: Long, val deltaMs: Long) : SpatialGestureAction()

    data class PlayMicroSound(val sound: GestureMicroSound) : SpatialGestureAction()

    data object ShowInterrupted : SpatialGestureAction()
}

/** Pure JVM classification for a Compose `PointerEvent` frame while tracking an active screen gesture. */
enum class ScreenPointerFrameAction {
    IGNORE,
    MOVE,
    UP,
    CANCEL,
    END_MISSING_RELEASE,
}

/**
 * Classifies a Compose `PointerEvent` frame for an actively tracked screen pointer:
 * - Strictly ignores hover `Enter` / `Exit` and unrelated auxiliary / second-hand pointer frames.
 * - Only terminates a missing-pointer stream on `PointerEventType.Release` with zero pressed pointers.
 * - Distinguishes Compose's synthetic `ACTION_CANCEL` frame (`!pressed && isConsumed`) from a real
 *   pointer release (`!pressed && !isConsumed`) so tracking loss during scrub never commits a seek.
 */
fun classifyScreenPointerFrame(
    isEnterOrExit: Boolean,
    isReleaseEvent: Boolean,
    trackedPointerPresent: Boolean,
    trackedPointerPressed: Boolean,
    trackedPointerConsumed: Boolean,
    anyPointerPressed: Boolean,
): ScreenPointerFrameAction {
    if (isEnterOrExit) return ScreenPointerFrameAction.IGNORE
    if (!trackedPointerPresent) {
        return if (isReleaseEvent && !anyPointerPressed) {
            ScreenPointerFrameAction.END_MISSING_RELEASE
        } else {
            ScreenPointerFrameAction.IGNORE
        }
    }
    if (!trackedPointerPressed) {
        return if (trackedPointerConsumed) {
            ScreenPointerFrameAction.CANCEL
        } else {
            ScreenPointerFrameAction.UP
        }
    }
    return ScreenPointerFrameAction.MOVE
}

/**
 * Pure JVM scheduler gate separating high-frequency state sync (90 Hz MOVE / ARMING progress)
 * from `LaunchedEffect` timer coroutine wakeups (`gestureTickSignal++`).
 *
 * Returns `true` ONLY when a new timer deadline must be scheduled or reset:
 * - A new transient capsule (`PlayPauseToggle` / `Interrupted` with a new `seq`) appeared
 * - The arbiter transitioned into a timer-driven phase (`POINTER_DOWN` / `PENDING_SINGLE_TAP` / `ARMING`)
 *
 * Returns `false` for steady-state 90 Hz `onMove` / `ARMING` progress updates so the active timer
 * coroutine is never cancelled and restarted mid-hold.
 */
fun shouldWakeGestureTimer(
    prevPhase: SpatialGesturePhase,
    nextPhase: SpatialGesturePhase,
    prevHud: SpatialGestureHudState,
    nextHud: SpatialGestureHudState,
    nextTickDelayMs: Long?,
): Boolean {
    if (nextTickDelayMs == null) return false

    val prevTransientSeq =
        when (prevHud) {
            is SpatialGestureHudState.PlayPauseToggle -> prevHud.seq
            is SpatialGestureHudState.Interrupted -> prevHud.seq
            else -> -1
        }
    val nextTransientSeq =
        when (nextHud) {
            is SpatialGestureHudState.PlayPauseToggle -> nextHud.seq
            is SpatialGestureHudState.Interrupted -> nextHud.seq
            else -> -1
        }
    val newTransientCapsule =
        nextTransientSeq != -1 &&
            (prevHud::class != nextHud::class || prevTransientSeq != nextTransientSeq)
    if (newTransientCapsule) return true

    if (prevPhase != nextPhase) {
        return nextPhase == SpatialGesturePhase.POINTER_DOWN ||
            nextPhase == SpatialGesturePhase.PENDING_SINGLE_TAP ||
            nextPhase == SpatialGesturePhase.ARMING
    }
    return false
}

/** Pure JVM throttle gate preventing crown-ratchet scrub ticks from flooding or crackling during fast sweeps. */
class ScrubTickThrottle(
    private val minIntervalMs: Long = GESTURE_SCRUB_TICK_MIN_INTERVAL_MS,
) {
    private var lastTickAtMs: Long = Long.MIN_VALUE

    fun tryAcquire(nowMs: Long): Boolean {
        if (lastTickAtMs != Long.MIN_VALUE && nowMs >= lastTickAtMs && (nowMs - lastTickAtMs) < minIntervalMs) {
            return false
        }
        lastTickAtMs = nowMs
        return true
    }

    fun markAcquired(nowMs: Long) {
        lastTickAtMs = nowMs
    }

    fun reset() {
        lastTickAtMs = Long.MIN_VALUE
    }
}

/**
 * Single unified pure-JVM gesture arbitration state machine for the spatial cinema screen.
 *
 * Unifies:
 * - Single tap (`0 ms` immediate when double-tap is OFF or locked/blocking overlay; `230 ms` window when ON)
 * - Full-screen double-tap Play/Pause (zero hidden spatial zones)
 * - Long-press temporary speed (`0–150ms` silent → `150–350ms` arming → `>=350ms` locked speed; disabled while paused; immune to small hand wobble while allowing deliberate `±52dp` horizontal breakout into scrub; unconditional restore on UP/CANCEL/blur/pause)
 * - Pinch + horizontal spatial scrub (`<350ms` or breakout from speed, nonlinear curve, upward cancel zone with hysteresis, commit ONLY on UP & !cancelZone, zero seek on CANCEL, works while paused)
 * - `200 ms` post-action cooldown suppressing residual release micro-events
 * - Dual-channel (`SPATIAL_ECS` vs `FALLBACK_2D`) ownership deduplication
 */
class SpatialScreenGestureArbiter(
    private val doubleTapWindowMs: Long = GESTURE_DOUBLE_TAP_WINDOW_MS,
    private val armingStartMs: Long = GESTURE_ARMING_START_MS,
    private val longPressLockMs: Long = GESTURE_LONG_PRESS_LOCK_MS,
    private val postActionCooldownMs: Long = GESTURE_POST_ACTION_COOLDOWN_MS,
    private val dragDeadzoneDp: Float = GESTURE_DRAG_DEADZONE_DP,
    private val horizontalDominance: Float = GESTURE_DRAG_HORIZONTAL_DOMINANCE,
    private val tapSlopDp: Float = GESTURE_TAP_SLOP_DP,
    private val speedBreakoutDragDp: Float = GESTURE_SPEED_BREAKOUT_DRAG_DP,
    private val speedBreakoutHorizontalDominance: Float = GESTURE_SPEED_BREAKOUT_HORIZONTAL_DOMINANCE,
) {
    var phase: SpatialGesturePhase = SpatialGesturePhase.IDLE
        private set

    var hudState: SpatialGestureHudState = SpatialGestureHudState.Hidden
        private set

    private var activeChannel: GestureInputChannel? = null
    private var activePointerId: Long = Long.MIN_VALUE
    private var lastSpatialEndAtMs: Long = Long.MIN_VALUE
    private var cooldownUntilMs: Long = Long.MIN_VALUE

    private var downAtMs: Long = 0L
    private var pendingSingleTapDeadlineMs: Long = 0L
    private var isSecondTapCandidate: Boolean = false
    private var tapExceededSlop: Boolean = false

    private var activeCaps: SpatialGestureCapabilities =
        SpatialGestureCapabilities(
            canDoubleTap = true,
            canLongPressSpeed = true,
            longPressTargetSpeed = DEFAULT_GESTURE_LONG_PRESS_SPEED,
            canHorizontalScrub = true,
        )
    private var lastMoveDxDp: Float = 0f
    private var lastMoveUpwardDp: Float = 0f
    private var speedLockAnchorDxDp: Float = 0f
    private var speedLockAnchorUpwardDp: Float = 0f

    private var scrubOriginMs: Long = 0L
    private var scrubDurationMs: Long = 0L
    private var scrubOriginDxDp: Float = 0f
    private var scrubOriginUpwardDp: Float = 0f
    private var scrubActiveDeadzoneDp: Float = dragDeadzoneDp
    private var scrubTargetMs: Long = 0L
    private var scrubDeltaMs: Long = 0L
    private var scrubCancelZone: Boolean = false
    private var lastDetentBucket: Long = 0L
    private var scrubAtBoundaryEdge: Int = 0 // -1 = at 0L, +1 = at durationMs, 0 = interior
    private val tickThrottle = ScrubTickThrottle()

    // Active per-gesture feel parameters dynamically synced from SpatialGestureConfig
    private var activeDoubleTapWindowMs: Long = doubleTapWindowMs
    private var activeArmingStartMs: Long = armingStartMs
    private var activeLongPressLockMs: Long = longPressLockMs
    private var activeMaxTapHoldMs: Long = computeGestureMaxTapHoldMs(longPressLockMs)
    private var activeScrubMode: GestureScrubMode = GestureScrubMode.ADAPTIVE
    private var activeScrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY
    private var activeSpeedBreakoutMode: GestureSpeedBreakoutMode = GestureSpeedBreakoutMode.STANDARD
    private var activeSpeedBreakoutDragDp: Float = speedBreakoutDragDp

    private var transientSeq: Int = 0
    private var transientExpireAtMs: Long = Long.MIN_VALUE

    private fun syncActiveConfig(config: SpatialGestureConfig) {
        val cfgDoubleTapMs = config.sanitizedDoubleTapWindowMs
        activeDoubleTapWindowMs =
            if (cfgDoubleTapMs != GESTURE_DOUBLE_TAP_WINDOW_MS) cfgDoubleTapMs
            else doubleTapWindowMs

        val cfgLockMs = config.sanitizedLongPressDelayMs
        activeLongPressLockMs =
            if (cfgLockMs != GESTURE_LONG_PRESS_LOCK_MS) cfgLockMs
            else longPressLockMs
        activeArmingStartMs =
            if (activeLongPressLockMs == longPressLockMs) armingStartMs
            else computeGestureArmingStartMs(activeLongPressLockMs)
        activeMaxTapHoldMs = computeGestureMaxTapHoldMs(activeLongPressLockMs)

        activeScrubMode = config.scrubMode
        activeScrubSensitivity = config.sanitizedScrubSensitivity
        activeSpeedBreakoutMode = config.speedBreakoutMode
        activeSpeedBreakoutDragDp =
            when (config.speedBreakoutMode) {
                GestureSpeedBreakoutMode.OFF -> Float.POSITIVE_INFINITY
                GestureSpeedBreakoutMode.STANDARD -> speedBreakoutDragDp
                GestureSpeedBreakoutMode.GUARDED -> config.speedBreakoutMode.thresholdDp
            }
    }

    private fun resolveBoundaryEdge(positionMs: Long, durationMs: Long): Int =
        when {
            durationMs <= 0L -> 0
            positionMs <= 0L -> -1
            positionMs >= durationMs -> 1
            else -> 0
        }

    val isPointerActive: Boolean
        get() = activePointerId != Long.MIN_VALUE

    val isTempSpeedActive: Boolean
        get() = phase == SpatialGesturePhase.LONG_PRESS_SPEED

    val isScrubbing: Boolean
        get() = phase == SpatialGesturePhase.HORIZONTAL_SCRUB

    /** Returns milliseconds elapsed since the active pointer went down, or 0 when idle. */
    fun elapsedSinceDownMs(nowMs: Long): Long =
        if (activePointerId != Long.MIN_VALUE) (nowMs - downAtMs).coerceAtLeast(0L) else 0L

    /**
     * Evaluates whether a new pointer stream on [channel] should be accepted.
     * Prevents dual-firing when both PICO Spatial ECS and 2D fallback listeners see the same input.
     */
    private fun shouldAcceptChannelDown(channel: GestureInputChannel, nowMs: Long): Boolean {
        if (activePointerId != Long.MIN_VALUE) return false
        if (
            channel == GestureInputChannel.FALLBACK_2D &&
                lastSpatialEndAtMs != Long.MIN_VALUE &&
                nowMs >= lastSpatialEndAtMs &&
                (nowMs - lastSpatialEndAtMs) < GESTURE_DUAL_CHANNEL_DEDUP_MS
        ) {
            return false
        }
        return true
    }

    fun onDown(
        pointerId: Long,
        channel: GestureInputChannel,
        nowMs: Long,
        config: SpatialGestureConfig,
        guards: SpatialGestureGuards,
    ): List<SpatialGestureAction> {
        if (cooldownUntilMs != Long.MIN_VALUE && nowMs >= 0L && nowMs < cooldownUntilMs) {
            return emptyList()
        }
        if (!shouldAcceptChannelDown(channel, nowMs)) {
            return emptyList()
        }

        val caps = resolveSpatialGestureCapabilities(config, guards)
        syncActiveConfig(config)
        val actions = ArrayList<SpatialGestureAction>(2)

        // Check if this DOWN completes a double-tap candidate within the configured window
        val continuingDoubleTap =
            phase == SpatialGesturePhase.PENDING_SINGLE_TAP &&
                caps.canDoubleTap &&
                nowMs <= pendingSingleTapDeadlineMs

        if (phase == SpatialGesturePhase.PENDING_SINGLE_TAP && !continuingDoubleTap) {
            // Stale pending tap expired right before this DOWN
            phase = SpatialGesturePhase.IDLE
            pendingSingleTapDeadlineMs = 0L
        }

        activeChannel = channel
        activePointerId = pointerId
        activeCaps = caps
        downAtMs = nowMs
        isSecondTapCandidate = continuingDoubleTap
        tapExceededSlop = false

        lastMoveDxDp = 0f
        lastMoveUpwardDp = 0f
        speedLockAnchorDxDp = 0f
        speedLockAnchorUpwardDp = 0f

        scrubOriginMs = guards.currentPositionMs.coerceIn(0L, guards.durationMs.coerceAtLeast(0L))
        scrubDurationMs = guards.durationMs.coerceAtLeast(0L)
        scrubOriginDxDp = 0f
        scrubOriginUpwardDp = 0f
        scrubActiveDeadzoneDp = dragDeadzoneDp
        scrubTargetMs = scrubOriginMs
        scrubDeltaMs = 0L
        scrubCancelZone = false
        lastDetentBucket = 0L
        scrubAtBoundaryEdge = resolveBoundaryEdge(scrubOriginMs, scrubDurationMs)
        tickThrottle.reset()

        phase = SpatialGesturePhase.POINTER_DOWN
        // 0-150ms stays completely silent (keep any existing fading transient untouched unless overridden later)
        return actions
    }

    fun onMove(
        pointerId: Long,
        nowMs: Long,
        dxDp: Float,
        upwardDp: Float,
        config: SpatialGestureConfig,
        guards: SpatialGestureGuards,
    ): List<SpatialGestureAction> {
        if (activePointerId != pointerId) return emptyList()
        if (!dxDp.isFinite() || !upwardDp.isFinite()) return emptyList()

        // Re-check hard guards mid-gesture (e.g. locked or error dialog opened mid-hold)
        if (guards.locked || guards.hasBlockingOverlay) {
            return onCancel(pointerId, nowMs, showInterruptToast = false)
        }
        syncActiveConfig(config)

        lastMoveDxDp = dxDp
        lastMoveUpwardDp = upwardDp

        val actions = ArrayList<SpatialGestureAction>(2)
        val absDx = abs(dxDp)
        val absDy = abs(upwardDp)
        val dist = hypot(absDx.toDouble(), absDy.toDouble()).toFloat()
        if (dist > tapSlopDp) {
            tapExceededSlop = true
        }

        when (phase) {
            SpatialGesturePhase.LONG_PRESS_SPEED -> {
                val liveCaps = resolveSpatialGestureCapabilities(config, guards)
                if (!liveCaps.canLongPressSpeed) {
                    return onCancel(pointerId, nowMs, showInterruptToast = false)
                }
                if (guards.durationMs > 0L) scrubDurationMs = guards.durationMs

                val relDx = dxDp - speedLockAnchorDxDp
                val relDy = upwardDp - speedLockAnchorUpwardDp
                val absRelDx = abs(relDx)
                val absRelDy = abs(relDy)

                if (
                    activeSpeedBreakoutMode != GestureSpeedBreakoutMode.OFF &&
                        activeCaps.canHorizontalScrub &&
                        scrubDurationMs > 0L &&
                        absRelDx >= activeSpeedBreakoutDragDp &&
                        absRelDx > speedBreakoutHorizontalDominance * absRelDy
                ) {
                    phase = SpatialGesturePhase.HORIZONTAL_SCRUB
                    isSecondTapCandidate = false
                    clearTransient()
                    scrubOriginMs = guards.currentPositionMs.coerceIn(0L, scrubDurationMs)
                    scrubOriginDxDp = dxDp
                    scrubOriginUpwardDp = upwardDp
                    scrubActiveDeadzoneDp = 0f
                    scrubTargetMs = scrubOriginMs
                    scrubDeltaMs = 0L
                    scrubCancelZone = false
                    lastDetentBucket = 0L
                    scrubAtBoundaryEdge = resolveBoundaryEdge(scrubOriginMs, scrubDurationMs)
                    tickThrottle.reset()
                    actions += SpatialGestureAction.StopTempSpeed
                    actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)
                    updateScrubPreview(dxDp, upwardDp, nowMs, actions)
                    return actions
                }

                // Small hand wobble stays stably locked in temporary speed
                return emptyList()
            }

            SpatialGesturePhase.SUPPRESSED_VERTICAL -> {
                return emptyList()
            }

            SpatialGesturePhase.POINTER_DOWN,
            SpatialGesturePhase.ARMING -> {
                // Refresh live duration in case player finished probing right after DOWN
                if (guards.durationMs > 0L) scrubDurationMs = guards.durationMs

                val elapsed = (nowMs - downAtMs).coerceAtLeast(0L)
                // If still before long-press lock (or long-press disabled), check horizontal scrub entry
                val canPromoteToScrub =
                    activeCaps.canHorizontalScrub &&
                        scrubDurationMs > 0L &&
                        (!activeCaps.canLongPressSpeed || elapsed < activeLongPressLockMs)

                if (
                    canPromoteToScrub &&
                        absDx >= dragDeadzoneDp &&
                        absDx > horizontalDominance * absDy
                ) {
                    phase = SpatialGesturePhase.HORIZONTAL_SCRUB
                    isSecondTapCandidate = false
                    clearTransient()
                    scrubAtBoundaryEdge = resolveBoundaryEdge(scrubOriginMs, scrubDurationMs)
                    actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_ENTER)
                    updateScrubPreview(dxDp, upwardDp, nowMs, actions)
                    return actions
                }

                // Clear vertical-only drag cancels pending tap / arming so it never misfires
                if (absDy >= GESTURE_VERTICAL_CANCEL_TAP_DP && absDy > absDx) {
                    phase = SpatialGesturePhase.SUPPRESSED_VERTICAL
                    isSecondTapCandidate = false
                    if (hudState is SpatialGestureHudState.Arming) {
                        hudState = SpatialGestureHudState.Hidden
                    }
                    return emptyList()
                }

                // Otherwise let time-based arming / lock-in advance cleanly
                return onTick(nowMs, config, guards)
            }

            SpatialGesturePhase.HORIZONTAL_SCRUB -> {
                if (guards.durationMs > 0L) scrubDurationMs = guards.durationMs
                updateScrubPreview(dxDp, upwardDp, nowMs, actions)
                return actions
            }

            else -> return emptyList()
        }
    }

    private fun updateScrubPreview(
        dxDp: Float,
        upwardDp: Float,
        nowMs: Long,
        actions: MutableList<SpatialGestureAction>,
    ) {
        val relScrubDx = dxDp - scrubOriginDxDp
        val relScrubUpward = upwardDp - scrubOriginUpwardDp
        val prevCancel = scrubCancelZone
        val nextCancel =
            if (!prevCancel) {
                relScrubUpward >= GESTURE_SCRUB_CANCEL_ENTER_UPWARD_DP ||
                    relScrubUpward <= GESTURE_SCRUB_CANCEL_ENTER_DOWNWARD_DP
            } else {
                !(relScrubUpward <= GESTURE_SCRUB_CANCEL_EXIT_UPWARD_DP &&
                    relScrubUpward >= GESTURE_SCRUB_CANCEL_EXIT_DOWNWARD_DP)
            }
        scrubCancelZone = nextCancel

        if (!prevCancel && nextCancel) {
            actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)
        }

        val mapped =
            mapSpatialScrubDeltaMs(
                dxDp = relScrubDx,
                originMs = scrubOriginMs,
                durationMs = scrubDurationMs,
                deadzoneDp = scrubActiveDeadzoneDp,
                mode = activeScrubMode,
                sensitivity = activeScrubSensitivity,
            )
        scrubTargetMs = mapped.targetMs
        scrubDeltaMs = mapped.deltaMs

        if (!nextCancel) {
            val boundaryEdge = resolveBoundaryEdge(mapped.targetMs, scrubDurationMs)
            val hitNewBoundary = boundaryEdge != 0 && boundaryEdge != scrubAtBoundaryEdge
            scrubAtBoundaryEdge = boundaryEdge

            val bucket = floor(mapped.deltaMs.toDouble() / GESTURE_SCRUB_STEP_DETENT_MS.toDouble()).toLong()
            val crossedDetent = bucket != lastDetentBucket
            if (crossedDetent) {
                lastDetentBucket = bucket
            }

            if (hitNewBoundary) {
                // Single crisp boundary tick on first contact with 0L or durationMs; zero spam while pinned
                tickThrottle.markAcquired(nowMs)
                actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)
            } else if (crossedDetent && boundaryEdge == 0) {
                if (tickThrottle.tryAcquire(nowMs)) {
                    actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SCRUB_TICK)
                }
            }
        }

        hudState =
            SpatialGestureHudState.HorizontalScrub(
                originMs = scrubOriginMs,
                targetMs = scrubTargetMs,
                durationMs = scrubDurationMs,
                deltaMs = scrubDeltaMs,
                isCancelZone = scrubCancelZone,
            )
    }

    fun onTick(
        nowMs: Long,
        config: SpatialGestureConfig,
        guards: SpatialGestureGuards,
    ): List<SpatialGestureAction> {
        val actions = ArrayList<SpatialGestureAction>(2)

        // Expire transient Play/Pause or Interrupted capsules cleanly
        if (
            transientExpireAtMs != Long.MIN_VALUE &&
                nowMs >= transientExpireAtMs &&
                (hudState is SpatialGestureHudState.PlayPauseToggle || hudState is SpatialGestureHudState.Interrupted)
        ) {
            clearTransient()
            hudState = SpatialGestureHudState.Hidden
        }

        when (phase) {
            SpatialGesturePhase.PENDING_SINGLE_TAP -> {
                if (nowMs >= pendingSingleTapDeadlineMs) {
                    phase = SpatialGesturePhase.IDLE
                    pendingSingleTapDeadlineMs = 0L
                    actions += SpatialGestureAction.SingleTap
                }
            }

            SpatialGesturePhase.POINTER_DOWN,
            SpatialGesturePhase.ARMING -> {
                if (guards.locked || guards.hasBlockingOverlay) {
                    return actions + onCancel(activePointerId, nowMs, showInterruptToast = false)
                }
                syncActiveConfig(config)
                val liveCaps = resolveSpatialGestureCapabilities(config, guards)
                if (!activeCaps.canLongPressSpeed || !liveCaps.canLongPressSpeed) {
                    if (phase == SpatialGesturePhase.ARMING) {
                        phase = SpatialGesturePhase.POINTER_DOWN
                        if (hudState is SpatialGestureHudState.Arming) {
                            hudState = SpatialGestureHudState.Hidden
                        }
                    }
                    return actions
                }
                val elapsed = (nowMs - downAtMs).coerceAtLeast(0L)
                if (elapsed >= activeLongPressLockMs) {
                    phase = SpatialGesturePhase.LONG_PRESS_SPEED
                    isSecondTapCandidate = false
                    speedLockAnchorDxDp = lastMoveDxDp
                    speedLockAnchorUpwardDp = lastMoveUpwardDp
                    clearTransient()
                    val spd = activeCaps.longPressTargetSpeed
                    hudState = SpatialGestureHudState.TempSpeed(spd)
                    actions += SpatialGestureAction.StartTempSpeed(spd)
                    actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_START)
                } else if (elapsed >= activeArmingStartMs) {
                    phase = SpatialGesturePhase.ARMING
                    clearTransient()
                    val span = (activeLongPressLockMs - activeArmingStartMs).coerceAtLeast(1L).toFloat()
                    val progress = ((elapsed - activeArmingStartMs).toFloat() / span).coerceIn(0f, 1f)
                    hudState =
                        SpatialGestureHudState.Arming(
                            targetSpeed = activeCaps.longPressTargetSpeed,
                            progress = progress,
                        )
                }
            }

            SpatialGesturePhase.LONG_PRESS_SPEED -> {
                // Hard safety check: if guards flipped (e.g. locked / live / overlay opened), restore speed immediately!
                val liveCaps = resolveSpatialGestureCapabilities(config, guards)
                if (!liveCaps.canLongPressSpeed) {
                    return actions + onCancel(activePointerId, nowMs, showInterruptToast = false)
                }
            }

            else -> Unit
        }
        return actions
    }

    fun onUp(
        pointerId: Long,
        nowMs: Long,
    ): List<SpatialGestureAction> {
        if (activePointerId != pointerId) return emptyList()
        val channel = activeChannel
        val elapsed = (nowMs - downAtMs).coerceAtLeast(0L)
        val actions = ArrayList<SpatialGestureAction>(3)

        when (phase) {
            SpatialGesturePhase.LONG_PRESS_SPEED -> {
                finishPointer(channel, nowMs, applyCooldown = true)
                phase = SpatialGesturePhase.IDLE
                hudState = SpatialGestureHudState.Hidden
                actions += SpatialGestureAction.StopTempSpeed
                actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_END)
            }

            SpatialGesturePhase.HORIZONTAL_SCRUB -> {
                val shouldSeek = !scrubCancelZone && scrubDeltaMs != 0L
                val target = scrubTargetMs
                val delta = scrubDeltaMs
                finishPointer(channel, nowMs, applyCooldown = true)
                phase = SpatialGesturePhase.IDLE
                hudState = SpatialGestureHudState.Hidden
                if (shouldSeek) {
                    actions += SpatialGestureAction.CommitSeek(targetMs = target, deltaMs = delta)
                }
            }

            SpatialGesturePhase.SUPPRESSED_VERTICAL -> {
                finishPointer(channel, nowMs, applyCooldown = false)
                phase = SpatialGesturePhase.IDLE
                if (hudState is SpatialGestureHudState.Arming) {
                    hudState = SpatialGestureHudState.Hidden
                }
            }

            SpatialGesturePhase.POINTER_DOWN,
            SpatialGesturePhase.ARMING -> {
                val wasArming = phase == SpatialGesturePhase.ARMING
                val wasSecondTap = isSecondTapCandidate
                val canDouble = activeCaps.canDoubleTap
                val validTap = !tapExceededSlop && elapsed < activeMaxTapHoldMs
                finishPointer(channel, nowMs, applyCooldown = false)
                if (wasArming) {
                    hudState = SpatialGestureHudState.Hidden
                }
                if (!validTap) {
                    phase = SpatialGesturePhase.IDLE
                } else if (wasSecondTap && canDouble) {
                    phase = SpatialGesturePhase.IDLE
                    pendingSingleTapDeadlineMs = 0L
                    actions += SpatialGestureAction.DoubleTapTogglePlayPause
                } else if (canDouble) {
                    phase = SpatialGesturePhase.PENDING_SINGLE_TAP
                    pendingSingleTapDeadlineMs = nowMs + activeDoubleTapWindowMs
                } else {
                    // Double-tap disabled (or locked/blocking overlay): 0ms instantaneous SingleTap!
                    phase = SpatialGesturePhase.IDLE
                    actions += SpatialGestureAction.SingleTap
                }
            }

            else -> {
                finishPointer(channel, nowMs, applyCooldown = false)
                phase = SpatialGesturePhase.IDLE
            }
        }
        return actions
    }

    /**
     * Unconditional safe abort on Android `ACTION_CANCEL`, pointer tracking loss, window focus
     * loss, or Activity pause:
     * - If in `LONG_PRESS_SPEED`: immediately restores original speed (never gets stuck).
     * - If in `HORIZONTAL_SCRUB`: NEVER seeks; shows `手势中断 · 未跳转` when [showInterruptToast].
     */
    fun onCancel(
        pointerId: Long? = null,
        nowMs: Long,
        showInterruptToast: Boolean = true,
    ): List<SpatialGestureAction> {
        if (pointerId != null && activePointerId != Long.MIN_VALUE && activePointerId != pointerId) {
            return emptyList()
        }
        val channel = activeChannel
        val prevPhase = phase
        val actions = ArrayList<SpatialGestureAction>(3)

        when (prevPhase) {
            SpatialGesturePhase.LONG_PRESS_SPEED -> {
                finishPointer(channel, nowMs, applyCooldown = true)
                phase = SpatialGesturePhase.IDLE
                hudState = SpatialGestureHudState.Hidden
                actions += SpatialGestureAction.StopTempSpeed
                actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.SPEED_END)
            }

            SpatialGesturePhase.HORIZONTAL_SCRUB -> {
                finishPointer(channel, nowMs, applyCooldown = true)
                phase = SpatialGesturePhase.IDLE
                if (showInterruptToast) {
                    transientSeq++
                    transientExpireAtMs = nowMs + GESTURE_HUD_INTERRUPTED_AUTO_HIDE_MS
                    hudState = SpatialGestureHudState.Interrupted(seq = transientSeq)
                    actions += SpatialGestureAction.ShowInterrupted
                    actions += SpatialGestureAction.PlayMicroSound(GestureMicroSound.CANCEL)
                } else {
                    hudState = SpatialGestureHudState.Hidden
                }
            }

            SpatialGesturePhase.ARMING -> {
                finishPointer(channel, nowMs, applyCooldown = false)
                phase = SpatialGesturePhase.IDLE
                hudState = SpatialGestureHudState.Hidden
            }

            SpatialGesturePhase.POINTER_DOWN,
            SpatialGesturePhase.SUPPRESSED_VERTICAL -> {
                finishPointer(channel, nowMs, applyCooldown = false)
                phase = SpatialGesturePhase.IDLE
            }

            SpatialGesturePhase.PENDING_SINGLE_TAP -> {
                phase = SpatialGesturePhase.IDLE
                pendingSingleTapDeadlineMs = 0L
            }

            SpatialGesturePhase.IDLE -> Unit
        }
        return actions
    }

    /** Records a confirmed double-tap play/pause toggle to render the morphing feedback pill for 850ms. */
    fun notifyPlayPauseToggled(nowPlaying: Boolean, nowMs: Long) {
        transientSeq++
        transientExpireAtMs = nowMs + GESTURE_HUD_PLAY_PAUSE_AUTO_HIDE_MS
        hudState = SpatialGestureHudState.PlayPauseToggle(playing = nowPlaying, seq = transientSeq)
    }

    /**
     * Returns the optimal millisecond delay until the next timer tick needed by the state machine,
     * or `null` when completely quiescent (allowing the UI ticker coroutine to sleep at 0% CPU).
     */
    fun nextScheduledTickDelayMs(nowMs: Long): Long? {
        var minDelay: Long? = null
        fun consider(delayMs: Long) {
            val d = delayMs.coerceAtLeast(1L)
            if (minDelay == null || d < minDelay!!) minDelay = d
        }

        if (
            transientExpireAtMs != Long.MIN_VALUE &&
                (hudState is SpatialGestureHudState.PlayPauseToggle || hudState is SpatialGestureHudState.Interrupted)
        ) {
            consider((transientExpireAtMs - nowMs).coerceAtLeast(1L))
        }

        when (phase) {
            SpatialGesturePhase.PENDING_SINGLE_TAP -> {
                consider((pendingSingleTapDeadlineMs - nowMs).coerceAtLeast(1L))
            }
            SpatialGesturePhase.POINTER_DOWN -> {
                if (activeCaps.canLongPressSpeed) {
                    val toArm = (downAtMs + activeArmingStartMs) - nowMs
                    consider(toArm.coerceAtLeast(1L))
                }
            }
            SpatialGesturePhase.ARMING -> {
                if (activeCaps.canLongPressSpeed) {
                    val toLock = (downAtMs + activeLongPressLockMs) - nowMs
                    consider(toLock.coerceIn(1L, 16L))
                }
            }
            else -> Unit
        }
        return minDelay
    }

    private fun finishPointer(
        channel: GestureInputChannel?,
        nowMs: Long,
        applyCooldown: Boolean,
    ) {
        if (channel == GestureInputChannel.SPATIAL_ECS) {
            lastSpatialEndAtMs = nowMs
        }
        if (applyCooldown) {
            cooldownUntilMs = nowMs + postActionCooldownMs
        }
        activeChannel = null
        activePointerId = Long.MIN_VALUE
        isSecondTapCandidate = false
        tapExceededSlop = false
        pendingSingleTapDeadlineMs = 0L
        lastMoveDxDp = 0f
        lastMoveUpwardDp = 0f
        speedLockAnchorDxDp = 0f
        speedLockAnchorUpwardDp = 0f
        scrubOriginDxDp = 0f
        scrubOriginUpwardDp = 0f
        scrubActiveDeadzoneDp = dragDeadzoneDp
        scrubAtBoundaryEdge = 0
    }

    private fun clearTransient() {
        transientExpireAtMs = Long.MIN_VALUE
    }
}
