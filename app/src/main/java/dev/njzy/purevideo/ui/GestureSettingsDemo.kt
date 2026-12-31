package dev.njzy.purevideo.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_LONG_PRESS_SPEED
import dev.njzy.purevideo.core.model.DEFAULT_GESTURE_SCRUB_SENSITIVITY
import dev.njzy.purevideo.core.model.GestureHudPosition
import dev.njzy.purevideo.core.model.GestureScrubMode
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressDelayMs
import dev.njzy.purevideo.core.model.sanitizeGestureLongPressSpeed
import dev.njzy.purevideo.core.model.sanitizeGestureScrubSensitivity
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

// ---------------------------------------------------------------------------
// Pure JVM Mini Cinema Gesture Demo State Evaluator (100% unit-testable)
// ---------------------------------------------------------------------------

const val GESTURE_DEMO_STAGE_HEIGHT_DP = 158f
const val GESTURE_DEMO_SCREEN_WIDTH_DP = 140f
const val GESTURE_DEMO_SCREEN_HEIGHT_DP = 78.75f // exact 16:9
const val GESTURE_DEMO_CAPSULE_OUTSIDE_OFFSET_DP = 59f

private const val DEMO_SCRUB_ORIGIN_MS = 480_000L // 08:00
private const val DEMO_SCRUB_DURATION_MS = 3_600_000L // 60:00 representative movie
private const val DEMO_SCRUB_SWEEP_DP = 56.5f // produces exact +00:25 under ADAPTIVE 1.0x
private const val DEMO_SCRUB_ORIGIN_FRAC = 0.36f
private const val DEMO_SCRUB_DEFAULT_SPAN = 0.32f // 0.36 -> 0.68 at default +00:25

enum class GestureDemoMode(val label: String) {
    DOUBLE_TAP("双击暂停"),
    LONG_PRESS("长按倍速"),
    HORIZONTAL_SCRUB("滑动进度"),
}

enum class GestureDemoCapsuleKind {
    NONE,
    PAUSED,
    PLAYING,
    SPEED_ARMING,
    SPEED_ACTIVE,
    SCRUB_PREVIEW,
    DISABLED,
}

data class GestureDemoFrame(
    val mode: GestureDemoMode,
    val progress: Float,
    val enabled: Boolean,
    val cursorVisible: Boolean,
    val cursorXNorm: Float,
    val cursorYNorm: Float,
    val cursorAlpha: Float,
    /** 0f = relaxed open pinch halo, 1f = pinched tight ring */
    val pinchAmount: Float,
    /** 0f..1f expanding concentric tap/confirm ripple progress */
    val rippleProgress: Float,
    val rippleAlpha: Float,
    /** 0f..1f clockwise arming charge arc around pinch halo (long-press 0.15..0.35 phase) */
    val chargeArcProgress: Float,
    /** 0f..1f breathing luminous glow while boost speed is locked */
    val activeGlow: Float,
    /** 0f..1f luminous motion trail during horizontal scrub */
    val dragTrailAlpha: Float,
    val dragTrailStartXNorm: Float,
    /** Mini cinema screen motion & atmosphere */
    val screenPlaying: Boolean,
    val screenMotionSpeed: Float,
    /** Seamless loop-wrapping flow phase [0f, N] driving mini-screen streaks/parallax */
    val screenFlowPhase: Float,
    /** 0f = bright normal cinema, higher = softly dimmed (paused or disabled) */
    val screenDimFactor: Float,
    /** Mini feedback capsule payload */
    val capsuleKind: GestureDemoCapsuleKind,
    val capsuleAlpha: Float,
    val capsuleText: String,
    val capsuleSpeedLabel: String,
    val capsuleArmingProgress: Float,
    /** Mini scrub progress bar payload */
    val scrubOriginFraction: Float,
    val scrubTargetFraction: Float,
    val scrubOriginMs: Long,
    val scrubTargetMs: Long,
    val scrubDeltaMs: Long,
    val scrubDeltaText: String,
)

fun resolveGestureDemoCycleDurationMs(mode: GestureDemoMode): Int =
    when (mode) {
        GestureDemoMode.DOUBLE_TAP -> 3600
        GestureDemoMode.LONG_PRESS -> 3600
        GestureDemoMode.HORIZONTAL_SCRUB -> 4000
    }

fun resolveGestureDemoDisabledLabel(mode: GestureDemoMode): String =
    when (mode) {
        GestureDemoMode.DOUBLE_TAP -> "双击已关闭"
        GestureDemoMode.LONG_PRESS -> "长按已关闭"
        GestureDemoMode.HORIZONTAL_SCRUB -> "滑动已关闭"
    }

fun formatGestureDemoSpeedStatus(speed: Float): String {
    val sanitized = sanitizeGestureLongPressSpeed(speed)
    if (sanitized <= 0.1f) return resolveGestureDemoDisabledLabel(GestureDemoMode.LONG_PRESS)
    return "${formatGestureSpeedLabel(sanitized)} 倍速中"
}

/**
 * Resolves the mini feedback capsule's vertical offset (dp from stage center) so switching
 * [GestureHudPosition] glides the capsule cleanly outside-above, center-on, or outside-below
 * the 16:9 mini cinema screen. Disabled notices always stay centered on the dimmed screen.
 */
fun resolveGestureDemoCapsuleOffsetYDp(
    position: GestureHudPosition,
    capsuleKind: GestureDemoCapsuleKind,
): Float {
    if (capsuleKind == GestureDemoCapsuleKind.DISABLED) return 0f
    return when (position) {
        GestureHudPosition.ABOVE_SCREEN -> -GESTURE_DEMO_CAPSULE_OUTSIDE_OFFSET_DP
        GestureHudPosition.CENTER_SCREEN -> 0f
        GestureHudPosition.BELOW_SCREEN -> GESTURE_DEMO_CAPSULE_OUTSIDE_OFFSET_DP
    }
}

private fun demoClamp01(v: Float): Float =
    if (!v.isFinite()) 0f else v.coerceIn(0f, 1f)

private fun demoSmoothStep(v: Float): Float {
    val t = demoClamp01(v)
    return t * t * (3f - 2f * t)
}

private fun demoLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * demoClamp01(t)

private fun demoWindowAlpha(p: Float, start: Float, fadeInEnd: Float, fadeOutStart: Float, end: Float): Float =
    when {
        p <= start || p >= end -> 0f
        p < fadeInEnd -> demoSmoothStep((p - start) / (fadeInEnd - start))
        p > fadeOutStart -> 1f - demoSmoothStep((p - fadeOutStart) / (end - fadeOutStart))
        else -> 1f
    }

private fun disabledDemoFrame(mode: GestureDemoMode, progress: Float): GestureDemoFrame =
    GestureDemoFrame(
        mode = mode,
        progress = progress,
        enabled = false,
        cursorVisible = false,
        cursorXNorm = 0f,
        cursorYNorm = 0f,
        cursorAlpha = 0f,
        pinchAmount = 0f,
        rippleProgress = 0f,
        rippleAlpha = 0f,
        chargeArcProgress = 0f,
        activeGlow = 0f,
        dragTrailAlpha = 0f,
        dragTrailStartXNorm = 0f,
        screenPlaying = false,
        screenMotionSpeed = 0f,
        screenFlowPhase = 0.25f,
        screenDimFactor = 0.56f,
        capsuleKind = GestureDemoCapsuleKind.DISABLED,
        capsuleAlpha = 1f,
        capsuleText = resolveGestureDemoDisabledLabel(mode),
        capsuleSpeedLabel = "",
        capsuleArmingProgress = 0f,
        scrubOriginFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubTargetFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubOriginMs = DEMO_SCRUB_ORIGIN_MS,
        scrubTargetMs = DEMO_SCRUB_ORIGIN_MS,
        scrubDeltaMs = 0L,
        scrubDeltaText = "00:00",
    )

/**
 * Pure deterministic frame evaluator for the three Mini Cinema vector gesture loops.
 * Driven by a single normalized cycle [progress] in `[0f, 1f]` with seamless wrap-around.
 */
fun evaluateGestureDemoFrame(
    mode: GestureDemoMode,
    progress: Float,
    doubleTapEnabled: Boolean = true,
    longPressSpeed: Float = DEFAULT_GESTURE_LONG_PRESS_SPEED,
    horizontalScrubEnabled: Boolean = true,
    longPressDelayMs: Int = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
    scrubMode: GestureScrubMode = GestureScrubMode.ADAPTIVE,
    scrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
    persistentPauseHud: Boolean = true,
): GestureDemoFrame {
    val p = demoClamp01(progress)
    return when (mode) {
        GestureDemoMode.DOUBLE_TAP -> evaluateDoubleTapDemoFrame(p, doubleTapEnabled, persistentPauseHud)
        GestureDemoMode.LONG_PRESS ->
            evaluateLongPressDemoFrame(p, longPressSpeed, longPressDelayMs)
        GestureDemoMode.HORIZONTAL_SCRUB ->
            evaluateHorizontalScrubDemoFrame(p, horizontalScrubEnabled, scrubMode, scrubSensitivity)
    }
}

private fun evaluateDoubleTapDemoFrame(
    p: Float,
    enabled: Boolean,
    persistentPauseHud: Boolean = true,
): GestureDemoFrame {
    if (!enabled) return disabledDemoFrame(GestureDemoMode.DOUBLE_TAP, p)

    // Sequence:
    // 0.00..0.08: Playing, pinch halo fades in cleanly
    // 0.08..0.16: Tap 1 (pinch contract + concentric ripple #1)
    // 0.16..0.24: Tap 2 (pinch contract + concentric ripple #2)
    // 0.24..0.54: Paused (screen frozen, "已暂停" capsule visible)
    // 0.54..0.62: Tap 1 to resume (pinch contract + ripple #1)
    // 0.62..0.70: Tap 2 to resume (pinch contract + ripple #2)
    // 0.70..0.96: Resumed playing ("继续播放" capsule visible)
    // 0.96..1.00: Brief calm wrap beat
    val isPaused = p >= 0.24f && p < 0.70f
    val playing = !isPaused

    // Exact integral normalized so flowPhase(0f) == 0f and flowPhase(1f) == 1f
    val totalPlaySpan = 0.24f + (1f - 0.70f) // 0.54f
    val flowPhase =
        when {
            p < 0.24f -> p / totalPlaySpan
            p < 0.70f -> 0.24f / totalPlaySpan
            else -> (0.24f + (p - 0.70f)) / totalPlaySpan
        }

    fun tapPulse(start: Float, end: Float): Pair<Float, Float> {
        if (p < start || p >= end) return 0f to 0f
        val u = (p - start) / (end - start)
        val pinch =
            if (u < 0.42f) demoSmoothStep(u / 0.42f)
            else 1f - demoSmoothStep((u - 0.42f) / 0.58f)
        val ripple = demoClamp01((u - 0.12f) / 0.88f)
        return pinch to ripple
    }

    val (pinch1, ripple1) = tapPulse(0.08f, 0.16f)
    val (pinch2, ripple2) = tapPulse(0.16f, 0.24f)
    val (pinch3, ripple3) = tapPulse(0.54f, 0.62f)
    val (pinch4, ripple4) = tapPulse(0.62f, 0.70f)

    val pinchAmount = maxOf(pinch1, pinch2, pinch3, pinch4)
    val rippleProgress =
        when {
            ripple1 > 0f -> ripple1
            ripple2 > 0f -> ripple2
            ripple3 > 0f -> ripple3
            ripple4 > 0f -> ripple4
            else -> 0f
        }
    val rippleAlpha =
        if (rippleProgress > 0.001f) (1f - rippleProgress) * 0.88f else 0f

    val cursorAlpha =
        when {
            p < 0.06f -> demoLerp(0.45f, 0.96f, p / 0.06f)
            p < 0.27f -> 0.96f
            p < 0.48f -> demoLerp(0.96f, 0.42f, (p - 0.27f) / 0.09f)
            p < 0.54f -> demoLerp(0.42f, 0.96f, (p - 0.48f) / 0.06f)
            p < 0.73f -> 0.96f
            p < 0.94f -> demoLerp(0.96f, 0.45f, (p - 0.73f) / 0.10f)
            else -> 0.45f
        }

    val pauseCapsuleAlpha =
        if (persistentPauseHud) {
            demoWindowAlpha(p, start = 0.23f, fadeInEnd = 0.27f, fadeOutStart = 0.66f, end = 0.70f)
        } else {
            demoWindowAlpha(p, start = 0.23f, fadeInEnd = 0.27f, fadeOutStart = 0.46f, end = 0.51f)
        }
    val playCapsuleAlpha = demoWindowAlpha(p, start = 0.69f, fadeInEnd = 0.73f, fadeOutStart = 0.90f, end = 0.96f)

    val capsuleKind: GestureDemoCapsuleKind
    val capsuleAlpha: Float
    val capsuleText: String
    when {
        pauseCapsuleAlpha > 0.001f -> {
            capsuleKind = GestureDemoCapsuleKind.PAUSED
            capsuleAlpha = pauseCapsuleAlpha
            capsuleText = "已暂停"
        }
        playCapsuleAlpha > 0.001f -> {
            capsuleKind = GestureDemoCapsuleKind.PLAYING
            capsuleAlpha = playCapsuleAlpha
            capsuleText = "继续播放"
        }
        else -> {
            capsuleKind = GestureDemoCapsuleKind.NONE
            capsuleAlpha = 0f
            capsuleText = ""
        }
    }

    val dimFactor =
        when {
            p < 0.24f -> 0f
            p < 0.28f -> demoLerp(0f, 0.22f, (p - 0.24f) / 0.04f)
            p < 0.70f -> 0.22f
            p < 0.74f -> demoLerp(0.22f, 0f, (p - 0.70f) / 0.04f)
            else -> 0f
        }

    return GestureDemoFrame(
        mode = GestureDemoMode.DOUBLE_TAP,
        progress = p,
        enabled = true,
        cursorVisible = true,
        cursorXNorm = 0f,
        cursorYNorm = 0.04f,
        cursorAlpha = cursorAlpha,
        pinchAmount = pinchAmount,
        rippleProgress = rippleProgress,
        rippleAlpha = rippleAlpha,
        chargeArcProgress = 0f,
        activeGlow = 0f,
        dragTrailAlpha = 0f,
        dragTrailStartXNorm = 0f,
        screenPlaying = playing,
        screenMotionSpeed = if (playing) 1f else 0f,
        screenFlowPhase = flowPhase,
        screenDimFactor = dimFactor,
        capsuleKind = capsuleKind,
        capsuleAlpha = capsuleAlpha,
        capsuleText = capsuleText,
        capsuleSpeedLabel = "",
        capsuleArmingProgress = 0f,
        scrubOriginFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubTargetFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubOriginMs = DEMO_SCRUB_ORIGIN_MS,
        scrubTargetMs = DEMO_SCRUB_ORIGIN_MS,
        scrubDeltaMs = 0L,
        scrubDeltaText = "00:00",
    )
}

private fun evaluateLongPressDemoFrame(
    p: Float,
    rawSpeed: Float,
    longPressDelayMs: Int = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
): GestureDemoFrame {
    val speed = sanitizeGestureLongPressSpeed(rawSpeed)
    if (speed <= 0.1f) return disabledDemoFrame(GestureDemoMode.LONG_PRESS, p)

    val sanitizedDelayMs = sanitizeGestureLongPressDelayMs(longPressDelayMs)
    val speedLabel = formatGestureSpeedLabel(speed)
    val speedStatus = formatGestureDemoSpeedStatus(speed)

    // Sequence (arming duration scales live with `longPressDelayMs`, exact 0.15..0.35 at 350ms):
    // 0.00..0.08: Playing 1x, open pinch halo arrives cleanly at center
    // 0.08..0.15: Pinch tightens & locks steady
    // 0.15..lockAt: Clockwise arming charge arc fills 0 -> 1, arming capsule builds glow
    // lockAt..0.80: Boost locked! Breathing halo, accelerated streaks, "▸▸ {speed} 倍速中"
    // 0.80..0.90: Smooth release & rebound to 1x
    // 0.90..1.00: Calm 1x beat
    val armStart = 0.15f
    val armSpan = (0.20f * (sanitizedDelayMs / 350f)).coerceIn(0.11f, 0.40f)
    val lockAt = armStart + armSpan

    val pinchAmount =
        when {
            p < 0.08f -> 0f
            p < armStart -> demoSmoothStep((p - 0.08f) / (armStart - 0.08f))
            p < 0.80f -> 1f
            p < 0.88f -> 1f - demoSmoothStep((p - 0.80f) / 0.08f)
            else -> 0f
        }

    val chargeArcProgress =
        when {
            p < armStart -> 0f
            p < lockAt -> demoSmoothStep((p - armStart) / armSpan)
            p < 0.80f -> 1f
            p < 0.86f -> 1f - demoSmoothStep((p - 0.80f) / 0.06f)
            else -> 0f
        }

    val boostSpan = (0.80f - lockAt).coerceAtLeast(0.05f)
    val activeGlow =
        when {
            p < lockAt -> 0f
            p < 0.80f -> {
                val u = (p - lockAt) / boostSpan
                val breath = 0.5f + 0.5f * sin(u * PI * 3.0).toFloat()
                0.55f + 0.45f * breath
            }
            p < 0.88f -> (1f - demoSmoothStep((p - 0.80f) / 0.08f)) * 0.55f
            else -> 0f
        }

    val motionSpeed =
        when {
            p < lockAt -> 1f
            p < lockAt + 0.05f -> demoLerp(1f, speed, (p - lockAt) / 0.05f)
            p < 0.80f -> speed
            p < 0.87f -> demoLerp(speed, 1f, (p - 0.80f) / 0.07f)
            else -> 1f
        }

    // Piecewise exact integral of playback speed so wrap-around at p=1 is smooth & proportional to speed
    val rawIntegralAtP =
        when {
            p <= lockAt -> p
            p <= 0.80f -> lockAt + (p - lockAt) * speed
            else -> lockAt + boostSpan * speed + (p - 0.80f)
        }
    val totalRawIntegral = lockAt + boostSpan * speed + 0.20f
    // Scale to exact integer cycles (2 cycles for 1.5x/2.0x, 3 cycles for 2.5x/3.0x) so screen speed visibly scales
    val targetCycles = if (speed >= 2.5f) 3f else 2f
    val flowPhase = (rawIntegralAtP / totalRawIntegral) * targetCycles

    val cursorAlpha =
        when {
            p < 0.07f -> demoLerp(0.42f, 0.96f, p / 0.07f)
            p < 0.86f -> 0.96f
            p < 0.94f -> demoLerp(0.96f, 0.42f, (p - 0.86f) / 0.08f)
            else -> 0.42f
        }

    val capsuleKind: GestureDemoCapsuleKind
    val capsuleAlpha: Float
    val capsuleText: String
    val capsuleArmingProgress: Float
    when {
        p >= armStart && p < lockAt -> {
            capsuleKind = GestureDemoCapsuleKind.SPEED_ARMING
            capsuleArmingProgress = demoSmoothStep((p - armStart) / armSpan)
            capsuleAlpha = demoClamp01((p - armStart) / 0.05f) * (0.72f + 0.28f * capsuleArmingProgress)
            capsuleText = speedLabel
        }
        p >= lockAt && p < 0.89f -> {
            capsuleKind = GestureDemoCapsuleKind.SPEED_ACTIVE
            capsuleArmingProgress = 1f
            capsuleAlpha =
                if (p < 0.80f) 1f
                else 1f - demoSmoothStep((p - 0.80f) / 0.09f)
            capsuleText = speedStatus
        }
        else -> {
            capsuleKind = GestureDemoCapsuleKind.NONE
            capsuleArmingProgress = 0f
            capsuleAlpha = 0f
            capsuleText = ""
        }
    }

    return GestureDemoFrame(
        mode = GestureDemoMode.LONG_PRESS,
        progress = p,
        enabled = true,
        cursorVisible = true,
        cursorXNorm = 0f,
        cursorYNorm = 0.04f,
        cursorAlpha = cursorAlpha,
        pinchAmount = pinchAmount,
        rippleProgress = 0f,
        rippleAlpha = 0f,
        chargeArcProgress = chargeArcProgress,
        activeGlow = activeGlow,
        dragTrailAlpha = 0f,
        dragTrailStartXNorm = 0f,
        screenPlaying = true,
        screenMotionSpeed = motionSpeed,
        screenFlowPhase = flowPhase,
        screenDimFactor = 0f,
        capsuleKind = capsuleKind,
        capsuleAlpha = capsuleAlpha,
        capsuleText = capsuleText,
        capsuleSpeedLabel = speedLabel,
        capsuleArmingProgress = capsuleArmingProgress,
        scrubOriginFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubTargetFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubOriginMs = DEMO_SCRUB_ORIGIN_MS,
        scrubTargetMs = DEMO_SCRUB_ORIGIN_MS,
        scrubDeltaMs = 0L,
        scrubDeltaText = "00:00",
    )
}

private fun evaluateHorizontalScrubDemoFrame(
    p: Float,
    enabled: Boolean,
    scrubMode: GestureScrubMode = GestureScrubMode.ADAPTIVE,
    scrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
): GestureDemoFrame {
    if (!enabled) return disabledDemoFrame(GestureDemoMode.HORIZONTAL_SCRUB, p)

    val safeSens = sanitizeGestureScrubSensitivity(scrubSensitivity)

    // Sequence:
    // 0.00..0.07: Pinch halo fades in at left-of-center (-0.34f)
    // 0.07..0.14: Pinch tightens (0 -> 1)
    // 0.14..0.62: Smooth rightward glide (-0.34f -> +0.34f) driven by real `mapSpatialScrubDeltaMs`
    // 0.62..0.72: Clean hold at target so user reads live delta & anchor tick clearly
    // 0.72..0.82: Pinch releases smoothly with subtle seek-confirm ripple
    // 0.82..0.92: Capsule & cursor softly fade out
    // 0.92..1.00: Brief calm wrap beat
    val startX = -0.34f
    val endX = 0.34f

    val dragU =
        when {
            p < 0.14f -> 0f
            p < 0.62f -> demoSmoothStep((p - 0.14f) / 0.48f)
            else -> 1f
        }

    val cursorX = demoLerp(startX, endX, dragU)

    val pinchAmount =
        when {
            p < 0.07f -> 0f
            p < 0.14f -> demoSmoothStep((p - 0.07f) / 0.07f)
            p < 0.72f -> 1f
            p < 0.80f -> 1f - demoSmoothStep((p - 0.72f) / 0.08f)
            else -> 0f
        }

    val dragTrailAlpha =
        when {
            p < 0.14f -> 0f
            p < 0.22f -> demoSmoothStep((p - 0.14f) / 0.08f) * 0.88f
            p < 0.72f -> 0.88f
            p < 0.82f -> (1f - demoSmoothStep((p - 0.72f) / 0.10f)) * 0.88f
            else -> 0f
        }

    val confirmRippleProgress =
        if (p in 0.72f..0.84f) demoClamp01((p - 0.72f) / 0.12f) else 0f
    val confirmRippleAlpha =
        if (confirmRippleProgress > 0.001f) (1f - confirmRippleProgress) * 0.78f else 0f

    val cursorAlpha =
        when {
            p < 0.07f -> demoSmoothStep(p / 0.07f) * 0.96f
            p < 0.82f -> 0.96f
            p < 0.92f -> (1f - demoSmoothStep((p - 0.82f) / 0.10f)) * 0.96f
            else -> 0f
        }

    val capsuleAlpha = demoWindowAlpha(p, start = 0.14f, fadeInEnd = 0.20f, fadeOutStart = 0.81f, end = 0.91f)
    val capsuleKind =
        if (capsuleAlpha > 0.001f) GestureDemoCapsuleKind.SCRUB_PREVIEW
        else GestureDemoCapsuleKind.NONE

    val maxMapped =
        mapSpatialScrubDeltaMs(
            dxDp = DEMO_SCRUB_SWEEP_DP,
            originMs = DEMO_SCRUB_ORIGIN_MS,
            durationMs = DEMO_SCRUB_DURATION_MS,
            deadzoneDp = 0f,
            mode = scrubMode,
            sensitivity = safeSens,
        )
    val curMapped =
        mapSpatialScrubDeltaMs(
            dxDp = DEMO_SCRUB_SWEEP_DP * dragU,
            originMs = DEMO_SCRUB_ORIGIN_MS,
            durationMs = DEMO_SCRUB_DURATION_MS,
            deadzoneDp = 0f,
            mode = scrubMode,
            sensitivity = safeSens,
        )
    val deltaMs = curMapped.deltaMs
    val targetMs = curMapped.targetMs
    val ratioToDefault = (maxMapped.deltaMs / 25_000.0).coerceAtLeast(0.0)
    val visualSpan =
        if (ratioToDefault <= 1.0) {
            (DEMO_SCRUB_DEFAULT_SPAN * ratioToDefault.pow(0.75)).toFloat().coerceAtLeast(0.14f)
        } else {
            (DEMO_SCRUB_DEFAULT_SPAN + 0.28 * (1.0 - exp(-(ratioToDefault - 1.0) * 0.45)))
                .toFloat()
                .coerceAtMost(0.60f)
        }
    val targetMaxFrac =
        (DEMO_SCRUB_ORIGIN_FRAC + visualSpan).coerceIn(DEMO_SCRUB_ORIGIN_FRAC + 0.14f, 0.96f)
    val progressFrac =
        if (maxMapped.deltaMs > 0L) (deltaMs.toFloat() / maxMapped.deltaMs.toFloat()).coerceIn(0f, 1f)
        else 0f
    val targetFrac = demoLerp(DEMO_SCRUB_ORIGIN_FRAC, targetMaxFrac, progressFrac)
    val deltaText = formatSpatialScrubDelta(deltaMs)

    // Mini cinema screen glides smoothly in lockstep with scrub drag, then drifts gently after release
    val flowPhase =
        when {
            p < 0.14f -> (p / 0.14f) * 0.10f
            p < 0.62f -> 0.10f + dragU * 0.72f
            p < 0.72f -> 0.82f
            else -> 0.82f + ((p - 0.72f) / 0.28f) * 0.18f
        }

    return GestureDemoFrame(
        mode = GestureDemoMode.HORIZONTAL_SCRUB,
        progress = p,
        enabled = true,
        cursorVisible = cursorAlpha > 0.01f,
        cursorXNorm = cursorX,
        cursorYNorm = 0.05f,
        cursorAlpha = cursorAlpha,
        pinchAmount = pinchAmount,
        rippleProgress = confirmRippleProgress,
        rippleAlpha = confirmRippleAlpha,
        chargeArcProgress = 0f,
        activeGlow = 0f,
        dragTrailAlpha = dragTrailAlpha,
        dragTrailStartXNorm = startX,
        screenPlaying = p < 0.14f || p >= 0.72f,
        screenMotionSpeed = if (p in 0.14f..0.72f) 0.5f else 1f,
        screenFlowPhase = flowPhase,
        screenDimFactor = 0f,
        capsuleKind = capsuleKind,
        capsuleAlpha = capsuleAlpha,
        capsuleText = deltaText,
        capsuleSpeedLabel = "",
        capsuleArmingProgress = 0f,
        scrubOriginFraction = DEMO_SCRUB_ORIGIN_FRAC,
        scrubTargetFraction = targetFrac,
        scrubOriginMs = DEMO_SCRUB_ORIGIN_MS,
        scrubTargetMs = targetMs,
        scrubDeltaMs = deltaMs,
        scrubDeltaText = deltaText,
    )
}

// ---------------------------------------------------------------------------
// Apple / visionOS-Style Pure Vector Mini Cinema Gesture Demo Composable
// ---------------------------------------------------------------------------

/**
 * Pure Jetpack Compose vector live demo stage for 「设置 → 播放体验 → 银幕快捷手势」:
 * - Zero raster assets, zero extra APK footprint, zero background CPU once the sheet closes.
 * - Live-syncs with [hudPosition] (smoothly glides feedback capsule above / center / below screen),
 *   [doubleTapEnabled], [longPressSpeed] (1.5× / 2.0× / 3.0× / off), and [horizontalScrubEnabled].
 * - Single-layer neutral smoked obsidian aesthetic (no nested `backgroundMaterial`).
 */
@Composable
fun SpatialGestureSettingsDemo(
    mode: GestureDemoMode,
    onSelectMode: (GestureDemoMode) -> Unit,
    hudPosition: GestureHudPosition,
    doubleTapEnabled: Boolean,
    longPressSpeed: Float,
    horizontalScrubEnabled: Boolean,
    longPressDelayMs: Int = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
    scrubMode: GestureScrubMode = GestureScrubMode.ADAPTIVE,
    scrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
    persistentPauseHud: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val sanitizedSpeed = sanitizeGestureLongPressSpeed(longPressSpeed)
    val sanitizedDelayMs = sanitizeGestureLongPressDelayMs(longPressDelayMs)
    val sanitizedSens = sanitizeGestureScrubSensitivity(scrubSensitivity)
    val cycleDurationMs = resolveGestureDemoCycleDurationMs(mode)

    // Keyed by `mode` so tapping a new gesture tab cleanly plays its intro from phase 0,
    // while tweaking `hudPosition`, `longPressSpeed`, `longPressDelayMs`, `scrubMode`, or
    // `scrubSensitivity` updates the live animation seamlessly.
    val cycleProgress =
        key(mode) {
            val infinite = rememberInfiniteTransition(label = "gestureSettingsDemoLoop")
            val progress by
                infinite.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec =
                        infiniteRepeatable(
                            animation = composeTween(durationMillis = cycleDurationMs, easing = LinearEasing),
                            repeatMode = RepeatMode.Restart,
                        ),
                    label = "gestureSettingsDemoProgress",
                )
            progress
        }

    val frame =
        evaluateGestureDemoFrame(
            mode = mode,
            progress = cycleProgress,
            doubleTapEnabled = doubleTapEnabled,
            longPressSpeed = sanitizedSpeed,
            horizontalScrubEnabled = horizontalScrubEnabled,
            longPressDelayMs = sanitizedDelayMs,
            scrubMode = scrubMode,
            scrubSensitivity = sanitizedSens,
            persistentPauseHud = persistentPauseHud,
        )

    val capsuleTargetOffsetY =
        resolveGestureDemoCapsuleOffsetYDp(hudPosition, frame.capsuleKind).dp
    val capsuleOffsetY by
        animateDpAsState(
            targetValue = capsuleTargetOffsetY,
            animationSpec = spring(dampingRatio = 0.84f, stiffness = 360f),
            label = "gestureDemoCapsuleOffsetY",
        )

    val stageShape = RoundedCornerShape(18.dp)
    val stageDescription =
        "银幕快捷手势实时预览 · ${mode.label} · 胶囊位置 ${hudPosition.label}"

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // 1. Mini Spatial Cinema Stage (158dp height, 18dp rounded smoked obsidian plate)
        Box(
            Modifier.fillMaxWidth()
                .height(GESTURE_DEMO_STAGE_HEIGHT_DP.dp)
                .semantics { contentDescription = stageDescription }
                .clip(stageShape)
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0xCC0A0D14),
                        0.5f to Color(0xD805060A),
                        1.0f to Color(0xE6030407),
                    )
                )
                .border(BorderStroke(0.75.dp, PVColors.specularRim), stageShape),
            contentAlignment = Alignment.Center,
        ) {
            // Layer A: Cinema Ambient PhotonGlow & Spatial Horizon Soft Falloff
            MiniCinemaAmbientBackdrop(
                frame = frame,
                modifier = Modifier.matchParentSize(),
            )

            // Subtle top-left instructional watermark ("手势示意") clarifying the pinch halo is demo-only
            val demoBadgeShape = RoundedCornerShape(999.dp)
            Box(
                Modifier.align(Alignment.TopStart)
                    .padding(start = 10.dp, top = 8.dp)
                    .clip(demoBadgeShape)
                    .background(Color.White.copy(alpha = 0.05f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.09f), demoBadgeShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                PVText(
                    text = "手势示意",
                    style =
                        PicoTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = Color.White.copy(alpha = 0.42f),
                )
            }

            // Live feel readout pill mirroring current trigger delay / scrub mode & sensitivity
            val feelBadgeText =
                when {
                    !frame.enabled -> null
                    mode == GestureDemoMode.DOUBLE_TAP ->
                        if (persistentPauseHud) "暂停常驻" else "暂停自动隐藏"
                    mode == GestureDemoMode.LONG_PRESS ->
                        "${formatGestureLongPressDelayLabel(sanitizedDelayMs)} · ${formatGestureSpeedLabel(sanitizedSpeed)}"
                    mode == GestureDemoMode.HORIZONTAL_SCRUB ->
                        "${scrubMode.label} · ${formatGestureSensitivityLabel(sanitizedSens)}"
                    else -> null
                }
            if (feelBadgeText != null) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(end = 10.dp, top = 8.dp)
                        .clip(demoBadgeShape)
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.11f), demoBadgeShape)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PVText(
                        text = feelBadgeText,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color = Color.White.copy(alpha = 0.56f),
                    )
                }
            }

            // Layer B: Central 16:9 Mini Cinema Screen (140dp × 78.75dp)
            MiniCinemaScreenCanvas(
                frame = frame,
                modifier =
                    Modifier.size(
                        width = GESTURE_DEMO_SCREEN_WIDTH_DP.dp,
                        height = GESTURE_DEMO_SCREEN_HEIGHT_DP.dp,
                    ),
            )

            // Layer C: Minimalist Spatial Pinch Halo / Ripples / Charge Arc / Drag Trail
            if (frame.cursorVisible && frame.cursorAlpha > 0.01f) {
                MiniSpatialPinchOverlay(
                    frame = frame,
                    modifier =
                        Modifier.size(
                            width = (GESTURE_DEMO_SCREEN_WIDTH_DP + 24f).dp,
                            height = (GESTURE_DEMO_SCREEN_HEIGHT_DP + 16f).dp,
                        ),
                )
            }

            // Layer D: Live-Gliding Mini Feedback Capsule (Above / Center / Below Screen)
            if (frame.capsuleKind != GestureDemoCapsuleKind.NONE && frame.capsuleAlpha > 0.01f) {
                Box(
                    Modifier.offset(y = capsuleOffsetY)
                        .graphicsLayer {
                            alpha = frame.capsuleAlpha
                            val popScale = 0.94f + 0.06f * frame.capsuleAlpha
                            scaleX = popScale
                            scaleY = popScale
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    MiniDemoFeedbackCapsule(frame = frame)
                }
            }
        }

        // 2. Refined 3-Tab Mode Selector (`双击暂停` · `长按倍速` · `滑动进度`)
        // Strictly honors B3110 OS 6.4 hover clip ordering:
        // `.spatialHoverEffectGroup` -> `.clip(tabShape)` -> `.silentClick`
        GestureDemoModeTabBar(
            selectedMode = mode,
            doubleTapEnabled = doubleTapEnabled,
            longPressEnabled = sanitizedSpeed > 0.1f,
            horizontalScrubEnabled = horizontalScrubEnabled,
            onSelectMode = onSelectMode,
        )
    }
}

@Composable
private fun MiniCinemaAmbientBackdrop(
    frame: GestureDemoFrame,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val glowStrength =
            when {
                !frame.enabled -> 0.035f
                frame.activeGlow > 0.01f -> 0.13f + 0.14f * frame.activeGlow
                !frame.screenPlaying -> 0.06f
                else -> 0.11f
            }

        // Soft PhotonGlow cinema halo radiating behind the 16:9 mini screen
        drawOval(
            brush =
                Brush.radialGradient(
                    0.0f to PVColors.accent.copy(alpha = glowStrength),
                    0.46f to Color(0xFF4A86B8).copy(alpha = glowStrength * 0.42f),
                    1.0f to Color.Transparent,
                    center = Offset(cx, cy),
                    radius = size.width * 0.36f,
                ),
            topLeft = Offset(cx - size.width * 0.38f, cy - size.height * 0.58f),
            size = Size(size.width * 0.76f, size.height * 1.16f),
        )

        // Subtle warm-neutral optical center sheen behind screen
        if (frame.enabled) {
            drawOval(
                brush =
                    Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = if (frame.screenPlaying) 0.055f else 0.025f),
                        1.0f to Color.Transparent,
                        center = Offset(cx, cy - size.height * 0.04f),
                        radius = size.height * 0.65f,
                    ),
                topLeft = Offset(cx - size.width * 0.24f, cy - size.height * 0.46f),
                size = Size(size.width * 0.48f, size.height * 0.92f),
            )
        }

        // Ultra-faint cinema floor reflection mist below the mini screen
        drawLine(
            brush =
                Brush.horizontalGradient(
                    0.0f to Color.Transparent,
                    0.30f to Color.White.copy(alpha = if (frame.enabled) 0.04f else 0.015f),
                    0.50f to Color.White.copy(alpha = if (frame.enabled) 0.075f else 0.025f),
                    0.70f to Color.White.copy(alpha = if (frame.enabled) 0.04f else 0.015f),
                    1.0f to Color.Transparent,
                ),
            start = Offset(size.width * 0.14f, size.height * 0.88f),
            end = Offset(size.width * 0.86f, size.height * 0.88f),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

@Composable
private fun MiniCinemaScreenCanvas(
    frame: GestureDemoFrame,
    modifier: Modifier = Modifier,
) {
    val screenShape = RoundedCornerShape(9.dp)
    val isBoosted = frame.activeGlow > 0.01f
    val borderBrush =
        when {
            !frame.enabled ->
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.05f))
                )
            isBoosted ->
                Brush.verticalGradient(
                    0.0f to PVColors.accent.copy(alpha = 0.42f + 0.30f * frame.activeGlow),
                    0.5f to Color.White.copy(alpha = 0.28f),
                    1.0f to PVColors.accent.copy(alpha = 0.24f + 0.18f * frame.activeGlow),
                )
            else ->
                Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = 0.36f),
                    0.45f to Color.White.copy(alpha = 0.14f),
                    1.0f to Color.White.copy(alpha = 0.08f),
                )
        }

    Box(
        modifier
            .clip(screenShape)
            .border(BorderStroke(0.85.dp, borderBrush), screenShape),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val phase = frame.screenFlowPhase % 1f
            val speedRatio = ((frame.screenMotionSpeed - 1f) / 2f).coerceIn(0f, 1f)

            // 1. Minimalist atmospheric film frame backdrop
            drawRect(
                brush =
                    Brush.linearGradient(
                        0.0f to Color(0xFF151E30),
                        0.48f to Color(0xFF0E1422),
                        1.0f to Color(0xFF090C15),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    )
            )

            // 2. Soft drifting cinematic nebula / bokeh key-light orb
            val orbX = w * (0.20f + 0.60f * phase)
            val orbY = h * (0.34f + 0.06f * sin(phase * PI * 2.0).toFloat())
            drawCircle(
                brush =
                    Brush.radialGradient(
                        0.0f to Color(0xFF8CD6FF).copy(alpha = 0.28f + 0.14f * speedRatio),
                        0.45f to Color(0xFF4772A8).copy(alpha = 0.16f),
                        1.0f to Color.Transparent,
                        center = Offset(orbX, orbY),
                        radius = w * 0.46f,
                    ),
                radius = w * 0.46f,
                center = Offset(orbX, orbY),
            )

            // Secondary warm cinema counter-light for subtle filmic depth
            val warmX = w * (0.82f - 0.50f * phase)
            val warmY = h * 0.66f
            drawCircle(
                brush =
                    Brush.radialGradient(
                        0.0f to Color(0xFFF2C977).copy(alpha = 0.15f),
                        0.55f to Color(0xFFB57F47).copy(alpha = 0.06f),
                        1.0f to Color.Transparent,
                        center = Offset(warmX, warmY),
                        radius = w * 0.38f,
                    ),
                radius = w * 0.38f,
                center = Offset(warmX, warmY),
            )

            // 3. Minimalist cinema horizon silhouette (gently glides with playback / scrub)
            val horizonShift = phase * w * 0.38f
            val hillPath =
                Path().apply {
                    moveTo(0f, h)
                    lineTo(0f, h * 0.76f)
                    cubicTo(
                        w * 0.24f - horizonShift * 0.25f,
                        h * 0.60f,
                        w * 0.54f - horizonShift * 0.25f,
                        h * 0.80f,
                        w,
                        h * 0.66f,
                    )
                    lineTo(w, h)
                    close()
                }
            drawPath(
                path = hillPath,
                brush =
                    Brush.verticalGradient(
                        0.0f to Color(0xFF0A0F1A).copy(alpha = 0.72f),
                        1.0f to Color(0xFF05070C).copy(alpha = 0.94f),
                        startY = h * 0.58f,
                        endY = h,
                    ),
            )

            // 4. Restraint optical cinema flow / motion speedlines
            // Freeze cleanly on pause, glide gently at 1x, elongate & brighten on 1.5x/2.0x/3.0x boost
            val streakYs = floatArrayOf(0.24f, 0.42f, 0.59f, 0.77f)
            val streakOffsets = floatArrayOf(0.08f, 0.41f, 0.72f, 0.25f)
            val streakBaseLens = floatArrayOf(0.24f, 0.32f, 0.21f, 0.27f)
            for (i in streakYs.indices) {
                val u = (phase + streakOffsets[i]) % 1f
                val len = w * (streakBaseLens[i] + 0.22f * speedRatio)
                val x1 = -len + u * (w + len)
                val x2 = x1 + len
                val y = h * streakYs[i]
                val lineAlpha =
                    (0.17f + 0.24f * speedRatio) * (if (i % 2 == 0) 1f else 0.78f)
                val lineColor =
                    if (speedRatio > 0.05f) PVColors.accent else Color.White
                drawLine(
                    brush =
                        Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            0.35f to lineColor.copy(alpha = lineAlpha * 0.65f),
                            0.85f to lineColor.copy(alpha = lineAlpha),
                            1.0f to Color.Transparent,
                            startX = x1,
                            endX = x2,
                        ),
                    start = Offset(x1, y),
                    end = Offset(x2, y),
                    strokeWidth = (1.15f + 0.50f * speedRatio).dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // 5. Delicate top glass highlight inside screen
            drawRect(
                brush =
                    Brush.verticalGradient(
                        0.0f to Color.White.copy(alpha = 0.09f),
                        0.26f to Color.Transparent,
                        startY = 0f,
                        endY = h * 0.30f,
                    )
            )

            // 6. Soft dim veil when paused or disabled
            if (frame.screenDimFactor > 0.005f) {
                drawRect(color = Color(0xFF040508).copy(alpha = frame.screenDimFactor.coerceIn(0f, 0.85f)))
            }
        }
    }
}

@Composable
private fun MiniSpatialPinchOverlay(
    frame: GestureDemoFrame,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val screenSpanX = GESTURE_DEMO_SCREEN_WIDTH_DP.dp.toPx()
        val screenSpanY = GESTURE_DEMO_SCREEN_HEIGHT_DP.dp.toPx()
        val cx = w * 0.5f + frame.cursorXNorm * screenSpanX * 0.44f
        val cy = h * 0.5f + frame.cursorYNorm * screenSpanY * 0.36f
        val alpha = frame.cursorAlpha.coerceIn(0f, 1f)

        // 1. Horizontal scrub luminous drag trail
        if (frame.dragTrailAlpha > 0.01f) {
            val trailStartX = w * 0.5f + frame.dragTrailStartXNorm * screenSpanX * 0.44f
            if (abs(cx - trailStartX) > 2f) {
                val tAlpha = frame.dragTrailAlpha * alpha
                // Wide soft ambient ribbon
                drawLine(
                    brush =
                        Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            0.55f to PVColors.accent.copy(alpha = 0.16f * tAlpha),
                            1.0f to Color.White.copy(alpha = 0.24f * tAlpha),
                            startX = minOf(trailStartX, cx),
                            endX = maxOf(trailStartX, cx),
                        ),
                    start = Offset(trailStartX, cy),
                    end = Offset(cx, cy),
                    strokeWidth = 7.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                // Crisp inner light filament
                drawLine(
                    brush =
                        Brush.horizontalGradient(
                            0.0f to Color.Transparent,
                            0.45f to PVColors.accent.copy(alpha = 0.45f * tAlpha),
                            1.0f to Color.White.copy(alpha = 0.80f * tAlpha),
                            startX = minOf(trailStartX, cx),
                            endX = maxOf(trailStartX, cx),
                        ),
                    start = Offset(trailStartX, cy),
                    end = Offset(cx, cy),
                    strokeWidth = 2.0.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        // 2. Concentric tap / release confirmation ripples
        if (frame.rippleAlpha > 0.01f) {
            val rAlpha = frame.rippleAlpha * alpha
            val outerR = (7.dp + 15.dp * frame.rippleProgress).toPx()
            drawCircle(
                color = Color.White.copy(alpha = rAlpha),
                radius = outerR,
                center = Offset(cx, cy),
                style = Stroke(width = 1.25.dp.toPx()),
            )
            if (frame.rippleProgress > 0.16f) {
                val innerR = (5.dp + 10.dp * frame.rippleProgress).toPx()
                drawCircle(
                    color = PVColors.accent.copy(alpha = rAlpha * 0.55f),
                    radius = innerR,
                    center = Offset(cx, cy),
                    style = Stroke(width = 0.9.dp.toPx()),
                )
            }
        }

        // 3. Breathing ice-blue active glow (Long Press locked boost)
        if (frame.activeGlow > 0.01f) {
            val glowR = (14.dp + 5.dp * frame.activeGlow).toPx()
            drawCircle(
                brush =
                    Brush.radialGradient(
                        0.0f to PVColors.accent.copy(alpha = 0.42f * frame.activeGlow * alpha),
                        0.55f to PVColors.accent.copy(alpha = 0.16f * frame.activeGlow * alpha),
                        1.0f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = glowR,
                    ),
                radius = glowR,
                center = Offset(cx, cy),
            )
        }

        // 4. Minimalist spatial thumb + index pinch halo & core dot
        val outerRingR = (11.0.dp - 4.2.dp * frame.pinchAmount).toPx()
        val coreDotR = (2.6.dp + 1.0.dp * frame.pinchAmount).toPx()

        // Translucent frosted disc inside pinch ring
        drawCircle(
            color =
                (if (frame.activeGlow > 0.01f) PVColors.accent else Color.White)
                    .copy(alpha = (0.12f + 0.18f * frame.pinchAmount) * alpha),
            radius = outerRingR,
            center = Offset(cx, cy),
        )

        // Crisp outer pinch ring
        drawCircle(
            color = Color.White.copy(alpha = (0.76f + 0.20f * frame.pinchAmount) * alpha),
            radius = outerRingR,
            center = Offset(cx, cy),
            style = Stroke(width = 1.35.dp.toPx()),
        )

        // Subtle thumb/index opposing pinch cue ticks when open, converging tightly as pinch closes
        val cueGap = (1.5.dp + 3.2.dp * (1f - frame.pinchAmount)).toPx()
        val cueArcR = outerRingR + cueGap
        val cueAlpha = (1f - frame.pinchAmount * 0.72f) * 0.42f * alpha
        if (cueAlpha > 0.02f) {
            val arcTopLeft = Offset(cx - cueArcR, cy - cueArcR)
            val arcSize = Size(cueArcR * 2f, cueArcR * 2f)
            drawArc(
                color = Color.White.copy(alpha = cueAlpha),
                startAngle = -118f,
                sweepAngle = 56f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 1.0.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = Color.White.copy(alpha = cueAlpha),
                startAngle = 62f,
                sweepAngle = 56f,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 1.0.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // 5. Clockwise arming charge arc (Long Press 0.15..0.35s)
        if (frame.chargeArcProgress > 0.01f) {
            val chargeR = 10.6.dp.toPx()
            val arcTopLeft = Offset(cx - chargeR, cy - chargeR)
            val arcSize = Size(chargeR * 2f, chargeR * 2f)
            val sweep = 360f * frame.chargeArcProgress.coerceIn(0f, 1f)
            // Soft outer halo on the charging arc
            drawArc(
                color = PVColors.accent.copy(alpha = 0.28f * alpha),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round),
            )
            // Sharp luminous charge arc
            drawArc(
                color = PVColors.accent.copy(alpha = 0.96f * alpha),
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = arcTopLeft,
                size = arcSize,
                style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        // Core focal touch dot
        drawCircle(
            color =
                if (frame.activeGlow > 0.01f) Color.White.copy(alpha = alpha)
                else Color.White.copy(alpha = 0.95f * alpha),
            radius = coreDotR,
            center = Offset(cx, cy),
        )
    }
}

@Composable
private fun MiniDemoFeedbackCapsule(frame: GestureDemoFrame) {
    val isSpeedActive = frame.capsuleKind == GestureDemoCapsuleKind.SPEED_ACTIVE
    val isScrub = frame.capsuleKind == GestureDemoCapsuleKind.SCRUB_PREVIEW
    val isDisabled = frame.capsuleKind == GestureDemoCapsuleKind.DISABLED
    val shape = if (isScrub) RoundedCornerShape(10.dp) else CircleShape

    val borderBrush =
        when {
            isSpeedActive ->
                Brush.verticalGradient(
                    0.0f to PVColors.accent.copy(alpha = 0.45f + 0.30f * frame.activeGlow),
                    0.5f to Color.White.copy(alpha = 0.28f),
                    1.0f to PVColors.accent.copy(alpha = 0.30f),
                )
            isDisabled ->
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.08f))
                )
            else -> PVColors.specularRim
        }

    val fillBrush =
        when {
            isDisabled ->
                Brush.verticalGradient(listOf(Color(0xD612141A), Color(0xE00A0C10)))
            frame.capsuleKind == GestureDemoCapsuleKind.SPEED_ARMING ->
                Brush.verticalGradient(listOf(Color(0xCC0A0D14), Color(0xDC06070B)))
            else ->
                Brush.verticalGradient(listOf(Color(0xE40C0F17), Color(0xF006070C)))
        }

    Box(
        Modifier.animateContentSize(
                animationSpec = composeTween(durationMillis = 150, easing = FastOutSlowInEasing)
            )
            .clip(shape)
            .background(fillBrush)
            .border(BorderStroke(0.75.dp, borderBrush), shape),
        contentAlignment = Alignment.Center,
    ) {
        when (frame.capsuleKind) {
            GestureDemoCapsuleKind.PAUSED,
            GestureDemoCapsuleKind.PLAYING -> {
                Row(
                    Modifier.height(24.dp).padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.5.dp),
                ) {
                    Glyph(
                        v = if (frame.capsuleKind == GestureDemoCapsuleKind.PLAYING) icons.PlayArrow else icons.Pause,
                        color = Color.White,
                        size = 12.dp,
                    )
                    PVText(
                        text = frame.capsuleText,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = PVColors.textPrimary,
                    )
                }
            }

            GestureDemoCapsuleKind.SPEED_ARMING -> {
                val clamped = frame.capsuleArmingProgress.coerceIn(0f, 1f)
                Column(
                    Modifier.width(78.dp)
                        .height(24.dp)
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                    ) {
                        MiniFlowChevrons(
                            phase = clamped,
                            tint = Color.White.copy(alpha = 0.70f + 0.28f * clamped),
                            modifier = Modifier.size(width = 9.5.dp, height = 7.dp),
                        )
                        PVText(
                            text = frame.capsuleSpeedLabel,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.80f + 0.18f * clamped),
                        )
                    }
                    Canvas(Modifier.fillMaxWidth().height(2.2.dp)) {
                        val h = size.height
                        val r = CornerRadius(h / 2f, h / 2f)
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.16f),
                            size = size,
                            cornerRadius = r,
                        )
                        val fillW = (size.width * clamped).coerceAtLeast(if (clamped > 0.02f) h else 0f)
                        if (fillW > 0f) {
                            drawRoundRect(
                                brush =
                                    Brush.horizontalGradient(
                                        0f to Color.White.copy(alpha = 0.78f),
                                        1f to PVColors.accent,
                                    ),
                                size = Size(fillW, h),
                                cornerRadius = r,
                            )
                        }
                    }
                }
            }

            GestureDemoCapsuleKind.SPEED_ACTIVE -> {
                Row(
                    Modifier.height(24.dp).padding(horizontal = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    MiniFlowChevrons(
                        phase = (frame.progress * 5f) % 1f,
                        tint = PVColors.accent,
                        modifier = Modifier.size(width = 11.5.dp, height = 8.5.dp),
                    )
                    PVText(
                        text = frame.capsuleSpeedLabel,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.accent,
                    )
                    PVText(
                        text = "倍速中",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.94f),
                    )
                }
            }

            GestureDemoCapsuleKind.SCRUB_PREVIEW -> {
                Column(
                    Modifier.width(172.dp)
                        .height(31.dp)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PVText(
                            text = clock(frame.scrubTargetMs),
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.86f),
                        )
                        PVText(
                            text = frame.scrubDeltaText,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = if (frame.scrubDeltaMs == 0L) PVColors.textSecondary else PVColors.accent,
                        )
                    }

                    // Mini scrub rail: base track + bright white fill + ice-blue delta + `┆` origin anchor + glowing dot
                    Canvas(Modifier.fillMaxWidth().height(7.5.dp)) {
                        val cy = size.height * 0.5f
                        val trackH = 2.8.dp.toPx()
                        val padX = 3.dp.toPx()
                        val span = (size.width - padX * 2f).coerceAtLeast(1f)
                        val startX = padX
                        val endX = padX + span
                        val originX = startX + span * frame.scrubOriginFraction.coerceIn(0f, 1f)
                        val targetX = startX + span * frame.scrubTargetFraction.coerceIn(0f, 1f)

                        drawLine(
                            color = Color.White.copy(alpha = 0.22f),
                            start = Offset(startX, cy),
                            end = Offset(endX, cy),
                            strokeWidth = trackH,
                            cap = StrokeCap.Round,
                        )
                        if (targetX > startX + 0.5f) {
                            drawLine(
                                color = Color.White.copy(alpha = 0.94f),
                                start = Offset(startX, cy),
                                end = Offset(targetX, cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round,
                            )
                        }
                        if (abs(targetX - originX) > 1.5f) {
                            drawLine(
                                color = PVColors.accent.copy(alpha = 0.90f),
                                start = Offset(minOf(originX, targetX), cy),
                                end = Offset(maxOf(originX, targetX), cy),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round,
                            )
                        }
                        // Crisp vertical origin anchor tick (`┆`)
                        val tickHalfH = 3.2.dp.toPx()
                        drawLine(
                            color = Color.White.copy(alpha = 0.72f),
                            start = Offset(originX, cy - tickHalfH),
                            end = Offset(originX, cy + tickHalfH),
                            strokeWidth = 1.5.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        // Glowing white target dot
                        drawCircle(
                            color = Color.White.copy(alpha = 0.30f),
                            radius = 4.0.dp.toPx(),
                            center = Offset(targetX, cy),
                        )
                        drawCircle(
                            color = Color.White,
                            radius = 2.4.dp.toPx(),
                            center = Offset(targetX, cy),
                        )
                    }
                }
            }

            GestureDemoCapsuleKind.DISABLED -> {
                Row(
                    Modifier.height(24.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier.size(5.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.45f))
                    )
                    PVText(
                        text = frame.capsuleText,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = Color.White.copy(alpha = 0.72f),
                    )
                }
            }

            GestureDemoCapsuleKind.NONE -> Unit
        }
    }
}

@Composable
private fun MiniFlowChevrons(
    phase: Float,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val a1 = 0.45f + 0.55f * sin((phase * PI).coerceIn(0.0, PI)).toFloat()
        val shifted = (phase + 0.42f) % 1f
        val a2 = 0.45f + 0.55f * sin((shifted * PI).coerceIn(0.0, PI)).toFloat()

        fun drawTriangle(leftX: Float, triW: Float, alpha: Float) {
            val path =
                Path().apply {
                    moveTo(leftX, h * 0.08f)
                    lineTo(leftX + triW, h * 0.5f)
                    lineTo(leftX, h * 0.92f)
                    close()
                }
            drawPath(path = path, color = tint.copy(alpha = alpha.coerceIn(0.25f, 1f)))
        }
        val triW = w * 0.46f
        drawTriangle(leftX = 0f, triW = triW, alpha = a1)
        drawTriangle(leftX = w * 0.50f, triW = triW, alpha = a2)
    }
}

@Composable
private fun GestureDemoModeTabBar(
    selectedMode: GestureDemoMode,
    doubleTapEnabled: Boolean,
    longPressEnabled: Boolean,
    horizontalScrubEnabled: Boolean,
    onSelectMode: (GestureDemoMode) -> Unit,
) {
    val trackShape = RoundedCornerShape(11.dp)
    Row(
        Modifier.fillMaxWidth()
            .height(34.dp)
            .clip(trackShape)
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), trackShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GestureDemoMode.entries.forEach { tabMode ->
            val selected = tabMode == selectedMode
            val modeEnabled =
                when (tabMode) {
                    GestureDemoMode.DOUBLE_TAP -> doubleTapEnabled
                    GestureDemoMode.LONG_PRESS -> longPressEnabled
                    GestureDemoMode.HORIZONTAL_SCRUB -> horizontalScrubEnabled
                }
            val tabShape = RoundedCornerShape(8.dp)
            val group = remember { SpatialHoverEffectGroup.obtain() }
            // B3110 OS 6.4 Eye-Gaze Hover Clipping Rule:
            // `.spatialHoverEffectGroup` -> `.clip(tabShape)` -> `.silentClick`
            Box(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .spatialHoverEffectGroup(group)
                    .clip(tabShape)
                    .silentClick("预览 ${tabMode.label}") { onSelectMode(tabMode) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(tabShape)
                        .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.Transparent)
                        .let {
                            if (selected) {
                                it.border(0.75.dp, Color.White.copy(alpha = 0.24f), tabShape)
                            } else {
                                it
                            }
                        }
                )
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(tabShape)
                        .background(Color.White.copy(alpha = if (selected) 0.10f else 0.15f))
                        .border(
                            0.75.dp,
                            Color.White.copy(alpha = if (selected) 0.34f else 0.28f),
                            tabShape,
                        )
                )
                Row(
                    Modifier.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        Modifier.size(4.5.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    !modeEnabled -> Color.White.copy(alpha = 0.22f)
                                    selected -> PVColors.accent
                                    else -> Color.White.copy(alpha = 0.42f)
                                }
                            )
                    )
                    PVText(
                        text = tabMode.label,
                        modifier =
                            Modifier.spatialHoverEffect {
                                animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                    alpha(
                                        when {
                                            selected || it.isActive -> if (modeEnabled) 1f else 0.72f
                                            modeEnabled -> 0.68f
                                            else -> 0.46f
                                        }
                                    )
                                }
                            },
                        style =
                            PicoTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}
