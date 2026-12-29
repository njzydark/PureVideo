package dev.njzy.purevideo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.layout.zOffset
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.FileViewMode
import dev.njzy.purevideo.core.offline.OfflineTask
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun formatDisplayFileName(rawName: String, isFolder: Boolean): String {
    val trimmed = rawName.trim()
    if (trimmed.isEmpty()) return trimmed
    val base =
        if (isFolder) trimmed
        else trimmed.substringBeforeLast('.').ifBlank { trimmed }
    // Replace underscores and dots with spaces so long release names wrap cleanly
    // while preserving audio/version decimals (e.g. 5.1, 7.1, 2.0) and H.264 / H.265.
    val spaced =
        base
            .replace('_', ' ')
            .replace(Regex("""(?<!\b\d)\.(?!\d\b)|(?<=\b\d)\.(?!\d\b)|(?<!\b\d)\.(?=\d\b)"""), " ")
            .replace(Regex("""(?i)\b([Hh])\s+(26[45])\b"""), "$1.$2")
            .replace(Regex("""\s+"""), " ")
            .trim()
    return spaced.ifBlank { base }
}

private fun formatFileSize(bytes: Long): String =
    when {
        bytes >= 1073741824L -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        bytes >= 1048576L -> "${bytes / 1048576L} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        bytes > 0L -> "$bytes B"
        else -> ""
    }

internal fun formatFileDate(timeMs: Long): String {
    if (timeMs <= 0L) return ""
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timeMs))
    }.getOrDefault("")
}

private val FILE_3D_NAME_REGEX =
    Regex("""(?i)(?:^|[.\s_\-\[(])(3D|MVC|HSBS|FSBS|HOU|FOU)(?:[.\s_\-\])]|$)""")

internal fun detectFileBadges(e: Entry): List<String> {
    if (e.folder) return emptyList()
    val out = ArrayList<String>(2)
    if (FILE_3D_NAME_REGEX.containsMatchIn(e.name)) out += "3D"
    val ext = e.name.substringAfterLast('.', "").uppercase(Locale.US)
    if (e.iso || ext == "ISO") {
        out += "ISO"
    } else if (ext.isNotBlank() && ext.length <= 5) {
        out += ext
    }
    return out.distinct().take(2)
}

internal fun computeFileGridColumns(windowWidthDp: Float): Int =
    ((windowWidthDp - 64f) / 255f).toInt().coerceIn(2, 6)

/** Pure JVM pagination trigger guard shared by Bilibili and Media Server infinite scrolling. */
internal fun shouldTriggerAutoLoadMore(
    lastVisibleRowIndex: Int,
    totalRowCount: Int,
    hasMore: Boolean,
    loadingMore: Boolean,
    refreshing: Boolean,
    busy: Boolean,
    loadMoreError: Boolean,
    prefetchAheadRows: Int = 2,
): Boolean {
    if (!hasMore || loadingMore || refreshing || busy || loadMoreError) return false
    if (totalRowCount <= 0 || lastVisibleRowIndex < 0) return false
    val threshold = (totalRowCount - 1 - prefetchAheadRows.coerceAtLeast(1)).coerceAtLeast(0)
    return lastVisibleRowIndex >= threshold
}

/** Pure JVM pull-to-refresh progress [0f..1f] mapper. */
internal fun computePullIndicatorProgress(pullPx: Float, triggerPx: Float): Float {
    if (!pullPx.isFinite() || !triggerPx.isFinite() || triggerPx <= 1f) return 0f
    return (pullPx / triggerPx).coerceIn(0f, 1f)
}

/**
 * Pure JVM rubber-band damping displacement (dp) for the content wall during spatial overscroll:
 * smoothly yields downward with increasing resistance and hard-caps at [maxOffsetDp] (`34 dp`)
 * so cards never clip or collide with the top navigation islands.
 */
internal fun computePullRubberBandOffsetDp(
    pullPx: Float,
    maxPullPx: Float,
    maxOffsetDp: Float = 34f,
): Float {
    if (!pullPx.isFinite() || !maxPullPx.isFinite() || !maxOffsetDp.isFinite()) return 0f
    if (pullPx <= 0f || maxPullPx <= 1f || maxOffsetDp <= 0f) return 0f
    val u = (pullPx / maxPullPx).coerceIn(0f, 1f)
    return maxOffsetDp * ((1.55f * u) / (1f + 0.55f * u))
}

/**
 * Pure JVM subtle spatial depth-retreat scale (`1.000 -> 0.990`) for the content wall as the
 * foreground optical glass orb emerges along `+Z`.
 */
internal fun computePullContentRetreatScale(
    progress: Float,
    minScale: Float = 0.990f,
): Float {
    if (!progress.isFinite() || !minScale.isFinite()) return 1f
    val p = progress.coerceIn(0f, 1f)
    val clampedMin = minScale.coerceIn(0.95f, 1f)
    val eased = 1f - (1f - p) * (1f - p)
    return 1f - (1f - clampedMin) * eased
}

/**
 * Pure JVM stereoscopic `+Z` elevation (dp) for the floating `44×44 dp` optical refresh orb:
 * - Pulling: rises smoothly along `+Z` from `0 dp` to `+28 dp` as progress approaches trigger.
 * - Refreshing: hovers steadily in foreground depth at `+24 dp`.
 */
internal fun computePullOrbZOffsetDp(
    progress: Float,
    isRefreshing: Boolean,
): Float {
    if (isRefreshing) return 24f
    if (!progress.isFinite() || progress <= 0f) return 0f
    val p = progress.coerceIn(0f, 1f)
    val eased = 1f - (1f - p) * (1f - p)
    return 28f * eased
}

/** Pure JVM physical icon rotation (degrees) driven continuously by pull displacement. */
internal fun computePullOrbIconRotationDeg(
    pullPx: Float,
    triggerPx: Float,
): Float {
    if (!pullPx.isFinite() || !triggerPx.isFinite() || pullPx <= 0f || triggerPx <= 1f) return 0f
    return ((pullPx / triggerPx).coerceIn(0f, 1.5f) * 210f)
}

/** Pure JVM release action for spatial pull-to-refresh pointer-up / pre-fling completion. */
internal enum class PullReleaseOutcome {
    NONE,
    REBOUND_ONLY,
    TRIGGER_AND_REBOUND,
}

internal fun resolvePullReleaseOutcome(
    enabled: Boolean,
    isRefreshing: Boolean,
    pullPx: Float,
    triggerPx: Float,
    minVisiblePx: Float = 0.5f,
    justReleasedPull: Boolean = false,
): PullReleaseOutcome {
    if (justReleasedPull) return PullReleaseOutcome.NONE
    if (!pullPx.isFinite() || pullPx <= minVisiblePx) return PullReleaseOutcome.NONE
    if (!enabled || isRefreshing) return PullReleaseOutcome.REBOUND_ONLY
    return if (triggerPx.isFinite() && triggerPx > 1f && pullPx >= triggerPx) {
        PullReleaseOutcome.TRIGGER_AND_REBOUND
    } else {
        PullReleaseOutcome.REBOUND_ONLY
    }
}

/**
 * Pure JVM guard deciding whether [SpatialPullToRefreshBox] must force a rebound to `0f`
 * when refresh state, enabled flag, or active pointer contact changes. Ensures fast `<500ms`
 * refreshes and no-fling pointer releases can never leave the orb frozen at the top.
 */
internal fun shouldForcePullReboundOnStateChange(
    enabled: Boolean,
    isRefreshing: Boolean,
    isPointerDragging: Boolean,
    pullPx: Float,
    minVisiblePx: Float = 0.5f,
): Boolean {
    if (!pullPx.isFinite() || pullPx <= minVisiblePx) return false
    if (!enabled || isRefreshing) return true
    return !isPointerDragging
}

/** Pure JVM gate rejecting stale async `snapTo` dispatches emitted before a release/rebound. */
internal fun shouldAcceptPullDragSnap(
    eventGeneration: Int,
    currentGeneration: Int,
    enabled: Boolean,
    isRefreshing: Boolean,
): Boolean = enabled && !isRefreshing && eventGeneration == currentGeneration

/** Pure JVM visibility predicate ensuring the orb cleanly unmounts once pull & presence settle. */
internal fun shouldRenderPullOrb(
    enabled: Boolean,
    pullPx: Float,
    refreshingPresence: Float,
    minPullPx: Float = 0.5f,
    minPresence: Float = 0.01f,
): Boolean {
    if (!enabled) return false
    val hasPull = pullPx.isFinite() && pullPx > minPullPx
    val hasPresence = refreshingPresence.isFinite() && refreshingPresence > minPresence
    return hasPull || hasPresence
}

private class PullGestureRuntime {
    var rawPullPx: Float = 0f
    var dragGeneration: Int = 0
    var snapJob: Job? = null
    var reboundJob: Job? = null
    var justReleasedPull: Boolean = false
    var isPointerDragging by mutableStateOf(false)
}

/** Compact smoked-glass List / Grid segmented icon toggle for SMB / WebDAV / SAF file browsers. */
@Composable
internal fun FileViewModeToggle(
    mode: FileViewMode,
    onSelect: (FileViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.5.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(
            Triple(FileViewMode.LIST, PVIcons.ViewList, "列表视图"),
            Triple(FileViewMode.GRID, PVIcons.ViewGrid, "网格视图"),
        ).forEach { (itemMode, icon, label) ->
            val selected = mode == itemMode
            val segShape = RoundedCornerShape(8.dp)
            val group = remember { SpatialHoverEffectGroup.obtain() }
            Box(
                Modifier.size(width = 36.dp, height = 30.dp)
                    .spatialHoverEffectGroup(group)
                    .silentClick(label) { onSelect(itemMode) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(segShape)
                        .background(if (selected) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                        .let {
                            if (selected) it.border(0.5.dp, Color.White.copy(alpha = 0.22f), segShape)
                            else it
                        }
                )
                if (!selected) {
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                    alpha(if (it.isActive) 1f else 0f)
                                }
                            }
                            .clip(segShape)
                            .background(Color.White.copy(alpha = 0.10f))
                    )
                }
                Glyph(
                    icon,
                    label = label,
                    color = Color.White.copy(alpha = if (selected) 0.96f else 0.56f),
                    size = 16.dp,
                )
            }
        }
    }
}

@Composable
internal fun FileListRow(
    e: Entry,
    showTopDivider: Boolean,
    offlineTask: OfflineTask? = null,
    onDownload: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val rowGroup = remember { SpatialHoverEffectGroup.obtain() }
    val rowShape = RoundedCornerShape(13.dp)
    val badges = remember(e.name, e.iso, e.folder) { detectFileBadges(e) }
    val dateText = remember(e.time) { formatFileDate(e.time) }
    val sizeText = remember(e.size) { formatFileSize(e.size) }
    val is3d = !e.folder && "3D" in badges

    Column(Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            HairlineHorizontalDivider(Modifier.padding(horizontal = 44.dp))
        }
        Box(
            Modifier.padding(horizontal = 32.dp, vertical = 2.dp)
                .fillMaxWidth()
                .spatialHoverEffectGroup(rowGroup)
                .silentClick(e.name, onClick)
        ) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(rowShape)
                    .background(Color.White.copy(alpha = 0.09f))
            )
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    Modifier.size(40.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            when {
                                e.folder -> PVColors.accentSoft
                                e.iso || is3d -> Color.White.copy(alpha = 0.11f)
                                else -> Color.White.copy(alpha = 0.07f)
                            }
                        )
                        .border(
                            0.5.dp,
                            when {
                                e.folder -> PVColors.accent.copy(alpha = 0.24f)
                                else -> Color.White.copy(alpha = 0.10f)
                            },
                            RoundedCornerShape(11.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        when {
                            e.folder -> icons.Folder
                            e.iso -> PVIcons.DiscIso
                            else -> icons.PlayArrow
                        },
                        color =
                            when {
                                e.folder -> PVColors.accent
                                else -> Color.White.copy(alpha = 0.90f)
                            },
                        size = 20.dp,
                    )
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PVText(
                        formatDisplayFileName(e.name, e.folder),
                        style =
                            PicoTheme.typography.titleMedium.copy(
                                fontSize = 14.5.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        maxLines = 2,
                    )
                    if (!e.folder && e.subs.isNotEmpty()) {
                        PVText(
                            "含 ${e.subs.size} 个同目录外挂字幕",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
                if (!e.folder) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        badges.forEach { FormatBadge(it) }
                    }
                    if (dateText.isNotBlank()) {
                        PVText(
                            dateText,
                            modifier = Modifier.widthIn(min = 78.dp),
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textTertiary,
                            textAlign = TextAlign.End,
                        )
                    }
                    if (sizeText.isNotBlank()) {
                        PVText(
                            sizeText,
                            modifier = Modifier.widthIn(min = 74.dp),
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textSecondary,
                            textAlign = TextAlign.End,
                        )
                    }
                    if (onDownload != null) {
                        OfflineDownloadStatusOrb(
                            task = offlineTask,
                            onClick = onDownload,
                            size = 30.dp,
                            iconSize = 14.dp,
                            subtle = true,
                            idleLabel = "离线缓存 ${e.name}",
                        )
                    }
                } else {
                    if (dateText.isNotBlank()) {
                        PVText(
                            dateText,
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textTertiary,
                        )
                    }
                    Glyph(
                        icons.KeyboardArrowRight,
                        color = PVColors.textTertiary,
                        size = 18.dp,
                    )
                }
            }
        }
    }
}

@Composable
internal fun FileGridCard(
    e: Entry,
    modifier: Modifier = Modifier,
    offlineTask: OfflineTask? = null,
    onDownload: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val cardShape = RoundedCornerShape(16.dp)
    val badges = remember(e.name, e.iso, e.folder) { detectFileBadges(e) }
    val dateText = remember(e.time) { formatFileDate(e.time) }
    val sizeText = remember(e.size) { formatFileSize(e.size) }

    Box(
        modifier
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name, onClick)
            .padding(3.dp)
            .spatialHoverEffect {
                animation(tween(durationMillis = 155, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.035f else 1f)
                }
            }
    ) {
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(Color.White.copy(alpha = 0.055f))
                .border(0.75.dp, PVColors.cardRim, cardShape)
        ) {
            // Top cinema visual stage
            Box(
                Modifier.fillMaxWidth()
                    .height(114.dp)
                    .background(
                        Brush.linearGradient(
                            if (e.folder) listOf(Color(0xFF141C24), Color(0xFF0C1016))
                            else listOf(Color(0xFF17181E), Color(0xFF0B0C10))
                        )
                    )
            ) {
                Box(
                    Modifier.size(52.dp)
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(15.dp))
                        .background(
                            if (e.folder) PVColors.accent.copy(alpha = 0.16f)
                            else Color.White.copy(alpha = 0.08f)
                        )
                        .border(
                            0.75.dp,
                            if (e.folder) PVColors.accent.copy(alpha = 0.30f)
                            else Color.White.copy(alpha = 0.16f),
                            RoundedCornerShape(15.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        when {
                            e.folder -> icons.Folder
                            e.iso -> PVIcons.DiscIso
                            else -> icons.PlayArrow
                        },
                        color = if (e.folder) PVColors.accent else Color.White.copy(alpha = 0.92f),
                        size = 26.dp,
                    )
                }
                if (badges.isNotEmpty()) {
                    Row(
                        Modifier.align(Alignment.TopStart).padding(9.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        badges.forEach { FormatBadge(it) }
                    }
                }
                val cornerTag = if (e.folder) "文件夹" else sizeText
                if (cornerTag.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB808090B))
                            .border(0.5.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    ) {
                        PVText(
                            cornerTag,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.88f),
                        )
                    }
                }
            }

            // Bottom metadata block
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = formatDisplayFileName(e.name, e.folder),
                    color = Color.White.copy(alpha = 0.94f),
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 18.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subMeta =
                    buildList {
                        if (dateText.isNotBlank()) add(dateText)
                        if (!e.folder && e.subs.isNotEmpty()) add("外挂字幕 ×${e.subs.size}")
                    }.joinToString(" · ")
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PVText(
                        subMeta.ifBlank { if (e.folder) "点击进入目录" else "视频文件" },
                        modifier = Modifier.weight(1f),
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                        maxLines = 1,
                    )
                    if (!e.folder && onDownload != null) {
                        OfflineDownloadStatusOrb(
                            task = offlineTask,
                            onClick = onDownload,
                            size = 24.dp,
                            iconSize = 12.5.dp,
                            subtle = true,
                            idleLabel = "离线缓存 ${e.name}",
                        )
                    }
                }
            }
        }
        // Specular eye-gaze hover rim matching card corner radius
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(cardShape)
                .border(BorderStroke(1.5.dp, cardHoverRimBrush), cardShape)
        )
    }
}

/**
 * Spatial overscroll pull-to-refresh container built for PICO Space Pro stereoscopic depth:
 * - Pure-icon `44×44 dp` neutral smoked optical glass orb emerging smoothly along `+Z` (`0 -> +28 dp`),
 *   zero mobile-style text banners or capsules.
 * - Physically rotating minimalist refresh icon + high-precision optical progress arc inside the orb,
 *   single restrained elastic pop (`1.0 -> 1.12 -> 1.0`) + crisp spatial detent tick upon crossing trigger.
 * - Smooth rubber-band content wall damping (max `34 dp`) + subtle depth-retreat scale (`1.0 -> 0.990`),
 *   settling cleanly with a zero-overshoot spring (`Spring.DampingRatioNoBouncy`) and zero conflict
 *   with `LazyColumn` scrolling or `TopNavBar` hover rays.
 */
@Composable
internal fun SpatialPullToRefreshBox(
    enabled: Boolean,
    isRefreshing: Boolean,
    refreshLabel: String = "",
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val triggerPx = with(density) { 82.dp.toPx() }
    val maxPullPx = with(density) { 128.dp.toPx() }
    val pullAnim = remember { Animatable(0f) }
    val popScaleAnim = remember { Animatable(1f) }
    val runtime = remember { PullGestureRuntime() }
    var thresholdCrossed by remember { mutableStateOf(false) }

    val liveEnabled by rememberUpdatedState(enabled)
    val liveRefreshing by rememberUpdatedState(isRefreshing)
    val liveOnRefresh by rememberUpdatedState(onRefresh)

    val refreshingPresence by
        animateFloatAsState(
            targetValue = if (enabled && isRefreshing) 1f else 0f,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            label = "pullOrbRefreshingPresence",
        )

    // Independent rebound job owned by `scope` (never cancelled by `isRefreshing` flipping true->false)
    fun reboundToZero() {
        runtime.dragGeneration++
        runtime.rawPullPx = 0f
        runtime.snapJob?.cancel()
        runtime.snapJob = null
        thresholdCrossed = false
        if (runtime.reboundJob?.isActive == true) return
        if (pullAnim.value <= 0.5f) {
            if (pullAnim.value != 0f) {
                runtime.reboundJob = scope.launch { pullAnim.snapTo(0f) }
            }
            return
        }
        runtime.reboundJob =
            scope.launch {
                try {
                    pullAnim.animateTo(
                        0f,
                        spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                } finally {
                    if (runtime.rawPullPx <= 0.5f && !runtime.isPointerDragging && pullAnim.value != 0f) {
                        pullAnim.snapTo(0f)
                    }
                }
            }
    }

    fun handleRelease(): Boolean {
        // Pointer-up and pre-fling can both arrive before the rebound has finished.
        if (runtime.justReleasedPull) return true
        val cur = maxOf(runtime.rawPullPx, pullAnim.value)
        if (!cur.isFinite() || cur <= 0.5f) {
            runtime.rawPullPx = 0f
            return false
        }
        val outcome = resolvePullReleaseOutcome(liveEnabled, liveRefreshing, cur, triggerPx)
        runtime.justReleasedPull = true
        reboundToZero()
        if (outcome == PullReleaseOutcome.TRIGGER_AND_REBOUND) {
            liveOnRefresh()
        }
        return true
    }

    // Safety net: whenever refreshing finishes, feature disables, or pointer contact ends with
    // residual pull displacement, guarantee an uninterrupted rebound back to 0f.
    LaunchedEffect(isRefreshing, enabled, runtime.isPointerDragging) {
        if (!enabled) {
            thresholdCrossed = false
        }
        val currentPull = maxOf(runtime.rawPullPx, pullAnim.value)
        if (
            shouldForcePullReboundOnStateChange(
                enabled = enabled,
                isRefreshing = isRefreshing,
                isPointerDragging = runtime.isPointerDragging,
                pullPx = currentPull,
            )
        ) {
            reboundToZero()
        }
    }

    val pullPx = pullAnim.value
    val progress = computePullIndicatorProgress(pullPx, triggerPx)

    // Trigger one restrained elastic pop (1.0 -> 1.12 -> 1.0) and crisp spatial detent tick when crossing threshold
    LaunchedEffect(progress, enabled, isRefreshing) {
        if (!enabled || isRefreshing) {
            thresholdCrossed = false
            return@LaunchedEffect
        }
        if (progress >= 0.99f && !thresholdCrossed) {
            thresholdCrossed = true
            SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
            popScaleAnim.snapTo(1f)
            popScaleAnim.animateTo(1.12f, composeTween(110, easing = FastOutSlowInEasing))
            popScaleAnim.animateTo(
                1f,
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            )
        } else if (progress < 0.72f && thresholdCrossed) {
            thresholdCrossed = false
        }
    }

    val nestedConnection =
        remember(triggerPx, maxPullPx) {
            object : NestedScrollConnection {
                private fun dispatchPullSnap(next: Float) {
                    runtime.rawPullPx = next
                    val gen = runtime.dragGeneration
                    runtime.snapJob?.cancel()
                    runtime.snapJob =
                        scope.launch {
                            if (
                                shouldAcceptPullDragSnap(
                                    eventGeneration = gen,
                                    currentGeneration = runtime.dragGeneration,
                                    enabled = liveEnabled,
                                    isRefreshing = liveRefreshing,
                                )
                            ) {
                                pullAnim.snapTo(next)
                            }
                        }
                }

                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (!liveEnabled || liveRefreshing || source != NestedScrollSource.UserInput) {
                        return Offset.Zero
                    }
                    val cur = maxOf(runtime.rawPullPx, pullAnim.value)
                    if (available.y < 0f && cur > 0.5f) {
                        runtime.reboundJob?.cancel()
                        runtime.reboundJob = null
                        val next = (cur + available.y * 0.55f).coerceAtLeast(0f)
                        val consumedY = (next - cur) / 0.55f
                        dispatchPullSnap(next)
                        return Offset(0f, consumedY)
                    }
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (!liveEnabled || liveRefreshing || source != NestedScrollSource.UserInput) {
                        return Offset.Zero
                    }
                    if (available.y > 0f) {
                        runtime.reboundJob?.cancel()
                        runtime.reboundJob = null
                        runtime.justReleasedPull = false
                        val cur = maxOf(runtime.rawPullPx, pullAnim.value)
                        val next = (cur + available.y * 0.50f).coerceIn(0f, maxPullPx)
                        dispatchPullSnap(next)
                        return Offset(0f, available.y)
                    }
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    return if (handleRelease()) Velocity(0f, available.y) else Velocity.Zero
                }
            }
        }

    val contentOffsetDp =
        if (enabled && pullPx > 0.5f) computePullRubberBandOffsetDp(pullPx, maxPullPx, maxOffsetDp = 34f)
        else 0f
    val contentScale =
        if (enabled && pullPx > 0.5f) computePullContentRetreatScale(progress, minScale = 0.990f)
        else 1f

    Box(
        modifier
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val anyPressed = event.changes.any { it.pressed }
                        if (anyPressed) {
                            if (!runtime.isPointerDragging) {
                                runtime.isPointerDragging = true
                                runtime.justReleasedPull = false
                            }
                        } else if (runtime.isPointerDragging) {
                            runtime.isPointerDragging = false
                            handleRelease()
                        }
                    }
                }
            }
            .nestedScroll(nestedConnection)
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationY = with(density) { contentOffsetDp.dp.toPx() }
                scaleX = contentScale
                scaleY = contentScale
                transformOrigin = TransformOrigin(0.5f, 0f)
            }
        ) {
            content()
        }

        val showOrb = shouldRenderPullOrb(enabled, pullPx, refreshingPresence)
        if (showOrb) {
            val pullAlpha = (progress * 1.45f).coerceIn(0f, 1f)
            val orbAlpha = maxOf(pullAlpha, refreshingPresence).coerceIn(0f, 1f)
            val pullZDp = computePullOrbZOffsetDp(progress, isRefreshing = false)
            val orbZDp = maxOf(pullZDp, 24f * refreshingPresence)
            val orbTopDp =
                maxOf(
                    (6f + contentOffsetDp * 0.52f).coerceIn(6f, 24f),
                    16f * refreshingPresence,
                ).dp
            val baseScale =
                maxOf(
                    0.78f + 0.22f * progress,
                    0.82f + 0.18f * refreshingPresence,
                )
            val finalScale = baseScale * popScaleAnim.value
            val iconRotationDeg = computePullOrbIconRotationDeg(pullPx, triggerPx)
            val ready = !isRefreshing && progress >= 0.98f
            val orbA11y = refreshLabel.ifBlank { "刷新" }

            // 72x72 outer zOffset layer reserves >=11dp padding around the 44dp orb so the subtle
            // ambient depth shadow and 1.12x elastic threshold pop are never clipped by PICO zOffset.
            Box(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = orbTopDp)
                    .size(72.dp)
                    .zOffset { orbZDp.dp.toPx() }
                    .semantics { contentDescription = orbA11y },
                contentAlignment = Alignment.Center,
            ) {
                // Soft neutral ambient depth shadow & subtle silver mist (zero garish neon ring)
                Canvas(
                    Modifier.size(64.dp).graphicsLayer {
                        alpha = orbAlpha * (if (ready || isRefreshing) 0.86f else 0.54f)
                        scaleX = finalScale
                        scaleY = finalScale
                    }
                ) {
                    drawCircle(
                        brush =
                            Brush.radialGradient(
                                0.00f to Color.Black.copy(alpha = 0.28f),
                                0.62f to Color.White.copy(alpha = if (ready) 0.14f else 0.07f),
                                1.00f to Color.Transparent,
                            )
                    )
                }

                // 44x44 deep-space neutral smoked crystal optical glass orb
                val orbRim =
                    remember(ready) {
                        Brush.verticalGradient(
                            0.0f to Color.White.copy(alpha = if (ready) 0.56f else 0.36f),
                            0.42f to Color.White.copy(alpha = if (ready) 0.22f else 0.13f),
                            1.0f to Color.White.copy(alpha = 0.06f),
                        )
                    }
                val orbFill =
                    remember {
                        Brush.verticalGradient(
                            0.0f to Color(0xDC111319),
                            1.0f to Color(0xEB07080C),
                        )
                    }
                Box(
                    Modifier.size(44.dp)
                        .graphicsLayer {
                            alpha = orbAlpha
                            scaleX = finalScale
                            scaleY = finalScale
                        }
                        .clip(CircleShape)
                        .background(orbFill)
                        .border(0.75.dp, orbRim, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isRefreshing || (refreshingPresence > 0.01f && pullPx <= 0.5f)) {
                        CometSpinner(size = 20.dp, strokeWidth = 2.05.dp)
                    } else {
                        // Single unified monochrome luminous comet refresh arc (20dp, matching CometSpinner
                        // 1:1 on handoff) + precision tangent chevron tip — zero competing double rings.
                        Canvas(Modifier.size(28.dp)) {
                            val strokePx = 2.05.dp.toPx()
                            val arcDia = 20.dp.toPx()
                            val radius = arcDia * 0.5f
                            val topLeft = Offset((size.width - arcDia) * 0.5f, (size.height - arcDia) * 0.5f)
                            val arcSize = Size(arcDia, arcDia)
                            val cx = size.width * 0.5f
                            val cy = size.height * 0.5f

                            // Whisper-soft circular glass groove
                            drawCircle(
                                color = Color.White.copy(alpha = 0.11f),
                                radius = radius,
                                center = Offset(cx, cy),
                                style = Stroke(width = strokePx * 0.85f),
                            )

                            val sweepDeg = (268f * progress).coerceIn(0f, 268f)
                            if (sweepDeg > 4f) {
                                val headBrightness = if (ready) 0.98f else (0.64f + 0.32f * progress)
                                // Rotate the entire comet sweep smoothly with pull displacement
                                rotate(degrees = -90f + iconRotationDeg * 0.72f, pivot = Offset(cx, cy)) {
                                    val sweepFrac = (sweepDeg / 360f).coerceIn(0.02f, 0.98f)
                                    drawArc(
                                        brush =
                                            Brush.sweepGradient(
                                                0.00f to Color.White.copy(alpha = 0.05f),
                                                (sweepFrac * 0.45f) to Color.White.copy(alpha = headBrightness * 0.38f),
                                                sweepFrac to Color.White.copy(alpha = headBrightness),
                                                1.00f to Color.Transparent,
                                                center = Offset(cx, cy),
                                            ),
                                        startAngle = 0f,
                                        sweepAngle = sweepDeg,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = arcSize,
                                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                                    )

                                    // Crisp tangent chevron tip mounted cleanly on the leading head of the arc
                                    val endRad = Math.toRadians(sweepDeg.toDouble())
                                    val hx = cx + (radius * kotlin.math.cos(endRad)).toFloat()
                                    val hy = cy + (radius * kotlin.math.sin(endRad)).toFloat()
                                    val tx = (-kotlin.math.sin(endRad)).toFloat()
                                    val ty = kotlin.math.cos(endRad).toFloat()
                                    val nx = kotlin.math.cos(endRad).toFloat()
                                    val ny = kotlin.math.sin(endRad).toFloat()
                                    val armLen = 3.5.dp.toPx()
                                    val tip = Offset(hx + tx * (armLen * 0.26f), hy + ty * (armLen * 0.26f))
                                    val wingOuter =
                                        Offset(
                                            hx - tx * armLen + nx * (armLen * 0.68f),
                                            hy - ty * armLen + ny * (armLen * 0.68f),
                                        )
                                    val wingInner =
                                        Offset(
                                            hx - tx * armLen - nx * (armLen * 0.68f),
                                            hy - ty * armLen - ny * (armLen * 0.68f),
                                        )
                                    val tipAlpha = (progress * 1.6f).coerceIn(0f, 1f) * headBrightness
                                    val chevronPath =
                                        Path().apply {
                                            moveTo(wingOuter.x, wingOuter.y)
                                            lineTo(tip.x, tip.y)
                                            lineTo(wingInner.x, wingInner.y)
                                        }
                                    drawPath(
                                        path = chevronPath,
                                        color = Color.White.copy(alpha = tipAlpha),
                                        style =
                                            Stroke(
                                                width = strokePx * 0.90f,
                                                cap = StrokeCap.Round,
                                                join = StrokeJoin.Round,
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
