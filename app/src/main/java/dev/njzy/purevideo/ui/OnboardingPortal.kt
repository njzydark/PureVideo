package dev.njzy.purevideo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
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
import com.pico.spatial.ui.foundation.material.backgroundMaterial
import com.pico.spatial.ui.platform.Material
import com.pico.spatial.ui.platform.MaterialHighlight
import dev.njzy.purevideo.R
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign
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
const val DEFAULT_PORTAL_CENTER_INDEX = 2

val BUILT_IN_SOURCE_PORTAL_ITEMS: List<SourcePortalItem> =
    listOf(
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
    )

fun buildSourcePortalItems(
    extraPlugins: List<SourcePortalItem> = emptyList(),
): List<SourcePortalItem> =
    if (extraPlugins.isEmpty()) BUILT_IN_SOURCE_PORTAL_ITEMS
    else (BUILT_IN_SOURCE_PORTAL_ITEMS + extraPlugins).distinctBy { it.id }

fun resolveDefaultPortalFocusIndex(
    items: List<SourcePortalItem> = BUILT_IN_SOURCE_PORTAL_ITEMS,
): Int {
    if (items.isEmpty()) return 0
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
        OnboardingPortalMode.FIRST_LAUNCH -> "选择你的片库来源"
        OnboardingPortalMode.ADD_SOURCE -> "添加媒体来源"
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

// Clean upright spatial depth shelf: zero awkward Y-skew/distortion, symmetric left-right spacing,
// genuine stereoscopic +Z elevation on the focused center sleeve, and zero window-edge clipping at ±3.
private val SHELF_STEP_X_DP = floatArrayOf(0f, 224f, 404f, 542f, 650f)
private val SHELF_STEP_Z_DP = floatArrayOf(46f, 22f, 8f, 0f, 0f)
private val SHELF_STEP_SCALE = floatArrayOf(1.00f, 0.86f, 0.74f, 0.63f, 0.56f)
private val SHELF_STEP_ALPHA = floatArrayOf(1.00f, 0.96f, 0.86f, 0.60f, 0.00f)
private val SHELF_STEP_LUMINANCE = floatArrayOf(1.00f, 0.80f, 0.62f, 0.46f, 0.30f)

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

    // Phase 3: Portal <-> Form recede choreography
    val recedeProgress by
        animateFloatAsState(
            targetValue = if (receded) 1f else 0f,
            animationSpec = composeTween(durationMillis = 240, easing = FastOutSlowInEasing),
            label = "portalRecede",
        )

    // Phase 4: Portal -> Library contract & fade choreography
    val exitProgress by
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
        val scaleFactor = computePortalScaleFactor(maxWidth.value, maxHeight.value)
        val cardWidth = (234f * scaleFactor).dp
        val cardHeight = (351f * scaleFactor).dp // Strict 2:3 collector sleeve ratio
        val cardStepPx = with(density) { (224f * scaleFactor).dp.toPx().coerceAtLeast(120f) }

        val chromeAlpha = (1f - recedeProgress).coerceIn(0f, 1f) * (1f - exitProgress)

        Column(
            modifier =
                Modifier.fillMaxSize()
                    .padding(
                        top = (26f * scaleFactor).dp,
                        bottom = (20f * scaleFactor).dp,
                    ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // 1. Floating Minimalist Spatial Header (zero heavy background pill)
            PortalFloatingHeader(
                subtitle = resolvePortalHeaderSubtitle(mode),
                scaleFactor = scaleFactor,
                modifier =
                    Modifier.graphicsLayer {
                        val h = headerEnter.value
                        alpha = h * chromeAlpha
                        translationY = (1f - h) * (-10.dp.toPx()) - exitProgress * 8.dp.toPx()
                    },
            )

            // 2. Upright 3D Depth-Layered Spatial Sleeve Stage
            val stageHeight = cardHeight + (76f * scaleFactor).dp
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
                val currentVirtual = virtualIndexAnim.value
                safeItems.forEachIndexed { idx, item ->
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
                            PortalCollectorSleeve(
                                item = item,
                                pose = pose,
                                cardWidth = cardWidth,
                                cardHeight = cardHeight,
                                scaleFactor = scaleFactor,
                                isCenterFocused = isCenterFocused,
                                interactive = !receded && !exiting,
                                onCardClick = {
                                    when (val out = resolvePortalCardTapAction(idx, clampedFocus, safeItems)) {
                                        is PortalRouteOutcome.FocusIndex -> {
                                            SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                                            onFocusIndexChange(out.index)
                                        }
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

            // 3. Minimal Pagination Dots + Whisper-Quiet Floating Ghost Footer Link
            Column(
                modifier =
                    Modifier.graphicsLayer {
                        val f = footerEnter.value
                        alpha = f * chromeAlpha
                        translationY = (1f - f) * 8.dp.toPx() + exitProgress * 6.dp.toPx()
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy((12f * scaleFactor).dp),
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
private fun PortalFloatingHeader(
    subtitle: String,
    scaleFactor: Float,
    modifier: Modifier = Modifier,
) {
    val titleShadow = remember { Shadow(Color.Black.copy(alpha = 0.78f), Offset(0f, 2f), 14f) }
    val subShadow = remember { Shadow(Color.Black.copy(alpha = 0.78f), Offset(0f, 2f), 14f) }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy((5f * scaleFactor).dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy((10f * scaleFactor).dp),
        ) {
            Box(
                modifier =
                    Modifier.size((28f * scaleFactor).dp)
                        .clip(CircleShape)
                        .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(id = R.mipmap.ic_spatial_launcher),
                    contentDescription = "PureVideo",
                    modifier = Modifier.fillMaxSize(),
                )
            }
            PVText(
                text = "PureVideo",
                style =
                    PicoTheme.typography.headlineMedium.copy(
                        fontSize = (24f * scaleFactor).sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.4).sp,
                        shadow = titleShadow,
                    ),
                color = Color.White,
            )
        }
        PVText(
            text = subtitle,
            style =
                PicoTheme.typography.bodyMedium.copy(
                    fontSize = (13.5f * scaleFactor).sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.25.sp,
                    shadow = subShadow,
                ),
            color = Color.White.copy(alpha = 0.94f),
        )
    }
}

@Composable
private fun PortalCollectorSleeve(
    item: SourcePortalItem,
    pose: PortalSleevePose,
    cardWidth: Dp,
    cardHeight: Dp,
    scaleFactor: Float,
    isCenterFocused: Boolean,
    interactive: Boolean,
    onCardClick: () -> Unit,
    onCtaClick: () -> Unit,
) {
    val density = LocalDensity.current
    val sleeveRadius = (22f * scaleFactor).dp
    val sleeveShape = RoundedCornerShape(sleeveRadius)
    val panelRadius = (15f * scaleFactor).dp
    val panelShape = RoundedCornerShape(panelRadius)
    val cardHoverGroup = remember(item.id) { SpatialHoverEffectGroup.obtain() }

    val focus = pose.focusWeight
    val lum = pose.contentLuminance
    val accentColor = remember(item.accentTint) { Color(item.accentTint) }

    // Generous inner padding inside zOffset so hover-scaled sleeve corners NEVER clip on PICO OS 6.
    // Keep zOffset attached unconditionally (0f -> 46f) so PICO Spatial Compose updates in place
    // without stale hardware layer ghosting during focus switches.
    val zPadH = (16f * scaleFactor).dp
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
        val rimBrush =
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = lerpFloat(0.18f, 0.44f, focus)),
                0.35f to Color.White.copy(alpha = lerpFloat(0.09f, 0.20f, focus)),
                1.0f to Color.White.copy(alpha = lerpFloat(0.05f, 0.11f, focus)),
            )
        // Rich smoked obsidian glass on BOTH center and flanking cards (never milky washed-out fog over sunlit walls)
        val sleeveFillBrush =
            Brush.verticalGradient(
                0.0f to Color(0xFF14161D).copy(alpha = lerpFloat(0.86f, 0.89f, focus)),
                0.55f to Color(0xFF0C0D12).copy(alpha = lerpFloat(0.90f, 0.92f, focus)),
                1.0f to Color(0xFF08090D).copy(alpha = lerpFloat(0.92f, 0.95f, focus)),
            )
        val topSheenBrush =
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = lerpFloat(0.03f, 0.08f, focus)),
                0.22f to Color.White.copy(alpha = 0.01f),
                1.0f to Color.Transparent,
            )

        // IMPORTANT: spatialHoverEffect precedes clip/background/border per AGENTS.md spatial rules
        Box(
            modifier =
                Modifier.size(cardWidth, cardHeight)
                    .graphicsLayer {
                        scaleX = pose.scale
                        scaleY = pose.scale
                        alpha = pose.alpha
                    }
                    .let { base ->
                        if (interactive) {
                            base.spatialHoverEffectGroup(cardHoverGroup)
                                .silentClick(
                                    label =
                                        if (isCenterFocused) "${item.title} · ${item.ctaLabel}"
                                        else item.title,
                                    on = onCardClick,
                                )
                                .spatialHoverEffect { ctx ->
                                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                        scale(if (ctx.isActive) (if (isCenterFocused) 1.02f else 1.032f) else 1f)
                                    }
                                }
                        } else {
                            base
                        }
                    }
                    .clip(sleeveShape)
                    .backgroundMaterial(
                        enable = true,
                        style = Material.Regular,
                        highlight = MaterialHighlight.Automatic,
                    )
                    .background(sleeveFillBrush)
                    .background(topSheenBrush)
                    .border(BorderStroke(1.dp, rimBrush), sleeveShape),
        ) {
            // Subtle eye-gaze rim lift (whisper-soft, never white fog)
            if (interactive) {
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect { ctx ->
                            animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                alpha(if (ctx.isActive) 1f else 0f)
                            }
                        }
                        .clip(sleeveShape)
                        .background(Color.White.copy(alpha = 0.045f))
                        .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.30f)), sleeveShape)
                )
            }

            Column(
                modifier =
                    Modifier.fillMaxSize()
                        .padding(
                            start = (12f * scaleFactor).dp,
                            end = (12f * scaleFactor).dp,
                            top = (12f * scaleFactor).dp,
                            bottom = (14f * scaleFactor).dp,
                        ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Upper Bespoke Architectural Cover Artwork (~58% height)
                Box(
                    modifier =
                        Modifier.fillMaxWidth()
                            .weight(0.58f)
                            .clip(panelShape)
                            .border(
                                BorderStroke(
                                    0.75.dp,
                                    Brush.verticalGradient(
                                        0f to accentColor.copy(alpha = lerpFloat(0.16f, 0.34f, focus)),
                                        0.4f to Color.White.copy(alpha = lerpFloat(0.08f, 0.14f, focus)),
                                        1f to Color.White.copy(alpha = 0.05f),
                                    ),
                                ),
                                panelShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    // Procedural source-specific cinema cover artwork
                    Canvas(Modifier.matchParentSize()) {
                        drawPortalCoverArtwork(
                            item = item,
                            accent = accentColor,
                            focus = focus,
                            luminance = lum,
                        )
                    }

                    // Precision top-right editorial micro-badge (e.g. 4K HDR / 3D ISO / 4K 弹幕)
                    if (item.coverBadge.isNotBlank()) {
                        Box(
                            modifier =
                                Modifier.align(Alignment.TopEnd)
                                    .padding(top = (9f * scaleFactor).dp, end = (9f * scaleFactor).dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.42f))
                                    .border(
                                        0.6.dp,
                                        Color.White.copy(alpha = lerpFloat(0.12f, 0.22f, focus)),
                                        CircleShape,
                                    )
                                    .padding(horizontal = (7.5f * scaleFactor).dp, vertical = (2.5f * scaleFactor).dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            PVText(
                                text = item.coverBadge,
                                style =
                                    PicoTheme.typography.labelSmall.copy(
                                        fontSize = (9.5f * scaleFactor).sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.45.sp,
                                    ),
                                color = Color.White.copy(alpha = lerpFloat(0.58f, 0.86f, focus)),
                            )
                        }
                    }

                    // Elevated glass medallion framing the crisp monochrome brand emblem
                    val medallionSize = (lerpFloat(68f, 78f, focus) * scaleFactor).dp
                    val iconSize = (lerpFloat(36f, 44f, focus) * scaleFactor).dp
                    Box(
                        modifier =
                            Modifier.size(medallionSize)
                                .clip(RoundedCornerShape((22f * scaleFactor).dp))
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.White.copy(alpha = lerpFloat(0.09f, 0.14f, focus)),
                                        1f to Color(0xFF0A0C12).copy(alpha = 0.56f),
                                    )
                                )
                                .border(
                                    BorderStroke(
                                        0.9.dp,
                                        Brush.verticalGradient(
                                            0f to Color.White.copy(alpha = lerpFloat(0.20f, 0.38f, focus)),
                                            0.55f to accentColor.copy(alpha = lerpFloat(0.18f, 0.36f, focus)),
                                            1f to Color.White.copy(alpha = 0.08f),
                                        ),
                                    ),
                                    RoundedCornerShape((22f * scaleFactor).dp),
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            imageVector = portalBrandIcon(item.kind),
                            contentDescription = null,
                            modifier = Modifier.size(iconSize),
                            colorFilter =
                                ColorFilter.tint(
                                    Color(0xFFF3F6FA).copy(alpha = lerpFloat(0.74f, 0.98f, focus))
                                ),
                        )
                    }
                }

                // Lower Metadata & Focused Pill CTA Area (~42% height)
                Column(
                    modifier =
                        Modifier.fillMaxWidth()
                            .weight(0.42f)
                            .padding(
                                top = (lerpFloat(22f, 12f, pose.ctaVisibility) * scaleFactor).dp,
                                start = (4f * scaleFactor).dp,
                                end = (4f * scaleFactor).dp,
                            ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy((4f * scaleFactor).dp),
                    ) {
                        PVText(
                            text = item.title,
                            style =
                                PicoTheme.typography.titleLarge.copy(
                                    fontSize = (18.5f * scaleFactor).sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                ),
                            color = Color.White.copy(alpha = lerpFloat(0.78f, 0.98f, focus)),
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                        PVText(
                            text = item.subtitle,
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = (11.5f * scaleFactor).sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                            color = Color.White.copy(alpha = lerpFloat(0.50f, 0.70f, focus)),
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
                        Spacer(Modifier.height((6f * scaleFactor).dp))
                    }
                }
            }

            // Subtle depth dimming scrim on non-focused flanking sleeves (preserves dark obsidian glass richness)
            val dimScrim = (1f - lum) * 0.42f
            if (dimScrim > 0.01f) {
                Box(
                    Modifier.matchParentSize()
                        .clip(sleeveShape)
                        .background(Color(0xFF040508).copy(alpha = dimScrim))
                )
            }
        }
    }
}

/**
 * Bespoke architectural dark-luxury cover artwork per media source:
 * restrained studio lighting, precision hairline geometry, and source-specific visual motifs
 * (zero loud neon, zero stock clutter, crisp at 4K Micro-OLED).
 */
private fun DrawScope.drawPortalCoverArtwork(
    item: SourcePortalItem,
    accent: Color,
    focus: Float,
    luminance: Float,
) {
    val w = size.width
    val h = size.height
    val mood = lerpFloat(0.62f, 1.0f, focus) * luminance

    // 1. Rich obsidian base with directional studio gradient
    val baseTop =
        when (item.kind) {
            Kind.EMBY -> Color(0xFF0B1F15)
            Kind.JELLYFIN -> Color(0xFF16102B)
            Kind.BILI -> Color(0xFF241120)
            Kind.SMB -> Color(0xFF0D192B)
            Kind.DAV -> Color(0xFF0A1D26)
            Kind.LOCAL -> Color(0xFF21180E)
            else -> Color(0xFF131620)
        }
    val baseBottom = Color(0xFF07080C)
    drawRect(
        brush =
            Brush.verticalGradient(
                0.0f to baseTop,
                0.68f to Color(0xFF0B0D13),
                1.0f to baseBottom,
            )
    )

    // 2. Sculptural optical key-light bloom (controlled, tasteful dark-luxury glow)
    drawRect(
        brush =
            Brush.radialGradient(
                colors =
                    listOf(
                        accent.copy(alpha = 0.24f * mood),
                        accent.copy(alpha = 0.08f * mood),
                        Color.Transparent,
                    ),
                center = Offset(w * 0.5f, h * 0.42f),
                radius = maxOf(w, h) * 0.78f,
            )
    )

    // 3. Secondary subtle counter-light for dimensionality
    val secondaryAccent =
        when (item.kind) {
            Kind.EMBY -> Color(0xFF2DD4BF)
            Kind.JELLYFIN -> Color(0xFF00A4DC)
            Kind.BILI -> Color(0xFF23ADE5)
            Kind.SMB -> Color(0xFF7DD3FC)
            Kind.DAV -> Color(0xFF2DD4BF)
            Kind.LOCAL -> Color(0xFFF59E0B)
            else -> accent
        }
    drawRect(
        brush =
            Brush.radialGradient(
                colors =
                    listOf(
                        secondaryAccent.copy(alpha = 0.11f * mood),
                        Color.Transparent,
                    ),
                center = Offset(w * 0.86f, h * 0.88f),
                radius = maxOf(w, h) * 0.62f,
            )
    )

    // 4. Bespoke architectural line-art motif per source (quiet obsidian restraint so brand icon stays hero)
    val lineAlpha = 0.095f * mood
    val hiLineAlpha = 0.165f * mood
    when (item.kind) {
        Kind.EMBY -> {
            // Subtle architectural cinema poster-wall mosaic tiles in background
            val cols = 3
            val rows = 2
            val padX = w * 0.08f
            val padY = h * 0.14f
            val gap = w * 0.045f
            val tileW = (w - padX * 2f - gap * (cols - 1)) / cols
            val tileH = (h - padY * 2f - gap * (rows - 1)) / rows
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val x = padX + c * (tileW + gap)
                    val y = padY + r * (tileH + gap) + (if (c == 1) -h * 0.03f else h * 0.02f)
                    val isAccentTile = (r == 0 && c == 2) || (r == 1 && c == 0)
                    drawRoundRect(
                        color = if (isAccentTile) accent.copy(alpha = 0.065f * mood) else Color.White.copy(alpha = 0.032f * mood),
                        topLeft = Offset(x, y),
                        size = Size(tileW, tileH),
                        cornerRadius = CornerRadius(w * 0.035f, w * 0.035f),
                    )
                    drawRoundRect(
                        color = if (isAccentTile) accent.copy(alpha = hiLineAlpha) else Color.White.copy(alpha = lineAlpha),
                        topLeft = Offset(x, y),
                        size = Size(tileW, tileH),
                        cornerRadius = CornerRadius(w * 0.035f, w * 0.035f),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }

        Kind.JELLYFIN -> {
            // Concentric optical direct-stream rings + soft diagonal aurora beam
            val center = Offset(w * 0.5f, h * 0.5f)
            listOf(0.28f, 0.42f, 0.56f).forEachIndexed { idx, frac ->
                val radius = minOf(w, h) * frac
                drawCircle(
                    color = (if (idx == 1) secondaryAccent else accent).copy(alpha = (0.14f - idx * 0.03f) * mood),
                    radius = radius,
                    center = center,
                    style = Stroke(width = (1.1f - idx * 0.15f).dp.toPx()),
                )
            }
            val wave =
                Path().apply {
                    moveTo(0f, h * 0.76f)
                    cubicTo(w * 0.30f, h * 0.62f, w * 0.65f, h * 0.88f, w, h * 0.68f)
                }
            drawPath(
                path = wave,
                brush = Brush.horizontalGradient(listOf(accent.copy(alpha = 0.04f), secondaryAccent.copy(alpha = 0.19f * mood), accent.copy(alpha = 0.04f))),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
            )
        }

        Kind.BILI -> {
            // Floating spatial danmaku light-stream capsules across upper & lower depth planes
            val lanes =
                listOf(
                    Triple(0.08f, 0.20f, 0.34f),
                    Triple(0.54f, 0.26f, 0.36f),
                    Triple(0.14f, 0.74f, 0.44f),
                    Triple(0.62f, 0.82f, 0.28f),
                    Triple(0.06f, 0.85f, 0.24f),
                )
            lanes.forEachIndexed { idx, (xFrac, yFrac, wFrac) ->
                val barH = h * 0.048f
                val barW = w * wFrac
                val tint = if (idx % 2 == 0) accent else secondaryAccent
                drawRoundRect(
                    color = tint.copy(alpha = 0.095f * mood),
                    topLeft = Offset(w * xFrac, h * yFrac),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                )
                drawRoundRect(
                    color = tint.copy(alpha = 0.18f * mood),
                    topLeft = Offset(w * xFrac, h * yFrac),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(barH / 2f, barH / 2f),
                    style = Stroke(width = 0.85.dp.toPx()),
                )
            }
        }

        Kind.SMB -> {
            // Optical Blu-ray disc reflection arcs + precision NAS bay horizontal rails
            val discCenter = Offset(w * 0.5f, h * 0.5f)
            drawCircle(
                brush =
                    Brush.sweepGradient(
                        0.0f to Color.White.copy(alpha = 0.03f * mood),
                        0.22f to accent.copy(alpha = 0.18f * mood),
                        0.45f to Color.White.copy(alpha = 0.04f * mood),
                        0.72f to secondaryAccent.copy(alpha = 0.15f * mood),
                        1.0f to Color.White.copy(alpha = 0.03f * mood),
                        center = discCenter,
                    ),
                radius = minOf(w, h) * 0.42f,
                center = discCenter,
                style = Stroke(width = minOf(w, h) * 0.065f),
            )
            listOf(0.20f, 0.80f).forEach { yFrac ->
                drawLine(
                    brush =
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = lineAlpha), Color.Transparent)
                        ),
                    start = Offset(w * 0.12f, h * yFrac),
                    end = Offset(w * 0.88f, h * yFrac),
                    strokeWidth = 1.dp.toPx(),
                )
            }
        }

        Kind.DAV -> {
            // Remote cloud constellation orbital arcs & subtle horizon grid
            val center = Offset(w * 0.5f, h * 0.56f)
            drawArc(
                color = accent.copy(alpha = 0.16f * mood),
                startAngle = 195f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(center.x - w * 0.42f, center.y - h * 0.34f),
                size = Size(w * 0.84f, h * 0.68f),
                style = Stroke(width = 1.1.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = secondaryAccent.copy(alpha = 0.12f * mood),
                startAngle = 205f,
                sweepAngle = 130f,
                useCenter = false,
                topLeft = Offset(center.x - w * 0.32f, center.y - h * 0.24f),
                size = Size(w * 0.64f, h * 0.48f),
                style = Stroke(width = 0.9.dp.toPx(), cap = StrokeCap.Round),
            )
            listOf(Offset(w * 0.18f, h * 0.34f), Offset(w * 0.82f, h * 0.32f), Offset(w * 0.24f, h * 0.76f), Offset(w * 0.78f, h * 0.74f))
                .forEach { pt ->
                    drawCircle(color = accent.copy(alpha = 0.30f * mood), radius = 2.1.dp.toPx(), center = pt)
                }
        }

        Kind.LOCAL -> {
            // Layered architectural glass vault cards & film-frame side perforations
            val backRectW = w * 0.68f
            val backRectH = h * 0.54f
            drawRoundRect(
                color = accent.copy(alpha = 0.06f * mood),
                topLeft = Offset((w - backRectW) * 0.5f, h * 0.17f),
                size = Size(backRectW, backRectH),
                cornerRadius = CornerRadius(w * 0.055f, w * 0.055f),
                style = Stroke(width = 1.dp.toPx()),
            )
            drawRoundRect(
                color = Color.White.copy(alpha = lineAlpha),
                topLeft = Offset((w - backRectW * 1.12f) * 0.5f, h * 0.25f),
                size = Size(backRectW * 1.12f, backRectH * 1.04f),
                cornerRadius = CornerRadius(w * 0.06f, w * 0.06f),
                style = Stroke(width = 0.9.dp.toPx()),
            )
            // Minimalist cinema film-frame notches along left & right edges
            val notchH = h * 0.045f
            val notchW = w * 0.032f
            for (i in 0 until 4) {
                val y = h * (0.20f + i * 0.18f)
                drawRoundRect(
                    color = accent.copy(alpha = 0.14f * mood),
                    topLeft = Offset(w * 0.055f, y),
                    size = Size(notchW, notchH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
                drawRoundRect(
                    color = accent.copy(alpha = 0.14f * mood),
                    topLeft = Offset(w * 0.945f - notchW, y),
                    size = Size(notchW, notchH),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }

        else -> {
            // Clean architectural radial rings for future JS plugins
            drawCircle(
                color = accent.copy(alpha = 0.22f * mood),
                radius = minOf(w, h) * 0.38f,
                center = Offset(w * 0.5f, h * 0.5f),
                style = Stroke(width = 1.1.dp.toPx()),
            )
        }
    }

    // 5. Crisp optical glass top specular sheen & soft vignette framing
    drawRect(
        brush =
            Brush.verticalGradient(
                0.0f to Color.White.copy(alpha = 0.08f * mood),
                0.20f to Color.Transparent,
                0.78f to Color.Transparent,
                1.0f to Color.Black.copy(alpha = 0.34f),
            )
    )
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
                        base.spatialHoverEffectGroup(group)
                            .silentClick(label = label, on = onClick)
                            .spatialHoverEffect { ctx ->
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    scale(if (ctx.isActive) 1.032f else 1f)
                                }
                            }
                    } else {
                        base
                    }
                }
                .clip(CircleShape)
                .background(pillBrush)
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
            Box(
                modifier =
                    Modifier.height(20.dp)
                        .silentClick(label = "第 ${i + 1} 项") { onSelect(i) }
                        .padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier.width(dotWidth)
                            .height(6.dp)
                            .clip(CircleShape)
                            .background(
                                Color.White.copy(alpha = if (active) 0.96f else 0.36f)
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
                        base.spatialHoverEffectGroup(group)
                            .silentClick(label = label, on = onClick)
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
        if (enabled) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect { ctx ->
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (ctx.isActive) 1f else 0f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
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
