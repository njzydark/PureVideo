package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private fun formatCompactCount(n: Int): String =
    when {
        n >= 10_000 -> String.format(Locale.US, "%.1f万", n / 10_000.0)
        n > 0 -> "$n"
        else -> "0"
    }

private fun formatVideoOptionSubtitle(opt: BiliVideoOption): String {
    val res = if (opt.width > 0 && opt.height > 0) "${opt.width}×${opt.height}" else ""
    val br =
        when {
            opt.bandwidth >= 1_000_000L -> String.format(Locale.US, "%.1f Mbps", opt.bandwidth / 1_000_000.0)
            opt.bandwidth >= 1_000L -> "${opt.bandwidth / 1_000L} kbps"
            else -> ""
        }
    return listOf(res, opt.fps, opt.codecLabel, br).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * Adaptive concave Left Spatial Wing (`+offsets.sideWingYawDegrees`, calibrated along natural
 * viewing-distance geometry from `~12.2°` on narrow portrait to `~25.9°` on default 1600 dp
 * widescreen, softly capped at `+28°`) for Bilibili playback:
 * - Hinged along its inner right edge (`pivot = (1, 0.5, 0)`) and mirrors the Right Adjust wing
 *   (`-offsets.sideWingYawDegrees`, `pivot = (0, 0.5, 0)`) to form a true concave theater wrap.
 * - VOD Tab 1: 详情 (current cover, UP space entry + follow, like/coin/fav/triple, multi-part/season
 *   episodes & related videos)
 * - VOD Tab 2 / Live Tab 1: 弹幕流 / 实时弹幕 (airy smoked glass bubble stream with smart spam folding)
 */
@Composable
fun BiliLeftWing(a: Session, offsets: PlayerAugmentOffsets) {
    val isDanmakuTab = a.t.isLive || a.leftPanel == "弹幕流"
    LaunchedEffect(isDanmakuTab, a.t.item.id) {
        if (!isDanmakuTab && !a.t.isLive) {
            a.ensureBiliMetaLoaded()
            a.ensureBiliInteractionLoaded()
        }
    }

    val dmMode = DanmakuDisplayMode.fromPref(a.p.dmMode)
    val overlayOn = a.p.dm && dmMode != DanmakuDisplayMode.SIDEBAR
    val wingBrush =
        if (isDanmakuTab) PVColors.danmakuWingGradient else PVColors.obsidianGlassGradient

    Augment(
        anchor = NormalizedPoint3D(0f, 0.5f, 0f),
        alignment = AugmentContentAlignment.CenterRight,
        offset = DpOffset3D(offsets.leftWingOffsetX.dp, 0.dp, 28.dp),
        rotation3D =
            Rotation3D(
                degree = offsets.sideWingYawDegrees,
                axis = RotationAxis3D.Y,
                pivot = NormalizedPoint3D(1f, 0.5f, 0f),
            ),
        cornerRadius = 26.dp,
        enableMaterialBackground = true,
    ) {
        AttachKeyboardShortcutWindowBridge()
        Column(
            Modifier.width(312.dp)
                .height(offsets.sidePanelHeight.dp)
                .obsidianAugment(26.dp, wingBrush)
                .padding(horizontal = 13.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!a.t.isLive) {
                        ObsidianDrawerTab(
                            label = "详情",
                            selected = !isDanmakuTab,
                            horizontalPad = 8.dp,
                            fontSizeSp = 13.5f,
                        ) {
                            a.leftPanel = "详情"
                            a.ensureBiliMetaLoaded()
                            a.ensureBiliInteractionLoaded()
                            a.touch()
                        }
                    }
                    ObsidianDrawerTab(
                        label = if (a.t.isLive) "实时弹幕" else "弹幕流",
                        selected = isDanmakuTab,
                        horizontalPad = 8.dp,
                        fontSizeSp = 13.5f,
                    ) {
                        a.leftPanel = "弹幕流"
                        a.touch()
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isDanmakuTab) {
                        val toggleGroup = remember { SpatialHoverEffectGroup.obtain() }
                        val toggleLabel = if (overlayOn) "画面开" else "仅侧边"
                        Box(
                            Modifier.height(28.dp)
                                .spatialHoverEffectGroup(toggleGroup)
                                .clip(CircleShape)
                                .silentClick(if (overlayOn) "关闭画面弹幕" else "开启画面弹幕") {
                                    a.setDanmakuMode(
                                        if (overlayOn) DanmakuDisplayMode.SIDEBAR
                                        else DanmakuDisplayMode.BOTH
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(CircleShape)
                                    .background(
                                        if (overlayOn) PVColors.accent.copy(alpha = 0.20f)
                                        else Color.White.copy(alpha = 0.09f)
                                    )
                                    .border(
                                        0.5.dp,
                                        if (overlayOn) PVColors.accent.copy(alpha = 0.44f)
                                        else Color.White.copy(alpha = 0.14f),
                                        CircleShape,
                                    )
                            )
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.12f))
                            )
                            Row(
                                Modifier.padding(horizontal = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Glyph(
                                    PVIcons.Danmaku,
                                    color = if (overlayOn) PVColors.accent else PVColors.textSecondary,
                                    size = 13.dp,
                                )
                                PVText(
                                    toggleLabel,
                                    style =
                                        PicoTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color = if (overlayOn) PVColors.accent else PVColors.textSecondary,
                                )
                            }
                        }
                    }
                    GlassIconButton(
                        icon = icons.Close,
                        label = "关闭左翼面板",
                        size = 34.dp,
                        iconSize = 16.dp,
                        subtle = true,
                    ) {
                        a.closeLeftWing()
                    }
                }
            }

            HairlineHorizontalDivider()

            if (isDanmakuTab) {
                BiliDanmakuStreamTab(a, Modifier.weight(1f))
            } else {
                BiliDetailWingTab(a, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun BiliDanmakuStreamTab(a: Session, modifier: Modifier = Modifier) {
    // O(log N) binary-search window signature: skip foldDanmakuStream regex work unless the active window changes
    val windowSig by
        remember(a.danmakuList) {
            derivedStateOf {
                val bucketMs = (a.time / 250L) * 250L
                computeDanmakuStreamWindowSignature(
                    danmaku = a.danmakuList,
                    currentTimeMs = bucketMs,
                    lookBehindMs = 240_000L,
                    lookAheadMs = 500L,
                    maxItems = 720,
                )
            }
        }
    val stream =
        remember(a.danmakuList, windowSig) {
            if (windowSig.endExclusive <= windowSig.startIdx || a.danmakuList.isEmpty()) {
                FoldedDanmakuStream(emptyList(), -1)
            } else {
                val slice = a.danmakuList.subList(windowSig.startIdx, windowSig.endExclusive)
                val activeAtMs =
                    if (windowSig.activeIdx in slice.indices) slice[windowSig.activeIdx].at
                    else 0L
                val folded = foldDanmakuStream(slice, activeAtMs, windowMs = 12_000L)
                if (folded.items.size > 120) {
                    val drop = folded.items.size - 120
                    FoldedDanmakuStream(
                        items = folded.items.drop(drop),
                        activeIndex = (folded.activeIndex - drop).coerceAtLeast(-1),
                    )
                } else {
                    folded
                }
            }
        }
    val listState = rememberLazyListState()
    var autoFollow by remember { mutableStateOf(true) }

    // Detect user manually scrolling upward away from the active bottom
    LaunchedEffect(listState) {
        snapshotFlow {
                val isScroll = listState.isScrollInProgress
                val info = listState.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                val total = info.totalItemsCount
                Triple(isScroll, lastVis, total)
            }
            .collect { (scrolling, lastVis, total) ->
                if (scrolling && total > 0) {
                    autoFollow = lastVis >= total - 3
                }
            }
    }

    // Smoothly keep the latest active bubble anchored near the bottom while older bubbles drift upward
    LaunchedEffect(stream.activeIndex, stream.items.size, autoFollow) {
        if (autoFollow && stream.items.isNotEmpty()) {
            val targetIdx =
                (if (stream.activeIndex >= 0) stream.activeIndex else stream.items.lastIndex)
                    .coerceIn(0, stream.items.lastIndex)
            runCatching { listState.scrollToItem(targetIdx) }
        }
    }

    Box(modifier.fillMaxWidth()) {
        when {
            a.danmakuLoading && a.danmakuList.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CometSpinner(size = 16.dp)
                        PVText(
                            "正在同步弹幕流…",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
            stream.items.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PVText(
                        "当前分段暂无弹幕",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = PVColors.textTertiary,
                    )
                }
            }
            else -> {
                // Soft top (34.dp) & bottom (38.dp) DstIn air-feather gradient mask
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            val h = size.height.coerceAtLeast(1f)
                            val topStop = (34.dp.toPx() / h).coerceIn(0.02f, 0.24f)
                            val botStop = (1f - (38.dp.toPx() / h)).coerceIn(0.72f, 0.98f)
                            drawRect(
                                brush =
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        topStop to Color.Black,
                                        botStop to Color.Black,
                                        1f to Color.Transparent,
                                    ),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 34.dp, bottom = 40.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        horizontalAlignment = Alignment.Start,
                    ) {
                        itemsIndexed(
                            items = stream.items,
                            key = { _, item -> "${item.firstAt}|${item.normalizedText}" },
                        ) { idx, item ->
                            val isActive = idx == stream.activeIndex
                            DanmakuBubbleRow(item = item, active = isActive) {
                                autoFollow = true
                                a.seek(item.firstAt)
                            }
                        }
                    }
                }
            }
        }

        if (!autoFollow && stream.items.isNotEmpty()) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)) {
                val backGroup = remember { SpatialHoverEffectGroup.obtain() }
                Box(
                    Modifier.height(30.dp)
                        .spatialHoverEffectGroup(backGroup)
                        .silentClick("回到底部") { autoFollow = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.matchParentSize().obsidianGlass(CircleShape, PVColors.hudCapsuleGradient))
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    alpha(if (it.isActive) 1f else 0f)
                                }
                            }
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                    )
                    Row(
                        Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Glyph(icons.KeyboardArrowDown, color = PVColors.accent, size = 15.dp)
                        PVText(
                            "回到底部",
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = PVColors.accent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DanmakuBubbleRow(
    item: FoldedDanmaku,
    active: Boolean,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(16.dp)
    val rawColor = item.color and 0xFFFFFF
    val hasAccentColor = rawColor != 0xFFFFFF && rawColor != 0
    val dotColor = Color(0xFF000000L or rawColor.toLong()).copy(alpha = 0.92f)
    val activeRim =
        remember {
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.42f), PVColors.accent.copy(alpha = 0.34f))
            )
        }

    Box(
        Modifier.widthIn(max = 262.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("${clock(item.firstAt)} ${item.text}", onClick)
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(
                    if (active) Color.White.copy(alpha = 0.16f)
                    else Color.White.copy(alpha = 0.085f)
                )
                .let {
                    if (active) it.border(BorderStroke(0.75.dp, activeRim), shape)
                    else it.border(0.5.dp, Color.White.copy(alpha = 0.07f), shape)
                }
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.12f))
        )
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (hasAccentColor) {
                Box(
                    Modifier.size(5.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Text(
                text = item.text,
                modifier = Modifier.weight(1f, fill = false),
                color = if (active) Color.White else Color.White.copy(alpha = 0.92f),
                style =
                    PicoTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                    ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.count > 1) {
                Box(
                    Modifier.clip(CircleShape)
                        .background(PVColors.accent.copy(alpha = if (active) 0.28f else 0.18f))
                        .border(
                            0.5.dp,
                            PVColors.accent.copy(alpha = if (active) 0.56f else 0.36f),
                            CircleShape,
                        )
                        .padding(horizontal = 6.5.dp, vertical = 1.5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PVText(
                        "×${item.count}",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.accent,
                    )
                }
            }
            PVText(
                clock(item.firstAt),
                modifier = Modifier.align(Alignment.Bottom).padding(bottom = 0.5.dp),
                style =
                    PicoTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Normal,
                        fontFeatureSettings = "tnum",
                    ),
                color = if (active) Color.White.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.30f),
            )
        }
    }
}

internal fun biliPartScrollIndex(displayParts: List<Entry>, currentCid: String): Int {
    if (currentCid.isBlank()) return 0
    val partIndex = displayParts.indexOfFirst { it.version == currentCid }
    // Keep the section header visible when the first displayed part is playing.
    return if (partIndex > 0) partIndex + 1 else 0
}

internal fun biliPartsOrderScopeKey(sourceId: String, bvid: String): String {
    val s = sourceId.trim()
    val b = bvid.trim()
    if (s.isEmpty() || b.isEmpty()) return ""
    return "bili_parts:$s:$b"
}

internal fun biliSeasonOrderScopeKey(
    sourceId: String,
    seriesId: String,
    seasonTitle: String,
    episodes: List<Entry>,
): String {
    val s = sourceId.trim()
    if (s.isEmpty()) return ""
    val sid = seriesId.trim()
    if (sid.isNotEmpty()) return "bili_season:$s:sid:$sid"
    val title = seasonTitle.trim()
    val epIds = episodes.mapNotNull { it.id.trim().takeIf(String::isNotEmpty) }
    val firstId = epIds.firstOrNull().orEmpty()
    val lastId = epIds.lastOrNull().orEmpty()
    if (title.isNotEmpty() && epIds.isNotEmpty()) {
        val lo = minOf(firstId, lastId)
        val hi = maxOf(firstId, lastId)
        return "bili_season:$s:title:$title:$lo:$hi:${epIds.size}"
    }
    if (title.isNotEmpty()) return "bili_season:$s:title:$title"
    if (epIds.isNotEmpty()) {
        val lo = minOf(firstId, lastId)
        val hi = maxOf(firstId, lastId)
        return "bili_season:$s:eps:$lo:$hi:${epIds.size}"
    }
    return ""
}

internal fun seriesOrderScopeKey(
    sourceId: String,
    seasonId: String,
    seriesId: String,
): String {
    val s = sourceId.trim()
    if (s.isEmpty()) return ""
    val target = seasonId.trim().ifEmpty { seriesId.trim() }
    if (target.isEmpty()) return ""
    return "series:$s:$target"
}

internal data class ListItemVisibleBound(
    val index: Int,
    val offset: Int,
    val size: Int,
)

/**
 * Resolves the exact item index of the currently playing part or season episode inside
 * `BiliDetailWingTab`'s lower scrollable `LazyColumn` (below the fixed top detail/UP/actions area).
 */
internal fun resolveBiliWingActiveListIndex(
    displayParts: List<Entry>,
    currentCid: String,
    displaySeasonEps: List<Entry>,
    currentItemId: String,
): Int {
    val hasPartsBlock = displayParts.size > 1
    if (hasPartsBlock && currentCid.isNotBlank()) {
        val partIdx = displayParts.indexOfFirst { it.version == currentCid }
        if (partIdx >= 0) return 1 + partIdx
    }
    if (displaySeasonEps.isNotEmpty() && currentItemId.isNotBlank()) {
        val epIdx = displaySeasonEps.indexOfFirst { it.id == currentItemId }
        if (epIdx >= 0) {
            val partsBlockCount = if (hasPartsBlock) 1 + displayParts.size + 1 else 0
            return partsBlockCount + 1 + epIdx
        }
    }
    return -1
}

/**
 * Smart auto-scroll visibility check: returns `false` when [targetIndex] is already completely
 * inside the current viewport (`[viewportStartOffset, viewportEndOffset]`) so short or visible
 * lists never jolt unnecessarily.
 */
internal fun shouldAutoScrollToListItem(
    targetIndex: Int,
    visibleItemBounds: List<ListItemVisibleBound>,
    viewportStartOffset: Int,
    viewportEndOffset: Int,
): Boolean {
    if (targetIndex < 0 || visibleItemBounds.isEmpty()) return false
    if (viewportEndOffset <= viewportStartOffset) return false
    val visibleTarget = visibleItemBounds.firstOrNull { it.index == targetIndex } ?: return true
    val fullyVisible =
        visibleTarget.offset >= viewportStartOffset &&
            visibleTarget.offset + visibleTarget.size <= viewportEndOffset
    return !fullyVisible
}

private fun formatWingPubdate(sec: Long): String {
    if (sec <= 0L) return ""
    return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(sec * 1000L))
}

private fun formatWingCountLong(n: Long): String =
    when {
        n >= 100_000_000L -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
        n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
        n > 0L -> "$n"
        else -> ""
    }

@Composable
private fun BiliDetailWingTab(a: Session, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val scrollScope = rememberCoroutineScope()
    val hero = a.biliDetailHero ?: a.t.item
    val meta = a.biliDetailMeta
    val isBiliUgc = a.t.source.kind == Kind.BILI && !a.t.isLive && a.t.item.id.startsWith("BV")
    val coverUrl =
        hero.art.ifBlank { hero.banner }.ifBlank { a.t.item.art }.ifBlank { a.t.item.banner }
    val title = hero.name.ifBlank { a.t.item.name }
    val durationMs = a.duration.takeIf { it > 0L } ?: hero.duration.takeIf { it > 0L } ?: a.t.item.duration
    val upMid = meta?.upMid.orEmpty().ifBlank { a.t.item.authorMid }
    val upName = meta?.upName.orEmpty().ifBlank { hero.authorName }.ifBlank { a.t.item.authorName }
    val upAvatar = meta?.upAvatar.orEmpty().ifBlank { hero.authorAvatar }.ifBlank { a.t.item.authorAvatar }
    val upFansCount = meta?.upFansCount ?: 0L
    val descText = remember(hero.note, a.t.item.note) {
        normalizeVideoDescription(hero.note.ifBlank { a.t.item.note })
    }
    var descExpanded by remember(a.t.item.id) { mutableStateOf(false) }

    val partsScopeKey = remember(a.t.source.id, a.t.item.id) {
        biliPartsOrderScopeKey(a.t.source.id, a.t.item.id)
    }
    val seasonScopeKey = remember(a.t.source.id, a.t.item.seriesId, a.biliSeasonTitle, a.biliSeasonEpisodes) {
        biliSeasonOrderScopeKey(
            sourceId = a.t.source.id,
            seriesId = a.t.item.seriesId,
            seasonTitle = a.biliSeasonTitle,
            episodes = a.biliSeasonEpisodes,
        )
    }
    val partsReversed = a.l.isPlaylistReversed(partsScopeKey)
    val episodesReversed = a.l.isPlaylistReversed(seasonScopeKey)
    val displayParts = remember(a.biliParts, partsReversed) {
        if (partsReversed) a.biliParts.asReversed() else a.biliParts
    }
    val displaySeasonEps = remember(a.biliSeasonEpisodes, episodesReversed) {
        if (episodesReversed) a.biliSeasonEpisodes.asReversed() else a.biliSeasonEpisodes
    }
    val listState = rememberLazyListState()

    // Smart auto-scroll for multi-part & season/collection playlists:
    // Waits for first laid-out frame and scrolls ONLY when the active item is not completely visible.
    LaunchedEffect(a.t.item.id, a.t.item.version, displayParts.size, displaySeasonEps.size) {
        val targetIndex =
            resolveBiliWingActiveListIndex(
                displayParts = displayParts,
                currentCid = a.t.item.version,
                displaySeasonEps = displaySeasonEps,
                currentItemId = a.t.item.id,
            )
        if (targetIndex < 0) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
        val info = listState.layoutInfo
        val bounds =
            info.visibleItemsInfo.map { item ->
                ListItemVisibleBound(index = item.index, offset = item.offset, size = item.size)
            }
        if (
            shouldAutoScrollToListItem(
                targetIndex = targetIndex,
                visibleItemBounds = bounds,
                viewportStartOffset = info.viewportStartOffset,
                viewportEndOffset = info.viewportEndOffset,
            )
        ) {
            listState.scrollToItem((targetIndex - 1).coerceAtLeast(0))
        }
    }

    val metaPieces =
        remember(meta, a.t.item) {
            listOfNotNull(
                formatWingPubdate(meta?.pubdateSec ?: 0L).takeIf { it.isNotBlank() },
                meta?.viewCount?.takeIf { it > 0L }?.let { "${formatWingCountLong(it)}播放" },
                meta?.danmakuCount?.takeIf { it > 0L }?.let { "${formatWingCountLong(it)}弹幕" },
            )
        }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // --- FIXED TOP REGION: Video Header + Description + UP主 Entry + Pure-Icon Actions ---
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (coverUrl.isNotBlank()) {
                    val coverShape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier.width(108.dp)
                            .aspectRatio(16f / 9f)
                            .clip(coverShape)
                            .border(0.65.dp, Color.White.copy(alpha = 0.16f), coverShape)
                    ) {
                        Art(a.t.source, coverUrl, Modifier.fillMaxSize(), wideCard = true)
                        Box(
                            Modifier.fillMaxWidth()
                                .height(24.dp)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.68f))
                                    )
                                )
                        )
                        if (durationMs > 0L) {
                            Box(
                                Modifier.align(Alignment.BottomEnd)
                                    .padding(4.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xC208090B))
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                PVText(
                                    clock(durationMs),
                                    style =
                                        PicoTheme.typography.labelSmall.copy(
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = title,
                        color = Color.White,
                        style =
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = 13.sp,
                                lineHeight = 17.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (metaPieces.isNotEmpty()) {
                        PVText(
                            metaPieces.joinToString(" · "),
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
            if (descText.isNotEmpty()) {
                var descHasOverflow by remember(descText) { mutableStateOf(false) }
                val canToggleDesc = descExpanded || descHasOverflow
                val descGroup = remember { SpatialHoverEffectGroup.obtain() }
                val descShape = RoundedCornerShape(8.dp)
                Box(
                    Modifier.fillMaxWidth()
                        .let {
                            if (canToggleDesc) {
                                it.spatialHoverEffectGroup(descGroup)
                                    .clip(descShape)
                                    .silentClick(if (descExpanded) "收起简介" else "展开完整简介") {
                                        descExpanded = !descExpanded
                                        a.touch()
                                    }
                            } else it
                        }
                ) {
                    if (canToggleDesc) {
                        Box(
                            Modifier.matchParentSize()
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                        alpha(if (it.isActive) 1f else 0f)
                                    }
                                }
                                .background(Color.White.copy(alpha = 0.08f), descShape)
                        )
                    }
                    Text(
                        text = descText,
                        modifier =
                            Modifier.fillMaxWidth()
                                .let {
                                    if (descExpanded) {
                                        it.heightIn(max = 132.dp).verticalScroll(rememberScrollState())
                                    } else it
                                }
                                .padding(vertical = 2.dp),
                        color = PVColors.textSecondary,
                        style =
                            PicoTheme.typography.bodySmall.copy(
                                fontSize = 11.sp,
                                lineHeight = 15.5.sp,
                            ),
                        maxLines = if (descExpanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { layout ->
                            if (!descExpanded && layout.hasVisualOverflow != descHasOverflow) {
                                descHasOverflow = layout.hasVisualOverflow
                            }
                        },
                    )
                }
            }
        }

        // 2. Slim UP主 Space Entry + Follow Pill
        if (upName.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                val upGroup = remember { SpatialHoverEffectGroup.obtain() }
                val upShape = RoundedCornerShape(11.dp)
                Box(
                    Modifier.weight(1f)
                        .spatialHoverEffectGroup(upGroup)
                        .clip(upShape)
                        .silentClick("进入 UP 主 $upName 空间") {
                            if (upMid.isNotBlank()) {
                                a.l.visitInSource(
                                    a.t.source,
                                    NavigationNode("up:$upMid", upName, "bili_up"),
                                )
                                if (a.l.activePlaybackUsesSeparateWindow) {
                                    val clearance =
                                        resolveBrowseSummonWingClearance(
                                            CinemaWindowHub.browsePlacement
                                        )
                                    if (clearance.clearRightWing) a.panel = ""
                                    if (clearance.clearLeftWing) a.leftPanel = ""
                                    if (!CinemaWindowHub.isBrowseVisible) {
                                        SpatialSoundEngine.play(
                                            ctx,
                                            SpatialSoundKind.BROWSE_WINDOW_OPEN,
                                        )
                                    }
                                    CinemaWindowHub.showBrowseWindow(
                                        ctx,
                                        navigator,
                                        reason = "cinema-up-space",
                                    )
                                } else {
                                    a.exitCinema()
                                }
                            }
                        }
                ) {
                    Box(
                        Modifier.matchParentSize()
                            .clip(upShape)
                            .background(Color.White.copy(alpha = 0.06f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.13f), upShape)
                    )
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    alpha(if (it.isActive) 1f else 0f)
                                }
                            }
                            .clip(upShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.28f), upShape)
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Box(
                            Modifier.size(26.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                        ) {
                            Art(a.t.source, upAvatar, Modifier.fillMaxSize())
                        }
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(0.5.dp),
                        ) {
                            PVText(
                                upName,
                                style =
                                    PicoTheme.typography.labelMedium.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = Color.White,
                            )
                            val subText =
                                if (upFansCount > 0L) "${formatWingCountLong(upFansCount)}粉丝 · 空间"
                                else "UP 主空间"
                            PVText(
                                subText,
                                style =
                                    PicoTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = PVColors.textTertiary,
                            )
                        }
                        Glyph(
                            icons.KeyboardArrowRight,
                            color = PVColors.textSecondary,
                            size = 15.dp,
                        )
                    }
                }

                if (upMid.isNotBlank() && upMid != a.t.source.accountScope) {
                    val following = a.biliInteraction.following
                    val followGroup = remember { SpatialHoverEffectGroup.obtain() }
                    Box(
                        Modifier.height(30.dp)
                            .spatialHoverEffectGroup(followGroup)
                            .clip(CircleShape)
                            .silentClick(if (following) "取消关注 $upName" else "关注 $upName") {
                                a.performBiliFollowCreator(upMid)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(CircleShape)
                                .background(
                                    if (following) Color.White.copy(alpha = 0.08f)
                                    else Color.White.copy(alpha = 0.92f)
                                )
                                .border(
                                    0.65.dp,
                                    if (following) Color.White.copy(alpha = 0.22f)
                                    else Color.White.copy(alpha = 0.95f),
                                    CircleShape,
                                )
                        )
                        Box(
                            Modifier.matchParentSize()
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                        alpha(if (it.isActive) 1f else 0f)
                                    }
                                }
                                .clip(CircleShape)
                                .background(
                                    if (following) Color.White.copy(alpha = 0.14f)
                                    else Color.Black.copy(alpha = 0.08f)
                                )
                        )
                        PVText(
                            if (following) "已关注" else "+ 关注",
                            modifier = Modifier.padding(horizontal = 9.dp),
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = if (following) PVColors.textSecondary else Color(0xFF0A0B0E),
                        )
                    }
                }
            }
        }

        // 3. Pure-Icon Like / Coin / Favorite / Triple Action Bar (UGC)
        if (isBiliUgc) {
            BiliWingInteractionBar(a = a)
        }

        HairlineHorizontalDivider()

        // --- INDEPENDENT SCROLLABLE LOWER REGION: Parts / Season Episodes / Related ---
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (a.biliMetaLoading && !a.biliMetaLoaded && displayParts.isEmpty() && displaySeasonEps.isEmpty() && a.biliRelated.isEmpty()) {
                item(key = "wing_detail_loading") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CometSpinner(size = 15.dp)
                            PVText(
                                "正在加载选集与相关推荐…",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                color = PVColors.textTertiary,
                            )
                        }
                    }
                }
            } else {
                if (displayParts.size > 1) {
                    item(key = "bili_parts_hdr") {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            ObsidianSectionHeader("分 P 选集 (${displayParts.size})")
                            Pill(
                                name = if (partsReversed) "倒序" else "正序",
                                icon = icons.SwapVert,
                                compact = true,
                            ) {
                                a.l.togglePlaylistReversed(partsScopeKey)
                                scrollScope.launch { listState.scrollToItem(0) }
                                a.touch()
                            }
                        }
                    }
                    items(displayParts, key = { "part_${it.version}_${it.name}" }) { part ->
                        val isCurrent = part.version == a.t.item.version
                        ObsidianOptionRow(
                            title = part.name,
                            leading = if (part.duration > 0L) clock(part.duration) else null,
                            selected = isCurrent,
                        ) {
                            if (!isCurrent) a.switchToBiliEntry(part)
                        }
                    }
                    item(key = "bili_parts_sep") { HairlineHorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                }

                if (displaySeasonEps.isNotEmpty()) {
                    val seasonHeaderIndex = if (displayParts.size > 1) 1 + displayParts.size + 1 else 0
                    item(key = "bili_season_hdr") {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            ObsidianSectionHeader(
                                a.biliSeasonTitle.ifBlank { "选集" } + " (${displaySeasonEps.size})"
                            )
                            if (displaySeasonEps.size > 1) {
                                Pill(
                                    name = if (episodesReversed) "倒序" else "正序",
                                    icon = icons.SwapVert,
                                    compact = true,
                                ) {
                                    a.l.togglePlaylistReversed(seasonScopeKey)
                                    scrollScope.launch { listState.scrollToItem(seasonHeaderIndex) }
                                    a.touch()
                                }
                            }
                        }
                    }
                    items(displaySeasonEps, key = { "sep_${it.id}_${it.version}" }) { ep ->
                        val isCurrent = ep.id == a.t.item.id
                        BiliEpisodeCompactRow(
                            a = a,
                            ep = ep,
                            isCurrent = isCurrent,
                        ) {
                            if (!isCurrent) a.switchToBiliEntry(ep) else a.touch()
                        }
                    }
                    item(key = "bili_season_sep") { HairlineHorizontalDivider(Modifier.padding(vertical = 4.dp)) }
                }

                if (a.biliRelated.isNotEmpty()) {
                    item(key = "bili_related_hdr") { ObsidianSectionHeader("相关推荐") }
                    items(a.biliRelated.take(18)) { rel ->
                        RelatedVideoCompactRow(a, rel)
                    }
                } else if (displayParts.size <= 1 && displaySeasonEps.isEmpty()) {
                    item(key = "bili_empty_playlist") {
                        PVText(
                            "暂无更多选集或相关推荐",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                            color = PVColors.textTertiary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BiliEpisodeCompactRow(
    a: Session,
    ep: Entry,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val cardShape = RoundedCornerShape(12.dp)
    val thumbShape = RoundedCornerShape(8.dp)
    val coverUrl = ep.art.ifBlank { ep.banner }.ifBlank { a.t.item.art }
    Box(
        Modifier.fillMaxWidth()
            .spatialHoverEffectGroup(group)
            .clip(cardShape)
            .silentClick(ep.name, onClick)
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(cardShape)
                .background(if (isCurrent) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                .let {
                    if (isCurrent) it.border(0.75.dp, Color.White.copy(alpha = 0.30f), cardShape)
                    else it
                }
        )
        if (!isCurrent) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(cardShape)
                    .background(Color.White.copy(alpha = 0.09f))
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(thumbShape)
                    .border(
                        0.5.dp,
                        if (isCurrent) Color.White.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.12f),
                        thumbShape,
                    )
            ) {
                Art(a.t.source, coverUrl, Modifier.fillMaxSize(), wideCard = true)
                Box(
                    Modifier.fillMaxWidth()
                        .height(22.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f)))
                        )
                )
                if (ep.subtitle.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.TopStart)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(4.5.dp))
                            .background(Color(0xC208090B))
                            .border(0.5.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(4.5.dp))
                            .padding(horizontal = 4.5.dp, vertical = 1.dp)
                    ) {
                        PVText(
                            ep.subtitle,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }
                if (ep.duration > 0L) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(end = 4.dp, bottom = 3.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xB808090B))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    ) {
                        PVText(
                            clock(ep.duration),
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.90f),
                        )
                    }
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                PVText(
                    ep.name,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            lineHeight = 17.5.sp,
                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                    color = if (isCurrent) Color.White else PVColors.textPrimary.copy(alpha = 0.88f),
                    maxLines = 2,
                )
                if (isCurrent) {
                    PVText(
                        "正在播放",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = PVColors.accent,
                    )
                } else if (ep.note.isNotBlank()) {
                    PVText(
                        ep.note,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.sp),
                        color = PVColors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun RelatedVideoCompactRow(a: Session, entry: Entry) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val rowShape = RoundedCornerShape(12.dp)
    val thumbShape = RoundedCornerShape(8.dp)
    Box(
        Modifier.fillMaxWidth()
            .spatialHoverEffectGroup(group)
            .clip(rowShape)
            .silentClick(entry.name) { a.switchToBiliEntry(entry) }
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
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.width(106.dp)
                    .aspectRatio(16f / 9f)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            scale(if (it.isActive) 1.04f else 1f)
                        }
                    }
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(thumbShape)
                        .border(0.5.dp, PVColors.cardRim, thumbShape)
                ) {
                    Art(a.t.source, entry.art, Modifier.fillMaxSize(), wideCard = true)
                    Box(
                        Modifier.fillMaxWidth()
                            .height(26.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                                )
                            )
                    )
                    if (entry.duration > 0L) {
                        Box(
                            Modifier.align(Alignment.BottomEnd)
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xB808090B))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        ) {
                            PVText(
                                clock(entry.duration),
                                style =
                                    PicoTheme.typography.labelSmall.copy(
                                        fontSize = 9.5.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                            )
                        }
                    }
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = entry.name,
                    color = PVColors.textPrimary,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.note.isNotBlank()) {
                    PVText(
                        entry.note,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                    )
                }
            }
        }
    }
}

/**
 * Right-wing Bilibili Quality & High-Res Audio selector content.
 */
@Composable
fun BiliQualityContent(a: Session) {
    val t = a.t
    val vOpts = t.videoOptions
    val aOpts = t.audioOptions

    ObsidianSectionHeader("画质档位（切换后自动原位续播）")
    if (vOpts.isEmpty()) {
        PVText(
            "当前视频使用默认流",
            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = PVColors.textTertiary,
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            vOpts.forEach { opt ->
                val selected = opt.qn == t.selectedVideoQn
                ObsidianOptionRow(
                    title = opt.label,
                    subtitle = formatVideoOptionSubtitle(opt).ifBlank { null },
                    selected = selected,
                ) {
                    a.switchBiliQuality(opt)
                }
            }
        }
    }

    if (aOpts.isNotEmpty()) {
        HairlineHorizontalDivider()
        ObsidianSectionHeader("高品音质（Hi-Res / 杜比 / AAC）")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            aOpts.forEach { opt ->
                val selected = opt.id == t.selectedAudioId
                ObsidianOptionRow(
                    title = opt.label,
                    subtitle = opt.detail.ifBlank { null },
                    selected = selected,
                ) {
                    a.switchBiliAudio(opt)
                }
            }
        }
    }
}

/**
 * Right-wing Native Bilibili Comments panel:
 * - Zero nested grey boxes — crisp editorial typography separated purely by 0.5dp hairlines.
 * - Supports 最热 / 最新 sort, clickable ice-blue timestamp jumps (`03:42` / `1:02:15`),
 *   UP pinned / UP liked tags, expandable sub-reply threads, and auto-pagination.
 */
@Composable
fun BiliCommentsContent(a: Session, modifier: Modifier = Modifier) {
    LaunchedEffect(a.t.item.aid) {
        a.ensureRepliesLoaded()
    }
    val listState = rememberLazyListState()

    LaunchedEffect(listState, a.replyIsEnd, a.replyLoading, a.replies.size) {
        snapshotFlow {
                val info = listState.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                val total = info.totalItemsCount
                total > 0 && lastVis >= total - 3
            }
            .collect { nearEnd ->
                if (nearEnd && !a.replyIsEnd && !a.replyLoading) {
                    a.loadReplies(reset = false)
                }
            }
    }

    ReplyLikeBurstHostBox(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Header row: Comments count + compact 最热 / 最新 toggle
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PVText(
                if (a.replyTotal > 0) "评论 · ${formatCompactCount(a.replyTotal)}" else "评论",
                style =
                    PicoTheme.typography.titleSmall.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = PVColors.textPrimary,
            )
            ObsidianSegmentedControl(
                options = listOf("最热", "最新"),
                selectedIndex = if (a.replyMode == 3) 0 else 1,
                onSelect = { idx -> a.switchReplyMode(if (idx == 0) 3 else 2) },
                modifier = Modifier.width(120.dp),
            )
        }

        when {
            a.replyLoading && a.replies.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CometSpinner(size = 16.dp)
                        PVText(
                            "正在加载评论…",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
            a.replyError.isNotBlank() && a.replies.isEmpty() -> {
                Column(
                    Modifier.weight(1f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                ) {
                    PVText(
                        a.replyError,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = PVColors.textSecondary,
                    )
                    Pill("重试", icons.Refresh, compact = true) { a.loadReplies(reset = true) }
                }
            }
            a.replies.isEmpty() -> {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    PVText(
                        "暂无评论",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = PVColors.textTertiary,
                    )
                }
            }
            else -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = 14.dp),
                ) {
                    itemsIndexed(a.replies, key = { _, r -> r.rpid }) { idx, reply ->
                        if (idx > 0) {
                            HairlineHorizontalDivider(Modifier.padding(vertical = 10.dp))
                        }
                        CommentEditorialItem(a, reply)
                    }
                    if (!a.replyIsEnd) {
                        item {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (a.replyLoading) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        CometSpinner(size = 16.dp)
                                        PVText(
                                            "正在加载更多评论…",
                                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                            color = PVColors.textTertiary,
                                        )
                                    }
                                } else {
                                    PVText(
                                        "上滑加载更多",
                                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                        color = PVColors.textTertiary,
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
}

@Composable
private fun CommentEditorialItem(a: Session, reply: BiliReply) {
    val expandedSubs = a.expandedSubReplies[reply.rpid]
    val isSubLoading = a.subReplyLoading[reply.rpid] == true
    val hasMoreSubs = a.subReplyHasMore[reply.rpid] == true

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Author + badges + likes
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(24.dp)
                    .clip(CircleShape)
                    .border(0.5.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            ) {
                Art(a.t.source, reply.avatar, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PVText(
                        reply.uname,
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.90f),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (reply.pinned) {
                        CommentMicroTag("置顶", PVColors.accent)
                    }
                    if (reply.upLiked) {
                        CommentMicroTag("UP赞过", PVColors.gold)
                    }
                }
                val meta = listOf(reply.timeDesc, reply.location).filter { it.isNotBlank() }.joinToString(" · ")
                if (meta.isNotBlank()) {
                    PVText(
                        meta,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = PVColors.textMuted,
                    )
                }
            }
            BiliReplyLikeButton(
                likes = reply.likes,
                liked = reply.liked,
                compact = true,
                onClick = { a.toggleReplyLike(reply) },
            )
        }

        // Body with clickable ice-blue timestamps
        TimestampedCommentBody(
            text = reply.message,
            maxDurationMs = a.duration,
            modifier = Modifier.padding(start = 32.dp),
            onSeek = { ms -> a.seek(ms) },
        )

        // Sub-replies (expanded thread OR compact preview + expand trigger)
        if (expandedSubs != null) {
            Column(
                Modifier.padding(start = 32.dp, top = 4.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier.width(1.5.dp)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                    )
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        expandedSubs.forEach { sub ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    PVText(
                                        sub.uname,
                                        style =
                                            PicoTheme.typography.labelMedium.copy(
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        color = PVColors.textSecondary,
                                        modifier = Modifier.weight(1f),
                                    )
                                    BiliReplyLikeButton(
                                        likes = sub.likes,
                                        liked = sub.liked,
                                        compact = true,
                                        onClick = { a.toggleReplyLike(sub, rootRpidForSub = reply.rpid) },
                                    )
                                }
                                TimestampedCommentBody(
                                    text = sub.message,
                                    maxDurationMs = a.duration,
                                    fontSizeSp = 12.5f,
                                    lineHeightSp = 17.5f,
                                    onSeek = { ms -> a.seek(ms) },
                                )
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasMoreSubs) {
                                CommentLinkButton(
                                    if (isSubLoading) "加载中…" else "加载更多回复"
                                ) {
                                    a.loadSubReplies(reply.rpid, more = true)
                                }
                            }
                            CommentLinkButton("收起回复", color = PVColors.textTertiary) {
                                a.collapseSubReplies(reply.rpid)
                            }
                        }
                    }
                }
            }
        } else if (reply.replyCount > 0 || reply.previewReplies.isNotEmpty()) {
            Column(
                Modifier.padding(start = 32.dp, top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                reply.previewReplies.take(2).forEach { pre ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            Modifier.padding(top = 6.dp)
                                .width(1.5.dp)
                                .height(10.dp)
                                .background(Color.White.copy(alpha = 0.16f))
                        )
                        Text(
                            text = "${pre.uname}：${pre.message}",
                            color = PVColors.textSecondary,
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 16.5.sp,
                                ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (reply.replyCount > 0) {
                    CommentLinkButton(
                        if (isSubLoading) "正在展开回复…" else "查看 ${reply.replyCount} 条回复 ›"
                    ) {
                        a.loadSubReplies(reply.rpid, more = false)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CommentMicroTag(label: String, color: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(4.dp))
            .background(color.copy(alpha = 0.16f))
            .border(0.5.dp, color.copy(alpha = 0.30f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        PVText(
            label,
            style =
                PicoTheme.typography.labelSmall.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            color = color,
        )
    }
}

@Composable
internal fun CommentLinkButton(
    label: String,
    color: Color = PVColors.accent,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.spatialHoverEffectGroup(group)
            .silentClick(label, onClick)
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.08f))
        )
        PVText(
            label,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            style =
                PicoTheme.typography.labelMedium.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
            color = color,
        )
    }
}

@Composable
internal fun TimestampedCommentBody(
    text: String,
    maxDurationMs: Long,
    modifier: Modifier = Modifier,
    fontSizeSp: Float = 13.5f,
    lineHeightSp: Float = 19.5f,
    onSeek: (Long) -> Unit,
) {
    val segments = remember(text, maxDurationMs) { parseCommentTimestamps(text, maxDurationMs) }
    val hasTimestamp = remember(segments) { segments.any { it.timestampMs != null } }
    val annotated =
        remember(segments) {
            buildAnnotatedString {
                segments.forEach { seg ->
                    val ts = seg.timestampMs
                    if (ts != null) {
                        pushStringAnnotation(tag = "ts", annotation = ts.toString())
                        withStyle(
                            SpanStyle(
                                color = PVColors.accent,
                                fontWeight = FontWeight.SemiBold,
                                textDecoration = TextDecoration.Underline,
                            )
                        ) {
                            append(seg.text)
                        }
                        pop()
                    } else {
                        append(seg.text)
                    }
                }
            }
        }
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    BasicText(
        text = annotated,
        style =
            PicoTheme.typography.bodyMedium.copy(
                color = PVColors.textPrimary.copy(alpha = 0.90f),
                fontSize = fontSizeSp.sp,
                lineHeight = lineHeightSp.sp,
            ),
        maxLines = 6,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layoutResult = it },
        modifier =
            modifier.let { base ->
                if (!hasTimestamp) base
                else
                    base.pointerInput(annotated) {
                        detectTapGestures { pos ->
                            val idx = layoutResult?.getOffsetForPosition(pos) ?: return@detectTapGestures
                            annotated
                                .getStringAnnotations(tag = "ts", start = idx, end = idx)
                                .firstOrNull()
                                ?.item
                                ?.toLongOrNull()
                                ?.let(onSeek)
                        }
                    }
            },
    )
}
