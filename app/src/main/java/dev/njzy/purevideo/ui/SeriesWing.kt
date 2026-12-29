package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Dedicated Left Concave Floating Episode Picker Wing (`+offsets.sideWingYawDegrees`, calibrated
 * along natural viewing-distance geometry from `~12.2°` on narrow portrait to `~25.9°` on default
 * 1600 dp widescreen, softly capped at `+28°`) for Emby / Jellyfin series playback:
 * - Decouples episode switching cleanly from the right technical settings drawer.
 * - Supports in-player multi-season switching, 16:9 episode thumbnails with monochrome
 *   episode/duration micro-pills, watched progress, auto-scroll to active episode, and auto-play-next.
 */
@Composable
fun SeriesEpisodeLeftWing(a: Session, offsets: PlayerAugmentOffsets) {
    val episodes = a.seasonEpisodes
    val seasons = a.t.seriesSeasons
    if (episodes.size <= 1 && seasons.size <= 1) return
    val scrollScope = rememberCoroutineScope()
    val scopeKey =
        remember(a.t.source.id, a.activeSeasonId, a.t.item.seriesId) {
            seriesOrderScopeKey(a.t.source.id, a.activeSeasonId, a.t.item.seriesId)
        }
    val reversed = a.l.isPlaylistReversed(scopeKey)
    val displayEpisodes = remember(episodes, reversed) {
        if (reversed) episodes.asReversed() else episodes
    }
    val currentId = a.t.item.id
    val listState = rememberLazyListState()

    // Smart auto-scroll: wait for first laid-out frame and scroll ONLY if the active episode is
    // not already completely visible in the viewport (never jolts short/visible seasons, and never
    // overrides a preserved `reversed` sort order with a forced jump to index 0).
    LaunchedEffect(a.activeSeasonId, currentId, displayEpisodes.size) {
        val targetIndex = displayEpisodes.indexOfFirst { it.id == currentId }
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
            Modifier.width(304.dp)
                .height(offsets.sidePanelHeight.dp)
                .obsidianAugment(26.dp)
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PVText(
                        "选集",
                        style =
                            PicoTheme.typography.titleMedium.copy(
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                    )
                    if (episodes.isNotEmpty()) {
                        PVText(
                            "共 ${episodes.size} 集",
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textTertiary,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (episodes.size > 1) {
                        Pill(
                            name = if (reversed) "倒序" else "正序",
                            icon = icons.SwapVert,
                            compact = true,
                        ) {
                            a.l.togglePlaylistReversed(scopeKey)
                            scrollScope.launch { listState.scrollToItem(0) }
                            a.touch()
                        }
                    }
                    GlassIconButton(
                        icon = icons.Close,
                        label = "关闭选集",
                        size = 34.dp,
                        iconSize = 16.dp,
                        subtle = true,
                    ) {
                        a.leftPanel = ""
                        a.touch()
                    }
                }
            }

            if (seasons.size > 1) {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.10f), CircleShape)
                        .padding(3.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    seasons.forEach { season ->
                        ObsidianNavTab(
                            label = season.name,
                            selected = season.id == a.activeSeasonId,
                            fontSizeSp = 12.5f,
                            horizontalPad = 11.dp,
                            height = 28.dp,
                        ) {
                            a.selectPlayerSeason(season.id)
                        }
                    }
                }
            }

            SettingToggleRow(
                title = "播完自动连播下一集",
                checked = a.p.autoPlayNext,
            ) { on ->
                a.p = a.p.copy(autoPlayNext = on)
                a.touch()
            }

            HairlineHorizontalDivider()

            if (a.seasonEpisodesLoading) {
                Box(
                    Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CometSpinner(size = 22.dp, strokeWidth = 2.dp)
                }
            } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(displayEpisodes, key = { _, ep -> ep.id }) { _, ep ->
                    val isCurrent = ep.id == currentId
                    val itemGroup = remember { SpatialHoverEffectGroup.obtain() }
                    val cardShape = RoundedCornerShape(13.dp)
                    val thumbShape = RoundedCornerShape(9.dp)
                    Box(
                        Modifier.fillMaxWidth()
                            .spatialHoverEffectGroup(itemGroup)
                            .clip(cardShape)
                            .silentClick(
                                listOf(ep.subtitle, ep.name).filter { it.isNotBlank() }.joinToString(" ")
                            ) {
                                if (!isCurrent) {
                                    a.switchEpisode(ep, episodes)
                                } else {
                                    a.touch()
                                }
                            }
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(cardShape)
                                .background(
                                    if (isCurrent) Color.White.copy(alpha = 0.14f)
                                    else Color.Transparent
                                )
                                .let {
                                    if (isCurrent)
                                        it.border(0.75.dp, Color.White.copy(alpha = 0.30f), cardShape)
                                    else it
                                }
                        )
                        if (!isCurrent) {
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(
                                            tween(durationMillis = 135, easing = FastOutSlowInEasing)
                                        ) {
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
                                Modifier.width(98.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(thumbShape)
                                    .border(
                                        0.5.dp,
                                        if (isCurrent) Color.White.copy(alpha = 0.42f)
                                        else Color.White.copy(alpha = 0.12f),
                                        thumbShape,
                                    )
                            ) {
                                Art(
                                    a.t.source,
                                    ep.art.ifBlank { ep.banner },
                                    Modifier.fillMaxSize(),
                                    wideCard = true,
                                )
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(24.dp)
                                        .align(Alignment.BottomCenter)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                                            )
                                        )
                                )
                                if (ep.subtitle.isNotBlank()) {
                                    Box(
                                        Modifier.align(Alignment.TopStart)
                                            .padding(4.dp)
                                            .clip(RoundedCornerShape(4.5.dp))
                                            .background(Color(0xC208090B))
                                            .border(
                                                0.5.dp,
                                                Color.White.copy(alpha = 0.16f),
                                                RoundedCornerShape(4.5.dp),
                                            )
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
                                            .padding(
                                                end = 4.dp,
                                                bottom = if (ep.progress > 0L) 7.dp else 4.dp,
                                            )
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
                                if (ep.progress > 0L && ep.duration > 0L) {
                                    val ratio = (ep.progress.toFloat() / ep.duration).coerceIn(0f, 1f)
                                    Box(
                                        Modifier.align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp, vertical = 3.dp)
                                            .height(2.5.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.24f))
                                    ) {
                                        Box(
                                            Modifier.fillMaxHeight()
                                                .fillMaxWidth(ratio)
                                                .clip(CircleShape)
                                                .background(Color.White)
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
                                        color = Color.White.copy(alpha = 0.72f),
                                    )
                                } else if (ep.note.isNotBlank()) {
                                    PVText(
                                        ep.note,
                                        style =
                                            PicoTheme.typography.bodySmall.copy(
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                            ),
                                        color = PVColors.textTertiary,
                                        maxLines = 1,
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
