package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.Chapter
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.source.SeekPreviewFrame
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal val TIMELINE_RAIL_HIT_HEIGHT = 44.dp
internal val TIMELINE_PREVIEW_LANE_HEIGHT = 34.dp
internal val TIMELINE_PREVIEW_GAP = 6.dp
private val TIMELINE_END_PAD = 12.dp
private val TIMELINE_THUMB_GRAB_RADIUS = 28.dp
private val TIMELINE_GAZE_CELL_STEP = 10.dp

const val BUFFERED_POSITION_QUANTIZE_MS = 500L
const val TIMELINE_THUMB_CARD_WIDTH_DP = 168f
const val TIMELINE_THUMB_CARD_MIN_HEIGHT_DP = 70f
const val TIMELINE_THUMB_CARD_MAX_HEIGHT_DP = 112f
const val TIMELINE_THUMB_CARD_DEFAULT_HEIGHT_DP = 95f

private val GENERIC_CHAPTER_NAME_REGEX =
    Regex("""^(?:第\s*\d+\s*章|Chapter\s*\d+)$""", RegexOption.IGNORE_CASE)

/** Returns true for local files or offline cached media where a buffered-progress rail is suppressed. */
fun isLocalOrOfflinePlaybackUrl(kind: Kind, url: String): Boolean =
    kind == Kind.LOCAL ||
        kind == Kind.OFFLINE ||
        url.startsWith("content:", ignoreCase = true) ||
        url.startsWith("file:", ignoreCase = true) ||
        url.startsWith("/")

/**
 * Pure JVM resolver for ExoPlayer buffered position display:
 * - Returns `0L` for live streams, local/offline files, 3D MVC discs, or non-positive durations.
 * - Clamps to `[0, durationMs]` and quantizes to [quantizeStepMs] (`500 ms` default) to prevent
 *   high-frequency Compose recompositions, while snapping cleanly to `durationMs` when 100% buffered.
 */
fun resolveBufferedPositionMs(
    rawBufferedMs: Long,
    durationMs: Long,
    isLive: Boolean,
    isLocalPlayback: Boolean,
    isMvc: Boolean,
    quantizeStepMs: Long = BUFFERED_POSITION_QUANTIZE_MS,
): Long {
    if (isLive || isLocalPlayback || isMvc || durationMs <= 0L || rawBufferedMs <= 0L) return 0L
    val clamped = rawBufferedMs.coerceIn(0L, durationMs)
    if (clamped >= durationMs) return durationMs
    if (quantizeStepMs <= 1L) return clamped
    return (clamped / quantizeStepMs) * quantizeStepMs
}

fun computeBufferedTrackFraction(bufferedMs: Long, durationMs: Long): Float {
    if (durationMs <= 0L || bufferedMs <= 0L) return 0f
    return (bufferedMs.coerceIn(0L, durationMs).toDouble() / durationMs.toDouble())
        .toFloat()
        .coerceIn(0f, 1f)
}

data class SeekPreviewCardSize(
    val widthDp: Float,
    val heightDp: Float,
)

/**
 * Computes the frosted timeline thumbnail card size (`168 dp` wide, height matched to the decoded
 * thumbnail aspect ratio clamped within `[70, 112] dp`, defaulting to `95 dp`).
 */
fun computeTimelinePreviewCardSize(
    imageWidthPx: Int,
    imageHeightPx: Int,
    cardWidthDp: Float = TIMELINE_THUMB_CARD_WIDTH_DP,
    minHeightDp: Float = TIMELINE_THUMB_CARD_MIN_HEIGHT_DP,
    maxHeightDp: Float = TIMELINE_THUMB_CARD_MAX_HEIGHT_DP,
    defaultHeightDp: Float = TIMELINE_THUMB_CARD_DEFAULT_HEIGHT_DP,
): SeekPreviewCardSize {
    val safeW =
        if (cardWidthDp.isFinite() && cardWidthDp > 0f) cardWidthDp else TIMELINE_THUMB_CARD_WIDTH_DP
    val safeMin = minHeightDp.coerceAtLeast(1f)
    val safeMax = maxHeightDp.coerceAtLeast(safeMin)
    val safeDefault = defaultHeightDp.coerceIn(safeMin, safeMax)
    if (imageWidthPx <= 0 || imageHeightPx <= 0) {
        return SeekPreviewCardSize(safeW, safeDefault)
    }
    val aspect = imageWidthPx.toFloat() / imageHeightPx.toFloat()
    if (!aspect.isFinite() || aspect <= 0.05f) {
        return SeekPreviewCardSize(safeW, safeDefault)
    }
    return SeekPreviewCardSize(
        widthDp = safeW,
        heightDp = (safeW / aspect).coerceIn(safeMin, safeMax),
    )
}

/**
 * Strict fallback guard: renders a thumbnail preview card ONLY when a decoded bitmap is available
 * for a valid non-live VOD duration; otherwise falls back seamlessly to the clean time pill.
 */
fun shouldRenderSeekPreviewThumbnail(
    hasPreviewImage: Boolean,
    isLive: Boolean,
    durationMs: Long,
): Boolean = hasPreviewImage && !isLive && durationMs > 0L

fun computePreviewCardLeftPx(
    centerXPx: Float,
    cardWidthPx: Int,
    containerWidthPx: Int,
    marginPx: Int = 8,
): Int {
    val safeMargin = marginPx.coerceAtLeast(0)
    val safeContainer = containerWidthPx.coerceAtLeast(1)
    val clampedCardW = cardWidthPx.coerceIn(1, safeContainer)
    val maxLeft = (safeContainer - clampedCardW - safeMargin).coerceAtLeast(safeMargin)
    val minLeft = safeMargin.coerceAtMost(maxLeft)
    if (!centerXPx.isFinite()) return minLeft
    return (centerXPx - clampedCardW * 0.5f).roundToInt().coerceIn(minLeft, maxLeft)
}

/** Resolves the active named chapter at [positionMs], omitting blank or generic numbered placeholders. */
fun resolvePreviewChapterTitle(
    positionMs: Long,
    chapters: List<Chapter>,
): String? {
    if (positionMs < 0L || chapters.isEmpty()) return null
    val matched =
        chapters
            .asSequence()
            .filter { it.at <= positionMs }
            .maxByOrNull { it.at }
            ?: return null
    val title = matched.name.trim()
    if (title.isEmpty() || GENERIC_CHAPTER_NAME_REGEX.matches(title)) return null
    return title
}

/**
 * Pure pixel-exact geometry shared 1:1 between PICO compositor gaze-hover cells and pinch hit-testing.
 * Every visible gaze stop resolves to the exact same cell index and timestamp when pinched.
 */
data class SpatialScrubGeometry(
    val widthPx: Int,
    val padPx: Float,
    val grabRadiusPx: Float,
    val cellStepPx: Float,
) {
    val spanPx: Float = (widthPx - padPx * 2f).coerceAtLeast(1f)
    val cellCount: Int = (spanPx / cellStepPx.coerceAtLeast(1f)).roundToInt().coerceIn(8, 84)

    fun fractionToX(fraction: Float): Float = padPx + spanPx * fraction.coerceIn(0f, 1f)

    fun xToFraction(x: Float): Float {
        if (!x.isFinite()) return 0f
        return ((x - padPx) / spanPx).coerceIn(0f, 1f)
    }

    fun cellFraction(index: Int): Float =
        index.coerceIn(0, cellCount).toFloat() / cellCount.toFloat()

    fun cellCenterX(index: Int): Float = fractionToX(cellFraction(index))

    fun cellLeftPx(index: Int): Int =
        when {
            index <= 0 -> 0
            index > cellCount -> widthPx
            else -> (padPx + (index - 0.5f) * spanPx / cellCount).roundToInt().coerceIn(0, widthPx)
        }

    fun cellRightPx(index: Int): Int = cellLeftPx(index + 1)

    fun cellIndexAtX(x: Float): Int {
        if (!x.isFinite() || widthPx <= 0) return 0
        val approx = (xToFraction(x) * cellCount).roundToInt().coerceIn(0, cellCount)
        return when {
            approx > 0 && x < cellLeftPx(approx) -> approx - 1
            approx < cellCount && x >= cellRightPx(approx) -> approx + 1
            else -> approx
        }
    }
}

/**
 * Separates two spatial timeline interactions cleanly:
 * 1. Grabbing near the active thumb (`±28dp`) performs smooth relative dragging and commits the
 *    last held valid position on release — NEVER reading jittery pointer-up coordinates!
 * 2. Tapping anywhere else along the rail commits the exact gaze-previewed cell if the pinch
 *    stays within `touchSlop`, preventing accidental micro-drift jumps on pinch release.
 */
class ScrubInteraction(
    private val geometry: SpatialScrubGeometry,
    private val downX: Float,
    private val downY: Float,
    private val anchorFraction: Float,
    private val touchSlopPx: Float,
) {
    val isThumbDrag: Boolean =
        downX.isFinite() && abs(downX - geometry.fractionToX(anchorFraction)) <= geometry.grabRadiusPx
    val tappedCellIndex: Int = geometry.cellIndexAtX(downX)
    var tapStillValid: Boolean = !isThumbDrag
        private set
    var lastValidFraction: Float =
        if (isThumbDrag) anchorFraction.coerceIn(0f, 1f) else geometry.cellFraction(tappedCellIndex)
        private set

    fun onPointerMove(x: Float, y: Float): Float? {
        if (!x.isFinite() || !y.isFinite()) return null
        val dx = x - downX
        val dy = y - downY
        if (!isThumbDrag) {
            if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                tapStillValid = false
            }
            return null
        }
        val next = (anchorFraction + dx / geometry.spanPx).coerceIn(0f, 1f)
        lastValidFraction = next
        return next
    }

    /**
     * Resolves the final committed fraction upon pointer release WITHOUT reading the release-frame
     * coordinates (immune to PICO hand-ray pinch-release snap jitter).
     */
    fun onPointerRelease(): Float? =
        when {
            isThumbDrag -> lastValidFraction
            tapStillValid -> geometry.cellFraction(tappedCellIndex)
            else -> null
        }
}

/** Legacy compositor fade spec retained for unit-test reference; Controls now uses deterministic unmount auto-hide. */
data class ControlBarFadeSpec(
    val alpha: Float,
    val delayMillis: Int,
    val durationMillis: Int,
    val collapseBounds: Boolean,
)

fun resolveControlBarFadeSpec(idle: Boolean, gazeActive: Boolean): ControlBarFadeSpec =
    when {
        !idle ->
            ControlBarFadeSpec(
                alpha = 1f,
                delayMillis = 0,
                durationMillis = 140,
                collapseBounds = false,
            )
        gazeActive ->
            ControlBarFadeSpec(
                alpha = 1f,
                delayMillis = 0,
                durationMillis = 120,
                collapseBounds = false,
            )
        else ->
            ControlBarFadeSpec(
                alpha = 0f,
                delayMillis = 2_200,
                durationMillis = 200,
                collapseBounds = true,
            )
    }

/**
 * Clean floating scrub/tap preview lane rendered above the bottom capsule ONLY while actively
 * dragging the thumb or pressing a tap point on the timeline rail (zero 84-cell hover clutter).
 * Displays a frosted rounded thumbnail card when [previewFrame] is ready, and seamlessly falls
 * back to the clean `34 dp` time pill otherwise (never showing empty or loading placeholder boxes).
 */
@Composable
fun SpatialTimelinePreviewLane(
    barWidth: Dp,
    trackStartDp: Dp,
    trackWidthDp: Dp,
    durationMs: Long,
    activeScrubMs: Long?,
    activeTapPreviewMs: Long?,
    activeTapCenterXDp: Dp?,
    previewFrame: SeekPreviewFrame? = null,
    chapters: List<Chapter> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val trackWidthPx = with(density) { trackWidthDp.roundToPx().coerceAtLeast(1) }
    val barWidthPx = with(density) { barWidth.roundToPx().coerceAtLeast(1) }
    val trackStartPx = with(density) { trackStartDp.toPx() }
    val geometry =
        remember(trackWidthPx, density.density) {
            with(density) {
                SpatialScrubGeometry(
                    widthPx = trackWidthPx,
                    padPx = TIMELINE_END_PAD.toPx(),
                    grabRadiusPx = TIMELINE_THUMB_GRAB_RADIUS.toPx(),
                    cellStepPx = TIMELINE_GAZE_CELL_STEP.toPx(),
                )
            }
        }
    val textStyle =
        PicoTheme.typography.titleSmall.copy(
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            fontFeatureSettings = "tnum",
        )
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val showThumbCard =
        shouldRenderSeekPreviewThumbnail(
            hasPreviewImage = previewFrame != null,
            isLive = false,
            durationMs = durationMs,
        )
    val cardSize =
        if (showThumbCard && previewFrame != null) {
            computeTimelinePreviewCardSize(previewFrame.pixelWidth, previewFrame.pixelHeight)
        } else {
            null
        }
    val laneHeight = cardSize?.heightDp?.dp ?: TIMELINE_PREVIEW_LANE_HEIGHT

    Box(modifier.width(barWidth).height(laneHeight)) {
        if (durationMs <= 0L) return@Box
        val activeMs = activeScrubMs ?: activeTapPreviewMs ?: return@Box
        val centerX =
            if (activeScrubMs != null) {
                val f =
                    (activeScrubMs.toDouble() / durationMs.coerceAtLeast(1L))
                        .toFloat()
                        .coerceIn(0f, 1f)
                trackStartPx + geometry.fractionToX(f)
            } else {
                trackStartPx + with(density) { (activeTapCenterXDp ?: 0.dp).toPx() }
            }
        if (showThumbCard && previewFrame != null && cardSize != null) {
            val cardWidthPx = with(density) { cardSize.widthDp.dp.roundToPx() }
            val leftPx = computePreviewCardLeftPx(centerX, cardWidthPx, barWidthPx, marginPx = 8)
            val chapterTitle =
                remember(activeMs, chapters) { resolvePreviewChapterTitle(activeMs, chapters) }
            TimelineThumbnailPreviewCard(
                frame = previewFrame,
                timestampMs = activeMs,
                chapterTitle = chapterTitle,
                cardSize = cardSize,
                leftPx = leftPx,
            )
        } else {
            val layout =
                remember(activeMs, measurer, textStyle) {
                    measurer.measure(clock(activeMs), textStyle, maxLines = 1)
                }
            TimePreviewPillCanvas(
                textLayout = layout,
                centerXPx = centerX,
                containerWidthPx = barWidthPx,
            )
        }
    }
}

@Composable
private fun TimelineThumbnailPreviewCard(
    frame: SeekPreviewFrame,
    timestampMs: Long,
    chapterTitle: String?,
    cardSize: SeekPreviewCardSize,
    leftPx: Int,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.absoluteOffset { IntOffset(leftPx, 0) }
            .size(cardSize.widthDp.dp, cardSize.heightDp.dp)
            .clip(shape)
            .background(Color(0xEB0A0C10))
    ) {
        Image(
            bitmap = frame.image,
            contentDescription = null,
            contentScale = if (frame.aspectRatio >= 1f) ContentScale.Crop else ContentScale.Fit,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(if (chapterTitle != null) 46.dp else 32.dp)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.38f to Color(0x52000000),
                        1f to Color(0xE0040508),
                    )
                )
        )
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            if (!chapterTitle.isNullOrBlank()) {
                PVText(
                    text = chapterTitle,
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    textAlign = TextAlign.Center,
                )
            }
            PVText(
                text = clock(timestampMs),
                style =
                    PicoTheme.typography.titleSmall.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                color = Color.White,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
        Box(
            Modifier.matchParentSize()
                .border(0.75.dp, Color.White.copy(alpha = 0.22f), shape)
        )
    }
}

@Composable
private fun TimePreviewPillCanvas(
    textLayout: TextLayoutResult,
    centerXPx: Float,
    containerWidthPx: Int,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pillWPx =
        (textLayout.size.width + with(density) { 22.dp.roundToPx() })
            .coerceIn(with(density) { 64.dp.roundToPx() }, containerWidthPx)
    val leftPx =
        (centerXPx - pillWPx * 0.5f)
            .roundToInt()
            .coerceIn(8, (containerWidthPx - pillWPx - 8).coerceAtLeast(8))
    Canvas(
        Modifier.absoluteOffset { IntOffset(leftPx, 0) }
            .size(with(density) { pillWPx.toDp() }, TIMELINE_PREVIEW_LANE_HEIGHT)
            .then(modifier)
    ) {
        val r = 12.dp.toPx()
        drawRoundRect(
            color = Color(0xE60B0C10),
            cornerRadius = CornerRadius(r, r),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.24f),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = 0.75.dp.toPx()),
        )
        drawText(
            textLayoutResult = textLayout,
            topLeft =
                Offset(
                    x = (size.width - textLayout.size.width) * 0.5f,
                    y = (size.height - textLayout.size.height) * 0.5f,
                ),
        )
    }
}

@Composable
fun SpatialTimelineRail(
    durationMs: Long,
    positionMs: Long,
    scrubMs: Long?,
    onDragPreview: (Long) -> Unit,
    onTapPreviewChange: (ms: Long?, centerXDp: Dp?) -> Unit,
    onCommitSeek: (Long) -> Unit,
    onCancelScrub: () -> Unit,
    modifier: Modifier = Modifier,
    bufferedMs: Long = 0L,
) {
    val density = LocalDensity.current
    val liveDuration by rememberUpdatedState(durationMs)
    val displayMs = scrubMs ?: positionMs
    val fraction =
        if (durationMs > 0L) (displayMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f) else 0f
    val bufferedFraction = computeBufferedTrackFraction(bufferedMs, durationMs)
    val liveFraction by rememberUpdatedState(fraction)
    val cbDragPreview by rememberUpdatedState(onDragPreview)
    val cbTapPreview by rememberUpdatedState(onTapPreviewChange)
    val cbCommit by rememberUpdatedState(onCommitSeek)
    val cbCancel by rememberUpdatedState(onCancelScrub)
    var activeTapX by remember { mutableStateOf<Float?>(null) }
    val railHoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val railHoverShape = RoundedCornerShape(12.dp)

    BoxWithConstraints(
        modifier =
            modifier
                .height(TIMELINE_RAIL_HIT_HEIGHT)
                .spatialHoverEffectGroup(railHoverGroup)
                .semantics {
                    contentDescription = "播放进度条"
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val widthPx = constraints.maxWidth.coerceAtLeast(1)
        val geometry =
            remember(widthPx, density.density) {
                with(density) {
                    SpatialScrubGeometry(
                        widthPx = widthPx,
                        padPx = TIMELINE_END_PAD.toPx(),
                        grabRadiusPx = TIMELINE_THUMB_GRAB_RADIUS.toPx(),
                        cellStepPx = TIMELINE_GAZE_CELL_STEP.toPx(),
                    )
                }
            }
        val thumbX = geometry.fractionToX(fraction)
        val thumbLeft = (thumbX - geometry.grabRadiusPx).roundToInt().coerceIn(0, widthPx)
        val thumbRight = (thumbX + geometry.grabRadiusPx).roundToInt().coerceIn(thumbLeft, widthPx)

        // Restrained, cohesive whole-rail hover highlight (replaces noisy 84-cell segmented ticks)
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect { ctx ->
                    animation(tween(durationMillis = 130, easing = FastOutSlowInEasing)) {
                        alpha(if (ctx.isActive || scrubMs != null) 1f else 0f)
                    }
                }
                .clip(railHoverShape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.5.dp, Color.White.copy(alpha = 0.10f), railHoverShape)
        )

        // Base slim track + generous 44dp pointer gesture handler
        Box(
            Modifier.fillMaxWidth()
                .height(TIMELINE_RAIL_HIT_HEIGHT)
                .pointerInput(geometry) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val dur = liveDuration
                        if (dur <= 0L) return@awaitEachGesture
                        down.consume()
                        val interaction =
                            ScrubInteraction(
                                geometry = geometry,
                                downX = down.position.x,
                                downY = down.position.y,
                                anchorFraction = liveFraction,
                                touchSlopPx = viewConfiguration.touchSlop,
                            )
                        val exactTapFrac = geometry.xToFraction(down.position.x)
                        if (interaction.isThumbDrag) {
                            cbDragPreview((interaction.lastValidFraction.toDouble() * dur).roundToLong())
                        } else {
                            val clampedX = geometry.fractionToX(exactTapFrac)
                            val targetMs = (exactTapFrac.toDouble() * dur).roundToLong()
                            activeTapX = clampedX
                            cbTapPreview(targetMs, with(density) { clampedX.toDp() })
                        }
                        var committed = false
                        try {
                            while (true) {
                                val ch =
                                    awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                        ?: break
                                if (ch.isConsumed) break
                                ch.consume()
                                if (!ch.pressed) {
                                    // NEVER read ch.position on pointer-up (eliminates PICO pinch-release snap jitter)
                                    val finalFrac =
                                        if (interaction.isThumbDrag) interaction.onPointerRelease()
                                        else if (interaction.tapStillValid) exactTapFrac
                                        else null
                                    if (finalFrac != null) {
                                        committed = true
                                        cbCommit((finalFrac.toDouble() * dur).roundToLong())
                                    }
                                    break
                                }
                                val movedFrac = interaction.onPointerMove(ch.position.x, ch.position.y)
                                if (movedFrac != null) {
                                    cbDragPreview((movedFrac.toDouble() * dur).roundToLong())
                                } else if (!interaction.isThumbDrag && !interaction.tapStillValid) {
                                    activeTapX = null
                                    cbTapPreview(null, null)
                                }
                            }
                        } finally {
                            activeTapX = null
                            cbTapPreview(null, null)
                            if (!committed) cbCancel()
                        }
                    }
                }
        ) {
            // 3-layer cinema track: base (0.20f) -> buffered (0.46f) -> played (0.95f)
            Canvas(Modifier.matchParentSize()) {
                val y = center.y
                val trackH = if (scrubMs != null) 5.2.dp.toPx() else 3.8.dp.toPx()
                val startX = geometry.padPx
                val endX = geometry.padPx + geometry.spanPx
                drawLine(
                    color = Color.White.copy(alpha = 0.20f),
                    start = Offset(startX, y),
                    end = Offset(endX, y),
                    strokeWidth = trackH,
                    cap = StrokeCap.Round,
                )
                if (bufferedFraction > fraction && durationMs > 0L) {
                    val bufferedX = geometry.fractionToX(bufferedFraction).coerceIn(startX, endX)
                    if (bufferedX > startX + 0.5f) {
                        if (fraction > 0f && thumbX > startX + 0.5f) {
                            clipRect(left = thumbX) {
                                drawLine(
                                    color = Color.White.copy(alpha = 0.46f),
                                    start = Offset(startX, y),
                                    end = Offset(bufferedX, y),
                                    strokeWidth = trackH,
                                    cap = StrokeCap.Round,
                                )
                            }
                        } else {
                            drawLine(
                                color = Color.White.copy(alpha = 0.46f),
                                start = Offset(startX, y),
                                end = Offset(bufferedX, y),
                                strokeWidth = trackH,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
                if (fraction > 0f) {
                    drawLine(
                        color = Color.White.copy(alpha = 0.95f),
                        start = Offset(startX, y),
                        end = Offset(thumbX, y),
                        strokeWidth = trackH,
                        cap = StrokeCap.Round,
                    )
                }
                activeTapX?.let { tx ->
                    drawCircle(Color.White.copy(alpha = 0.28f), 8.5.dp.toPx(), Offset(tx, y))
                    drawCircle(PVColors.accent, 4.2.dp.toPx(), Offset(tx, y))
                }
            }

            // Interactive thumb with generous ±28dp grab radius and clean hover scale
            val pivotX =
                if (thumbRight > thumbLeft) ((thumbX - thumbLeft) / (thumbRight - thumbLeft)).coerceIn(0f, 1f)
                else 0.5f
            Canvas(
                Modifier.absoluteOffset { IntOffset(thumbLeft, 0) }
                    .size(with(density) { (thumbRight - thumbLeft).toDp() }, TIMELINE_RAIL_HIT_HEIGHT)
                    .spatialHoverEffect { ctx ->
                        animation(tween(durationMillis = 120, easing = FastOutSlowInEasing)) {
                            scale(
                                if (ctx.isActive || scrubMs != null) 1.38f else 1f,
                                TransformOrigin(pivotX, 0.5f),
                            )
                        }
                    }
            ) {
                val cx = thumbX - thumbLeft
                if (scrubMs != null) {
                    drawCircle(Color.White.copy(alpha = 0.24f), 11.dp.toPx(), Offset(cx, center.y))
                }
                drawCircle(Color.White, (if (scrubMs != null) 7f else 5.5f).dp.toPx(), Offset(cx, center.y))
            }
        }
    }
}
