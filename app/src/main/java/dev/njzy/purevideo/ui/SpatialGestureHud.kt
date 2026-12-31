package dev.njzy.purevideo.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.runtime.*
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import kotlinx.coroutines.delay

/**
 * Unified non-touchable Morphing Mini Feedback Capsule for spatial screen shortcut gestures:
 * - Single-layer neutral obsidian smoked glass (`frostedGlassIsland`) matching PureVideo optics
 * - Smoothly morphs in place across `Arming` -> `TempSpeed` / `HorizontalScrub`, `PlayPauseToggle`,
 *   and `Interrupted` without ever summoning or disturbing the bottom control bar or CaptionBar
 * - Strictly non-touchable (`MakeAugmentNonTouchable`) and dynamically anchored via
 *   [resolveGestureHudPlacement] for bottom-bar & 3D danmaku spatial avoidance
 */
@Composable
fun SpatialGestureHudOverlay(
    hudState: SpatialGestureHudState,
    placement: GestureHudPlacement,
) {
    val isVisible = hudState !is SpatialGestureHudState.Hidden
    var retainedState by remember { mutableStateOf<SpatialGestureHudState?>(null) }
    var retainedPlacement by remember { mutableStateOf(placement) }

    LaunchedEffect(hudState) {
        if (hudState !is SpatialGestureHudState.Hidden) {
            retainedState = hudState
        } else if (retainedState != null) {
            delay(175L)
            retainedState = null
        }
    }

    // Only update retainedPlacement while visible so fading out (e.g. when bottom bar opens and
    // dismisses the persistent paused pill) stays anchored in place instead of teleporting upward.
    SideEffect {
        if (isVisible) {
            retainedPlacement = placement
        }
    }

    val renderState = if (isVisible) hudState else retainedState ?: return
    val renderPlacement = if (isVisible) placement else retainedPlacement

    val alpha by
        animateFloatAsState(
            targetValue = if (isVisible) 1f else 0f,
            animationSpec =
                composeTween(
                    durationMillis = if (isVisible) 125 else 155,
                    easing = FastOutSlowInEasing,
                ),
            label = "gestureHudAlpha",
        )
    val popScale by
        animateFloatAsState(
            targetValue =
                when {
                    !isVisible -> 0.94f
                    renderState is SpatialGestureHudState.Arming -> 0.97f + 0.03f * renderState.progress
                    else -> 1f
                },
            animationSpec =
                composeTween(
                    durationMillis = if (isVisible) 145 else 150,
                    easing = FastOutSlowInEasing,
                ),
            label = "gestureHudScale",
        )

    val anchorPoint =
        when (renderPlacement.anchor) {
            GestureHudAnchor.BELOW_SCREEN,
            GestureHudAnchor.ABOVE_BOTTOM_BAR -> NormalizedPoint3D(0.5f, 1f, 0f)
            GestureHudAnchor.ABOVE_SCREEN -> NormalizedPoint3D(0.5f, 0f, 0f)
            GestureHudAnchor.CENTER_SCREEN -> NormalizedPoint3D(0.5f, 0.5f, 0f)
        }
    val augmentAlignment =
        when (renderPlacement.anchor) {
            GestureHudAnchor.BELOW_SCREEN -> AugmentContentAlignment.TopCenter
            GestureHudAnchor.ABOVE_BOTTOM_BAR,
            GestureHudAnchor.ABOVE_SCREEN -> AugmentContentAlignment.BottomCenter
            GestureHudAnchor.CENTER_SCREEN -> AugmentContentAlignment.Center
        }

    key(renderPlacement.anchor) {
        Augment(
            anchor = anchorPoint,
            alignment = augmentAlignment,
            offset = DpOffset3D(0.dp, renderPlacement.offsetYDp.dp, renderPlacement.zOffsetDp.dp),
            cornerRadius = 0.dp,
            enableMaterialBackground = false,
            focusable = false,
        ) {
            MakeAugmentNonTouchable("SpatialGestureHud")
            Box(
                Modifier.widthIn(max = 360.dp)
                    .padding(6.dp)
                    .graphicsLayer {
                        this.alpha = alpha
                        scaleX = popScale
                        scaleY = popScale
                    }
            ) {
                MorphingGestureCapsuleContent(renderState)
            }
        }
    }
}

@Composable
private fun MorphingGestureCapsuleContent(state: SpatialGestureHudState) {
    val isSpeedActive = state is SpatialGestureHudState.TempSpeed
    val isCancelVisual =
        state is SpatialGestureHudState.Interrupted ||
            (state is SpatialGestureHudState.HorizontalScrub && state.isCancelZone)
    val cornerDp =
        when (state) {
            is SpatialGestureHudState.HorizontalScrub -> 18.dp
            else -> 21.dp
        }
    val shape = RoundedCornerShape(cornerDp)

    val infinite = rememberInfiniteTransition(label = "gestureCapsuleWave")
    val wavePhase by
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec =
                infiniteRepeatable(
                    animation = composeTween(durationMillis = 720, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            label = "gestureChevronPhase",
        )
    val breathAlpha by
        infinite.animateFloat(
            initialValue = 0.34f,
            targetValue = 0.62f,
            animationSpec =
                infiniteRepeatable(
                    animation = composeTween(durationMillis = 820, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "gestureRimBreath",
        )

    val glassBrush =
        when {
            isCancelVisual ->
                Brush.verticalGradient(listOf(Color(0xB818191D), Color(0xC6101114)))
            state is SpatialGestureHudState.Arming ->
                Brush.verticalGradient(listOf(Color(0x9A030305), Color(0xAA020204)))
            else -> PVColors.navIslandGradient
        }

    val semanticLabel =
        when (state) {
            is SpatialGestureHudState.Arming -> "银幕手势 · 蓄力 ${formatGestureSpeedLabel(state.targetSpeed)}"
            is SpatialGestureHudState.TempSpeed -> "银幕手势 · ${formatGestureSpeedLabel(state.speed)} 倍速中"
            is SpatialGestureHudState.HorizontalScrub ->
                if (state.isCancelZone) "银幕手势 · 松手取消"
                else "银幕手势 · 进度 ${clock(state.targetMs)} ${formatSpatialScrubDelta(state.deltaMs)}"
            is SpatialGestureHudState.PlayPauseToggle ->
                if (state.playing) "银幕手势 · 继续播放" else "银幕手势 · 已暂停"
            is SpatialGestureHudState.Interrupted -> "银幕手势 · 手势中断 · 未跳转"
            SpatialGestureHudState.Hidden -> "银幕手势"
        }

    Box(
        Modifier.semantics { contentDescription = semanticLabel }
            .animateContentSize(
                animationSpec = composeTween(durationMillis = 165, easing = FastOutSlowInEasing)
            )
            .frostedGlassIsland(shape = shape, brush = glassBrush)
            .let { base ->
                when {
                    isSpeedActive ->
                        base.border(
                            BorderStroke(
                                1.0.dp,
                                Brush.verticalGradient(
                                    0f to PVColors.accent.copy(alpha = breathAlpha),
                                    0.45f to Color.White.copy(alpha = 0.24f),
                                    1f to PVColors.accent.copy(alpha = breathAlpha * 0.45f),
                                ),
                            ),
                            shape,
                        )
                    isCancelVisual ->
                        base.border(
                            BorderStroke(0.75.dp, Color.White.copy(alpha = 0.16f)),
                            shape,
                        )
                    else -> base
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            is SpatialGestureHudState.Arming -> {
                ArmingCapsuleBody(
                    targetSpeed = state.targetSpeed,
                    progress = state.progress,
                )
            }

            is SpatialGestureHudState.PlayPauseToggle -> {
                Row(
                    Modifier.height(40.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Glyph(
                        v = if (state.playing) icons.PlayArrow else icons.Pause,
                        color = Color.White,
                        size = 18.dp,
                    )
                    PVText(
                        text = if (state.playing) "继续播放" else "已暂停",
                        style =
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = PVColors.textPrimary,
                    )
                }
            }

            is SpatialGestureHudState.TempSpeed -> {
                Row(
                    Modifier.height(42.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DualFlowChevrons(
                        phase = wavePhase,
                        tint = PVColors.accent,
                        modifier = Modifier.size(width = 18.dp, height = 13.dp),
                    )
                    PVText(
                        text = formatGestureSpeedLabel(state.speed),
                        style =
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.accent,
                    )
                    PVText(
                        text = "倍速中",
                        style =
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.92f),
                    )
                }
            }

            is SpatialGestureHudState.HorizontalScrub -> {
                HorizontalScrubCapsuleBody(state)
            }

            is SpatialGestureHudState.Interrupted -> {
                Row(
                    Modifier.height(38.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        Modifier.size(6.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.48f))
                    )
                    PVText(
                        text = "手势中断 · 未跳转",
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = Color.White.copy(alpha = 0.72f),
                    )
                }
            }

            SpatialGestureHudState.Hidden -> Unit
        }
    }
}

@Composable
private fun ArmingCapsuleBody(targetSpeed: Float, progress: Float) {
    val clamped = progress.coerceIn(0f, 1f)
    Column(
        Modifier.width(112.dp)
            .height(38.dp)
            .padding(horizontal = 15.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DualFlowChevrons(
                phase = clamped,
                tint = Color.White.copy(alpha = 0.65f + 0.30f * clamped),
                modifier = Modifier.size(width = 14.dp, height = 10.dp),
            )
            PVText(
                text = formatGestureSpeedLabel(targetSpeed),
                style =
                    PicoTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = Color.White.copy(alpha = 0.72f + 0.24f * clamped),
            )
        }
        Canvas(Modifier.fillMaxWidth().height(3.dp)) {
            val h = size.height
            val r = CornerRadius(h / 2f, h / 2f)
            drawRoundRect(
                color = Color.White.copy(alpha = 0.16f),
                size = size,
                cornerRadius = r,
            )
            val fillW = (size.width * clamped).coerceAtLeast(if (clamped > 0.01f) h else 0f)
            if (fillW > 0f) {
                drawRoundRect(
                    brush =
                        Brush.horizontalGradient(
                            0f to Color.White.copy(alpha = 0.75f),
                            1f to PVColors.accent,
                        ),
                    size = Size(fillW, h),
                    cornerRadius = r,
                )
            }
        }
    }
}

@Composable
private fun HorizontalScrubCapsuleBody(state: SpatialGestureHudState.HorizontalScrub) {
    val dur = state.durationMs.coerceAtLeast(1L).toFloat()
    val originFrac = (state.originMs / dur).coerceIn(0f, 1f)
    val targetFrac = (state.targetMs / dur).coerceIn(0f, 1f)
    val isCancel = state.isCancelZone

    Column(
        Modifier.width(312.dp)
            .height(54.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PVText(
                    text = clock(state.targetMs),
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (isCancel) Color.White.copy(alpha = 0.56f) else Color.White,
                )
                PVText(
                    text = "/ ${clock(state.durationMs)}",
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    color = Color.White.copy(alpha = if (isCancel) 0.36f else 0.54f),
                )
            }
            if (isCancel) {
                PVText(
                    text = "松手取消",
                    style =
                        PicoTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = Color.White.copy(alpha = 0.62f),
                )
            } else {
                PVText(
                    text = formatSpatialScrubDelta(state.deltaMs),
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (state.deltaMs == 0L) PVColors.textSecondary else PVColors.accent,
                )
            }
        }

        // Ultra-slim 4.5dp Mini scrub track with original-position anchor tick (`┆`) & glowing dot
        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
            val cy = size.height * 0.5f
            val trackH = 4.5.dp.toPx()
            val padX = 5.dp.toPx()
            val span = (size.width - padX * 2f).coerceAtLeast(1f)
            val startX = padX
            val endX = padX + span
            val originX = startX + span * originFrac
            val targetX = startX + span * targetFrac

            // 1. Semi-transparent base track
            drawLine(
                color = Color.White.copy(alpha = if (isCancel) 0.14f else 0.20f),
                start = Offset(startX, cy),
                end = Offset(endX, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round,
            )

            // 2. Preview fill bar from start to target
            if (targetX > startX + 0.5f) {
                drawLine(
                    color = Color.White.copy(alpha = if (isCancel) 0.34f else 0.92f),
                    start = Offset(startX, cy),
                    end = Offset(targetX, cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
            }

            // 3. Subtle luminous delta segment between original anchor & preview target
            if (!isCancel && kotlin.math.abs(targetX - originX) > 1.5f) {
                drawLine(
                    color = PVColors.accent.copy(alpha = 0.85f),
                    start = Offset(minOf(originX, targetX), cy),
                    end = Offset(maxOf(originX, targetX), cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
            }

            // 4. Original playback position anchor tick (`┆` crisp vertical notch)
            val tickHalfH = 4.8.dp.toPx()
            val tickW = 2.0.dp.toPx()
            drawLine(
                color = Color.White.copy(alpha = if (isCancel) 0.36f else 0.64f),
                start = Offset(originX, cy - tickHalfH),
                end = Offset(originX, cy + tickHalfH),
                strokeWidth = tickW,
                cap = StrokeCap.Round,
            )

            // 5. Luminous preview target dot + soft outer glow
            if (!isCancel) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.28f),
                    radius = 6.5.dp.toPx(),
                    center = Offset(targetX, cy),
                )
            }
            drawCircle(
                color = if (isCancel) Color.White.copy(alpha = 0.55f) else Color.White,
                radius = 4.0.dp.toPx(),
                center = Offset(targetX, cy),
            )
        }
    }
}

@Composable
private fun DualFlowChevrons(
    phase: Float,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val a1 = 0.45f + 0.55f * kotlin.math.sin((phase * kotlin.math.PI).coerceIn(0.0, kotlin.math.PI)).toFloat()
        val shifted = (phase + 0.42f) % 1f
        val a2 = 0.45f + 0.55f * kotlin.math.sin((shifted * kotlin.math.PI).coerceIn(0.0, kotlin.math.PI)).toFloat()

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
