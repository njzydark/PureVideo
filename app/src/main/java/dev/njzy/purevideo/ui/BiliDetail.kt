package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.bili.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun formatDetailPubdate(sec: Long): String {
    if (sec <= 0L) return ""
    return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(sec * 1000L))
}

/**
 * Normalizes a video/media description string for detail views:
 * - Normalizes CRLF/CR line breaks and trims leading/trailing whitespace.
 * - Treats blank text or Bilibili's common empty-description placeholder `"-"` as empty (`""`)
 *   so empty descriptions never reserve awkward space or displace adjacent metadata.
 */
fun normalizeVideoDescription(raw: String?): String {
    val trimmed = raw?.replace("\r\n", "\n")?.replace('\r', '\n')?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed == "-") return ""
    return trimmed
}

/**
 * Truncated detail description block that automatically detects visual overflow (`maxLines` wrap
 * or explicit multi-line clipping) and becomes a clean B3110-compliant spatial gaze-clickable
 * area with zero extra button/label clutter (the `…` ellipsis itself signals truncation).
 */
@Composable
internal fun ExpandableDetailDescription(
    text: String,
    maxLines: Int,
    style: androidx.compose.ui.text.TextStyle,
    color: Color = Color.White.copy(alpha = 0.78f),
    expandAccessibilityLabel: String = "查看完整简介",
    modifier: Modifier = Modifier,
    onExpand: () -> Unit,
) {
    if (text.isBlank()) return
    var hasOverflow by remember(text, maxLines) { mutableStateOf(false) }
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(10.dp)

    if (hasOverflow) {
        Box(
            modifier
                .fillMaxWidth()
                .offset(x = (-8).dp)
                .spatialHoverEffectGroup(group)
                .silentClick(expandAccessibilityLabel, onExpand)
        ) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.085f))
                    .border(0.65.dp, Color.White.copy(alpha = 0.18f), shape)
            )
            Text(
                text = text,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                color = color,
                style = style,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { layout ->
                    val overflow = layout.hasVisualOverflow
                    if (overflow != hasOverflow) hasOverflow = overflow
                },
            )
        }
    } else {
        Text(
            text = text,
            modifier = modifier.fillMaxWidth(),
            color = color,
            style = style,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layout ->
                if (layout.hasVisualOverflow) hasOverflow = true
            },
        )
    }
}

/** Spatial full-description reader sheet built on `ObsidianSheet` with smooth vertical scroll. */
@Composable
internal fun DetailDescriptionSheet(
    sheetTitle: String,
    itemTitle: String,
    subtitle: String = "",
    description: String,
    onDismiss: () -> Unit,
) {
    ObsidianSheet(
        title = sheetTitle,
        onDismissRequest = onDismiss,
        width = 560.dp,
    ) {
        if (itemTitle.isNotBlank() || subtitle.isNotBlank()) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (itemTitle.isNotBlank()) {
                    Text(
                        text = itemTitle,
                        color = PVColors.textPrimary,
                        style =
                            PicoTheme.typography.titleMedium.copy(
                                fontSize = 15.5.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitle.isNotBlank()) {
                    PVText(
                        subtitle,
                        style =
                            PicoTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                    )
                }
            }
            HairlineHorizontalDivider()
        }
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = description,
                color = Color.White.copy(alpha = 0.88f),
                style =
                    PicoTheme.typography.bodyLargeMultiline.copy(
                        fontSize = 14.5.sp,
                        lineHeight = 23.sp,
                    ),
            )
        }
    }
}

/**
 * Spatial Apple TV / visionOS-inspired UGC Video Detail View for Bilibili:
 * - Atmospheric soft-blurred cover background tinted with [rememberHeroAtmosphereColor]
 * - Upper half left-right layout:
 *   - Left: title + clickable UP avatar/name/fans chip + pubdate/views/danmaku/coins + description + action pills
 *   - Right: floating 16:9 rounded HD cover preview card with duration pill (tap plays directly)
 * - Lower half vertical extension:
 *   - Multi-P / UGC season episodes (when available)
 *   - 推荐: horizontal 16:9 related video cards
 *   - 标签: horizontal frosted-glass Tag capsules (tap searches that tag!)
 *   - 评论 >: 4 horizontal hot comment preview cards (tap expands full nested reply overlay!)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BiliUgcDetailView(
    l: Library,
    page: Page,
    winW: Dp,
    winH: Dp,
) {
    val hero = page.hero ?: return
    val meta = page.biliDetailMeta ?: BiliVideoDetailMeta(
        bvid = hero.id,
        aid = hero.aid,
        cid = hero.version,
        upMid = hero.authorMid,
        upName = hero.authorName,
        upAvatar = hero.authorAvatar,
    )
    val f = l.frame
    val heroTint = rememberHeroAtmosphereColor(l.s, hero.art.ifBlank { hero.banner })

    val bvidKey = meta.bvid.ifBlank { hero.id }
    val cachedRel = l.cachedBiliInteraction(l.s.id, bvidKey)
    var interaction by
        remember(hero.id, meta) {
            val base = meta.toInteractionState()
            mutableStateOf(
                if (cachedRel != null) {
                    base.copy(
                        liked = cachedRel.liked,
                        coins = cachedRel.coins,
                        favorited = cachedRel.favorited,
                        following = cachedRel.following || base.following,
                    )
                } else base
            )
        }
    var interactionMutationGen by remember(hero.id) { mutableIntStateOf(0) }
    var interactionActionSeq by remember(hero.id) { mutableIntStateOf(0) }
    var interactionBusy by remember(hero.id) { mutableStateOf(false) }
    var coinPickerOpen by remember(hero.id) { mutableStateOf(false) }
    var favSheetOpen by remember(hero.id) { mutableStateOf(false) }
    var descSheetOpen by remember(hero.id) { mutableStateOf(false) }
    var inToView by remember(hero.id) { mutableStateOf(meta.inToView) }
    var feedbackToast by remember(hero.id) { mutableStateOf("") }
    var commentsOverlayOpen by remember(hero.id) { mutableStateOf(false) }

    // Immediately pull any interaction changes made inside Player right wing upon returning
    LaunchedEffect(cachedRel) {
        if (cachedRel != null && !interactionBusy) {
            interaction =
                interaction.copy(
                    liked = cachedRel.liked,
                    coins = cachedRel.coins,
                    favorited = cachedRel.favorited,
                    following = cachedRel.following || interaction.following,
                )
        }
    }

    LaunchedEffect(hero.id, l.s.isLoggedInBili, l.target == null) {
        if (l.target != null) return@LaunchedEffect
        val bvid = meta.bvid.ifBlank { hero.id }
        val aid = meta.aid.ifBlank { hero.aid }
        if (l.s.isLoggedInBili && bvid.startsWith("BV")) {
            val startGen = interactionMutationGen
            val fresh =
                withContext(Dispatchers.IO) {
                    runCatching { l.shelf.bili.fetchArchiveRelationOrNull(bvid, aid) }.getOrNull()
                }
            if (fresh != null && interactionMutationGen == startGen) {
                val merged =
                    interaction.copy(
                        liked = fresh.liked,
                        coins = fresh.coins,
                        favorited = fresh.favorited,
                        following = fresh.following,
                    )
                interaction = merged
                l.updateCachedBiliInteraction(l.s.id, bvid, merged)
            }
        }
    }

    fun requireLoggedInOrToast(): Boolean {
        if (!l.s.isLoggedInBili) {
            feedbackToast = "请先扫码登录哔哩哔哩账号"
            return false
        }
        return true
    }

    fun triggerLikeToggle() {
        if (!requireLoggedInOrToast() || interactionBusy) return
        val bvid = meta.bvid.ifBlank { hero.id }
        val aid = meta.aid.ifBlank { hero.aid }
        val prev = interaction
        val nextLike = !prev.liked
        val action = if (nextLike) InteractionAction.LIKE else InteractionAction.UNLIKE
        val optimistic = applyOptimisticInteraction(prev, action)
        interactionMutationGen++
        interactionActionSeq++
        interaction = optimistic
        interactionBusy = true
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { l.shelf.bili.likeArchive(bvid, nextLike, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, action)
            interaction = resolved
            if (res.ok || res.code == 65006 || res.code == 65004) {
                l.updateCachedBiliInteraction(l.s.id, bvid, resolved)
            }
            feedbackToast = res.message.ifBlank { if (res.ok) (if (nextLike) "已点赞" else "已取消点赞") else "点赞操作失败" }
            interactionBusy = false
        }
    }

    fun triggerCoinSubmit(multiply: Int, selectLike: Boolean) {
        coinPickerOpen = false
        if (!requireLoggedInOrToast() || interactionBusy) return
        val bvid = meta.bvid.ifBlank { hero.id }
        val aid = meta.aid.ifBlank { hero.aid }
        val prev = interaction
        val optimistic =
            applyOptimisticInteraction(
                current = prev,
                action = InteractionAction.COIN,
                coinMultiply = multiply,
                coinSelectLike = selectLike,
            )
        interactionMutationGen++
        interactionActionSeq++
        interaction = optimistic
        interactionBusy = true
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { l.shelf.bili.coinArchive(bvid, multiply, selectLike, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.COIN)
            interaction = resolved
            if (res.ok || res.code == 34005) {
                l.updateCachedBiliInteraction(l.s.id, bvid, resolved)
            }
            feedbackToast = res.message.ifBlank { if (res.ok) "投币成功" else "投币失败" }
            interactionBusy = false
        }
    }

    fun triggerFavoriteDeal(addIds: List<String>, delIds: List<String>, nowFavorited: Boolean) {
        favSheetOpen = false
        if (!requireLoggedInOrToast() || interactionBusy) return
        val aid = meta.aid.ifBlank { hero.aid }
        val bvid = meta.bvid.ifBlank { hero.id }
        val prev = interaction
        val optimistic =
            applyOptimisticInteraction(
                current = prev,
                action = InteractionAction.FAVORITE,
                favoriteTarget = nowFavorited,
            )
        interactionMutationGen++
        interactionActionSeq++
        interaction = optimistic
        interactionBusy = true
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { l.shelf.bili.dealFavorite(aid, bvid, addIds, delIds) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.FAVORITE)
            interaction = resolved
            if (res.ok) {
                l.updateCachedBiliInteraction(l.s.id, bvid, resolved)
            }
            feedbackToast = res.message.ifBlank { if (res.ok) "收藏夹已更新" else "收藏更新失败" }
            interactionBusy = false
        }
    }

    fun triggerTriple() {
        if (!requireLoggedInOrToast() || interactionBusy) return
        val bvid = meta.bvid.ifBlank { hero.id }
        val aid = meta.aid.ifBlank { hero.aid }
        val prev = interaction
        val optimistic = applyOptimisticInteraction(prev, InteractionAction.TRIPLE)
        interactionMutationGen++
        interactionActionSeq++
        interaction = optimistic
        interactionBusy = true
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { l.shelf.bili.tripleArchive(bvid, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.TRIPLE)
            interaction = resolved
            if (res.ok) {
                l.updateCachedBiliInteraction(l.s.id, bvid, resolved)
            }
            feedbackToast = res.message.ifBlank { if (res.ok) "一键三连成功" else "一键三连失败" }
            interactionBusy = false
        }
    }

    LaunchedEffect(feedbackToast) {
        if (feedbackToast.isNotBlank()) {
            delay(2_000L)
            feedbackToast = ""
        }
    }

    val parts = remember(page.sections) {
        page.sections.firstOrNull { it.name == "分 P" }?.entries.orEmpty()
    }
    val ugcSeasons = remember(page.sections) {
        page.sections.filter { it.name != "分 P" && it.name != "UP 主" && it.entries.isNotEmpty() }
    }

    Box(Modifier.fillMaxSize()) {
        // Atmospheric soft-blurred cover backdrop
        Box(Modifier.fillMaxSize()) {
            BlurredHeroArt(
                s = l.s,
                url = hero.art.ifBlank { hero.banner },
                m = Modifier.fillMaxSize(),
            )
            Box(
                Modifier.fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.00f to Color(0xBC07080B),
                            0.45f to
                                (if (heroTint.alpha > 0.01f) heroTint.copy(alpha = 0.20f) else Color.Transparent),
                            1.00f to Color(0xF007080B),
                        )
                    )
            )
            Box(Modifier.fillMaxSize().background(Color(0x9A06070A)))
        }

        LazyColumn(
            Modifier.fillMaxSize(),
            state = f.scroll,
            contentPadding = PaddingValues(top = 20.dp, bottom = 46.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 1. Top Back Bar
            item(key = "detail_top_bar") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BiliDetailBackButton { l.back() }
                    if (feedbackToast.isNotBlank()) {
                        Box(
                            Modifier.clip(CircleShape)
                                .background(Color(0xCC0D0F14))
                                .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        ) {
                            PVText(
                                feedbackToast,
                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                color = Color.White.copy(alpha = 0.94f),
                            )
                        }
                    }
                }
            }

            // 2. Upper Half Hero Composition (modeled after IMG_0003: full-width title, crisp right cover, full-width single-line action row)
            item(key = "detail_hero_split") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 42.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = hero.name,
                        color = Color.White,
                        style =
                            PicoTheme.typography.displaySmall.copy(
                                fontSize = 26.sp,
                                lineHeight = 34.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.4).sp,
                            ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val normalizedDesc = remember(hero.note) { normalizeVideoDescription(hero.note) }
                    val metaItems =
                        listOfNotNull(
                            formatDetailPubdate(meta.pubdateSec).takeIf { it.isNotBlank() },
                            if (meta.viewCount > 0L) "${formatBiliCompactCount(meta.viewCount)}播放" else null,
                            if (meta.danmakuCount > 0L) "${formatBiliCompactCount(meta.danmakuCount)}弹幕" else null,
                            if (meta.coinCount > 0L) "${formatBiliCompactCount(meta.coinCount)}投币" else null,
                        )

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(
                            Modifier.weight(1f).padding(top = 2.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (meta.upName.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    BiliDetailUpChip(
                                        s = l.s,
                                        name = meta.upName,
                                        avatar = meta.upAvatar,
                                        fansCount = meta.upFansCount,
                                    ) {
                                        if (meta.upMid.isNotBlank()) {
                                            l.visit(NavigationNode("up:${meta.upMid}", meta.upName, "bili_up"))
                                        }
                                    }
                                    if (meta.upMid.isNotBlank() && meta.upMid != l.s.accountScope) {
                                        BiliFollowCreatorButton(
                                            l = l,
                                            mid = meta.upMid,
                                            initialFollowing = interaction.following,
                                            height = 46.dp,
                                            onFeedback = { msg -> feedbackToast = msg },
                                        )
                                    }
                                }
                            }

                            if (metaItems.isNotEmpty()) {
                                PVText(
                                    metaItems.joinToString("  ·  "),
                                    style =
                                        PicoTheme.typography.labelLarge.copy(
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = Color.White.copy(alpha = 0.76f),
                                )
                            }

                            if (normalizedDesc.isNotEmpty()) {
                                ExpandableDetailDescription(
                                    text = normalizedDesc,
                                    maxLines = 3,
                                    style =
                                        PicoTheme.typography.bodyMedium.copy(
                                            fontSize = 13.5.sp,
                                            lineHeight = 20.5.sp,
                                        ),
                                    color = Color.White.copy(alpha = 0.78f),
                                    expandAccessibilityLabel = "查看完整视频简介",
                                ) {
                                    descSheetOpen = true
                                }
                            }
                        }

                        val coverHover = remember { SpatialHoverEffectGroup.obtain() }
                        val coverShape = RoundedCornerShape(16.dp)
                        val coverWidth = (winW * 0.29f).coerceIn(248.dp, 320.dp)
                        Box(
                            Modifier.width(coverWidth)
                                .aspectRatio(16f / 9f)
                                .spatialHoverEffectGroup(coverHover)
                                .silentClick("播放 ${hero.name}") {
                                    l.play(hero, at = hero.progress.takeIf { it > 0L })
                                }
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 170, easing = FastOutSlowInEasing)) {
                                        scale(if (it.isActive) 1.03f else 1f)
                                    }
                                }
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(coverShape)
                                    .border(0.85.dp, PVColors.specularRim, coverShape)
                            ) {
                                Art(l.s, hero.art.ifBlank { hero.banner }, Modifier.fillMaxSize(), wideCard = true)
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(50.dp)
                                        .align(Alignment.BottomCenter)
                                        .background(
                                            Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB060709)))
                                        )
                                )
                                if (hero.duration > 0L) {
                                    Box(
                                        Modifier.align(Alignment.BottomEnd)
                                            .padding(10.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(Color(0xC808090C))
                                            .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(7.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        PVText(
                                            clock(hero.duration),
                                            style =
                                                PicoTheme.typography.labelMedium.copy(
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                        )
                                    }
                                }
                                Box(
                                    Modifier.align(Alignment.Center)
                                        .size(54.dp)
                                        .spatialHoverEffect {
                                            animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                                alpha(if (it.isActive) 1f else 0.72f)
                                            }
                                        }
                                        .clip(CircleShape)
                                        .background(Color(0x9E08090C))
                                        .border(0.85.dp, Color.White.copy(alpha = 0.34f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Glyph(icons.PlayArrow, color = Color.White, size = 28.dp)
                                }
                            }
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(coverShape)
                                    .border(BorderStroke(1.5.dp, cardHoverRimBrush), coverShape)
                            )
                        }
                    }

                    // Full-width single-line Action Bar (zero wrapping, zero edge clipping)
                    val playLabel =
                        if (hero.progress > 0L) "继续观看  ${clock(hero.progress)}"
                        else "播放"
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Pill(
                            name = playLabel,
                            icon = icons.PlayArrow,
                            white = true,
                        ) {
                            l.play(hero, at = hero.progress.takeIf { it > 0L })
                        }
                        if (hero.progress > 0L) {
                            Pill("从头播放", icons.Refresh) { l.play(hero, at = 0L) }
                        }
                        BiliDetailInteractionPills(
                            state = interaction,
                            inToView = inToView,
                            busy = interactionBusy,
                            actionSeq = interactionActionSeq,
                            onLikeClick = { triggerLikeToggle() },
                            onCoinClick = {
                                if (!requireLoggedInOrToast()) return@BiliDetailInteractionPills
                                if (interaction.coins >= 2) {
                                    feedbackToast = "已达到本视频投币上限（最多 2 枚）"
                                } else {
                                    coinPickerOpen = true
                                }
                            },
                            onFavClick = {
                                if (!requireLoggedInOrToast()) return@BiliDetailInteractionPills
                                favSheetOpen = true
                            },
                            onTripleClick = { triggerTriple() },
                            onToViewClick = {
                                if (!requireLoggedInOrToast()) return@BiliDetailInteractionPills
                                val nextState = !inToView
                                inToView = nextState
                                l.scope.launch {
                                    val ok =
                                        withContext(Dispatchers.IO) {
                                            runCatching {
                                                if (nextState) l.shelf.bili.addToView(meta.bvid)
                                                else l.shelf.bili.removeFromToView(meta.bvid)
                                            }.getOrDefault(false)
                                        }
                                    if (ok) {
                                        feedbackToast = if (nextState) "已加入稍后再看" else "已移出稍后再看"
                                    } else {
                                        inToView = !nextState
                                        feedbackToast = "稍后再看更新失败，请稍后重试"
                                    }
                                }
                            },
                        )
                    }
                }
            }

            // 3. Multi-P / UGC Season Episodes (if > 1 part or season exists)
            if (parts.size > 1) {
                item(key = "detail_parts") {
                    var partsReversed by remember(hero.id) { mutableStateOf(false) }
                    val partsRowState = rememberLazyListState()
                    val indexedParts = remember(parts, partsReversed) {
                        val list = parts.mapIndexed { idx, part -> idx + 1 to part }
                        if (partsReversed) list.asReversed() else list
                    }
                    LaunchedEffect(partsReversed) {
                        partsRowState.scrollToItem(0)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 42.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                PVText(
                                    "选集",
                                    style =
                                        PicoTheme.typography.headlineSmall.copy(
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = (-0.2).sp,
                                        ),
                                    color = Color.White.copy(alpha = 0.94f),
                                )
                                PVText(
                                    "共 ${parts.size} P",
                                    style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                                    color = Color.White.copy(alpha = 0.56f),
                                )
                            }
                            Pill(
                                name = if (partsReversed) "倒序" else "正序",
                                icon = icons.SwapVert,
                                compact = true,
                            ) {
                                partsReversed = !partsReversed
                            }
                        }
                        LazyRow(
                            state = partsRowState,
                            contentPadding = PaddingValues(horizontal = 42.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(indexedParts, key = { (pNum, item) -> "p_${item.version}_$pNum" }) { (pNum, part) ->
                                BiliPartChipCard(
                                    index = pNum,
                                    entry = part,
                                    selected = part.version == hero.version,
                                ) {
                                    l.play(part, at = 0L)
                                }
                            }
                        }
                    }
                }
            }

            ugcSeasons.forEachIndexed { sIdx, sec ->
                item(key = "detail_ugc_season_$sIdx") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        BiliDetailSectionHeader(sec.name.ifBlank { "合集" }, "共 ${sec.entries.size} 集")
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 42.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            items(sec.entries, key = { "sea_${sIdx}_${it.id}" }) { ep ->
                                BiliVideoCard(
                                    l = l,
                                    e = ep,
                                    action = "detail",
                                    modifier = Modifier.width(264.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 4. Related Recommendations (`推荐`)
            if (meta.related.isNotEmpty()) {
                item(key = "detail_related") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        BiliDetailSectionHeader("推荐")
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 42.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(meta.related, key = { "rel_${it.id}" }) { rel ->
                                BiliVideoCard(
                                    l = l,
                                    e = rel,
                                    action = "detail",
                                    modifier = Modifier.width(276.dp),
                                )
                            }
                        }
                    }
                }
            }

            // 5. Tags Row (`标签` — clicking triggers keyword search!)
            if (meta.tags.isNotEmpty()) {
                item(key = "detail_tags") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        BiliDetailSectionHeader("标签")
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 42.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(meta.tags, key = { "tag_${it.id}_${it.name}" }) { tag ->
                                BiliTagPill(tag.name) {
                                    l.recordSearchQuery(tag.name)
                                    l.visit(NavigationNode("q:${tag.name}", tag.name))
                                }
                            }
                        }
                    }
                }
            }

            // 6. Hot Comments Preview Row (`评论 >` — interactive spatial hover capsule + 4 frosted-glass cards)
            item(key = "detail_comments_preview") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val headerHover = remember { SpatialHoverEffectGroup.obtain() }
                    val headerShape = CircleShape
                    Box(
                        Modifier.padding(horizontal = 42.dp)
                            .heightIn(min = 42.dp)
                            .spatialHoverEffectGroup(headerHover)
                            .silentClick("查看全部评论") { commentsOverlayOpen = true }
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                    scale(if (it.isActive) 1.035f else 1f)
                                }
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(headerShape)
                                .background(Color.White.copy(alpha = 0.06f))
                                .border(0.65.dp, Color.White.copy(alpha = 0.12f), headerShape)
                        )
                        Box(
                            Modifier.matchParentSize()
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                        alpha(if (it.isActive) 1f else 0f)
                                    }
                                }
                                .clip(headerShape)
                                .background(Color.White.copy(alpha = 0.16f))
                                .border(0.95.dp, Color.White.copy(alpha = 0.36f), headerShape)
                        )
                        Row(
                            Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PVText(
                                "评论",
                                style = PicoTheme.typography.headlineMedium.copy(fontSize = 17.5.sp, fontWeight = FontWeight.SemiBold),
                            )
                            if (meta.totalReplies > 0) {
                                PVText(
                                    formatBiliCompactCount(meta.totalReplies.toLong()),
                                    style = PicoTheme.typography.labelLarge.copy(fontSize = 13.sp, fontFeatureSettings = "tnum"),
                                    color = PVColors.textSecondary,
                                )
                            }
                            PVText(
                                "查看全部",
                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                color = Color.White.copy(alpha = 0.68f),
                            )
                            Glyph(icons.KeyboardArrowRight, color = Color.White.copy(alpha = 0.85f), size = 18.dp)
                        }
                    }

                    if (meta.hotReplies.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 42.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            items(meta.hotReplies.take(4), key = { "hot_c_${it.rpid}" }) { reply ->
                                BiliCommentPreviewCard(l.s, reply) {
                                    commentsOverlayOpen = true
                                }
                            }
                        }
                    } else {
                        val emptyCommentHover = remember { SpatialHoverEffectGroup.obtain() }
                        val emptyShape = RoundedCornerShape(14.dp)
                        Box(
                            Modifier.padding(horizontal = 42.dp)
                                .spatialHoverEffectGroup(emptyCommentHover)
                                .silentClick("查看评论") { commentsOverlayOpen = true }
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                        scale(if (it.isActive) 1.025f else 1f)
                                    }
                                }
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(emptyShape)
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(0.65.dp, Color.White.copy(alpha = 0.13f), emptyShape)
                            )
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(emptyShape)
                                    .background(Color.White.copy(alpha = 0.15f))
                                    .border(0.95.dp, Color.White.copy(alpha = 0.34f), emptyShape)
                            )
                            Row(
                                Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PVText(
                                    "轻触查看全部评论",
                                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                    color = Color.White.copy(alpha = 0.86f),
                                )
                                Glyph(icons.KeyboardArrowRight, color = PVColors.textSecondary, size = 18.dp)
                            }
                        }
                    }
                }
            }
        }

        // Spatial Comments Sheet (`ObsidianSheet` / PICO `BasicSheet`) with Nested Sub-Replies (`楼中楼`)
        if (commentsOverlayOpen) {
            BiliDetailCommentsSheet(
                l = l,
                aid = meta.aid.ifBlank { hero.aid },
                bvid = meta.bvid.ifBlank { hero.id },
                winW = winW,
                winH = winH,
                initialTotal = meta.totalReplies,
                initialReplies = meta.hotReplies,
                onDismiss = { commentsOverlayOpen = false },
            )
        }

        if (coinPickerOpen) {
            BiliCoinPickerDialog(
                alreadyCoins = interaction.coins,
                onDismiss = { coinPickerOpen = false },
                onConfirm = { mul, like -> triggerCoinSubmit(mul, like) },
            )
        }

        if (favSheetOpen) {
            BiliFavoriteFoldersSheet(
                loadFolders = { l.shelf.bili.fetchFavoriteFolders(meta.aid.ifBlank { hero.aid }) },
                onDismiss = { favSheetOpen = false },
                onConfirm = { addIds, delIds, nowFav -> triggerFavoriteDeal(addIds, delIds, nowFav) },
            )
        }

        val fullDescText = remember(hero.note) { normalizeVideoDescription(hero.note) }
        if (descSheetOpen && fullDescText.isNotEmpty()) {
            val descMetaSubtitle =
                listOfNotNull(
                    meta.upName.takeIf { it.isNotBlank() },
                    formatDetailPubdate(meta.pubdateSec).takeIf { it.isNotBlank() },
                ).joinToString("  ·  ")
            DetailDescriptionSheet(
                sheetTitle = "视频简介",
                itemTitle = hero.name,
                subtitle = descMetaSubtitle,
                description = fullDescText,
                onDismiss = { descSheetOpen = false },
            )
        }
    }
}

@Composable
private fun BiliDetailBackButton(onClick: () -> Unit) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(40.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("返回", onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.matchParentSize().obsidianGlass(CircleShape))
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
            Modifier.padding(start = 13.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Glyph(icons.ArrowBack, color = Color.White.copy(alpha = 0.92f), size = 17.dp)
            PVText(
                "返回",
                style = PicoTheme.typography.labelLarge.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
            )
        }
    }
}

@Composable
private fun BiliDetailUpChip(
    s: SourceInstance,
    name: String,
    avatar: String,
    fansCount: Long,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(46.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("UP 主 $name", onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.065f))
                .border(0.65.dp, Color.White.copy(alpha = 0.14f), CircleShape)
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
                .border(0.85.dp, Color.White.copy(alpha = 0.30f), CircleShape)
        )
        Row(
            Modifier.padding(start = 6.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            ) {
                Art(s, avatar, Modifier.fillMaxSize())
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                PVText(
                    name,
                    style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                )
                PVText(
                    if (fansCount > 0L) "${formatBiliCompactCount(fansCount)}粉丝" else "查看 UP 主空间",
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                    color = PVColors.textTertiary,
                )
            }
            Glyph(icons.KeyboardArrowRight, color = PVColors.textTertiary, size = 16.dp)
        }
    }
}

@Composable
private fun BiliDetailSectionHeader(title: String, countLabel: String = "") {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 42.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PVText(
            title,
            style =
                PicoTheme.typography.headlineMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                ),
        )
        if (countLabel.isNotBlank()) {
            PVText(
                countLabel,
                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.sp, fontFeatureSettings = "tnum"),
                color = PVColors.textTertiary,
            )
        }
    }
}

@Composable
private fun BiliPartChipCard(
    index: Int,
    entry: Entry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.width(248.dp)
            .height(66.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(entry.name, onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.06f))
                .border(
                    if (selected) 0.9.dp else 0.6.dp,
                    if (selected) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.13f),
                    shape,
                )
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.11f))
                .border(0.85.dp, Color.White.copy(alpha = 0.28f), shape)
        )
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PVText(
                    "P$index",
                    style = PicoTheme.typography.labelMedium.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                    color = if (selected) PVColors.accent else PVColors.textTertiary,
                )
                if (entry.duration > 0L) {
                    PVText(
                        clock(entry.duration),
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                        color = PVColors.textTertiary,
                    )
                }
            }
            PVText(
                entry.name.removePrefix("P$index").trim(),
                style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                color = Color.White,
            )
        }
    }
}

@Composable
private fun BiliTagPill(name: String, onClick: () -> Unit) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(38.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("搜索标签 $name", onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.04f else 1f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.065f))
                .border(0.65.dp, Color.White.copy(alpha = 0.14f), CircleShape)
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.13f))
                .border(0.85.dp, Color.White.copy(alpha = 0.30f), CircleShape)
        )
        PVText(
            "# $name",
            modifier = Modifier.padding(horizontal = 15.dp),
            style = PicoTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = Color.White.copy(alpha = 0.88f),
        )
    }
}

@Composable
private fun BiliCommentPreviewCard(
    s: SourceInstance,
    reply: BiliReply,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.width(292.dp)
            .height(132.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("${reply.uname} 的评论", onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.025f else 1f)
                }
            }
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.7.dp, Color.White.copy(alpha = 0.13f), shape)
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
                .border(1.dp, Color.White.copy(alpha = 0.30f), shape)
        )
        Column(
            Modifier.fillMaxSize().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                ) {
                    Art(s, reply.avatar, Modifier.fillMaxSize())
                }
                PVText(
                    reply.uname,
                    modifier = Modifier.weight(1f),
                    style = PicoTheme.typography.labelLarge.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                    color = PVColors.textPrimary,
                )
                if (reply.likes > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Glyph(PVIcons.ThumbUpSmall, color = PVColors.textTertiary, size = 12.dp)
                        PVText(
                            formatBiliCompactCount(reply.likes.toLong()),
                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
            Text(
                text = reply.message,
                color = Color.White.copy(alpha = 0.84f),
                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.5.sp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Spatial Comments Modal Sheet (`ObsidianSheet` / PICO `BasicSheet` + 楼中楼)
// ---------------------------------------------------------------------------

internal fun resolveBiliCommentsSheetWidthDp(windowWidthDp: Float): Float =
    (windowWidthDp - 88f).coerceIn(460f, 640f)

internal fun resolveBiliCommentsSheetContentHeightDp(windowHeightDp: Float): Float =
    (windowHeightDp * 0.72f).coerceIn(360f, 520f)

@Composable
private fun BiliDetailCommentsSheet(
    l: Library,
    aid: String,
    bvid: String,
    winW: Dp,
    winH: Dp,
    initialTotal: Int,
    initialReplies: List<BiliReply>,
    onDismiss: () -> Unit,
) {
    var mode by remember { mutableIntStateOf(3) }
    var replies by remember { mutableStateOf(initialReplies) }
    var total by remember { mutableIntStateOf(initialTotal) }
    var nextOffset by remember { mutableStateOf("") }
    var isEnd by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    val expandedSubs = remember { mutableStateMapOf<Long, List<BiliReply>>() }
    val subHasMore = remember { mutableStateMapOf<Long, Boolean>() }
    val subPage = remember { mutableStateMapOf<Long, Int>() }
    val subLoading = remember { mutableStateMapOf<Long, Boolean>() }
    val likingRpids = remember { mutableStateMapOf<Long, Boolean>() }
    var overlayToast by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val sheetScope = rememberCoroutineScope()
    var fetchJob by remember { mutableStateOf<Job?>(null) }
    var fetchGen by remember { mutableIntStateOf(0) }
    var hasLoadedOnce by remember { mutableStateOf(false) }

    LaunchedEffect(overlayToast) {
        if (overlayToast.isNotBlank()) {
            delay(2_000L)
            overlayToast = ""
        }
    }

    fun toggleDetailReplyLike(target: BiliReply, rootRpidForSub: Long? = null) {
        if (!l.s.isLoggedInBili) {
            overlayToast = "请先扫码登录哔哩哔哩账号"
            return
        }
        if (likingRpids[target.rpid] == true) return
        val nextLiked = !target.liked
        val updated = applyOptimisticReplyLike(target, nextLiked)
        fun replaceInState(item: BiliReply) {
            if (rootRpidForSub == null) {
                replies = replies.map { if (it.rpid == item.rpid) item else it }
            } else {
                val cur = expandedSubs[rootRpidForSub] ?: return
                expandedSubs[rootRpidForSub] = cur.map { if (it.rpid == item.rpid) item else it }
            }
        }
        replaceInState(updated)
        likingRpids[target.rpid] = true
        sheetScope.launch {
            val res = withContext(Dispatchers.IO) { l.shelf.bili.likeReply(aid, bvid, target.rpid, nextLiked) }
            if (!res.ok) {
                replaceInState(target)
                overlayToast = res.message.ifBlank { "评论点赞失败" }
            }
            likingRpids.remove(target.rpid)
        }
    }

    fun fetchPage(reset: Boolean, clearExisting: Boolean = false) {
        if (!reset && (loading || isEnd)) return
        val targetMode = mode
        val offset = if (reset) "" else nextOffset
        val gen = if (reset) ++fetchGen else fetchGen
        if (reset) {
            fetchJob?.cancel()
            if (clearExisting) {
                replies = emptyList()
            }
            expandedSubs.clear()
            subHasMore.clear()
            subPage.clear()
            subLoading.clear()
            errorMsg = ""
            isEnd = false
            nextOffset = ""
            if (clearExisting) {
                sheetScope.launch { listState.scrollToItem(0) }
            }
        }
        loading = true
        fetchJob =
            sheetScope.launch {
                try {
                    val res =
                        withContext(Dispatchers.IO) {
                            l.shelf.bili.replies(aid, bvid, mode = targetMode, nextOffset = offset)
                        }
                    if (fetchGen == gen && mode == targetMode) {
                        total = res.totalCount.coerceAtLeast(total)
                        replies =
                            if (reset) res.replies
                            else (replies + res.replies).distinctBy { it.rpid }
                        nextOffset = res.nextOffset
                        isEnd = res.isEnd
                        errorMsg = ""
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (fetchGen == gen && mode == targetMode) {
                        errorMsg = (e as? Failure)?.label ?: "评论加载失败"
                    }
                } finally {
                    if (fetchGen == gen) {
                        loading = false
                    }
                }
            }
    }

    fun fetchSubReplies(rootRpid: Long, more: Boolean) {
        if (subLoading[rootRpid] == true) return
        val nextP = if (more) (subPage[rootRpid] ?: 1) + 1 else 1
        subLoading[rootRpid] = true
        sheetScope.launch {
            try {
                val (items, hasMore) =
                    withContext(Dispatchers.IO) {
                        l.shelf.bili.subReplies(aid, bvid, rootRpid, nextP)
                    }
                val prev = if (more) expandedSubs[rootRpid].orEmpty() else emptyList()
                expandedSubs[rootRpid] = (prev + items).distinctBy { it.rpid }
                subHasMore[rootRpid] = hasMore
                subPage[rootRpid] = nextP
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore transient sub-reply errors
            } finally {
                subLoading[rootRpid] = false
            }
        }
    }

    LaunchedEffect(aid, mode) {
        val clearNow = hasLoadedOnce || mode != 3
        hasLoadedOnce = true
        fetchPage(reset = true, clearExisting = clearNow)
    }

    LaunchedEffect(listState, isEnd, loading, replies.size) {
        snapshotFlow {
                val info = listState.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                val count = info.totalItemsCount
                count > 0 && lastVis >= count - 3
            }
            .collect { nearEnd ->
                if (nearEnd && !isEnd && !loading) {
                    fetchPage(reset = false)
                }
            }
    }

    val sheetWidth = resolveBiliCommentsSheetWidthDp(winW.value).dp
    val contentHeight = resolveBiliCommentsSheetContentHeightDp(winH.value).dp

    ObsidianSheet(
        title = "评论",
        onDismissRequest = onDismiss,
        width = sheetWidth,
        headerContent = {
            Row(
                Modifier.align(Alignment.CenterStart).padding(end = 200.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PVText(
                    "评论",
                    style =
                        PicoTheme.typography.headlineMedium.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        ),
                )
                if (total > 0) {
                    PVText(
                        formatBiliCompactCount(total.toLong()),
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                    )
                }
                if (overlayToast.isNotBlank()) {
                    PVText(
                        overlayToast,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        color = PVColors.accent,
                        maxLines = 1,
                    )
                }
            }
            ObsidianSegmentedControl(
                options = listOf("最热", "最新"),
                selectedIndex = if (mode == 3) 0 else 1,
                onSelect = { idx ->
                    val nextMode = if (idx == 0) 3 else 2
                    if (mode != nextMode) {
                        mode = nextMode
                    }
                },
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 46.dp).width(142.dp),
            )
        },
    ) {
        ReplyLikeBurstHostBox(Modifier.fillMaxWidth().height(contentHeight)) {
            when {
                loading && replies.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CometSpinner(size = 18.dp)
                            PVText(
                                if (mode == 2) "正在加载最新评论…" else "正在加载热门评论…",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                                color = PVColors.textSecondary,
                            )
                        }
                    }
                }
                errorMsg.isNotBlank() && replies.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            PVText(errorMsg, color = PVColors.textSecondary)
                            Pill("重试", icons.Refresh, compact = true) { fetchPage(reset = true, clearExisting = true) }
                        }
                    }
                }
                replies.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PVText(
                            "暂无评论",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        itemsIndexed(replies, key = { _, it -> "full_c_${it.rpid}" }) { idx, reply ->
                            if (idx > 0) {
                                HairlineHorizontalDivider(Modifier.padding(vertical = 14.dp))
                            }
                            BiliDetailCommentRow(
                                s = l.s,
                                reply = reply,
                                expandedSubs = expandedSubs[reply.rpid],
                                subLoading = subLoading[reply.rpid] == true,
                                subHasMore = subHasMore[reply.rpid] == true,
                                onLikeReply = { toggleDetailReplyLike(reply) },
                                onLikeSubReply = { sub -> toggleDetailReplyLike(sub, rootRpidForSub = reply.rpid) },
                                onExpandSubs = { fetchSubReplies(reply.rpid, more = false) },
                                onLoadMoreSubs = { fetchSubReplies(reply.rpid, more = true) },
                                onCollapseSubs = {
                                    expandedSubs.remove(reply.rpid)
                                    subHasMore.remove(reply.rpid)
                                    subPage.remove(reply.rpid)
                                },
                            )
                        }

                        if (!isEnd) {
                            item {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (loading) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            CometSpinner(size = 16.dp)
                                            PVText(
                                                "正在加载更多评论…",
                                                style = PicoTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                                color = PVColors.textTertiary,
                                            )
                                        }
                                    } else {
                                        Pill("加载更多评论", icons.Refresh, compact = true) {
                                            fetchPage(reset = false)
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
}

@Composable
private fun BiliDetailCommentRow(
    s: SourceInstance,
    reply: BiliReply,
    expandedSubs: List<BiliReply>?,
    subLoading: Boolean,
    subHasMore: Boolean,
    onLikeReply: () -> Unit,
    onLikeSubReply: (BiliReply) -> Unit,
    onExpandSubs: () -> Unit,
    onLoadMoreSubs: () -> Unit,
    onCollapseSubs: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            ) {
                Art(s, reply.avatar, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PVText(
                        reply.uname,
                        style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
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
                    PVText(meta, style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp), color = PVColors.textMuted)
                }
            }
            BiliReplyLikeButton(
                likes = reply.likes,
                liked = reply.liked,
                onClick = onLikeReply,
            )
        }

        Text(
            text = reply.message,
            modifier = Modifier.padding(start = 42.dp),
            color = Color.White.copy(alpha = 0.90f),
            style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.5.sp),
        )

        // Nested sub-replies (`楼中楼热评缩进回复`)
        if (expandedSubs != null) {
            Row(
                Modifier.padding(start = 42.dp, top = 4.dp).fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.width(1.5.dp)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    expandedSubs.forEach { sub ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PVText(
                                    sub.uname,
                                    style = PicoTheme.typography.labelLarge.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                                    color = PVColors.textSecondary,
                                    modifier = Modifier.weight(1f),
                                )
                                BiliReplyLikeButton(
                                    likes = sub.likes,
                                    liked = sub.liked,
                                    compact = true,
                                    onClick = { onLikeSubReply(sub) },
                                )
                            }
                            Text(
                                text = sub.message,
                                color = Color.White.copy(alpha = 0.84f),
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.5.sp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (subHasMore) {
                            CommentLinkButton(
                                label = if (subLoading) "加载中…" else "加载更多回复",
                                onClick = onLoadMoreSubs,
                            )
                        }
                        CommentLinkButton(
                            label = "收起回复",
                            color = PVColors.textTertiary,
                            onClick = onCollapseSubs,
                        )
                    }
                }
            }
        } else if (reply.replyCount > 0 || reply.previewReplies.isNotEmpty()) {
            Column(
                Modifier.padding(start = 42.dp, top = 2.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.045f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                reply.previewReplies.take(2).forEach { pre ->
                    Text(
                        text = "${pre.uname}：${pre.message}",
                        color = PVColors.textSecondary,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 17.5.sp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (reply.replyCount > 0) {
                    CommentLinkButton(
                        label = if (subLoading) "正在展开回复…" else "查看全部 ${reply.replyCount} 条回复 ›",
                        onClick = onExpandSubs,
                    )
                }
            }
        }
    }
}
