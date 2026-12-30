package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.NavigationNode
import dev.njzy.purevideo.core.plugin.PluginComment
import dev.njzy.purevideo.core.plugin.PluginLiveChatMessage
import dev.njzy.purevideo.core.plugin.PluginSortOption
import dev.njzy.purevideo.core.source.Dan

/** Formats a plugin live chat message for PureVideo's 90 Hz VSync floating danmaku engine. */
internal fun formatPluginLiveDanmakuText(msg: PluginLiveChatMessage): String {
    val clean = msg.text.replace('\n', ' ').trim()
    if (clean.isEmpty()) return ""
    val prefix =
        if (msg.highlightLabel.isNotBlank()) {
            val author = msg.authorName.trim()
            if (author.isNotBlank()) "[${msg.highlightLabel}] $author: " else "[${msg.highlightLabel}] "
        } else {
            ""
        }
    return (prefix + clean).take(120)
}

/**
 * Staggers a polled batch of live chat messages gently across the upcoming poll window so
 * DanmakuEngine launches them smoothly rather than clumping every message on the same millisecond.
 */
internal fun mapPluginLiveChatToDanmaku(
    messages: List<PluginLiveChatMessage>,
    baseClockMs: Long,
    pollIntervalMs: Long,
): List<Dan> {
    if (messages.isEmpty()) return emptyList()
    val safeWindowMs = pollIntervalMs.coerceIn(1_200L, 6_000L)
    val stepMs =
        if (messages.size <= 1) 0L
        else ((safeWindowMs * 7L) / 10L / messages.size.toLong()).coerceIn(60L, 420L)
    return messages.mapIndexedNotNull { idx, msg ->
        val txt = formatPluginLiveDanmakuText(msg)
        if (txt.isEmpty()) return@mapIndexedNotNull null
        val isHighlighted = msg.highlightLabel.isNotBlank()
        val effectiveColor =
            when {
                (msg.color and 0x00FFFFFF) != 0 -> msg.color and 0x00FFFFFF
                isHighlighted -> 0xFFD54F
                else -> 0xFFFFFF
            }
        val effectiveMode =
            if (isHighlighted && msg.mode == 1) 5 else msg.mode
        Dan(
            at = baseClockMs + 50L + idx * stepMs,
            mode = effectiveMode,
            size = if (isHighlighted) 27 else 25,
            color = effectiveColor,
            text = txt,
        )
    }
}

/**
 * Adaptive concave Left Spatial Wing (`+offsets.sideWingYawDegrees`, hinged at inner right edge
 * `pivot = (1, 0.5, 0)`) mirroring Bilibili's iconic Dual-Wings theater wrap for ANY `Kind.PLUGIN`:
 * - VOD (`!a.t.isLive`): `详情` (creator header + subscribe, like/watch-later actions, title,
 *   expandable description & clickable related recommendations for seamless video switching)
 * - Live (`a.t.isLive`): `实时弹幕` (airy smoked-glass live chat bubble stream + `画面开 / 仅侧边`
 *   toggle pill synced with PureVideo's 90 Hz VSync [BiliDanmakuOverlay])
 */
@Composable
fun PluginLeftWing(a: Session, offsets: PlayerAugmentOffsets) {
    val isLiveChat = a.t.isLive || a.leftPanel == "弹幕流"
    LaunchedEffect(isLiveChat, a.t.item.id) {
        if (!isLiveChat && !a.t.isLive) {
            a.ensurePluginDetailLoaded()
            a.ensurePluginInteractionLoaded()
        }
    }

    val dmMode = DanmakuDisplayMode.fromPref(a.p.dmMode)
    val overlayOn = a.p.dm && dmMode != DanmakuDisplayMode.SIDEBAR
    val wingBrush =
        if (isLiveChat) PVColors.danmakuWingGradient else PVColors.obsidianGlassGradient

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
                    ObsidianDrawerTab(
                        label = if (isLiveChat) "实时弹幕" else "详情",
                        selected = true,
                        horizontalPad = 8.dp,
                        fontSizeSp = 13.5f,
                    ) {
                        a.touch()
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLiveChat) {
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

            if (isLiveChat) {
                PluginLiveChatStreamContent(a, Modifier.weight(1f))
            } else {
                PluginDetailWingContent(a, Modifier.weight(1f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginDetailWingContent(
    a: Session,
    modifier: Modifier = Modifier,
) {
    val hero = a.pluginDetailHero ?: a.t.item
    val st = a.pluginInteraction
    val related = a.pluginRelated
    var descExpanded by remember(hero.id) { mutableStateOf(false) }
    val descText = remember(hero.note) { normalizeVideoDescription(hero.note) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Title & stats
        item(key = "plw_title") {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                PVText(
                    hero.name,
                    style = PicoTheme.typography.titleSmall.copy(
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 19.sp,
                    ),
                    color = PVColors.textPrimary,
                    maxLines = 3,
                )
                val stats =
                    hero.tags.filter { it.isNotBlank() }.joinToString(" · ")
                        .ifBlank { hero.viewText }
                        .ifBlank { hero.subtitle }
                if (stats.isNotBlank()) {
                    PVText(
                        stats,
                        style = PicoTheme.typography.labelSmall.copy(
                            fontSize = 11.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }
            }
        }

        // Creator Space Entry + Sibling Subscribe Pill (1:1 aligned with Bilibili BiliDetailWingTab)
        val authorName = hero.authorName.ifBlank { st?.channelName.orEmpty() }
        val authorAvatar = hero.authorAvatar
        val channelId = st?.channelId?.ifBlank { hero.authorMid } ?: hero.authorMid
        if (authorName.isNotBlank()) {
            item(key = "plw_author") {
                val ctx = LocalContext.current
                val navigator = LocalSpatialNavigator.current
                val canOpenChannel = channelId.isNotBlank()
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    val creatorGroup = remember { SpatialHoverEffectGroup.obtain() }
                    val creatorShape = RoundedCornerShape(11.dp)
                    Box(
                        Modifier.weight(1f)
                            .let { base ->
                                if (canOpenChannel) {
                                    base.spatialHoverEffectGroup(creatorGroup)
                                        .clip(creatorShape)
                                        .silentClick("进入频道 $authorName") {
                                            a.l.visitInSource(
                                                a.t.source,
                                                NavigationNode("ch:$channelId", authorName, "Channel"),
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
                                                    reason = "cinema-plugin-channel",
                                                )
                                            } else {
                                                a.exitCinema()
                                            }
                                        }
                                } else base.clip(creatorShape)
                            }
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(creatorShape)
                                .background(Color.White.copy(alpha = 0.06f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.13f), creatorShape)
                        )
                        if (canOpenChannel) {
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(creatorShape)
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .border(0.8.dp, Color.White.copy(alpha = 0.28f), creatorShape)
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Box(
                                Modifier.size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.20f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (authorAvatar.isNotBlank()) {
                                    Art(a.t.source, authorAvatar, Modifier.fillMaxSize())
                                } else {
                                    Glyph(icons.Person, color = PVColors.textSecondary, size = 14.dp)
                                }
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(0.5.dp),
                            ) {
                                PVText(
                                    authorName,
                                    style =
                                        PicoTheme.typography.labelMedium.copy(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    color = Color.White,
                                    maxLines = 1,
                                )
                                val subCount = st?.subscriberCountText.orEmpty()
                                val subText =
                                    when {
                                        subCount.isNotBlank() && canOpenChannel -> "$subCount · 频道"
                                        subCount.isNotBlank() -> subCount
                                        canOpenChannel -> "作者频道"
                                        else -> ""
                                    }
                                if (subText.isNotBlank()) {
                                    PVText(
                                        subText,
                                        style =
                                            PicoTheme.typography.labelSmall.copy(
                                                fontSize = 10.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = PVColors.textTertiary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            if (canOpenChannel) {
                                Glyph(
                                    icons.KeyboardArrowRight,
                                    color = PVColors.textSecondary,
                                    size = 15.dp,
                                )
                            }
                        }
                    }

                    if (a.pluginCapabilities.interactions && (st?.canSubscribe != false) && channelId.isNotBlank()) {
                        val subscribed = st?.subscribed == true
                        val subGroup = remember { SpatialHoverEffectGroup.obtain() }
                        Box(
                            Modifier.height(30.dp)
                                .spatialHoverEffectGroup(subGroup)
                                .clip(CircleShape)
                                .silentClick(if (subscribed) "取消订阅 $authorName" else "订阅 $authorName") {
                                    a.performPluginInteraction("subscribe", !subscribed)
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(CircleShape)
                                    .background(
                                        if (subscribed) Color.White.copy(alpha = 0.08f)
                                        else Color.White.copy(alpha = 0.92f)
                                    )
                                    .border(
                                        0.65.dp,
                                        if (subscribed) Color.White.copy(alpha = 0.22f)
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
                                        if (subscribed) Color.White.copy(alpha = 0.14f)
                                        else Color.Black.copy(alpha = 0.08f)
                                    )
                            )
                            PVText(
                                if (a.pluginInteractionBusy == "subscribe") "…" else if (subscribed) "已订阅" else "+ 订阅",
                                modifier = Modifier.padding(horizontal = 9.dp),
                                style =
                                    PicoTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                color = if (subscribed) PVColors.textSecondary else Color(0xFF0A0B0E),
                            )
                        }
                    }
                }
            }
        }

        // Social action strip (Like with Bilibili spatial burst + Watch Later — zero awkward inline text line)
        if (a.pluginCapabilities.interactions) {
            item(key = "plw_actions") {
                val ctx = LocalContext.current
                val liked = st?.liked == true
                val actionSeq = a.pluginInteractionActionSeq
                var prevActionSeq by remember(hero.id) { mutableIntStateOf(actionSeq) }
                var prevLiked by remember(hero.id) { mutableStateOf(liked) }
                var likeBurstSeq by remember(hero.id) { mutableIntStateOf(0) }

                LaunchedEffect(liked, actionSeq) {
                    if (actionSeq > prevActionSeq) {
                        if (!prevLiked && liked) {
                            likeBurstSeq++
                        } else if (prevLiked && !liked) {
                            SpatialSoundEngine.play(ctx, SpatialSoundKind.UNDO_SOFT)
                        }
                    }
                    prevActionSeq = actionSeq
                    prevLiked = liked
                }

                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (st?.canLike != false) {
                        val lbl =
                            if (!st?.likeCountText.isNullOrBlank()) st!!.likeCountText
                            else if (liked) "已赞" else "点赞"
                        BiliInteractionPill(
                            icon = PVIcons.ThumbUpSmall,
                            label = lbl,
                            active = liked,
                            height = 36.dp,
                            enabled = a.pluginInteractionBusy.isEmpty(),
                            spatialKind = SpatialActionKind.LIKE_THUMB,
                            spatialTriggerSeq = likeBurstSeq,
                            useUnclippedAugment = false,
                        ) {
                            a.performPluginInteraction("like", !liked)
                        }
                    }
                    if (st?.canSave != false) {
                        val saved = st?.saved == true
                        val saveBase = st?.saveLabel?.ifBlank { "稍后再看" } ?: "稍后再看"
                        BiliInteractionPill(
                            icon = if (saved) icons.Check else BiliSpatialIcons.Clock,
                            label = if (saved) "已加入" else saveBase,
                            active = saved,
                            height = 36.dp,
                            enabled = a.pluginInteractionBusy.isEmpty(),
                            useUnclippedAugment = false,
                        ) {
                            a.performPluginInteraction("save", !saved)
                        }
                    }
                }
            }
        }

        // Collapsible description
        if (descText.isNotEmpty()) {
            item(key = "plw_desc") {
                val descGroup = remember { SpatialHoverEffectGroup.obtain() }
                val descShape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.fillMaxWidth()
                        .spatialHoverEffectGroup(descGroup)
                        .clip(descShape)
                        .silentClick(if (descExpanded) "收起简介" else "展开简介") {
                            descExpanded = !descExpanded
                            a.touch()
                        },
                ) {
                    Box(
                        Modifier.matchParentSize()
                            .clip(descShape)
                            .background(Color.White.copy(alpha = 0.04f))
                    )
                    Column(
                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        PVText(
                            descText,
                            style = PicoTheme.typography.bodySmall.copy(
                                fontSize = 11.5.sp,
                                lineHeight = 16.5.sp,
                            ),
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = if (descExpanded) 18 else 3,
                        )
                        PVText(
                            if (descExpanded) "收起简介" else "展开简介",
                            style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
        }

        if (a.pluginMetaLoading && related.isEmpty()) {
            item(key = "plw_loading") {
                Row(
                    Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CometSpinner(size = 14.dp, strokeWidth = 1.8.dp)
                    PVText("加载相关推荐…", style = PicoTheme.typography.bodySmall, color = PVColors.textSecondary)
                }
            }
        } else if (related.isNotEmpty()) {
            item(key = "plw_rel_hdr") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HairlineHorizontalDivider()
                    ObsidianSectionHeader("相关推荐 (${related.size})")
                }
            }
            items(related, key = { "rel:${it.id}" }) { item ->
                PluginRelatedWingCard(source = a.t.source, item = item) {
                    a.playPluginRelated(item)
                }
            }
        }
    }
}

@Composable
private fun PluginRelatedWingCard(
    source: dev.njzy.purevideo.core.model.SourceInstance,
    item: Entry,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth()
            .spatialHoverEffectGroup(group)
            .clip(shape)
            .silentClick(item.name, onClick),
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.045f))
                .border(0.5.dp, Color.White.copy(alpha = 0.08f), shape)
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.11f))
        )
        Row(
            Modifier.fillMaxWidth().padding(7.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(108.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp)),
            ) {
                Art(
                    source,
                    item.art.ifBlank { item.banner },
                    Modifier.fillMaxSize(),
                    wideCard = true,
                    fallbackUrl = item.artFallback,
                )
                if (item.duration > 0L) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xC8050608))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    ) {
                        PVText(
                            clock(item.duration),
                            style = PicoTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = Color.White,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PVText(
                    item.name,
                    style = PicoTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 16.sp,
                    ),
                    color = PVColors.textPrimary,
                    maxLines = 2,
                )
                val sub =
                    listOfNotNull(
                        item.authorName.takeIf { it.isNotBlank() },
                        item.viewText.takeIf { it.isNotBlank() },
                    ).joinToString(" · ").ifBlank { item.subtitle }
                if (sub.isNotBlank()) {
                    PVText(
                        sub,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = PVColors.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Airy real-time live chat bubble stream hosted in [PluginLeftWing] for live streams.
 * Displays author avatars, badges, and SuperChat / paid highlight styling with auto-follow.
 */
@Composable
private fun PluginLiveChatStreamContent(
    a: Session,
    modifier: Modifier = Modifier,
) {
    val messages = a.pluginLiveChatMessages
    val listState = rememberLazyListState()
    var autoFollow by remember { mutableStateOf(true) }

    LaunchedEffect(messages.size, autoFollow) {
        if (autoFollow && messages.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(messages.lastIndex) }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            val total = listState.layoutInfo.totalItemsCount
            total == 0 || lastVisible >= total - 3
        }.collect { atBottom ->
            autoFollow = atBottom
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        when {
            a.pluginLiveChatEnded && messages.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PVText(
                        a.pluginLiveChatError.ifBlank { "该直播间未开启实时聊天" },
                        style = PicoTheme.typography.bodyMedium,
                        color = PVColors.textTertiary,
                    )
                }
            }
            messages.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CometSpinner(size = 14.dp, strokeWidth = 1.8.dp)
                        PVText(
                            a.pluginLiveChatError.ifBlank { "正在连接直播实时聊天…" },
                            style = PicoTheme.typography.bodySmall,
                            color = PVColors.textSecondary,
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = 4.dp, bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    items(messages, key = { "lc:${it.id}" }) { msg ->
                        val isPaid = msg.highlightLabel.isNotBlank()
                        val accent =
                            if (msg.highlightColor != 0) Color(msg.highlightColor or 0xFF000000.toInt())
                            else if (isPaid) Color(0xFFFFCA28)
                            else Color.White
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isPaid) accent.copy(alpha = 0.20f)
                                    else Color.White.copy(alpha = 0.08f)
                                )
                                .border(
                                    0.5.dp,
                                    if (isPaid) accent.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.08f),
                                    RoundedCornerShape(14.dp),
                                )
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (msg.authorAvatar.isNotBlank()) {
                                    Art(a.t.source, msg.authorAvatar, Modifier.size(18.dp).clip(CircleShape))
                                }
                                PVText(
                                    msg.authorName.ifBlank { "观众" },
                                    style = PicoTheme.typography.labelSmall.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = if (isPaid) Color.White else Color.White.copy(alpha = 0.78f),
                                    maxLines = 1,
                                )
                                if (msg.authorBadge.isNotBlank()) {
                                    CommentMicroTag(msg.authorBadge, Color(0xFF7BB7FF))
                                }
                                Spacer(Modifier.weight(1f))
                                if (isPaid) {
                                    CommentMicroTag(msg.highlightLabel, accent)
                                }
                            }
                            PVText(
                                msg.text,
                                style = PicoTheme.typography.bodySmall.copy(
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.5.sp,
                                ),
                                color = Color.White.copy(alpha = 0.94f),
                                maxLines = 5,
                            )
                        }
                    }
                }
                if (!autoFollow) {
                    Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp)) {
                        Pill("回到底部", icons.KeyboardArrowDown, white = true, compact = true) {
                            autoFollow = true
                        }
                    }
                }
            }
        }
    }
}

/**
 * Generic in-player right spatial drawer for `Kind.PLUGIN` VOD comments (paired with [PluginLeftWing]
 * `详情` in Dual-Wings mode). Shares `PluginCommentCard` with `PluginVideoDetailView`.
 */
@Composable
internal fun PluginCommentsDrawerContent(
    a: Session,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(a.t.item.id) {
        a.ensurePluginCommentsLoaded()
    }

    ReplyLikeBurstHostBox(modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header + Sort toggle (matching BiliCommentsContent ObsidianSegmentedControl)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PVText(
                    if (a.pluginCommentsTotal.isNotBlank()) "评论 · ${a.pluginCommentsTotal}" else "评论",
                    style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                    color = PVColors.textPrimary,
                )
                val sorts =
                    a.pluginCommentsSortOptions.ifEmpty {
                        listOf(PluginSortOption("top", "最热"), PluginSortOption("newest", "最新"))
                    }
                if (sorts.size > 1 && !a.pluginCommentsDisabled) {
                    val selIdx = sorts.indexOfFirst { it.id == a.pluginCommentsSort }.coerceAtLeast(0)
                    ObsidianSegmentedControl(
                        options = sorts.map { it.label },
                        selectedIndex = selIdx,
                        onSelect = { idx ->
                            sorts.getOrNull(idx)?.let { a.switchPluginCommentsSort(it.id) }
                        },
                        modifier = Modifier.width(120.dp),
                    )
                }
            }

            when {
                a.pluginCommentsDisabled -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PVText("该视频已关闭评论", style = PicoTheme.typography.bodyMedium, color = PVColors.textTertiary)
                    }
                }
                a.pluginCommentsLoading && a.pluginComments.isEmpty() -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CometSpinner(size = 15.dp, strokeWidth = 1.9.dp)
                            PVText("加载评论中…", style = PicoTheme.typography.bodySmall, color = PVColors.textSecondary)
                        }
                    }
                }
                a.pluginCommentsError.isNotBlank() && a.pluginComments.isEmpty() -> {
                    Column(
                        Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PVText(a.pluginCommentsError, style = PicoTheme.typography.bodySmall, color = PVColors.textSecondary)
                        Pill("重试", icons.Refresh, compact = true) {
                            a.loadPluginComments(sort = a.pluginCommentsSort, cursor = "", append = false)
                        }
                    }
                }
                a.pluginComments.isEmpty() -> {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PVText("暂无评论", style = PicoTheme.typography.bodyMedium, color = PVColors.textTertiary)
                    }
                }
                else -> {
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 12.dp),
                    ) {
                        itemsIndexed(a.pluginComments, key = { _, it -> "pc:${it.id}" }) { idx, comment ->
                            if (idx > 0) {
                                HairlineHorizontalDivider(Modifier.padding(vertical = 10.dp))
                            }
                            PluginCommentEditorialItem(
                                a = a,
                                comment = comment,
                                expandedSubs = a.pluginExpandedReplies[comment.id],
                                hasMoreSubs = !a.pluginReplyCursors[comment.id].isNullOrBlank(),
                                isSubLoading = a.pluginReplyLoading[comment.id] == true,
                                onExpandSubs = { a.loadPluginSubReplies(comment, append = false) },
                                onLoadMoreSubs = { a.loadPluginSubReplies(comment, append = true) },
                                onCollapseSubs = {
                                    a.pluginExpandedReplies.remove(comment.id)
                                    a.pluginReplyCursors.remove(comment.id)
                                },
                                onLikeComment = { a.togglePluginCommentLike(comment) },
                                onLikeSubReply = { sub -> a.togglePluginCommentLike(sub, parentCommentId = comment.id) },
                            )
                        }
                        if (a.pluginCommentsHasMore) {
                            item(key = "pc_load_more") {
                                Row(
                                    Modifier.fillMaxWidth().padding(top = 12.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    Pill(
                                        if (a.pluginCommentsLoading) "加载中…" else "加载更多评论",
                                        icons.Refresh,
                                        compact = true,
                                    ) {
                                        a.loadPluginComments(
                                            sort = a.pluginCommentsSort,
                                            cursor = a.pluginCommentsCursor,
                                            append = true,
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

/**
 * Editorial comment row inside [PluginCommentsDrawerContent], 1:1 aligned with Bilibili's
 * `CommentEditorialItem` (`BiliWings.kt`):
 * - Clean hairline separators (no bulky double-boxed cards)
 * - Single `Column(Modifier.weight(1f))` header so every `PluginCommentLikeButton(compact = true)`
 *   aligns flush to the right edge in a uniform vertical column
 * - `32.dp`-indented `TimestampedCommentBody` with clickable seek timestamps + vertical hairline
 *   sub-reply rail with flush-right sub-reply like buttons
 */
@Composable
private fun PluginCommentEditorialItem(
    a: Session,
    comment: PluginComment,
    expandedSubs: List<PluginComment>?,
    hasMoreSubs: Boolean,
    isSubLoading: Boolean,
    onExpandSubs: () -> Unit,
    onLoadMoreSubs: () -> Unit,
    onCollapseSubs: () -> Unit,
    onLikeComment: () -> Unit,
    onLikeSubReply: (PluginComment) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Author + badges + flush-right Like pill
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier.size(24.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (comment.authorAvatar.isNotBlank()) {
                    Art(a.t.source, comment.authorAvatar, Modifier.fillMaxSize())
                } else {
                    Glyph(icons.Person, color = PVColors.textSecondary, size = 13.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PVText(
                        comment.authorName.ifBlank { "用户" },
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        color = if (comment.isCreator) Color.White else PVColors.textPrimary.copy(alpha = 0.90f),
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.isPinned) {
                        CommentMicroTag("置顶", PVColors.accent)
                    }
                    if (comment.isCreator) {
                        CommentMicroTag("作者", Color(0xFF7BB7FF))
                    } else if (comment.authorBadge.isNotBlank()) {
                        CommentMicroTag(comment.authorBadge, Color.White.copy(alpha = 0.72f))
                    }
                }
                if (comment.publishedText.isNotBlank()) {
                    PVText(
                        comment.publishedText,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = PVColors.textMuted,
                        maxLines = 1,
                    )
                }
            }
            PluginCommentLikeButton(
                likeCountText = comment.likeCountText,
                liked = comment.liked,
                compact = true,
                onClick = onLikeComment,
            )
        }

        // Indented body with clickable ice-blue seek timestamps
        TimestampedCommentBody(
            text = comment.content,
            maxDurationMs = a.duration,
            modifier = Modifier.padding(start = 32.dp),
            onSeek = { ms -> a.seek(ms) },
        )

        // Sub-replies thread or expand button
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
                                    Row(
                                        Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        PVText(
                                            sub.authorName.ifBlank { "用户" },
                                            style =
                                                PicoTheme.typography.labelMedium.copy(
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                            color = if (sub.isCreator) Color(0xFF9AC7FF) else PVColors.textSecondary,
                                            maxLines = 1,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (sub.isCreator) {
                                            CommentMicroTag("作者", Color(0xFF7BB7FF))
                                        }
                                    }
                                    PluginCommentLikeButton(
                                        likeCountText = sub.likeCountText,
                                        liked = sub.liked,
                                        compact = true,
                                        onClick = { onLikeSubReply(sub) },
                                    )
                                }
                                TimestampedCommentBody(
                                    text = sub.content,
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
                                    if (isSubLoading) "加载中…" else "加载更多回复",
                                    onClick = onLoadMoreSubs,
                                )
                            }
                            CommentLinkButton(
                                "收起回复",
                                color = PVColors.textTertiary,
                                onClick = onCollapseSubs,
                            )
                        }
                    }
                }
            }
        } else if (comment.replyCount > 0 && comment.replyCursor.isNotBlank()) {
            Box(Modifier.padding(start = 32.dp, top = 2.dp)) {
                CommentLinkButton(
                    if (isSubLoading) "正在展开回复…" else "查看全部 ${comment.replyCount} 条回复 ›",
                    onClick = onExpandSubs,
                )
            }
        }
    }
}
