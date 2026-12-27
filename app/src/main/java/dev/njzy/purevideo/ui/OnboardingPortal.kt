package dev.njzy.purevideo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.layout.zOffset
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Data-Driven Extensible Source Portal Registry (Ready for Future JS Plugins)
// ---------------------------------------------------------------------------

enum class PortalEntryAction {
    OPEN_SHEET,
    PICK_LOCAL_DIR,
    PLUGIN_CUSTOM,
}

data class SourcePortalItem(
    val id: String,
    val kind: Kind,
    val title: String,
    val subtitle: String,
    val accentTint: Long,
    val ctaLabel: String,
    val isPlugin: Boolean = false,
    val action: PortalEntryAction = PortalEntryAction.OPEN_SHEET,
    val sheetName: String = "",
    val coverBadge: String = "",
)

const val DEFAULT_PORTAL_CENTER_ID = "builtin:emby"
const val DEFAULT_PORTAL_CENTER_INDEX = 3

val BUILT_IN_SOURCE_PORTAL_ITEMS: List<SourcePortalItem> =
    listOf(
        SourcePortalItem(
            id = "builtin:local",
            kind = Kind.LOCAL,
            title = "本机目录",
            subtitle = "头显本地影片与 ISO",
            accentTint = 0xFFE5A952L,
            ctaLabel = "选择目录",
            isPlugin = false,
            action = PortalEntryAction.PICK_LOCAL_DIR,
            sheetName = "",
            coverBadge = "LOCAL",
        ),
        SourcePortalItem(
            id = "builtin:smb",
            kind = Kind.SMB,
            title = "SMB 共享",
            subtitle = "NAS · 3D 蓝光原盘",
            accentTint = 0xFF4C9AFFL,
            ctaLabel = "连接片库",
            isPlugin = false,
            action = PortalEntryAction.OPEN_SHEET,
            sheetName = "SMB",
            coverBadge = "3D ISO",
        ),
        SourcePortalItem(
            id = "builtin:bili",
            kind = Kind.BILI,
            title = "哔哩哔哩",
            subtitle = "4K 番剧 · 空间弹幕",
            accentTint = 0xFFFB7299L,
            ctaLabel = "扫码登录",
            isPlugin = false,
            action = PortalEntryAction.OPEN_SHEET,
            sheetName = "扫码登录",
            coverBadge = "4K 弹幕",
        ),
        SourcePortalItem(
            id = "builtin:emby",
            kind = Kind.EMBY,
            title = "Emby",
            subtitle = "海报墙 · 多版本 · 4K HDR",
            accentTint = 0xFF52B54BL,
            ctaLabel = "连接片库",
            isPlugin = false,
            action = PortalEntryAction.OPEN_SHEET,
            sheetName = "Emby",
            coverBadge = "4K HDR",
        ),
        SourcePortalItem(
            id = "builtin:jellyfin",
            kind = Kind.JELLYFIN,
            title = "Jellyfin",
            subtitle = "开源直连 · 原画播放",
            accentTint = 0xFF7B61FFL,
            ctaLabel = "连接片库",
            isPlugin = false,
            action = PortalEntryAction.OPEN_SHEET,
            sheetName = "Jellyfin",
            coverBadge = "DIRECT",
        ),
        SourcePortalItem(
            id = "builtin:dav",
            kind = Kind.DAV,
            title = "WebDAV",
            subtitle = "网盘挂载 · 远程影音",
            accentTint = 0xFF38BDF8L,
            ctaLabel = "连接片库",
            isPlugin = false,
            action = PortalEntryAction.OPEN_SHEET,
            sheetName = "WebDAV",
            coverBadge = "CLOUD",
        ),
    )

fun buildSourcePortalItems(
    extraPlugins: List<SourcePortalItem> = emptyList(),
): List<SourcePortalItem> =
    if (extraPlugins.isEmpty()) BUILT_IN_SOURCE_PORTAL_ITEMS
    else (BUILT_IN_SOURCE_PORTAL_ITEMS + extraPlugins).distinctBy { it.id }

fun resolveDefaultPortalFocusIndex(
    items: List<SourcePortalItem> = BUILT_IN_SOURCE_PORTAL_ITEMS,
    lastFocusedId: String = "",
): Int {
    if (items.isEmpty()) return 0
    if (lastFocusedId.isNotBlank()) {
        val savedIdx = items.indexOfFirst { it.id == lastFocusedId }
        if (savedIdx >= 0) return savedIdx
    }
    val embyIdx = items.indexOfFirst { it.id == DEFAULT_PORTAL_CENTER_ID }
    if (embyIdx >= 0) return embyIdx
    return (items.size / 2).coerceIn(0, items.lastIndex)
}

// ---------------------------------------------------------------------------
// Trigger Modes, Gating, Transition Phases & Routing (Pure JVM Testable)
// ---------------------------------------------------------------------------

enum class OnboardingPortalMode {
    FIRST_LAUNCH,
    ADD_SOURCE,
}

enum class PortalTransitionPhase {
    INACTIVE,
    ENTERING_FROM_LIB,
    PORTAL_ACTIVE,
    EXITING_TO_LIB,
}

const val PORTAL_LIBRARY_FADE_OUT_MS = 180L
const val PORTAL_EXIT_CONTRACT_MS = 200L
const val PORTAL_LIBRARY_REVEAL_MS = 240L

/**
 * First-launch onboarding auto-opens ONLY when the user has zero persisted non-OFFLINE sources
 * and has not already dismissed onboarding. Existing users are never disrupted.
 */
fun shouldAutoOpenOnboardingPortal(
    savedSources: List<SourceInstance>,
    onboardingDismissed: Boolean,
): Boolean {
    if (onboardingDismissed) return false
    return savedSources.none { it.kind != Kind.OFFLINE }
}

/** True while the Browse window must remain pure transparent passthrough (no material bg / frame). */
fun isPortalStageTransparent(phase: PortalTransitionPhase): Boolean =
    phase == PortalTransitionPhase.PORTAL_ACTIVE || phase == PortalTransitionPhase.EXITING_TO_LIB

/** True while the Spatial Portal composable should be mounted and visible/animating. */
fun isPortalVisibleInTree(phase: PortalTransitionPhase): Boolean =
    phase == PortalTransitionPhase.PORTAL_ACTIVE || phase == PortalTransitionPhase.EXITING_TO_LIB

/** Prevents redundant guest Bilibili network fetches while first-launch onboarding is still open. */
fun shouldDeferInitialLibraryLoad(
    mode: OnboardingPortalMode?,
    phase: PortalTransitionPhase,
): Boolean = mode == OnboardingPortalMode.FIRST_LAUNCH && phase != PortalTransitionPhase.INACTIVE

fun resolvePortalHeaderSubtitle(mode: OnboardingPortalMode): String =
    when (mode) {
        OnboardingPortalMode.FIRST_LAUNCH -> "选择片库"
        OnboardingPortalMode.ADD_SOURCE -> "添加来源"
    }

fun resolvePortalFooterLabel(mode: OnboardingPortalMode): String =
    when (mode) {
        OnboardingPortalMode.FIRST_LAUNCH -> "先随便看看 ›"
        OnboardingPortalMode.ADD_SOURCE -> "返回片库"
    }

sealed class PortalRouteOutcome {
    data class FocusIndex(val index: Int) : PortalRouteOutcome()
    data class OpenSheet(val sheetName: String) : PortalRouteOutcome()
    data object PickLocalDir : PortalRouteOutcome()
    data class PluginAction(val pluginId: String) : PortalRouteOutcome()
    data object None : PortalRouteOutcome()
}

fun resolvePortalCtaAction(item: SourcePortalItem): PortalRouteOutcome =
    when (item.action) {
        PortalEntryAction.OPEN_SHEET ->
            if (item.sheetName.isNotBlank()) PortalRouteOutcome.OpenSheet(item.sheetName)
            else PortalRouteOutcome.None
        PortalEntryAction.PICK_LOCAL_DIR -> PortalRouteOutcome.PickLocalDir
        PortalEntryAction.PLUGIN_CUSTOM -> PortalRouteOutcome.PluginAction(item.id)
    }

fun resolvePortalCardTapAction(
    tappedIndex: Int,
    focusedIndex: Int,
    items: List<SourcePortalItem>,
): PortalRouteOutcome {
    if (tappedIndex !in items.indices) return PortalRouteOutcome.None
    return if (tappedIndex == focusedIndex) {
        resolvePortalCtaAction(items[tappedIndex])
    } else {
        PortalRouteOutcome.FocusIndex(tappedIndex)
    }
}

enum class PortalDismissOutcome {
    CLOSE_MODAL,
    DISMISS_FIRST_LAUNCH_TO_GUEST,
    EXIT_ADD_SOURCE_TO_LIBRARY,
}

fun resolvePortalBackOrEscOutcome(
    mode: OnboardingPortalMode,
    hasOpenModalOrError: Boolean,
): PortalDismissOutcome =
    when {
        hasOpenModalOrError -> PortalDismissOutcome.CLOSE_MODAL
        mode == OnboardingPortalMode.FIRST_LAUNCH -> PortalDismissOutcome.DISMISS_FIRST_LAUNCH_TO_GUEST
        else -> PortalDismissOutcome.EXIT_ADD_SOURCE_TO_LIBRARY
    }

sealed class PortalShortcutAction {
    data object FocusPrev : PortalShortcutAction()
    data object FocusNext : PortalShortcutAction()
    data object ActivateFocused : PortalShortcutAction()
    data object Escape : PortalShortcutAction()
}

fun mapPortalShortcut(
    input: ShortcutKeyInput,
    isTextInputFocused: Boolean,
    hasOpenSheetOrError: Boolean,
): PortalShortcutAction? {
    if (!input.isActionDown) return null
    if (input.keyCode == ShortcutKeyCodes.ESCAPE) {
        if (!input.hasNoPrimaryModifiers || input.repeatCount > 0) return null
        return PortalShortcutAction.Escape
    }
    if (isTextInputFocused || hasOpenSheetOrError) return null
    if (!input.hasNoPrimaryModifiers) return null
    return when (input.keyCode) {
        ShortcutKeyCodes.DPAD_LEFT -> PortalShortcutAction.FocusPrev
        ShortcutKeyCodes.DPAD_RIGHT -> PortalShortcutAction.FocusNext
        ShortcutKeyCodes.ENTER,
        ShortcutKeyCodes.NUMPAD_ENTER,
        ShortcutKeyCodes.DPAD_CENTER,
        ShortcutKeyCodes.SPACE ->
            if (input.repeatCount > 0) null else PortalShortcutAction.ActivateFocused
        else -> null
    }
}

// ---------------------------------------------------------------------------
// Upright Planar 3D Spatial Depth Geometry & Snap Physics (Pure JVM Testable)
// ---------------------------------------------------------------------------

data class PortalSleevePose(
    val translationXDp: Float,
    val zOffsetDp: Float,
    val rotationYDeg: Float,
    val scale: Float,
    val alpha: Float,
    val contentLuminance: Float,
    val ctaVisibility: Float,
    val focusWeight: Float,
    val zIndex: Float,
    val visible: Boolean,
)

// Clean upright spatial depth shelf: zero Y-skew distortion, golden-perspective tapering gaps
// (0<->1: ~16.5dp, 1<->2: ~14.2dp, 2<->3: ~12.2dp), stereoscopic +Z lift, and DstIn edge feathering.
private val SHELF_STEP_X_DP = floatArrayOf(0f, 236f, 439f, 614f, 764f)
private val SHELF_STEP_Z_DP = floatArrayOf(46f, 22f, 8f, 0f, 0f)
private val SHELF_STEP_SCALE = floatArrayOf(1.00f, 0.86f, 0.74f, 0.64f, 0.56f)
private val SHELF_STEP_ALPHA = floatArrayOf(1.00f, 0.96f, 0.88f, 0.76f, 0.00f)
private val SHELF_STEP_LUMINANCE = floatArrayOf(1.00f, 0.76f, 0.58f, 0.44f, 0.30f)

private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x < edge0) 0f else 1f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Computes smooth world-space horizontal edge-feather alpha stops (matching above-screen danmaku's
 * DstIn gradient feathering) for a card centered at [cardCenterXDp] with visual width [cardVisualWidthDp]
 * inside a stage of half-width [stageHalfWidthDp].
 *
 * Returns `null` when the entire card lies comfortably inside the unfeathered center zone so focused
 * and inner cards avoid unnecessary offscreen compositing.
 */
fun computePortalEdgeFadeStops(
    cardCenterXDp: Float,
    cardVisualWidthDp: Float,
    stageHalfWidthDp: Float,
    outerSafeMarginDp: Float = 14f,
    fadeZoneFraction: Float = 0.32f,
): List<Pair<Float, Float>>? {
    if (cardVisualWidthDp <= 1f || stageHalfWidthDp <= outerSafeMarginDp + 10f) return null
    val outerZeroX = (stageHalfWidthDp - outerSafeMarginDp).coerceAtLeast(1f)
    val innerFullX = (outerZeroX * (1f - fadeZoneFraction.coerceIn(0.08f, 0.45f))).coerceAtLeast(0f)
    val leftEdgeX = cardCenterXDp - cardVisualWidthDp * 0.5f
    val rightEdgeX = cardCenterXDp + cardVisualWidthDp * 0.5f
    if (leftEdgeX >= -innerFullX && rightEdgeX <= innerFullX) return null

    val sampleCount = 9
    return List(sampleCount) { idx ->
        val u = idx.toFloat() / (sampleCount - 1).toFloat()
        val worldX = leftEdgeX + u * cardVisualWidthDp
        val absX = abs(worldX)
        val alpha = 1f - smoothstep(innerFullX, outerZeroX, absX)
        u to alpha.coerceIn(0f, 1f)
    }
}

private fun samplePiecewiseCurve(table: FloatArray, absOffset: Float): Float {
    val maxIdx = table.lastIndex
    if (absOffset <= 0f) return table[0]
    if (absOffset >= maxIdx.toFloat()) return table[maxIdx]
    val lo = absOffset.toInt().coerceIn(0, maxIdx - 1)
    val frac = (absOffset - lo).coerceIn(0f, 1f)
    return table[lo] + (table[lo + 1] - table[lo]) * frac
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction.coerceIn(0f, 1f)

fun computePortalCardEnterDelayMs(index: Int, initialFocusIndex: Int): Long {
    val dist = abs(index - initialFocusIndex)
    return when {
        dist == 0 -> 0L
        dist == 1 -> 55L
        else -> 110L
    }
}

fun computePortalScaleFactor(windowWidthDp: Float, windowHeightDp: Float): Float {
    if (!windowWidthDp.isFinite() || !windowHeightDp.isFinite()) return 1f
    if (windowWidthDp <= 0f || windowHeightDp <= 0f) return 1f
    return minOf(windowWidthDp / 1280f, windowHeightDp / 720f).coerceIn(0.84f, 1.24f)
}

/**
 * Computes continuous upright 3D depth-layered pose for any collector sleeve at [offsetFromFocus].
 * - Keeps sleeves strictly upright (`rotationYDeg == 0f`) for 100% left-right symmetry and zero
 *   perspective text distortion across `PICO_Space_Pro_63` and B3110.
 * - Uses genuine stereoscopic `+Z` elevation (`46 -> 22 -> 8 -> 0 dp`, always `>= 0dp`), smooth
 *   scale step-down (`1.00 -> 0.87 -> 0.76 -> 0.67`), and rich dark obsidian opacity with
 *   recessed [contentLuminance] so flanking sleeves stay deep smoked glass even over sunlit walls.
 */
fun computePortalSleevePose(
    offsetFromFocus: Float,
    scaleFactor: Float = 1f,
    recedeProgress: Float = 0f,
    enterProgress: Float = 1f,
    exitProgress: Float = 0f,
): PortalSleevePose {
    val absOff = abs(offsetFromFocus)
    val dir = sign(offsetFromFocus)
    val clampedScaleFactor = scaleFactor.coerceIn(0.75f, 1.35f)
    val enter = enterProgress.coerceIn(0f, 1f)
    val recede = recedeProgress.coerceIn(0f, 1f)
    val exit = exitProgress.coerceIn(0f, 1f)

    val baseX = dir * samplePiecewiseCurve(SHELF_STEP_X_DP, absOff) * clampedScaleFactor
    val baseZ = samplePiecewiseCurve(SHELF_STEP_Z_DP, absOff)
    val baseScale = samplePiecewiseCurve(SHELF_STEP_SCALE, absOff)
    val baseAlpha = samplePiecewiseCurve(SHELF_STEP_ALPHA, absOff)
    val baseLuminance = samplePiecewiseCurve(SHELF_STEP_LUMINANCE, absOff)

    val enterScaleMul = lerpFloat(0.90f, 1f, enter)
    val recedeScaleMul = lerpFloat(1f, 0.93f, recede)
    val exitScaleMul = lerpFloat(1f, 0.92f, exit)

    val recedeAlphaMul = lerpFloat(1f, 0.15f, recede)
    val exitAlphaMul = 1f - exit

    val recedeZMul = lerpFloat(1f, 0.15f, recede)
    val exitZMul = 1f - exit

    val finalScale = baseScale * enterScaleMul * recedeScaleMul * exitScaleMul
    val finalAlpha = (baseAlpha * enter * recedeAlphaMul * exitAlphaMul).coerceIn(0f, 1f)
    val finalZ = (baseZ * enter * recedeZMul * exitZMul).coerceAtLeast(0f)

    val focusWeight = (1f - absOff).coerceIn(0f, 1f)
    val ctaVisibility = ((1f - absOff * 1.85f).coerceIn(0f, 1f)) * enter * (1f - recede * 0.7f) * exitAlphaMul

    return PortalSleevePose(
        translationXDp = baseX,
        zOffsetDp = finalZ,
        rotationYDeg = 0f,
        scale = finalScale,
        alpha = finalAlpha,
        contentLuminance = baseLuminance,
        ctaVisibility = ctaVisibility.coerceIn(0f, 1f),
        focusWeight = focusWeight,
        zIndex = 20f - absOff * 2f,
        visible = absOff <= 3.75f && finalAlpha > 0.005f,
    )
}

fun stepPortalFocusIndex(currentIndex: Int, delta: Int, itemCount: Int): Int {
    if (itemCount <= 0) return 0
    return (currentIndex + delta).coerceIn(0, itemCount - 1)
}

fun resolvePortalSnapIndex(
    virtualIndex: Float,
    dragDeltaCards: Float,
    velocityPxPerSec: Float,
    itemCount: Int,
): Int {
    if (itemCount <= 0) return 0
    val velocityBoost =
        when {
            velocityPxPerSec <= -420f -> +0.42f
            velocityPxPerSec >= 420f -> -0.42f
            else -> (dragDeltaCards * 0.12f).coerceIn(-0.22f, 0.22f)
        }
    return (virtualIndex + velocityBoost).roundToInt().coerceIn(0, itemCount - 1)
}

// ---------------------------------------------------------------------------
// Spatial Cinema Sleeves Onboarding & Source Portal UI
// ---------------------------------------------------------------------------

private fun portalBrandIcon(kind: Kind): ImageVector =
    when (kind) {
        Kind.EMBY -> PVIcons.BrandEmby
        Kind.JELLYFIN -> PVIcons.BrandJellyfin
        Kind.BILI -> PVIcons.BrandBilibili
        Kind.SMB -> PVIcons.SmbServer
        Kind.DAV -> PVIcons.BrandWebDav
        Kind.LOCAL -> icons.Folder
        Kind.OFFLINE -> PVIcons.BrandOffline
        Kind.LINK -> icons.Folder
    }

@Composable
fun SpatialOnboardingPortal(
    mode: OnboardingPortalMode,
    items: List<SourcePortalItem>,
    focusedIndex: Int,
    receded: Boolean,
    exiting: Boolean,
    onFocusIndexChange: (Int) -> Unit,
    onActivateItem: (SourcePortalItem) -> Unit,
    onFooterAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val safeItems = items.ifEmpty { BUILT_IN_SOURCE_PORTAL_ITEMS }
    val clampedFocus = focusedIndex.coerceIn(0, safeItems.lastIndex)
    val initialFocus = remember(mode) { clampedFocus }

    // Continuous virtual carousel position (spring-damped on tap/key, direct scrub on drag)
    val virtualIndexAnim = remember { Animatable(clampedFocus.toFloat()) }
    var isDragging by remember { mutableStateOf(false) }
    var dragAccumCards by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(clampedFocus) {
        if (!isDragging) {
            virtualIndexAnim.animateTo(
                targetValue = clampedFocus.toFloat(),
                animationSpec =
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
            )
        }
    }

    // Phase 1: Enter Choreography (~420ms) — header gently settles (0..180ms), sleeves cascade outward
    val headerEnter = remember { Animatable(0f) }
    val footerEnter = remember { Animatable(0f) }
    val cardEnters = remember(safeItems.size) { List(safeItems.size) { Animatable(0f) } }

    LaunchedEffect(mode) {
        SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_ENTER)
        launch {
            headerEnter.animateTo(
                1f,
                animationSpec = composeTween(durationMillis = 180, easing = FastOutSlowInEasing),
            )
        }
        launch {
            delay(140L)
            footerEnter.animateTo(
                1f,
                animationSpec = composeTween(durationMillis = 220, easing = FastOutSlowInEasing),
            )
        }
        cardEnters.forEachIndexed { idx, anim ->
            launch {
                val delayMs = computePortalCardEnterDelayMs(idx, initialFocus)
                if (delayMs > 0L) delay(delayMs)
                anim.animateTo(
                    1f,
                    animationSpec = composeTween(durationMillis = 320, easing = FastOutSlowInEasing),
                )
            }
        }
    }

    // Phase 3: Portal <-> Form recede choreography (kept as State<Float> so outer portal never recomposes per frame)
    val recedeProgressState =
        animateFloatAsState(
            targetValue = if (receded) 1f else 0f,
            animationSpec = composeTween(durationMillis = 240, easing = FastOutSlowInEasing),
            label = "portalRecede",
        )

    // Phase 4: Portal -> Library contract & fade choreography (kept as State<Float>)
    val exitProgressState =
        animateFloatAsState(
            targetValue = if (exiting) 1f else 0f,
            animationSpec =
                composeTween(
                    durationMillis = PORTAL_EXIT_CONTRACT_MS.toInt(),
                    easing = FastOutSlowInEasing,
                ),
            label = "portalExit",
        )

    val latestItems by rememberUpdatedState(safeItems)
    val latestOnFocus by rememberUpdatedState(onFocusIndexChange)
    val latestFocusedIndex by rememberUpdatedState(clampedFocus)
    val latestReceded by rememberUpdatedState(receded)
    val latestExiting by rememberUpdatedState(exiting)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val stageHalfWidthDp = maxWidth.value * 0.5f
        val scaleFactor = computePortalScaleFactor(maxWidth.value, maxHeight.value)
        val cardWidth = (236f * scaleFactor).dp
        val cardHeight = (354f * scaleFactor).dp // Strict 2:3 collector monolith ratio
        val cardStepPx = with(density) { (236f * scaleFactor).dp.toPx().coerceAtLeast(120f) }

        val focusedItem = safeItems[clampedFocus]

        Column(
            modifier =
                Modifier.fillMaxSize()
                    .padding(bottom = (6f * scaleFactor).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
        ) {
            // 1. Borderless Vertical Editorial Title backed by Zero-Allocation Organic Fluid Light Nebula
            PortalFloatingHeader(
                subtitle = resolvePortalHeaderSubtitle(mode),
                focusedKind = focusedItem.kind,
                targetAccentTint = focusedItem.accentTint,
                scaleFactor = scaleFactor,
                animateAurora = !receded && !exiting,
                zElevationProvider = {
                    14f * headerEnter.value * (1f - recedeProgressState.value) * (1f - exitProgressState.value)
                },
                modifier =
                    Modifier.graphicsLayer {
                        val h = headerEnter.value
                        val recede = recedeProgressState.value
                        val exit = exitProgressState.value
                        val chromeAlpha = (1f - recede).coerceIn(0f, 1f) * (1f - exit)
                        alpha = h * chromeAlpha
                        translationY = (1f - h) * (-10.dp.toPx()) - exit * 8.dp.toPx()
                    },
            )

            Spacer(Modifier.height((10f * scaleFactor).dp))

            // 2. Isolated Upright 3D Depth-Layered Spatial Sleeve Stage (carousel animations only recompose this scope)
            val stageHeight = cardHeight + (34f * scaleFactor).dp
            Box(
                modifier =
                    Modifier.fillMaxWidth()
                        .height(stageHeight)
                        .pointerInput(cardStepPx, safeItems.size) {
                            val velocityTracker = VelocityTracker()
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    if (latestReceded || latestExiting) return@detectHorizontalDragGestures
                                    isDragging = true
                                    dragAccumCards = 0f
                                    velocityTracker.resetTracking()
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    if (!isDragging || latestReceded || latestExiting) return@detectHorizontalDragGestures
                                    change.consume()
                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                    val deltaCards = -dragAmount / cardStepPx
                                    dragAccumCards += deltaCards
                                    val maxIdx = (latestItems.size - 1).coerceAtLeast(0).toFloat()
                                    val rawNext = virtualIndexAnim.value + deltaCards
                                    val resisted =
                                        when {
                                            rawNext < 0f -> rawNext * 0.35f
                                            rawNext > maxIdx -> maxIdx + (rawNext - maxIdx) * 0.35f
                                            else -> rawNext
                                        }
                                    scope.launch {
                                        virtualIndexAnim.snapTo(resisted.coerceIn(-0.35f, maxIdx + 0.35f))
                                    }
                                },
                                onDragEnd = {
                                    if (!isDragging) return@detectHorizontalDragGestures
                                    isDragging = false
                                    val vx = runCatching { velocityTracker.calculateVelocity().x }.getOrDefault(0f)
                                    val targetIdx =
                                        resolvePortalSnapIndex(
                                            virtualIndex = virtualIndexAnim.value,
                                            dragDeltaCards = dragAccumCards,
                                            velocityPxPerSec = vx,
                                            itemCount = latestItems.size,
                                        )
                                    val changed = targetIdx != latestFocusedIndex
                                    latestOnFocus(targetIdx)
                                    if (changed) {
                                        SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                                    }
                                    scope.launch {
                                        virtualIndexAnim.animateTo(
                                            targetValue = targetIdx.toFloat(),
                                            animationSpec =
                                                spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                        )
                                    }
                                },
                                onDragCancel = {
                                    if (!isDragging) return@detectHorizontalDragGestures
                                    isDragging = false
                                    val targetIdx =
                                        virtualIndexAnim.value.roundToInt().coerceIn(0, latestItems.lastIndex)
                                    latestOnFocus(targetIdx)
                                    scope.launch {
                                        virtualIndexAnim.animateTo(
                                            targetValue = targetIdx.toFloat(),
                                            animationSpec =
                                                spring(
                                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                                    stiffness = Spring.StiffnessMediumLow,
                                                ),
                                        )
                                    }
                                },
                            )
                        },
                contentAlignment = Alignment.Center,
            ) {
                PortalSleeveStage(
                    items = safeItems,
                    clampedFocus = clampedFocus,
                    virtualIndexAnim = virtualIndexAnim,
                    cardEnters = cardEnters,
                    recedeProgressState = recedeProgressState,
                    exitProgressState = exitProgressState,
                    cardWidth = cardWidth,
                    cardHeight = cardHeight,
                    scaleFactor = scaleFactor,
                    stageHalfWidthDp = stageHalfWidthDp,
                    interactive = !receded && !exiting,
                    onFocusIndexChange = { nextIdx ->
                        SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                        onFocusIndexChange(nextIdx)
                    },
                    onActivateItem = onActivateItem,
                )
            }

            Spacer(Modifier.height((12f * scaleFactor).dp))

            // 3. Tightly Anchored Pagination Dots + Whisper-Quiet Ghost Footer Link (sits closely above CaptionBar)
            Column(
                modifier =
                    Modifier.graphicsLayer {
                        val f = footerEnter.value
                        val recede = recedeProgressState.value
                        val exit = exitProgressState.value
                        val chromeAlpha = (1f - recede).coerceIn(0f, 1f) * (1f - exit)
                        alpha = f * chromeAlpha
                        translationY = (1f - f) * 8.dp.toPx() + exit * 6.dp.toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy((8f * scaleFactor).dp),
            ) {
                PortalPaginationDots(
                    count = safeItems.size,
                    activeIndex = clampedFocus,
                    onSelect = { idx ->
                        if (!receded && !exiting && idx != clampedFocus) {
                            SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                            onFocusIndexChange(idx)
                        }
                    },
                )
                PortalGhostFooterLink(
                    label = resolvePortalFooterLabel(mode),
                    scaleFactor = scaleFactor,
                    enabled = !receded && !exiting,
                    onClick = onFooterAction,
                )
            }
        }
    }
}

@Composable
private fun PortalSleeveStage(
    items: List<SourcePortalItem>,
    clampedFocus: Int,
    virtualIndexAnim: Animatable<Float, *>,
    cardEnters: List<Animatable<Float, *>>,
    recedeProgressState: androidx.compose.runtime.State<Float>,
    exitProgressState: androidx.compose.runtime.State<Float>,
    cardWidth: Dp,
    cardHeight: Dp,
    scaleFactor: Float,
    stageHalfWidthDp: Float,
    interactive: Boolean,
    onFocusIndexChange: (Int) -> Unit,
    onActivateItem: (SourcePortalItem) -> Unit,
) {
    val currentVirtual = virtualIndexAnim.value
    val recedeProgress = recedeProgressState.value
    val exitProgress = exitProgressState.value
    items.forEachIndexed { idx, item ->
        key(item.id) {
            val offsetFromFocus = idx.toFloat() - currentVirtual
            val enterVal = cardEnters.getOrNull(idx)?.value ?: 1f
            val pose =
                computePortalSleevePose(
                    offsetFromFocus = offsetFromFocus,
                    scaleFactor = scaleFactor,
                    recedeProgress = recedeProgress,
                    enterProgress = enterVal,
                    exitProgress = exitProgress,
                )
            if (pose.visible) {
                val isCenterFocused = idx == clampedFocus && abs(offsetFromFocus) < 0.35f
                val edgeFadeStops =
                    computePortalEdgeFadeStops(
                        cardCenterXDp = pose.translationXDp,
                        cardVisualWidthDp = cardWidth.value * pose.scale,
                        stageHalfWidthDp = stageHalfWidthDp,
                    )?.map { (u, a) -> u to ((a * 50f).roundToInt() / 50f) }
                PortalCollectorSleeve(
                    item = item,
                    pose = pose,
                    cardWidth = cardWidth,
                    cardHeight = cardHeight,
                    scaleFactor = scaleFactor,
                    edgeFadeStops = edgeFadeStops,
                    isCenterFocused = isCenterFocused,
                    interactive = interactive,
                    onCardClick = {
                        when (val out = resolvePortalCardTapAction(idx, clampedFocus, items)) {
                            is PortalRouteOutcome.FocusIndex -> onFocusIndexChange(out.index)
                            is PortalRouteOutcome.OpenSheet,
                            PortalRouteOutcome.PickLocalDir,
                            is PortalRouteOutcome.PluginAction -> onActivateItem(item)
                            PortalRouteOutcome.None -> Unit
                        }
                    },
                    onCtaClick = { onActivateItem(item) },
                )
            }
        }
    }
}

private fun portalSecondaryAccent(kind: Kind, fallback: Color): Color =
    when (kind) {
        Kind.EMBY -> Color(0xFF2DD4BF)
        Kind.JELLYFIN -> Color(0xFF00A4DC)
        Kind.BILI -> Color(0xFF23ADE5)
        Kind.SMB -> Color(0xFF7DD3FC)
        Kind.DAV -> Color(0xFF2DD4BF)
        Kind.LOCAL -> Color(0xFFF59E0B)
        else -> fallback
    }

@Composable
private fun PortalFloatingHeader(
    subtitle: String,
    focusedKind: Kind,
    targetAccentTint: Long,
    scaleFactor: Float,
    animateAurora: Boolean,
    zElevationProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val accentColor by
        animateColorAsState(
            targetValue = Color(targetAccentTint),
            animationSpec = composeTween(durationMillis = 420, easing = FastOutSlowInEasing),
            label = "portalHeaderAccent",
        )
    val secondaryAccentColor by
        animateColorAsState(
            targetValue = portalSecondaryAccent(focusedKind, Color(targetAccentTint)),
            animationSpec = composeTween(durationMillis = 460, easing = FastOutSlowInEasing),
            label = "portalHeaderSecondaryAccent",
        )

    val twoPi = (2.0 * PI).toFloat()
    // Keep State objects (NOT delegated `by`) so phase reads happen strictly inside Canvas draw phase:
    // ZERO Compose recompositions per frame while the fluid aurora animates at 90Hz!
    val phaseAState: androidx.compose.runtime.State<Float>
    val phaseBState: androidx.compose.runtime.State<Float>
    val phaseCState: androidx.compose.runtime.State<Float>
    if (animateAurora) {
        val infinite = rememberInfiniteTransition(label = "portalHeaderAurora")
        phaseAState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = twoPi,
                animationSpec = infiniteRepeatable(composeTween(6800, easing = LinearEasing), RepeatMode.Restart),
                label = "auroraA",
            )
        phaseBState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = twoPi,
                animationSpec = infiniteRepeatable(composeTween(9300, easing = LinearEasing), RepeatMode.Restart),
                label = "auroraB",
            )
        phaseCState =
            infinite.animateFloat(
                initialValue = 0f,
                targetValue = twoPi,
                animationSpec = infiniteRepeatable(composeTween(11900, easing = LinearEasing), RepeatMode.Restart),
                label = "auroraC",
            )
    } else {
        phaseAState = remember { mutableFloatStateOf(0.4f) }
        phaseBState = remember { mutableFloatStateOf(1.1f) }
        phaseCState = remember { mutableFloatStateOf(2.2f) }
    }

    val titleShadow = remember { Shadow(Color.Black.copy(alpha = 0.68f), Offset(0f, 2f), 14f) }
    val subShadow = remember { Shadow(Color.Black.copy(alpha = 0.64f), Offset(0f, 1.5f), 12f) }
    val silkHighlight = remember(accentColor) { lerpColor(accentColor, Color.White, 0.42f) }

    // Pre-allocated unit-circle radial brushes (center = Zero, radius = 1f) transformed via GPU matrix:
    // achieves 0 bytes/frame heap allocation at 90Hz!
    val darkCoreBrush =
        remember {
            Brush.radialGradient(
                0.0f to Color(0xFF06080E).copy(alpha = 0.52f),
                0.42f to Color(0xFF06080E).copy(alpha = 0.28f),
                0.74f to Color(0xFF06080E).copy(alpha = 0.08f),
                1.0f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
        }
    val primaryLobeBrush =
        remember(accentColor) {
            Brush.radialGradient(
                0.0f to accentColor.copy(alpha = 0.36f),
                0.48f to accentColor.copy(alpha = 0.16f),
                0.80f to accentColor.copy(alpha = 0.04f),
                1.0f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
        }
    val secondaryLobeBrush =
        remember(secondaryAccentColor) {
            Brush.radialGradient(
                0.0f to secondaryAccentColor.copy(alpha = 0.28f),
                0.50f to secondaryAccentColor.copy(alpha = 0.11f),
                0.82f to secondaryAccentColor.copy(alpha = 0.02f),
                1.0f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
        }
    val silkGlintBrush =
        remember(silkHighlight) {
            Brush.radialGradient(
                0.0f to silkHighlight.copy(alpha = 0.20f),
                0.55f to silkHighlight.copy(alpha = 0.06f),
                1.0f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
        }

    Box(
        modifier =
            modifier
                .zOffset { zElevationProvider().coerceAtLeast(0f).dp.toPx() }
                .width((360f * scaleFactor).dp)
                .height((96f * scaleFactor).dp),
        contentAlignment = Alignment.Center,
    ) {
        // Completely borderless organic morphing fluid light clouds behind the vertical typography
        Canvas(Modifier.fillMaxSize()) {
            val phaseA = phaseAState.value
            val phaseB = phaseBState.value
            val phaseC = phaseCState.value
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val rxBase = size.width * 0.42f
            val ryBase = size.height * 0.44f

            // 1. Ultra-soft feather-edged dark atmospheric core for effortless white-text legibility over bright walls
            val coreBreath = 1f + 0.06f * sin(phaseC)
            val coreR = ryBase * 1.15f
            withTransform({
                translate(left = cx, top = cy)
                scale(scaleX = coreR * 1.65f * coreBreath, scaleY = coreR * 0.78f / coreBreath, pivot = Offset.Zero)
            }) {
                drawCircle(brush = darkCoreBrush, radius = 1f, center = Offset.Zero)
            }

            // 2. Primary morphing brand-color fluid lobe (drifting & stretching organically)
            val p1x = cx + rxBase * 0.26f * cos(phaseA)
            val p1y = cy + ryBase * 0.18f * sin(phaseB)
            val p1r = ryBase * (0.95f + 0.14f * sin(phaseA + 1.2f))
            withTransform({
                translate(left = p1x, top = p1y)
                scale(
                    scaleX = p1r * (1.55f + 0.24f * cos(phaseB)),
                    scaleY = p1r * (0.72f + 0.14f * sin(phaseA)),
                    pivot = Offset.Zero,
                )
            }) {
                drawCircle(brush = primaryLobeBrush, radius = 1f, center = Offset.Zero)
            }

            // 3. Counter-drifting secondary harmonic fluid lobe
            val p2x = cx - rxBase * 0.28f * sin(phaseC)
            val p2y = cy - ryBase * 0.16f * cos(phaseA)
            val p2r = ryBase * (0.88f + 0.16f * cos(phaseC + 0.7f))
            withTransform({
                translate(left = p2x, top = p2y)
                scale(
                    scaleX = p2r * (1.48f + 0.22f * sin(phaseA)),
                    scaleY = p2r * (0.76f + 0.12f * cos(phaseC)),
                    pivot = Offset.Zero,
                )
            }) {
                drawCircle(brush = secondaryLobeBrush, radius = 1f, center = Offset.Zero)
            }

            // 4. Subtle luminous silk-white core glint riding the fluid motion
            val p3x = cx + rxBase * 0.16f * sin(phaseB + 2.1f)
            val p3y = cy + ryBase * 0.10f * cos(phaseC + 1.4f)
            val p3r = ryBase * 0.62f
            withTransform({
                translate(left = p3x, top = p3y)
                scale(scaleX = p3r * 1.45f, scaleY = p3r * 0.68f, pivot = Offset.Zero)
            }) {
                drawCircle(brush = silkGlintBrush, radius = 1f, center = Offset.Zero)
            }
        }

        // Pure vertical 2-line editorial typography (zero border, zero box, zero icon/dot)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy((4f * scaleFactor).dp),
        ) {
            PVText(
                text = "PureVideo",
                style =
                    PicoTheme.typography.headlineMedium.copy(
                        fontSize = (23f * scaleFactor).sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        shadow = titleShadow,
                    ),
                color = Color.White,
                maxLines = 1,
            )
            PVText(
                text = subtitle,
                style =
                    PicoTheme.typography.bodyMedium.copy(
                        fontSize = (13f * scaleFactor).sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.8.sp,
                        shadow = subShadow,
                    ),
                color = Color.White.copy(alpha = 0.90f),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PortalCollectorSleeve(
    item: SourcePortalItem,
    pose: PortalSleevePose,
    cardWidth: Dp,
    cardHeight: Dp,
    scaleFactor: Float,
    edgeFadeStops: List<Pair<Float, Float>>?,
    isCenterFocused: Boolean,
    interactive: Boolean,
    onCardClick: () -> Unit,
    onCtaClick: () -> Unit,
) {
    val density = LocalDensity.current
    val sleeveRadius = (24f * scaleFactor).dp
    val sleeveShape = remember(sleeveRadius) { RoundedCornerShape(sleeveRadius) }
    val cardHoverGroup = remember(item.id) { SpatialHoverEffectGroup.obtain() }

    val focus = pose.focusWeight
    val lum = pose.contentLuminance
    val accentColor = remember(item.accentTint) { Color(item.accentTint) }
    val edgeFadeBrush =
        remember(edgeFadeStops) {
            edgeFadeStops?.let { stops ->
                Brush.horizontalGradient(
                    colorStops = stops.map { (u, a) -> u to Color.Black.copy(alpha = a) }.toTypedArray()
                )
            }
        }

    // Generous inner padding inside zOffset so hover-scaled sleeve corners NEVER clip on PICO OS 6.
    val zPadH = (20f * scaleFactor).dp
    val zPadV = (20f * scaleFactor).dp

    Box(
        modifier =
            Modifier.zIndex(pose.zIndex)
                .offset {
                    IntOffset(
                        x = with(density) { pose.translationXDp.dp.roundToPx() },
                        y = 0,
                    )
                }
                .zOffset { pose.zOffsetDp.dp.toPx() }
                .padding(horizontal = zPadH, vertical = zPadV),
        contentAlignment = Alignment.Center,
    ) {
        // Architectural single-surface smoked obsidian monolith (zero nested frames, zero milky fog)
        val rimBrush =
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = lerpFloat(0.20f, 0.52f, focus)),
                0.28f to Color.White.copy(alpha = lerpFloat(0.08f, 0.22f, focus)),
                0.70f to accentColor.copy(alpha = 0.20f * focus),
                1.0f to Color.White.copy(alpha = lerpFloat(0.04f, 0.12f, focus)),
            )
        val sleeveFillBrush =
            Brush.verticalGradient(
                0.0f to Color(0xFF151821).copy(alpha = lerpFloat(0.88f, 0.94f, focus)),
                0.52f to Color(0xFF0A0C11).copy(alpha = lerpFloat(0.92f, 0.96f, focus)),
                1.0f to Color(0xFF050609).copy(alpha = lerpFloat(0.95f, 0.98f, focus)),
            )
        val topSpecularBrush =
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = lerpFloat(0.04f, 0.10f, focus)),
                0.18f to Color.White.copy(alpha = 0.015f),
                1.0f to Color.Transparent,
            )

        // CRITICAL PICO OS 6 Spatial Hover + Clip + Transparent Window Rule:
        // 1. On B3110 HWUI, activating `spatialHoverEffect` inside a `zOffset` subtree can bypass
        //    parent `RenderNode.clipToOutline` (`.clip(sleeveShape)`), exposing any unshaped
        //    `.background(brush)` or `Canvas.drawRect()` as sharp 90° corners!
        // 2. Therefore EVERY background fill, scrim, hover sheen, and Canvas wash MUST draw an
        //    explicit Skia RoundRect (`sleeveShape` / `drawRoundRect(CornerRadius)`) directly —
        //    zero pixels outside the 24dp radius are ever emitted to the GPU.
        // 3. Keep the outer scale Box NON-CLICKABLE (`Responder` only) so it smoothly scales the
        //    entire rounded sleeve OUTSIDE `Offscreen DstIn` without clipping scaled corners.
        Box(
            modifier =
                Modifier.graphicsLayer {
                    scaleX = pose.scale
                    scaleY = pose.scale
                    alpha = pose.alpha
                }
                    .let { base ->
                        if (interactive) {
                            base.spatialHoverEffectGroup(
                                    cardHoverGroup.behavior(SpatialHoverEffectGroup.Behavior.Responder)
                                )
                                .spatialHoverEffect { ctx ->
                                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                        scale(if (ctx.isActive) (if (isCenterFocused) 1.024f else 1.045f) else 1f)
                                    }
                                }
                        } else {
                            base
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier =
                    Modifier.size(cardWidth, cardHeight)
                        .let { base ->
                            if (edgeFadeBrush != null) {
                                base.graphicsLayer {
                                    compositingStrategy = CompositingStrategy.Offscreen
                                }.drawWithContent {
                                    drawContent()
                                    drawRect(brush = edgeFadeBrush, blendMode = BlendMode.DstIn)
                                }
                            } else {
                                base
                            }
                        }
                        .clip(sleeveShape)
                        .let { base ->
                            if (interactive) {
                                base.spatialHoverEffectGroup(cardHoverGroup)
                                    .silentClick(
                                        label =
                                            if (isCenterFocused) "${item.title} · ${item.ctaLabel}"
                                            else item.title,
                                        on = onCardClick,
                                    )
                            } else {
                                base
                            }
                        }
                        .background(sleeveFillBrush, sleeveShape)
                        .background(topSpecularBrush, sleeveShape)
                        .border(BorderStroke(1.dp, rimBrush), sleeveShape),
            ) {
                // Sculptural studio key-light wash — drawn strictly via drawRoundRect (never drawRect!)
                // so HWUI hover layers can NEVER un-clip it into 90° corners on B3110.
                Canvas(Modifier.matchParentSize()) {
                    val w = size.width
                    val h = size.height
                    val cornerPx = sleeveRadius.toPx()
                    val corner = CornerRadius(cornerPx, cornerPx)
                    if (focus > 0.02f) {
                        drawRoundRect(
                            brush =
                                Brush.radialGradient(
                                    colors =
                                        listOf(
                                            accentColor.copy(alpha = 0.25f * focus),
                                            accentColor.copy(alpha = 0.08f * focus),
                                            Color.Transparent,
                                        ),
                                    center = Offset(w * 0.5f, h * 0.28f),
                                    radius = maxOf(w, h) * 0.68f,
                                ),
                            cornerRadius = corner,
                        )
                    }
                    // Whisper-soft neutral optical halo right behind the floating emblem
                    drawRoundRect(
                        brush =
                            Brush.radialGradient(
                                colors =
                                    listOf(
                                        Color.White.copy(alpha = lerpFloat(0.045f, 0.11f, focus)),
                                        Color.Transparent,
                                    ),
                                center = Offset(w * 0.5f, h * 0.34f),
                                radius = w * 0.44f,
                            ),
                        cornerRadius = corner,
                    )
                }

                Column(
                    modifier =
                        Modifier.fillMaxSize()
                            .padding(
                                start = (18f * scaleFactor).dp,
                                end = (18f * scaleFactor).dp,
                                top = (22f * scaleFactor).dp,
                                bottom = (18f * scaleFactor).dp,
                            ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Upper Pure Floating Monochrome Brand Emblem (no nested rectangle, no square medallion box)
                    Box(
                        modifier = Modifier.fillMaxWidth().weight(0.56f),
                        contentAlignment = Alignment.Center,
                    ) {
                        val iconSize = (lerpFloat(54f, 70f, focus) * scaleFactor).dp
                        Image(
                            imageVector = portalBrandIcon(item.kind),
                            contentDescription = null,
                            modifier = Modifier.size(iconSize),
                            colorFilter =
                                ColorFilter.tint(
                                    Color(0xFFF5F7FB).copy(alpha = lerpFloat(0.72f, 0.99f, focus))
                                ),
                        )
                    }

                    // Lower Clean Editorial Typography & Center-Only Pill CTA
                    Column(
                        modifier =
                            Modifier.fillMaxWidth()
                                .weight(0.44f)
                                .padding(
                                    top = (lerpFloat(14f, 4f, pose.ctaVisibility) * scaleFactor).dp,
                                ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy((5f * scaleFactor).dp),
                        ) {
                            PVText(
                                text = item.title,
                                style =
                                    PicoTheme.typography.titleLarge.copy(
                                        fontSize = (lerpFloat(18f, 21f, focus) * scaleFactor).sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = (-0.3).sp,
                                    ),
                                color = Color.White.copy(alpha = lerpFloat(0.76f, 0.99f, focus)),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                            PVText(
                                text = item.subtitle,
                                style =
                                    PicoTheme.typography.bodySmall.copy(
                                        fontSize = (12f * scaleFactor).sp,
                                        fontWeight = FontWeight.Normal,
                                    ),
                                color = Color.White.copy(alpha = lerpFloat(0.46f, 0.70f, focus)),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }

                        // Center-only Frosted White Pill CTA (strictly rendered only for the focused card)
                        if (isCenterFocused && pose.ctaVisibility > 0.05f) {
                            PortalPrimaryCtaPill(
                                label = item.ctaLabel,
                                scaleFactor = scaleFactor,
                                visibility = pose.ctaVisibility,
                                enabled = interactive && pose.ctaVisibility > 0.5f,
                                onClick = onCtaClick,
                            )
                        } else {
                            Spacer(Modifier.height((8f * scaleFactor).dp))
                        }
                    }
                }

                // Depth dimming scrim drawn directly with sleeveShape (never un-clips on HWUI hover)
                val dimScrim = (1f - lum) * 0.28f
                if (dimScrim > 0.01f) {
                    Box(
                        Modifier.matchParentSize()
                            .background(Color(0xFF030407).copy(alpha = dimScrim), sleeveShape)
                    )
                }

                // Sleek eye-gaze hover wake — drawn strictly with sleeveShape (zero milky wash, zero 90° corners)
                if (interactive) {
                    val hoverRimBrush =
                        remember(accentColor, isCenterFocused) {
                            Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = if (isCenterFocused) 0.72f else 0.78f),
                                0.45f to accentColor.copy(alpha = if (isCenterFocused) 0.44f else 0.54f),
                                1.0f to Color.White.copy(alpha = 0.26f),
                            )
                        }
                    val hoverFillBrush =
                        remember(accentColor, isCenterFocused) {
                            Brush.verticalGradient(
                                0.0f to Color.White.copy(alpha = if (isCenterFocused) 0.05f else 0.065f),
                                0.45f to accentColor.copy(alpha = if (isCenterFocused) 0.03f else 0.055f),
                                1.0f to Color.Transparent,
                            )
                        }
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect { ctx ->
                                animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                    alpha(if (ctx.isActive) 1f else 0f)
                                }
                            }
                            .background(hoverFillBrush, sleeveShape)
                            .border(
                                BorderStroke(if (isCenterFocused) 1.5.dp else 1.65.dp, hoverRimBrush),
                                sleeveShape,
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun PortalPrimaryCtaPill(
    label: String,
    scaleFactor: Float,
    visibility: Float,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val group = remember(label) { SpatialHoverEffectGroup.obtain() }
    val pillBrush =
        remember {
            Brush.verticalGradient(
                0.0f to Color(0xFFF7F8FA),
                1.0f to Color(0xFFE4E7EE),
            )
        }
    Box(
        modifier =
            Modifier.fillMaxWidth()
                .height((40f * scaleFactor).dp)
                .graphicsLayer {
                    val s = lerpFloat(0.92f, 1f, visibility)
                    scaleX = s
                    scaleY = s
                    alpha = visibility
                }
                .let { base ->
                    if (enabled) {
                        base.spatialHoverEffectGroup(
                                group.behavior(SpatialHoverEffectGroup.Behavior.Responder)
                            )
                            .spatialHoverEffect { ctx ->
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    scale(if (ctx.isActive) 1.032f else 1f)
                                }
                            }
                    } else {
                        base
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.fillMaxSize()
                    .clip(CircleShape)
                    .let { base ->
                        if (enabled) {
                            base.spatialHoverEffectGroup(group)
                                .silentClick(label = label, on = onClick)
                        } else {
                            base
                        }
                    }
                    .background(pillBrush, CircleShape)
                    .border(BorderStroke(0.75.dp, Color.White.copy(alpha = 0.85f)), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            PVText(
                text = label,
                style =
                    PicoTheme.typography.titleSmall.copy(
                        fontSize = (13.5f * scaleFactor).sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.2.sp,
                    ),
                color = Color(0xFF0E1014),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun PortalPaginationDots(
    count: Int,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until count) {
            val active = i == activeIndex
            val dotWidth by
                animateDpAsState(
                    targetValue = if (active) 22.dp else 6.dp,
                    animationSpec = composeTween(durationMillis = 220, easing = FastOutSlowInEasing),
                    label = "portalDotWidth_$i",
                )
            val dotGroup = remember(i) { SpatialHoverEffectGroup.obtain() }
            Box(
                modifier =
                    Modifier.height(22.dp)
                        .clip(CircleShape)
                        .spatialHoverEffectGroup(dotGroup)
                        .silentClick(label = "第 ${i + 1} 项") { onSelect(i) }
                        .padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier.width(dotWidth)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(
                                Color.White.copy(alpha = if (active) 0.96f else 0.42f)
                            )
                )
            }
        }
    }
}

@Composable
private fun PortalGhostFooterLink(
    label: String,
    scaleFactor: Float,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val group = remember(label) { SpatialHoverEffectGroup.obtain() }
    val textShadow = remember { Shadow(Color.Black.copy(alpha = 0.80f), Offset(0f, 2f), 14f) }
    Box(
        modifier =
            Modifier.height((38f * scaleFactor).dp)
                .let { base ->
                    if (enabled) {
                        base.spatialHoverEffectGroup(
                                group.behavior(SpatialHoverEffectGroup.Behavior.Responder)
                            )
                            .spatialHoverEffect { ctx ->
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    scale(if (ctx.isActive) 1.03f else 1f)
                                }
                            }
                    } else {
                        base
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier.height((38f * scaleFactor).dp)
                    .clip(CircleShape)
                    .let { base ->
                        if (enabled) {
                            base.spatialHoverEffectGroup(group)
                                .silentClick(label = label, on = onClick)
                        } else {
                            base
                        }
                    },
            contentAlignment = Alignment.Center,
        ) {
            if (enabled) {
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect { ctx ->
                            animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                alpha(if (ctx.isActive) 1f else 0f)
                            }
                        }
                        .background(Color.White.copy(alpha = 0.14f), CircleShape)
                        .border(BorderStroke(0.6.dp, Color.White.copy(alpha = 0.26f)), CircleShape)
                )
            }
            PVText(
                text = label,
                modifier = Modifier.padding(horizontal = (18f * scaleFactor).dp),
                style =
                    PicoTheme.typography.bodyMedium.copy(
                        fontSize = (14f * scaleFactor).sp,
                        fontWeight = FontWeight.Medium,
                        shadow = textShadow,
                    ),
                color = Color.White.copy(alpha = 0.95f),
            )
        }
    }
}
