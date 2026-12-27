package dev.njzy.purevideo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.layout.zOffset
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

/** Distinct spatial action archetypes for true stereo Z-depth micro-feedback on PICO Space Pro. */
enum class SpatialActionKind {
    FAVORITE_HEART,
    LIKE_THUMB,
    COIN_GOLD,
    STAR_COLLECT,
    TRIPLE_COMBO,
}

data class SpatialCoinPose(
    val offsetYDp: Float,
    val zDp: Float,
    val rotationYDeg: Float,
    val scale: Float,
    val alpha: Float,
)

data class SpatialParticlePose(
    val offsetXPx: Float,
    val offsetYPx: Float,
    val radiusPx: Float,
    val alpha: Float,
    val rotationDeg: Float,
    val isStar: Boolean,
)

/** Pure JVM easing: fast spring rise along +Z toward viewer's eyes, then smooth elastic settle to 0. */
fun computeSpatialZPopDp(progress: Float, peakDp: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    if (t <= 0f || t >= 1f) return 0f
    return if (t < 0.34f) {
        val u = t / 0.34f
        val easeOut = 1f - (1f - u) * (1f - u) * (1f - u)
        peakDp * easeOut
    } else {
        val u = (t - 0.34f) / 0.66f
        val settle = (1f - u) * (1f - u)
        peakDp * settle
    }
}

/** Pure JVM spring scale curve with subtle tactile overshoot (`1.0 -> peakScale -> 0.96 -> 1.0`). */
fun computeSpatialIconScale(progress: Float, peakScale: Float = 1.38f): Float {
    val t = progress.coerceIn(0f, 1f)
    if (t <= 0f || t >= 1f) return 1f
    val amp = (peakScale - 1f).coerceAtLeast(0.04f)
    return when {
        t < 0.30f -> {
            val u = t / 0.30f
            1f + amp * sin(u * (PI / 2.0)).toFloat()
        }
        t < 0.68f -> {
            val u = (t - 0.30f) / 0.38f
            val v = cos(u * PI).toFloat()
            1f + amp * (0.5f + 0.5f * v) - 0.045f * sin(u * PI).toFloat()
        }
        else -> {
            val u = (t - 0.68f) / 0.32f
            1f - 0.03f * (1f - u) * sin(u * PI).toFloat()
        }
    }
}

/** Pure JVM 3D parabolic golden coin toss trajectory (`-Y` high arc, `+Z` stereo pop, `720°` Y-spin). */
fun computeSpatialCoinArc(
    progress: Float,
    peakYDp: Float = 76f,
    peakZDp: Float = 62f,
): SpatialCoinPose {
    val t = progress.coerceIn(0f, 1f)
    if (t <= 0f || t >= 1f) return SpatialCoinPose(0f, 0f, 0f, 0f, 0f)
    val arc = sin(t * PI).toFloat()
    val offsetY = -peakYDp * arc
    val z = peakZDp * (0.30f + 0.70f * arc)
    val rotY = 720f * (1f - (1f - t) * (1f - t))
    val scale =
        when {
            t < 0.16f -> 0.42f + 0.78f * (t / 0.16f)
            t > 0.78f -> (1.18f * (1f - (t - 0.78f) / 0.22f)).coerceAtLeast(0f)
            else -> 1.20f - 0.08f * ((t - 0.16f) / 0.62f)
        }
    val alpha =
        when {
            t < 0.08f -> t / 0.08f
            t > 0.76f -> ((1f - t) / 0.24f).coerceIn(0f, 1f)
            else -> 1f
        }
    return SpatialCoinPose(
        offsetYDp = offsetY,
        zDp = z,
        rotationYDeg = rotY,
        scale = scale,
        alpha = alpha,
    )
}

/** Pure JVM deterministic multi-particle radial burst pose for stereoscopic foreground sparks. */
fun computeSpatialParticlePose(
    progress: Float,
    index: Int,
    count: Int,
    maxRadiusPx: Float,
): SpatialParticlePose {
    val t = progress.coerceIn(0f, 1f)
    if (t <= 0f || t >= 1f || count <= 0) {
        return SpatialParticlePose(0f, 0f, 0f, 0f, 0f, false)
    }
    val eased = 1f - (1f - t) * (1f - t) * (1f - t)
    val angleRad =
        (index.toDouble() / count.toDouble()) * 2.0 * PI - PI / 2.0 +
            when (index % 3) {
                0 -> 0.0
                1 -> 0.14
                else -> -0.11
            }
    val distScale =
        when (index % 3) {
            0 -> 1.04f
            1 -> 0.80f
            else -> 0.62f
        }
    val dist = maxRadiusPx * distScale * (0.18f + 0.82f * eased)
    val liftY = -maxRadiusPx * 0.14f * sin(t * PI * 0.85).toFloat()
    val alpha =
        when {
            t < 0.12f -> t / 0.12f
            t > 0.58f -> ((1f - t) / 0.42f).coerceIn(0f, 1f)
            else -> 1f
        }
    val baseRadius =
        when (index % 3) {
            0 -> 5.2f
            1 -> 3.8f
            else -> 2.8f
        }
    val radius = baseRadius * (1.20f - 0.52f * t)
    return SpatialParticlePose(
        offsetXPx = (cos(angleRad) * dist).toFloat(),
        offsetYPx = (sin(angleRad) * dist).toFloat() + liftY,
        radiusPx = radius.coerceAtLeast(0.6f),
        alpha = alpha,
        rotationDeg = (index * 33f) + 125f * eased,
        isStar = index % 2 == 0,
    )
}

internal data class SpatialActionPalette(
    val primary: Color,
    val secondary: Color,
    val glow: Color,
    val peakZDp: Float,
    val durationMs: Int,
)

internal fun paletteForSpatialAction(kind: SpatialActionKind): SpatialActionPalette =
    when (kind) {
        SpatialActionKind.FAVORITE_HEART ->
            SpatialActionPalette(
                primary = Color(0xFFFF4D73),
                secondary = Color(0xFFFFC18A),
                glow = Color(0xFFFF6688),
                peakZDp = 36f,
                durationMs = 740,
            )
        SpatialActionKind.LIKE_THUMB ->
            SpatialActionPalette(
                primary = Color(0xFFFF5C8D),
                secondary = Color(0xFF7AD6FF),
                glow = Color(0xFFFF7AA2),
                peakZDp = 34f,
                durationMs = 660,
            )
        SpatialActionKind.COIN_GOLD ->
            SpatialActionPalette(
                primary = Color(0xFFFFCA3A),
                secondary = Color(0xFFFFF3B8),
                glow = Color(0xFFFFB21A),
                peakZDp = 40f,
                durationMs = 860,
            )
        SpatialActionKind.STAR_COLLECT ->
            SpatialActionPalette(
                primary = Color(0xFFFFC83D),
                secondary = Color(0xFF90E4FF),
                glow = Color(0xFFFFDC73),
                peakZDp = 38f,
                durationMs = 760,
            )
        SpatialActionKind.TRIPLE_COMBO ->
            SpatialActionPalette(
                primary = Color(0xFFFF5E92),
                secondary = Color(0xFFFFCE42),
                glow = Color(0xFFFF9C5E),
                peakZDp = 44f,
                durationMs = 920,
            )
    }

/**
 * Icon wrapper that pops forward along true stereoscopic `+Z` (`zOffset`) with elastic 3D tilt/spin
 * whenever `triggerSeq` increments, without disturbing sibling layout or clipping hover bounds.
 */
@Composable
fun SpatialActionIcon(
    icon: ImageVector,
    color: Color,
    size: Dp,
    kind: SpatialActionKind,
    triggerSeq: Int,
    delayMs: Long = 0L,
    contentDescription: String? = null,
) {
    val palette = remember(kind) { paletteForSpatialAction(kind) }
    val anim = remember { Animatable(0f) }
    var animating by remember { mutableStateOf(false) }

    LaunchedEffect(triggerSeq) {
        if (triggerSeq <= 0) return@LaunchedEffect
        if (delayMs > 0L) delay(delayMs)
        animating = true
        anim.snapTo(0f)
        anim.animateTo(
            targetValue = 1f,
            animationSpec = composeTween(durationMillis = palette.durationMs, easing = LinearEasing),
        )
        animating = false
    }

    val p = if (animating) anim.value else 0f
    val zDp = if (animating) computeSpatialZPopDp(p, palette.peakZDp) else 0f
    val scale =
        if (animating)
            computeSpatialIconScale(
                p,
                peakScale = if (kind == SpatialActionKind.TRIPLE_COMBO) 1.52f else 1.42f,
            )
        else 1f
    val rotZ =
        when {
            !animating -> 0f
            kind == SpatialActionKind.LIKE_THUMB -> (-22f * sin(p * PI * 1.5).toFloat() * (1f - p))
            kind == SpatialActionKind.FAVORITE_HEART -> (-12f * sin(p * PI * 2.0).toFloat() * (1f - p))
            kind == SpatialActionKind.STAR_COLLECT -> 360f * (1f - (1f - p) * (1f - p) * (1f - p))
            else -> 0f
        }
    val rotY =
        when {
            !animating -> 0f
            kind == SpatialActionKind.COIN_GOLD -> 540f * (1f - (1f - p) * (1f - p))
            kind == SpatialActionKind.TRIPLE_COMBO -> 360f * (1f - (1f - p) * (1f - p) * (1f - p))
            else -> 0f
        }

    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier.requiredSize(size + 28.dp)
                .let { base ->
                    if (zDp > 0.25f) base.zOffset { zDp.dp.toPx() } else base
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    rotationZ = rotZ
                    rotationY = rotY
                    cameraDistance = 12f * density
                },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(icon, contentDescription, color, size)
        }
    }
}

/**
 * Theatrical, unclipped stereoscopic 3D spatial burst + procedural acoustic feedback.
 *
 * When `anchorWindowCenterPx != null` (buttons hosted inside the main `WindowContainer`, e.g.
 * Emby top-right favorite button or Bilibili detail page), mounts a temporary **non-touchable**
 * floating `Augment` (`MakeAugmentNonTouchable`) at the exact button coordinates in 3D space so
 * the `280 × 240 dp` burst breaks completely past the window borders with ZERO clipping!
 * When inside an existing `Augment` (e.g. player right wing), renders in-place (`useAugment = false`).
 */
/**
 * Sheet/wing-level overlay host for comment reply like bursts:
 * renders the micro burst ABOVE any scrolling `LazyColumn` and clamps the burst anchor safely
 * inside host bounds so top/bottom/right-edge comment likes are NEVER clipped by `LazyColumn`!
 */
internal val LocalReplyLikeBurstHost = compositionLocalOf<((Offset) -> Unit)?> { null }

@Composable
internal fun ReplyLikeBurstHostBox(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    var burstLocalPx by remember { mutableStateOf<Offset?>(null) }
    var burstSeq by remember { mutableIntStateOf(0) }

    val triggerBurst: (Offset) -> Unit =
        remember {
            { buttonCenterInRoot ->
                if (hostBounds.width > 1f && hostBounds.height > 1f) {
                    val halfW = with(density) { 58.dp.toPx() }
                    val halfH = with(density) { 50.dp.toPx() }
                    val rawX = buttonCenterInRoot.x - hostBounds.left
                    val rawY = buttonCenterInRoot.y - hostBounds.top
                    val maxX = (hostBounds.width - halfW).coerceAtLeast(halfW)
                    val maxY = (hostBounds.height - halfH).coerceAtLeast(halfH)
                    burstLocalPx =
                        Offset(
                            x = rawX.coerceIn(halfW.coerceAtMost(hostBounds.width * 0.5f), maxX),
                            y = rawY.coerceIn(halfH.coerceAtMost(hostBounds.height * 0.5f), maxY),
                        )
                    burstSeq++
                }
            }
        }

    CompositionLocalProvider(LocalReplyLikeBurstHost provides triggerBurst) {
        Box(
            modifier.onGloballyPositioned { coords ->
                hostBounds = coords.boundsInRoot()
            }
        ) {
            content()
            val anchor = burstLocalPx
            if (anchor != null && burstSeq > 0) {
                Box(
                    Modifier.align(Alignment.TopStart)
                        .offset {
                            IntOffset(anchor.x.roundToInt(), anchor.y.roundToInt())
                        }
                ) {
                    SpatialActionBurstLayer(
                        kind = SpatialActionKind.LIKE_THUMB,
                        triggerSeq = burstSeq,
                        heroIcon = PVIcons.ThumbUpSmall,
                        compact = true,
                        micro = true,
                        anchorWindowCenterPx = null,
                    )
                }
            }
        }
    }
}

@Composable
fun SpatialActionBurstLayer(
    kind: SpatialActionKind,
    triggerSeq: Int,
    heroIcon: ImageVector? = null,
    coinCount: Int = 1,
    delayMs: Long = 0L,
    compact: Boolean = false,
    micro: Boolean = false,
    playSound: Boolean = true,
    anchorWindowCenterPx: Offset? = null,
) {
    if (triggerSeq <= 0) return
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val palette = remember(kind) { paletteForSpatialAction(kind) }
    val anim = remember { Animatable(0f) }
    var active by remember { mutableStateOf(false) }

    LaunchedEffect(triggerSeq) {
        if (triggerSeq <= 0) return@LaunchedEffect
        if (delayMs > 0L) delay(delayMs)
        if (playSound) {
            SpatialSoundEngine.playForAction(ctx, kind, coinCount)
        }
        active = true
        anim.snapTo(0f)
        anim.animateTo(
            targetValue = 1f,
            animationSpec = composeTween(durationMillis = palette.durationMs, easing = LinearEasing),
        )
        active = false
    }

    if (!active) return
    val p = anim.value
    val canvasW = when {
        micro -> 112.dp
        compact -> 220.dp
        else -> 340.dp
    }
    val canvasH = when {
        micro -> 96.dp
        compact -> 190.dp
        else -> 340.dp
    }

    if (anchorWindowCenterPx != null && anchorWindowCenterPx.x > 0f && anchorWindowCenterPx.y > 0f) {
        val cxDp = with(density) { anchorWindowCenterPx.x.toDp() }
        val cyDp = with(density) { anchorWindowCenterPx.y.toDp() }
        Augment(
            anchor = NormalizedPoint3D(0f, 0f, 0f),
            alignment = AugmentContentAlignment.Center,
            offset = DpOffset3D(cxDp, cyDp, 44.dp),
            cornerRadius = 0.dp,
            enableMaterialBackground = false,
        ) {
            MakeAugmentNonTouchable("SpatialBurst")
            SpatialBurstVisualStage(
                kind = kind,
                palette = palette,
                progress = p,
                canvasW = canvasW,
                canvasH = canvasH,
                heroIcon = heroIcon,
                coinCount = coinCount,
                compact = compact,
                micro = micro,
                insideFloatingAugment = true,
            )
        }
    } else {
        // Zero-size layout anchor so in-place bursts (e.g. comment like buttons inside LazyColumn)
        // NEVER stretch the host pill or comment row while overflowing cleanly centered on the button.
        Box(Modifier.size(0.dp), contentAlignment = Alignment.Center) {
            SpatialBurstVisualStage(
                kind = kind,
                palette = palette,
                progress = p,
                canvasW = canvasW,
                canvasH = canvasH,
                heroIcon = heroIcon,
                coinCount = coinCount,
                compact = compact,
                micro = micro,
                insideFloatingAugment = false,
            )
        }
    }
}

/**
 * Pure JVM clearance check ensuring rising hero symbols and spinning coins remain strictly inside
 * their full-canvas `zOffset` spatial surface bounds (preventing top/edge clipping on PICO OS 6).
 */
fun computeSpatialBurstTopClearanceDp(
    canvasHeightDp: Float,
    peakLiftYDp: Float,
    elementBaseSizeDp: Float,
    maxScale: Float,
): Float {
    val halfCanvas = canvasHeightDp * 0.5f
    val topExtent = peakLiftYDp + (elementBaseSizeDp * maxScale * 0.5f)
    return halfCanvas - topExtent
}

@Composable
private fun SpatialBurstVisualStage(
    kind: SpatialActionKind,
    palette: SpatialActionPalette,
    progress: Float,
    canvasW: Dp,
    canvasH: Dp,
    heroIcon: ImageVector?,
    coinCount: Int,
    compact: Boolean,
    micro: Boolean = false,
    insideFloatingAugment: Boolean,
) {
    val p = progress
    val zBaseOffset = if (insideFloatingAugment) 0f else (if (micro) 10f else 18f)
    val particleCount =
        when {
            micro -> 10
            kind == SpatialActionKind.TRIPLE_COMBO -> 22
            kind == SpatialActionKind.FAVORITE_HEART ||
                kind == SpatialActionKind.STAR_COLLECT -> 16
            else -> 14
        }

    Box(Modifier.requiredSize(canvasW, canvasH), contentAlignment = Alignment.Center) {
        // Layer 1: Wide luminous shockwaves, volumetric glow & radial speed rays
        Box(
            Modifier.requiredSize(canvasW, canvasH)
                .let { if (zBaseOffset > 0f) it.zOffset { zBaseOffset.dp.toPx() } else it },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.requiredSize(canvasW, canvasH)) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val maxR = size.minDimension * 0.42f
                val ringEase = 1f - (1f - p) * (1f - p) * (1f - p)
                val ringR = maxR * (0.16f + 0.84f * ringEase)
                val ringAlpha = ((1f - p) * 0.92f).coerceIn(0f, 1f)
                if (ringAlpha > 0.01f) {
                    // Rich volumetric radial bloom
                    drawCircle(
                        brush =
                            Brush.radialGradient(
                                colors =
                                    listOf(
                                        palette.glow.copy(alpha = ringAlpha * 0.46f),
                                        palette.primary.copy(alpha = ringAlpha * 0.18f),
                                        Color.Transparent,
                                    ),
                                center = c,
                                radius = ringR * 1.32f,
                            ),
                        radius = ringR * 1.32f,
                        center = c,
                    )
                    // Primary expanding shockwave ring
                    drawCircle(
                        color = palette.primary.copy(alpha = ringAlpha),
                        radius = ringR,
                        center = c,
                        style = Stroke(width = (3.6.dp.toPx() * (1f - 0.65f * p)).coerceAtLeast(0.8f)),
                    )
                    // Secondary delayed outer echo ring
                    val p2 = ((p - 0.10f) / 0.90f).coerceIn(0f, 1f)
                    if (p2 > 0f) {
                        val r2 = maxR * (0.20f + 0.92f * (1f - (1f - p2) * (1f - p2)))
                        val a2 = ((1f - p2) * 0.74f).coerceIn(0f, 1f)
                        drawCircle(
                            color = palette.secondary.copy(alpha = a2),
                            radius = r2,
                            center = c,
                            style = Stroke(width = (2.1.dp.toPx() * (1f - 0.55f * p2)).coerceAtLeast(0.6f)),
                        )
                    }
                    // Radial luminous speed rays for dramatic spatial punch
                    val rayCount = if (kind == SpatialActionKind.TRIPLE_COMBO) 16 else 12
                    val rayAlpha = ((1f - p * 1.25f) * 0.85f).coerceIn(0f, 1f)
                    if (rayAlpha > 0.02f) {
                        val innerRayR = maxR * (0.22f + 0.55f * ringEase)
                        val outerRayR = maxR * (0.42f + 0.62f * ringEase)
                        for (k in 0 until rayCount) {
                            val ang = (k.toDouble() / rayCount) * 2.0 * PI
                            val pStart = Offset(c.x + (cos(ang) * innerRayR).toFloat(), c.y + (sin(ang) * innerRayR).toFloat())
                            val pEnd = Offset(c.x + (cos(ang) * outerRayR).toFloat(), c.y + (sin(ang) * outerRayR).toFloat())
                            drawLine(
                                color = (if (k % 2 == 0) palette.primary else palette.secondary).copy(alpha = rayAlpha),
                                start = pStart,
                                end = pEnd,
                                strokeWidth = (2.2.dp.toPx() * (1f - 0.5f * p)).coerceAtLeast(0.8f),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            }
        }

        // Layer 2 (+20 dp further forward): Wide stereoscopic stars, diamonds & glowing bokeh orbs
        Box(
            Modifier.requiredSize(canvasW, canvasH)
                .zOffset { (zBaseOffset + 20f).dp.toPx() },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.requiredSize(canvasW, canvasH)) {
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                val maxR = size.minDimension * 0.44f
                for (idx in 0 until particleCount) {
                    val pose = computeSpatialParticlePose(p, idx, particleCount, maxR)
                    if (pose.alpha <= 0.02f) continue
                    val pos = Offset(c.x + pose.offsetXPx, c.y + pose.offsetYPx)
                    val col =
                        when (idx % 3) {
                            0 -> palette.primary
                            1 -> palette.secondary
                            else -> Color.White
                        }
                    val radPx = pose.radiusPx * density
                    if (pose.isStar) {
                        rotate(degrees = pose.rotationDeg, pivot = pos) {
                            val path =
                                Path().apply {
                                    val rOut = radPx * 1.45f
                                    val rIn = radPx * 0.36f
                                    for (k in 0 until 8) {
                                        val r = if (k % 2 == 0) rOut else rIn
                                        val a = k * (PI / 4.0)
                                        val px = pos.x + (cos(a) * r).toFloat()
                                        val py = pos.y + (sin(a) * r).toFloat()
                                        if (k == 0) moveTo(px, py) else lineTo(px, py)
                                    }
                                    close()
                                }
                            drawPath(path, color = col.copy(alpha = pose.alpha))
                        }
                    } else {
                        drawCircle(
                            color = col.copy(alpha = pose.alpha * 0.94f),
                            radius = radPx,
                            center = pos,
                        )
                    }
                }
            }
        }

        // Layer 3 (+28..42 dp forward): Hero floating 3D symbol inside a FULL-CANVAS zOffset layer
        // (CRITICAL: never apply translationY after zOffset on a small box — PICO Spatial Compose
        // clips zOffset layers to their own layout size!)
        if (heroIcon != null && kind != SpatialActionKind.COIN_GOLD) {
            val heroEase = sin(p.coerceIn(0f, 1f) * PI).toFloat()
            val heroLiftY = -(if (micro) 15f else if (compact) 30f else 54f) * (1f - (1f - p) * (1f - p))
            val heroZ = (if (micro) 10f else if (compact) 22f else 32f) * heroEase
            val heroScale =
                when {
                    p < 0.22f -> 0.55f + 1.05f * (p / 0.22f)
                    else -> (1.60f - 0.55f * ((p - 0.22f) / 0.78f)).coerceAtLeast(0.8f)
                }
            val heroAlpha =
                when {
                    p < 0.10f -> p / 0.10f
                    p > 0.62f -> ((1f - p) / 0.38f).coerceIn(0f, 1f)
                    else -> 1f
                }
            val heroRotY =
                when (kind) {
                    SpatialActionKind.STAR_COLLECT,
                    SpatialActionKind.TRIPLE_COMBO -> 360f * (1f - (1f - p) * (1f - p))
                    else -> 0f
                }
            val heroRotZ =
                when (kind) {
                    SpatialActionKind.LIKE_THUMB -> -16f * sin(p * PI * 1.4).toFloat() * (1f - p)
                    SpatialActionKind.FAVORITE_HEART -> 10f * sin(p * PI * 2.0).toFloat() * (1f - p)
                    else -> 0f
                }
            val iconSize = when {
                micro -> 18.dp
                compact -> 28.dp
                else -> 38.dp
            }
            Box(
                Modifier.requiredSize(canvasW, canvasH)
                    .zOffset { (zBaseOffset + 22f + heroZ).dp.toPx() },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.offset(y = heroLiftY.dp)
                        .requiredSize(iconSize * 2)
                        .graphicsLayer {
                            scaleX = heroScale
                            scaleY = heroScale
                            rotationY = heroRotY
                            rotationZ = heroRotZ
                            alpha = heroAlpha
                            cameraDistance = 12f * density
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(heroIcon, null, palette.primary, iconSize)
                }
            }
        }

        // Layer 4: Large gleaming 3D 720° Y-spinning golden coin toss inside a FULL-CANVAS zOffset layer
        if (kind == SpatialActionKind.COIN_GOLD || kind == SpatialActionKind.TRIPLE_COMBO) {
            val coins = if (kind == SpatialActionKind.COIN_GOLD) coinCount.coerceIn(1, 2) else 2
            val coinDp = if (compact) 28.dp else 38.dp
            for (cIdx in 0 until coins) {
                val subStart = cIdx * 0.14f
                val subP = ((p - subStart) / (1f - subStart)).coerceIn(0f, 1f)
                if (subP <= 0.001f || subP >= 0.999f) continue
                val coinPose =
                    computeSpatialCoinArc(
                        progress = subP,
                        peakYDp = if (compact) 44f else 78f,
                        peakZDp = if (compact) 30f else 48f,
                    )
                val spreadXDp =
                    if (coins == 1) 0f
                    else (if (cIdx == 0) -24f else 24f) * sin(subP * PI * 0.85).toFloat()
                Box(
                    Modifier.requiredSize(canvasW, canvasH)
                        .zOffset { (zBaseOffset + 18f + coinPose.zDp).dp.toPx() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.offset(x = spreadXDp.dp, y = coinPose.offsetYDp.dp)
                            .requiredSize(coinDp * 2)
                            .graphicsLayer {
                                rotationY = coinPose.rotationYDeg
                                scaleX = coinPose.scale
                                scaleY = coinPose.scale
                                alpha = coinPose.alpha
                                cameraDistance = 12f * density
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(Modifier.requiredSize(coinDp)) {
                            val r = size.minDimension * 0.46f
                            val center = Offset(size.width * 0.5f, size.height * 0.5f)
                            drawCircle(
                                brush =
                                    Brush.linearGradient(
                                        colors = listOf(Color(0xFFFFF8CC), Color(0xFFFFCA3A), Color(0xFFD68600)),
                                        start = Offset(0f, 0f),
                                        end = Offset(size.width, size.height),
                                    ),
                                radius = r,
                                center = center,
                            )
                            drawCircle(
                                color = Color(0xFFFFFCE6).copy(alpha = 0.92f),
                                radius = r,
                                center = center,
                                style = Stroke(width = 2.2.dp.toPx()),
                            )
                            drawCircle(
                                color = Color(0xFF9C5800).copy(alpha = 0.55f),
                                radius = r * 0.64f,
                                center = center,
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                            drawLine(
                                color = Color(0xFFFFFAD6),
                                start = Offset(center.x, center.y - r * 0.36f),
                                end = Offset(center.x, center.y + r * 0.36f),
                                strokeWidth = 2.4.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
            }
        }
    }
}
