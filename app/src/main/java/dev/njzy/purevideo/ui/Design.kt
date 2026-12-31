package dev.njzy.purevideo.ui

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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import com.pico.spatial.ui.foundation.layout.zOffset
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.SwitchDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.BasicSheet
import com.pico.spatial.ui.design.windows.SpatialPopup
import com.pico.spatial.ui.design.windows.popup.HorizontalPlacement
import com.pico.spatial.ui.design.windows.popup.VerticalPlacement
import com.pico.spatial.ui.design.windows.rememberSpatialPopupPositionProvider
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight

val icons = Icons.Rounded

object PVColors {
    // True Translucent Neutral Smoked Optical Glass (#030305 / #020204):
    // Pure neutral obsidian tint (zero slate-blue cast) calibrated for PICO OS 6's bright
    // Material.Regular hardware blur so ~26–41% of warm living-room light softly refracts
    // through without turning milky cement-grey, keeping white typography & ice-blue accents crisp.
    val windowBackdropTop = Color(0xAE030305)
    val windowBackdropMid = Color(0xB5020204)
    val windowBackdropBottom = Color(0xBC020203)
    val playerBackdrop = Color(0xFF050507)

    val windowGradient =
        Brush.verticalGradient(listOf(windowBackdropTop, windowBackdropMid, windowBackdropBottom))

    // Floating capsules, bottom playback bar & right wing over native Augment material (~29-34% pass-through)
    val obsidianGlassGradient =
        Brush.verticalGradient(listOf(Color(0xA6030305), Color(0xB4020204)))

    // Independent TopNavBar frosted islands over Modifier.backgroundMaterial(Material.Regular)
    val navIslandGradient =
        Brush.verticalGradient(listOf(Color(0xAD030305), Color(0xBA020204)))

    val obsidianOrbGradient =
        Brush.verticalGradient(listOf(Color(0xAD030305), Color(0xBA020204)))

    // Extra-airy Photon spatial glass for left danmaku bubble stream (~36-42% pass-through)
    val danmakuWingGradient =
        Brush.verticalGradient(listOf(Color(0x94030305), Color(0xA4020204)))

    // Modal forms & sheets: deep neutral smoked obsidian glass (never milky white) with crisp top specular rim
    val obsidianSheetGradient =
        Brush.verticalGradient(
            0.0f to Color(0xC2090B10),
            0.40f to Color(0xCE050609),
            1.0f to Color(0xD8030406),
        )

    val obsidianSheetTopSheen =
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.055f),
            0.18f to Color.White.copy(alpha = 0.012f),
            1.0f to Color.Transparent,
        )

    val obsidianSheetRim =
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.34f),
            0.35f to Color.White.copy(alpha = 0.14f),
            1.0f to Color.White.copy(alpha = 0.06f),
        )

    // Floating dropdown popover over ObsidianSheet: crisp single-layer deep smoked charcoal card
    val obsidianDropdownGradient =
        Brush.verticalGradient(
            0.0f to Color(0xE60F1117),
            0.45f to Color(0xEE090A0E),
            1.0f to Color(0xF4050609),
        )

    val obsidianDropdownRim =
        Brush.verticalGradient(
            0.0f to Color.White.copy(alpha = 0.32f),
            0.45f to Color.White.copy(alpha = 0.16f),
            1.0f to Color.White.copy(alpha = 0.09f),
        )

    // Buffering & skip HUD over raw video or browse surface (no double backgroundMaterial)
    val hudCapsuleGradient =
        Brush.verticalGradient(listOf(Color(0xBE050507), Color(0xCC030305)))

    val glassElevated = Color(0xAD030305)
    val surfaceSubtle = Color.White.copy(alpha = 0.08f)
    val surfaceSelected = Color.White.copy(alpha = 0.16f)

    val pillDefault = Color.White.copy(alpha = 0.11f)
    val pillSelected = Color.White.copy(alpha = 0.19f)
    val pillPrimaryBg = Color(0xF5F6F7FA)
    val pillPrimaryFg = Color(0xFF09090B)

    val borderHairline = Color.White.copy(alpha = 0.11f)
    val borderMedium = Color.White.copy(alpha = 0.19f)
    val divider = Color.White.copy(alpha = 0.11f)

    val textPrimary = Color.White.copy(alpha = 0.96f)
    val textSecondary = Color.White.copy(alpha = 0.72f)
    val textTertiary = Color.White.copy(alpha = 0.54f)
    val textMuted = Color.White.copy(alpha = 0.40f)

    val accent = Color(0xFF7AD2FF)
    val accentSoft = Color(0x267AD2FF)
    val gold = Color(0xFFF2C977)

    // Ultra-fine top-lit optical glass refraction rim (0.75.dp): white 28% -> 11% -> 5%
    val specularRim =
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.28f),
            0.35f to Color.White.copy(alpha = 0.11f),
            1f to Color.White.copy(alpha = 0.05f),
        )

    // Luminous crystal active-tab gradient & rim for TopNavBar
    val navTabActiveBg =
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.23f),
            1f to Color.White.copy(alpha = 0.13f),
        )

    val navTabActiveRim =
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.36f),
            1f to Color.White.copy(alpha = 0.14f),
        )

    val cardRim =
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.18f),
            1f to Color.White.copy(alpha = 0.05f),
        )

    val artPlaceholder =
        Brush.linearGradient(listOf(Color(0xFF141519), Color(0xFF0B0C0F)))
}

fun Modifier.round(r: Int = 24): Modifier = clip(RoundedCornerShape(r.dp))

/** Clickable modifier WITHOUT default harsh white spatialHoverEffect (paired with CustomHover + Group). */
@Composable
fun Modifier.silentClick(label: String? = null, on: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return this.let { m -> if (label != null) m.semantics { contentDescription = label } else m }
        .clickable(interactionSource = interaction, indication = null, onClick = on)
}

/**
 * Pure monochrome optical white spinner shared across buffering orb, modal connection states,
 * comment/danmaku loaders, and pagination footers.
 */
@Composable
fun CometSpinner(
    size: Dp = 26.dp,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = (size.value * 0.092f).coerceIn(1.8f, 2.6f).dp,
) {
    val transition = rememberInfiniteTransition(label = "cometSpinner")
    val angle by
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec =
                infiniteRepeatable(
                    animation = composeTween(durationMillis = 920, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
            label = "cometAngle",
        )
    Canvas(modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        drawCircle(
            color = Color.White.copy(alpha = 0.14f),
            style = Stroke(width = strokePx),
        )
        rotate(degrees = angle) {
            drawArc(
                brush =
                    Brush.sweepGradient(
                        0.00f to Color.White.copy(alpha = 0f),
                        0.20f to Color.White.copy(alpha = 0f),
                        0.62f to Color.White.copy(alpha = 0.35f),
                        0.94f to Color.White.copy(alpha = 0.96f),
                        1.00f to Color.White.copy(alpha = 0f),
                    ),
                startAngle = 60f,
                sweepAngle = 285f,
                useCenter = false,
                style = Stroke(width = strokePx, cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * Minimalist, strictly symmetric Apple/visionOS-grade spatial loading orb:
 * - Top: perfect 56×56 circular smoked glass orb with centered 26dp pure white optical spinner
 *   (`frosted = true` on playback screen for single-layer PICO OS 6 hardware frosted glass;
 *   `frosted = false` on browse window to preserve the single-layer rule).
 * - Bottom (optional): strictly centered single-line micro-pill shown ONLY for meaningful live data
 *   (e.g. real download throughput `384 KB/s` or concise reconnect status `重连 1/3`).
 */
@Composable
fun ObsidianBufferingCapsule(
    label: String = "",
    modifier: Modifier = Modifier,
    frosted: Boolean = false,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(56.dp)
                .let {
                    if (frosted) it.frostedGlassIsland(CircleShape, PVColors.navIslandGradient)
                    else it.obsidianGlass(CircleShape, PVColors.hudCapsuleGradient)
                },
            contentAlignment = Alignment.Center,
        ) {
            CometSpinner(size = 26.dp, strokeWidth = 2.4.dp)
        }
        if (label.isNotBlank()) {
            Box(
                Modifier.let {
                        if (frosted) it.frostedGlassIsland(CircleShape, PVColors.navIslandGradient)
                        else it.obsidianGlass(CircleShape, PVColors.hudCapsuleGradient)
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                PVText(
                    text = label,
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    color = Color.White.copy(alpha = 0.92f),
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Floating skip indicator capsule (`+10s` / `-10s`) with optional single-layer frosted glass. */
@Composable
fun ObsidianSkipCapsule(
    text: String,
    modifier: Modifier = Modifier,
    frosted: Boolean = false,
) {
    Box(
        modifier
            .let {
                if (frosted) it.frostedGlassIsland(CircleShape, PVColors.navIslandGradient)
                else it.obsidianGlass(CircleShape, PVColors.hudCapsuleGradient)
            }
            .padding(horizontal = 26.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        PVText(
            text,
            style =
                PicoTheme.typography.headlineLarge.copy(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
        )
    }
}

/** Refined CustomHover text tab for player settings drawer with generous >=44dp eye-gaze hit target. */
@Composable
fun ObsidianDrawerTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    horizontalPad: Dp = 8.dp,
    fontSizeSp: Float = 14f,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .heightIn(min = 44.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(label, onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.04f else 1f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                Modifier.matchParentSize()
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), shape)
            )
        }
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = if (selected) 0.12f else 0.20f))
                .border(0.9.dp, Color.White.copy(alpha = 0.36f), shape)
        )
        Column(
            Modifier.padding(horizontal = horizontalPad, vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PVText(
                label,
                modifier =
                    Modifier.spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (selected || it.isActive) 1f else 0.68f)
                        }
                    },
                style =
                    PicoTheme.typography.titleSmall.copy(
                        fontSize = fontSizeSp.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = Color.White,
            )
            Box(
                Modifier.width(18.dp)
                    .height(2.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) Color.White.copy(alpha = 0.92f)
                        else Color.Transparent
                    )
            )
        }
    }
}

/** Refined CustomHover capsule tab for TopNavBar & breadcrumbs (zero harsh white fog). */
@Composable
fun ObsidianNavTab(
    label: String,
    selected: Boolean,
    fontSizeSp: Float = 14f,
    horizontalPad: Dp = 16.dp,
    height: Dp = 38.dp,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(height)
            .spatialHoverEffectGroup(group)
            .silentClick(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .let {
                    if (selected)
                        it.background(PVColors.navTabActiveBg)
                            .border(BorderStroke(0.75.dp, PVColors.navTabActiveRim), CircleShape)
                    else it.background(Color.Transparent)
                }
        )
        if (!selected) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.11f))
            )
        }
        PVText(
            label,
            modifier =
                Modifier.padding(horizontal = horizontalPad)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (selected || it.isActive) 0.98f else 0.74f)
                        }
                    },
            style =
                PicoTheme.typography.titleSmall.copy(
                    fontSize = fontSizeSp.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = Color.White,
        )
    }
}

fun Modifier.obsidianWindow(cornerRadius: Dp = 32.dp): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return clip(shape)
        .background(PVColors.windowGradient)
        .border(BorderStroke(0.75.dp, PVColors.specularRim), shape)
}

fun Modifier.obsidianGlass(
    shape: Shape = RoundedCornerShape(26.dp),
    brush: Brush = PVColors.obsidianGlassGradient,
): Modifier =
    clip(shape)
        .background(brush)
        .border(BorderStroke(0.75.dp, PVColors.specularRim), shape)

fun Modifier.obsidianAugment(
    cornerRadius: Dp,
    brush: Brush = PVColors.obsidianGlassGradient,
): Modifier {
    val shape = RoundedCornerShape(cornerRadius)
    return clip(shape)
        .background(brush)
        .border(BorderStroke(0.75.dp, PVColors.specularRim), shape)
}

/**
 * Independent floating hardware frosted-glass island — strictly for multi-island Augments
 * with `enableMaterialBackground = false` so air gaps stay 100% transparent while each island
 * renders true single-layer PICO OS 6 Gaussian blur.
 */
fun Modifier.frostedGlassIsland(
    shape: Shape = CircleShape,
    brush: Brush = PVColors.navIslandGradient,
    style: Material = Material.Regular,
    highlight: MaterialHighlight = MaterialHighlight.Automatic,
): Modifier =
    clip(shape)
        .backgroundMaterial(enable = true, style = style, highlight = highlight)
        .background(brush)
        .border(BorderStroke(0.75.dp, PVColors.specularRim), shape)

/** Unified Spatial Crystal Glass Modal Sheet built on PICO BasicSheet with 3D specular depth. */
@Composable
fun ObsidianSheet(
    title: String,
    onDismissRequest: () -> Unit,
    width: Dp = 472.dp,
    onBack: (() -> Unit)? = null,
    headerContent: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetShape = RoundedCornerShape(28.dp)
    BasicSheet(onDismissRequest = onDismissRequest, cornerRadius = 28.dp) {
        AttachKeyboardShortcutWindowBridge()
        Box(
            Modifier.width(width)
                .onPreviewKeyEvent { keyEvent ->
                    val native = keyEvent.nativeKeyEvent
                    if (
                        native.keyCode == ShortcutKeyCodes.ESCAPE &&
                            native.action == android.view.KeyEvent.ACTION_DOWN &&
                            native.repeatCount == 0
                    ) {
                        if (onBack != null) onBack() else onDismissRequest()
                        true
                    } else {
                        false
                    }
                }
                .clip(sheetShape)
                .backgroundMaterial(enable = true, style = Material.Regular, highlight = MaterialHighlight.Automatic)
                .background(PVColors.obsidianSheetGradient)
                .background(PVColors.obsidianSheetTopSheen)
                .border(BorderStroke(0.85.dp, PVColors.obsidianSheetRim), sheetShape)
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .zOffset { 8.dp.toPx() }
                    .padding(horizontal = 24.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 34.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (onBack != null) {
                        GlassIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            label = "返回上一级",
                            modifier = Modifier.align(Alignment.CenterStart),
                            size = 34.dp,
                            iconSize = 16.dp,
                        ) {
                            onBack()
                        }
                    }
                    if (headerContent != null) {
                        headerContent()
                    } else {
                        PVText(
                            title,
                            modifier =
                                if (onBack != null) {
                                    Modifier.align(Alignment.Center).padding(horizontal = 44.dp)
                                } else {
                                    Modifier.padding(end = 44.dp)
                                },
                            style =
                                PicoTheme.typography.headlineMedium.copy(
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                ),
                        )
                    }
                    GlassIconButton(
                        icon = Icons.Rounded.Close,
                        label = "关闭",
                        modifier = Modifier.align(Alignment.CenterEnd),
                        size = 34.dp,
                        iconSize = 16.dp,
                    ) {
                        onDismissRequest()
                    }
                }
                HairlineHorizontalDivider()
                content()
            }
        }
    }
}

@Composable
fun PVText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = PicoTheme.typography.bodyLarge,
    color: Color = PVColors.textPrimary,
    maxLines: Int = 1,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
    )
}

@Composable
fun HeroTitleText(text: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    Text(
        text = text,
        modifier = modifier,
        color = PVColors.textPrimary,
        style =
            PicoTheme.typography.displaySmall.copy(
                fontSize = 35.sp,
                lineHeight = 43.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.6).sp,
                shadow = Shadow(Color.Black.copy(alpha = 0.65f), Offset(0f, 3f), 14f),
            ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Glyph(
    v: ImageVector,
    label: String? = null,
    color: Color = PVColors.textPrimary,
    size: Dp = 20.dp,
) {
    Image(v, label, Modifier.size(size), colorFilter = ColorFilter.tint(color))
}

@Composable
fun Pill(
    name: String,
    icon: ImageVector? = null,
    trailing: ImageVector? = null,
    white: Boolean = false,
    selected: Boolean = false,
    compact: Boolean = false,
    m: Modifier = Modifier,
    go: () -> Unit,
) {
    val fg = if (white) PVColors.pillPrimaryFg else PVColors.textPrimary
    val bg =
        when {
            white -> PVColors.pillPrimaryBg
            selected -> PVColors.pillSelected
            else -> PVColors.pillDefault
        }
    val shape = CircleShape
    val border =
        when {
            white -> BorderStroke(0.dp, Color.Transparent)
            selected -> BorderStroke(0.75.dp, PVColors.borderMedium)
            else -> BorderStroke(0.5.dp, PVColors.borderHairline)
        }
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        m.height(if (compact) 38.dp else 44.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(name.ifBlank { null }, go)
            .spatialHoverEffect {
                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) (if (white) 1.035f else 1.02f) else 1f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(bg)
                .let { if (!white) it.border(border, shape) else it }
        )
        if (!white) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.11f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.24f), shape)
            )
        }
        Row(
            Modifier.padding(horizontal = if (compact) 14.dp else 20.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { Glyph(it, color = fg, size = if (compact) 17.dp else 19.dp) }
            if (name.isNotBlank()) {
                PVText(
                    name,
                    style =
                        if (compact) PicoTheme.typography.labelLarge.copy(fontSize = 13.5.sp)
                        else
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = 14.5.sp,
                                fontWeight = if (white || selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                    color = fg,
                )
            }
            trailing?.let { Glyph(it, color = fg.copy(alpha = 0.72f), size = 16.dp) }
        }
    }
}

@Composable
fun GlassIconButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 19.dp,
    primary: Boolean = false,
    active: Boolean = false,
    subtle: Boolean = false,
    enabled: Boolean = true,
    iconColor: Color? = null,
    onClick: () -> Unit,
) {
    val bg =
        when {
            !enabled -> Color.Transparent
            primary -> Color.White
            active -> PVColors.surfaceSelected
            subtle -> Color.Transparent
            else -> PVColors.surfaceSubtle
        }
    val fg =
        (iconColor
            ?: when {
                primary -> PVColors.pillPrimaryFg
                active -> Color.White
                subtle -> Color.White.copy(alpha = 0.84f)
                else -> PVColors.textPrimary
            })
            .let { if (enabled) it else it.copy(alpha = 0.28f) }
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        modifier
            .size(size)
            .let { base ->
                if (!enabled) base
                else
                    base.spatialHoverEffectGroup(group)
                        .silentClick(label, onClick)
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                                scale(if (it.isActive) (if (primary) 1.06f else 1.04f) else 1f)
                            }
                        }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(bg)
                .let {
                    if (!enabled) it
                    else if (active) it.border(0.5.dp, PVColors.borderMedium, CircleShape)
                    else if (!primary && !subtle) it.border(0.5.dp, PVColors.borderHairline, CircleShape)
                    else it
                }
        )
        if (!primary && enabled) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.17f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
            )
        }
        Glyph(icon, label, fg, iconSize)
    }
}

/** Editorial small-caps section title directly on obsidian glass — ZERO nested grey cards. */
@Composable
fun ObsidianSectionHeader(title: String, modifier: Modifier = Modifier) {
    PVText(
        title,
        modifier = modifier.padding(top = 2.dp),
        style =
            PicoTheme.typography.labelMedium.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.5.sp,
            ),
        color = Color.White.copy(alpha = 0.48f),
    )
}

/**
 * VisionOS-grade single recessed segmented control track.
 * Replaces clusters of disconnected floating grey pills with one crisp unified selector.
 */
@Composable
fun ObsidianSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val segShape = RoundedCornerShape(8.dp)
            val group = remember { SpatialHoverEffectGroup.obtain() }
            Box(
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .spatialHoverEffectGroup(group)
                    .clip(segShape)
                    .silentClick(label) { onSelect(idx) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(segShape)
                        .background(if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                        .let {
                            if (selected)
                                it.border(0.75.dp, Color.White.copy(alpha = 0.24f), segShape)
                            else it
                        }
                )
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(segShape)
                        .background(Color.White.copy(alpha = if (selected) 0.10f else 0.16f))
                        .border(
                            0.75.dp,
                            Color.White.copy(alpha = if (selected) 0.34f else 0.28f),
                            segShape,
                        )
                )
                PVText(
                    label,
                    modifier =
                        Modifier.padding(horizontal = 4.dp)
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                    alpha(if (selected || it.isActive) 1f else 0.66f)
                                }
                            },
                    style =
                        PicoTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Frameless clean single-line selectable option row for tracks, titles, and chapters. */
@Composable
fun ObsidianOptionRow(
    title: String,
    selected: Boolean = false,
    subtitle: String? = null,
    leading: String? = null,
    onClick: () -> Unit,
) {
    val rowShape = RoundedCornerShape(12.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 46.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(title, onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(rowShape)
                .background(if (selected) Color.White.copy(alpha = 0.13f) else Color.Transparent)
                .let {
                    if (selected) it.border(0.75.dp, Color.White.copy(alpha = 0.22f), rowShape)
                    else it
                }
        )
        // Consistent eye-gaze lock-on highlight regardless of selected state
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(rowShape)
                .background(Color.White.copy(alpha = if (selected) 0.09f else 0.17f))
                .border(1.dp, Color.White.copy(alpha = 0.34f), rowShape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!leading.isNullOrBlank()) {
                PVText(
                    leading,
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (selected) PVColors.accent else PVColors.textTertiary,
                    modifier = Modifier.widthIn(min = 44.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PVText(
                    title,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    color = if (selected) Color.White else PVColors.textPrimary.copy(alpha = 0.90f),
                    maxLines = 2,
                )
                if (!subtitle.isNullOrBlank()) {
                    PVText(
                        subtitle,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }
            }
            if (selected) {
                Glyph(Icons.Rounded.Check, color = Color.White, size = 16.dp)
            }
        }
    }
}

@Composable
fun SettingToggleRow(
    title: String,
    checked: Boolean,
    subtitle: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    val rowShape = RoundedCornerShape(12.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 46.dp)
            .spatialHoverEffectGroup(group)
            .clip(rowShape)
            .silentClick(null) { onCheckedChange(!checked) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(rowShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), rowShape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PVText(
                    title,
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                    color = PVColors.textPrimary,
                )
                if (!subtitle.isNullOrBlank()) {
                    PVText(
                        subtitle,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.semantics { contentDescription = title },
                colors =
                    SwitchDefaults.switchColors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = Color(0xFF3E9EE8),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.88f),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                    ),
            )
        }
    }
}

data class ObsidianDropdownOption<T>(
    val value: T,
    val triggerLabel: String,
    val menuLabel: String = triggerLabel,
    val subtitle: String? = null,
)

/**
 * Reusable spatial dropdown trigger + floating smoked-glass menu (`SpatialPopup` on Level23).
 * Renders safely inside `ObsidianSheet` (`BasicSheet` / `Dialog` window) without parent clipping
 * or milky default material, with >= 42 dp eye-gaze-friendly items and clean Esc/outside dismiss.
 */
@Composable
fun <T> ObsidianDropdownSelect(
    options: List<ObsidianDropdownOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "下拉选择",
    menuWidth: Dp = 184.dp,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
) {
    val selectedOption = options.firstOrNull { it.value == selectedValue } ?: options.firstOrNull()
    val currentLabel = selectedOption?.triggerLabel.orEmpty()
    val triggerShape = CircleShape
    val triggerGroup = remember { SpatialHoverEffectGroup.obtain() }
    val chevronRotation by
        animateFloatAsState(
            targetValue = if (expanded) 180f else 0f,
            animationSpec = composeTween(durationMillis = 180, easing = FastOutSlowInEasing),
            label = "obsidianDropdownChevron",
        )
    Box(modifier = modifier, contentAlignment = Alignment.CenterEnd) {
        Box(
            Modifier.height(36.dp)
                .widthIn(min = 84.dp)
                .spatialHoverEffectGroup(triggerGroup)
                .silentClick("$contentDescription：$currentLabel") { onExpandedChange(!expanded) }
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.03f else 1f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.matchParentSize()
                    .clip(triggerShape)
                    .background(
                        if (expanded) Color.White.copy(alpha = 0.19f)
                        else Color.White.copy(alpha = 0.11f)
                    )
                    .border(
                        0.75.dp,
                        Color.White.copy(alpha = if (expanded) 0.30f else 0.16f),
                        triggerShape,
                    )
            )
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(triggerShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(0.9.dp, Color.White.copy(alpha = 0.32f), triggerShape)
            )
            Row(
                Modifier.padding(start = 13.dp, end = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PVText(
                    currentLabel,
                    style =
                        PicoTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = PVColors.textPrimary,
                )
                Box(Modifier.graphicsLayer { rotationZ = chevronRotation }) {
                    Glyph(
                        Icons.Rounded.KeyboardArrowDown,
                        color = PVColors.textSecondary,
                        size = 16.dp,
                    )
                }
            }
        }

        if (expanded) {
            val positionProvider =
                rememberSpatialPopupPositionProvider(
                    horizontalPlacement = HorizontalPlacement.alignEnd(),
                    verticalPlacement = VerticalPlacement.below(6.dp),
                )
            val menuShape = RoundedCornerShape(18.dp)
            SpatialPopup(
                onDismissRequest = { onExpandedChange(false) },
                popupPositionProvider = positionProvider,
                cornerRadius = 18.dp,
                defaultMinWidth = menuWidth,
                defaultMinHeight = 0.dp,
                disableMaterialBackground = true,
                properties =
                    PopupProperties(
                        focusable = true,
                        dismissOnBackPress = true,
                        dismissOnClickOutside = true,
                        clippingEnabled = false,
                    ),
            ) {
                Column(
                    Modifier.width(menuWidth)
                        .onPreviewKeyEvent { keyEvent ->
                            val native = keyEvent.nativeKeyEvent
                            if (
                                native.keyCode == ShortcutKeyCodes.ESCAPE &&
                                    native.action == android.view.KeyEvent.ACTION_DOWN &&
                                    native.repeatCount == 0
                            ) {
                                onExpandedChange(false)
                                true
                            } else {
                                false
                            }
                        }
                        .shadow(elevation = 18.dp, shape = menuShape, clip = false)
                        .clip(menuShape)
                        .backgroundMaterial(
                            enable = true,
                            style = Material.Regular,
                            highlight = MaterialHighlight.Automatic,
                        )
                        .background(PVColors.obsidianDropdownGradient)
                        .background(PVColors.obsidianSheetTopSheen)
                        .border(BorderStroke(1.dp, PVColors.obsidianDropdownRim), menuShape)
                        .padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    options.forEach { option ->
                        ObsidianDropdownMenuItem(
                            label = option.menuLabel,
                            subtitle = option.subtitle,
                            selected = option.value == selectedValue,
                        ) {
                            onExpandedChange(false)
                            if (option.value != selectedValue) {
                                onSelect(option.value)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun <T> ObsidianDropdownSelect(
    options: List<ObsidianDropdownOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "下拉选择",
    menuWidth: Dp = 184.dp,
) {
    var expanded by remember { mutableStateOf(false) }
    ObsidianDropdownSelect(
        options = options,
        selectedValue = selectedValue,
        onSelect = onSelect,
        modifier = modifier,
        contentDescription = contentDescription,
        menuWidth = menuWidth,
        expanded = expanded,
        onExpandedChange = { expanded = it },
    )
}

@Composable
private fun ObsidianDropdownMenuItem(
    label: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val itemShape = RoundedCornerShape(12.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 42.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(label, onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(itemShape)
                .background(if (selected) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                .let {
                    if (selected) it.border(0.75.dp, Color.White.copy(alpha = 0.22f), itemShape)
                    else it
                }
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(itemShape)
                .background(Color.White.copy(alpha = if (selected) 0.10f else 0.18f))
                .border(0.9.dp, Color.White.copy(alpha = 0.34f), itemShape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                PVText(
                    label,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    color = if (selected) Color.White else PVColors.textPrimary.copy(alpha = 0.88f),
                )
                if (!subtitle.isNullOrBlank()) {
                    PVText(
                        subtitle,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = PVColors.textTertiary,
                    )
                }
            }
            if (selected) {
                Glyph(Icons.Rounded.Check, color = Color.White, size = 16.dp)
            }
        }
    }
}

/** Settings row pairing a title + subtitle with a right-aligned [ObsidianDropdownSelect]. */
@Composable
fun <T> ObsidianDropdownRow(
    title: String,
    options: List<ObsidianDropdownOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    menuWidth: Dp = 184.dp,
) {
    var expanded by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(12.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(null) { expanded = !expanded },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(rowShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), rowShape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                Modifier.weight(1f).padding(end = 14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PVText(
                    title,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = PVColors.textPrimary,
                )
                if (!subtitle.isNullOrBlank()) {
                    PVText(
                        subtitle,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }
            }
            ObsidianDropdownSelect(
                options = options,
                selectedValue = selectedValue,
                onSelect = onSelect,
                contentDescription = title,
                menuWidth = menuWidth,
                expanded = expanded,
                onExpandedChange = { expanded = it },
            )
        }
    }
}

/** Pure JVM directional gesture arbiter separating horizontal slider drags from vertical parent scrolling. */
enum class SliderDragDecision {
    UNDECIDED,
    HORIZONTAL_SLIDER,
    VERTICAL_SCROLL,
}

class SliderDragArbiter(
    private val downX: Float,
    private val downY: Float,
    touchSlopPx: Float,
) {
    private val slopPx: Float = touchSlopPx.coerceAtLeast(1f)
    var decision: SliderDragDecision = SliderDragDecision.UNDECIDED
        private set
    var isTapValid: Boolean = true
        private set

    fun onMove(x: Float, y: Float): SliderDragDecision {
        if (decision != SliderDragDecision.UNDECIDED) return decision
        if (!x.isFinite() || !y.isFinite()) return decision
        val dx = kotlin.math.abs(x - downX)
        val dy = kotlin.math.abs(y - downY)
        if (dx > slopPx || dy > slopPx) {
            isTapValid = false
            decision =
                if (dx > dy) SliderDragDecision.HORIZONTAL_SLIDER
                else SliderDragDecision.VERTICAL_SCROLL
        }
        return decision
    }

    fun shouldCommitTapOnRelease(wasConsumed: Boolean): Boolean =
        !wasConsumed && decision == SliderDragDecision.UNDECIDED && isTapValid
}

/** Pure pixel-to-value mapper shared by all eye-tracking-friendly spatial slider rails. */
fun mapRailXToRangeValue(
    xPx: Float,
    widthPx: Int,
    padPx: Float,
    rangeStart: Float,
    rangeEnd: Float,
): Float {
    if (!xPx.isFinite() || widthPx <= 0 || rangeEnd <= rangeStart) return rangeStart
    val span = (widthPx - padPx * 2f).coerceAtLeast(1f)
    val frac = ((xPx - padPx) / span).coerceIn(0f, 1f)
    return (rangeStart + frac * (rangeEnd - rangeStart)).coerceIn(rangeStart, rangeEnd)
}

/**
 * Eye-tracking-friendly spatial interactive slider rail (used by BOTH the Volume popover and
 * every SettingSliderRow in the right settings drawer):
 * - Generous 38–44dp vertical gaze target with unified `spatialHoverEffect` brightening feedback
 * - Tap ANYWHERE along the rail to jump immediately on release (immune to release-frame jitter)
 * - Directional drag arbitration: only explicit horizontal drags (`|dx| > |dy|` past `touchSlop`)
 *   capture pointer events; vertical drags yield immediately to parent `verticalScroll`/`LazyColumn`.
 */
@Composable
fun SpatialEyeSliderRail(
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    hitHeight: Dp = 38.dp,
    label: String = "调节滑块",
    accentColor: Color = Color.White.copy(alpha = 0.92f),
) {
    val density = LocalDensity.current
    val start = range.start
    val end = range.endInclusive
    val spanVal = (end - start).coerceAtLeast(1e-5f)
    val fraction = ((value - start) / spanVal).coerceIn(0f, 1f)
    val liveOnChange by rememberUpdatedState(onValueChange)
    val liveStart by rememberUpdatedState(start)
    val liveEnd by rememberUpdatedState(end)
    var dragging by remember { mutableStateOf(false) }
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val railShape = RoundedCornerShape(12.dp)

    BoxWithConstraints(
        modifier =
            modifier
                .height(hitHeight)
                .spatialHoverEffectGroup(hoverGroup)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1)
        val padPx = with(density) { 12.dp.toPx() }
        val grabRadiusPx = with(density) { 24.dp.toPx() }
        val trackSpanPx = (widthPx - padPx * 2f).coerceAtLeast(1f)
        val thumbX = padPx + trackSpanPx * fraction
        val thumbLeft = (thumbX - grabRadiusPx).roundToInt().coerceIn(0, widthPx)
        val thumbRight = (thumbX + grabRadiusPx).roundToInt().coerceIn(thumbLeft, widthPx)

        // Luminous whole-rail hover capsule aligned with ObsidianOptionRow & SettingToggleRow
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect { ctx ->
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (ctx.isActive || dragging) 1f else 0f)
                    }
                }
                .clip(railShape)
                .background(Color.White.copy(alpha = 0.16f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), railShape)
        )

        // Interactive rail gesture + slim optical track & independent eye-tracked thumb
        Box(
            Modifier.fillMaxWidth()
                .height(hitHeight)
                .pointerInput(widthPx, padPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        val arbiter =
                            SliderDragArbiter(
                                downX = down.position.x,
                                downY = down.position.y,
                                touchSlopPx = viewConfiguration.touchSlop,
                            )
                        var lastVal = Float.NaN
                        try {
                            while (true) {
                                val ch =
                                    awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                        ?: break
                                if (!ch.pressed) {
                                    // Tap commit: use down.position.x (immune to PICO pinch-release snap)
                                    if (arbiter.shouldCommitTapOnRelease(ch.isConsumed)) {
                                        ch.consume()
                                        val tapVal =
                                            mapRailXToRangeValue(
                                                down.position.x,
                                                widthPx,
                                                padPx,
                                                liveStart,
                                                liveEnd,
                                            )
                                        liveOnChange(tapVal)
                                    } else if (arbiter.decision == SliderDragDecision.HORIZONTAL_SLIDER) {
                                        ch.consume()
                                    }
                                    break
                                }
                                if (ch.isConsumed) break
                                when (arbiter.onMove(ch.position.x, ch.position.y)) {
                                    SliderDragDecision.VERTICAL_SCROLL -> {
                                        // Yield immediately to parent verticalScroll / LazyColumn
                                        break
                                    }
                                    SliderDragDecision.HORIZONTAL_SLIDER -> {
                                        ch.consume()
                                        dragging = true
                                        if (ch.position.x.isFinite()) {
                                            val nextVal =
                                                mapRailXToRangeValue(
                                                    ch.position.x,
                                                    widthPx,
                                                    padPx,
                                                    liveStart,
                                                    liveEnd,
                                                )
                                            if (lastVal.isNaN() || kotlin.math.abs(nextVal - lastVal) > 1e-4f) {
                                                lastVal = nextVal
                                                liveOnChange(nextVal)
                                            }
                                        }
                                    }
                                    SliderDragDecision.UNDECIDED -> Unit
                                }
                            }
                        } finally {
                            dragging = false
                        }
                    }
                }
        ) {
            Canvas(Modifier.matchParentSize()) {
                val cy = center.y
                val trackH = if (dragging) 5.4.dp.toPx() else 4.2.dp.toPx()
                val startX = padPx
                val endX = padPx + trackSpanPx
                drawLine(
                    color = Color.White.copy(alpha = 0.22f),
                    start = Offset(startX, cy),
                    end = Offset(endX, cy),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
                if (fraction > 0.001f) {
                    drawLine(
                        color = accentColor,
                        start = Offset(startX, cy),
                        end = Offset(thumbX, cy),
                        strokeWidth = trackH,
                        cap = StrokeCap.Round,
                    )
                }
            }

            // Independent ±24dp eye-gaze thumb target (mirrors proven SpatialTimelineRail behavior)
            val pivotX =
                if (thumbRight > thumbLeft) ((thumbX - thumbLeft) / (thumbRight - thumbLeft)).coerceIn(0f, 1f)
                else 0.5f
            Canvas(
                Modifier.absoluteOffset { IntOffset(thumbLeft, 0) }
                    .size(with(density) { (thumbRight - thumbLeft).toDp() }, hitHeight)
                    .spatialHoverEffect { ctx ->
                        animation(tween(durationMillis = 120, easing = FastOutSlowInEasing)) {
                            scale(
                                if (ctx.isActive || dragging) 1.38f else 1f,
                                TransformOrigin(pivotX, 0.5f),
                            )
                        }
                    }
            ) {
                val cx = thumbX - thumbLeft
                if (dragging) {
                    drawCircle(
                        color = Color.White.copy(alpha = 0.24f),
                        radius = 11.dp.toPx(),
                        center = Offset(cx, center.y),
                    )
                }
                drawCircle(
                    color = Color.White,
                    radius = (if (dragging) 7.0f else 5.8f).dp.toPx(),
                    center = Offset(cx, center.y),
                )
            }
        }
    }
}

@Composable
fun SettingSliderRow(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float> = 0f..1f,
    resetLabel: String? = null,
    onReset: (() -> Unit)? = null,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PVText(
                label,
                style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                color = PVColors.textPrimary.copy(alpha = 0.88f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!resetLabel.isNullOrBlank() && onReset != null) {
                    Box(
                        Modifier.clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .silentClick(resetLabel, onReset)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            resetLabel,
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = PVColors.accent,
                        )
                    }
                }
                PVText(
                    valueText,
                    style =
                        PicoTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    color = PVColors.textSecondary,
                )
            }
        }
        SpatialEyeSliderRail(
            value = value,
            range = range,
            onValueChange = onValueChange,
            hitHeight = 38.dp,
            label = label,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun DiagnosticRow(label: String, value: String, accent: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        PVText(
            label,
            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = PVColors.textTertiary,
            modifier = Modifier.padding(end = 14.dp),
        )
        PVText(
            value,
            style =
                PicoTheme.typography.bodySmall.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
            color = if (accent) PVColors.accent else PVColors.textPrimary.copy(alpha = 0.92f),
            maxLines = 3,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun HairlineHorizontalDivider(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(PVColors.divider))
}

/**
 * Marks a purely visual PICO OS 6 `Augment` (e.g. behind-screen Photon ambient glow halo or
 * scrub-time preview lane) as `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE` on its host `PopupLayout`
 * window so Android's `InputDispatcher` sets `touchableRegion = <empty>` and eye-gaze / pointer
 * rays pass cleanly through to interactive side wings and controls.
 */
@Composable
fun MakeAugmentNonTouchable(tag: String = "Augment") {
    val view = androidx.compose.ui.platform.LocalView.current
    val applyFlags: () -> Unit = {
        runCatching {
            val root = view.rootView
            val wm =
                root.context.getSystemService(android.content.Context.WINDOW_SERVICE)
                    as? android.view.WindowManager
            val lp = root.layoutParams as? android.view.WindowManager.LayoutParams
            if (wm != null && lp != null) {
                val targetFlags =
                    lp.flags or
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                if (lp.flags != targetFlags) {
                    lp.flags = targetFlags
                    if (root.isAttachedToWindow) {
                        wm.updateViewLayout(root, lp)
                    }
                    android.util.Log.i(
                        "PureVideoWindow",
                        "MakeAugmentNonTouchable($tag): applied FLAG_NOT_TOUCHABLE (flags=0x${targetFlags.toString(16)})",
                    )
                }
            }
        }
    }
    androidx.compose.runtime.SideEffect { applyFlags() }
    androidx.compose.runtime.DisposableEffect(view) {
        applyFlags()
        val root = view.rootView
        val layoutListener =
            android.view.ViewTreeObserver.OnGlobalLayoutListener { applyFlags() }
        val attachListener =
            object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: android.view.View) = applyFlags()
                override fun onViewDetachedFromWindow(v: android.view.View) = Unit
            }
        root.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
        root.addOnAttachStateChangeListener(attachListener)
        onDispose {
            runCatching { root.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener) }
            runCatching { root.removeOnAttachStateChangeListener(attachListener) }
        }
    }
}
