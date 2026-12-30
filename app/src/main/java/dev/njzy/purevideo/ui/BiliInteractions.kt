package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.bili.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.silentCombinedClick(
    label: String? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return this.let { m -> if (label != null) m.semantics { contentDescription = label } else m }
        .combinedClickable(
            interactionSource = interaction,
            indication = null,
            onClick = onClick,
            onLongClick = onLongClick,
        )
}

/**
 * Restrained spatial coin selector (`ObsidianSheet`):
 * Offers 1-coin / 2-coin choices (respecting already coined count) plus an optional
 * "同时点赞视频" toggle, all with >= 44 dp eye-hand hit targets.
 */
@Composable
fun BiliCoinPickerDialog(
    alreadyCoins: Int,
    onDismiss: () -> Unit,
    onConfirm: (multiply: Int, selectLike: Boolean) -> Unit,
) {
    val maxAdditional = (2 - alreadyCoins.coerceIn(0, 2)).coerceAtLeast(1)
    var selectedMultiply by remember(alreadyCoins) { mutableIntStateOf(if (maxAdditional >= 2) 2 else 1) }
    var selectLike by remember { mutableStateOf(true) }

    ObsidianSheet(
        title = "投币支持",
        onDismissRequest = onDismiss,
        width = 440.dp,
    ) {
        PVText(
            if (alreadyCoins == 1) "已投 1 枚硬币，还可再投 1 枚" else "选择要投出的硬币数量",
            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
            color = PVColors.textSecondary,
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CoinChoiceCard(
                count = 1,
                subtitle = "轻度支持",
                selected = selectedMultiply == 1,
                enabled = true,
                modifier = Modifier.weight(1f),
            ) {
                selectedMultiply = 1
            }
            CoinChoiceCard(
                count = 2,
                subtitle = if (maxAdditional < 2) "已达上限" else "大力支持",
                selected = selectedMultiply == 2 && maxAdditional >= 2,
                enabled = maxAdditional >= 2,
                modifier = Modifier.weight(1f),
            ) {
                if (maxAdditional >= 2) selectedMultiply = 2
            }
        }

        SettingToggleRow(
            title = "同时点赞视频",
            checked = selectLike,
            subtitle = "投币时自动为稿件点赞",
            onCheckedChange = { selectLike = it },
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill("取消", icons.Close, compact = true) { onDismiss() }
            Pill("确认投币", icons.Check, white = true, compact = true) {
                onConfirm(selectedMultiply.coerceAtMost(maxAdditional), selectLike)
            }
        }
    }
}

@Composable
private fun CoinChoiceCard(
    count: Int,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .height(86.dp)
            .alpha(if (enabled) 1f else 0.42f)
            .spatialHoverEffectGroup(group)
            .let { base -> if (enabled) base.silentClick("投 $count 枚硬币", onClick) else base },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(
                    if (selected) PVColors.accent.copy(alpha = 0.20f)
                    else Color.White.copy(alpha = 0.06f)
                )
                .border(
                    if (selected) 1.dp else 0.65.dp,
                    if (selected) PVColors.accent.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.14f),
                    shape,
                )
        )
        if (enabled) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.9.dp, Color.White.copy(alpha = 0.30f), shape)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Glyph(
                    BiliSpatialIcons.Coin,
                    color = if (selected) PVColors.accent else Color.White.copy(alpha = 0.90f),
                    size = 18.dp,
                )
                PVText(
                    "$count 枚硬币",
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (selected) PVColors.accent else Color.White,
                )
            }
            PVText(
                subtitle,
                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = if (selected) PVColors.accent.copy(alpha = 0.84f) else PVColors.textTertiary,
            )
        }
    }
}

/**
 * Multi-select Favorite Folders sheet (`ObsidianSheet`):
 * Fetches `v3/fav/folder/created/list-all?rid=<aid>&type=2`, preserves `fav_state` checkboxes,
 * and computes exact `(addMediaIds, delMediaIds)` diffs via [computeFavoriteFolderDiff].
 */
@Composable
fun BiliFavoriteFoldersSheet(
    loadFolders: suspend () -> List<FavoriteFolderOption>,
    onDismiss: () -> Unit,
    onConfirm: (addIds: List<String>, delIds: List<String>, nowFavorited: Boolean) -> Unit,
) {
    var folders by remember { mutableStateOf<List<FavoriteFolderOption>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf("") }
    var reloadSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadSeq) {
        loading = true
        errorMsg = ""
        val fetched =
            withContext(Dispatchers.IO) {
                runCatching { loadFolders() }
            }
        val list = fetched.getOrNull()
        if (list != null) {
            folders = list
            selectedIds = list.filter { it.selected }.mapTo(LinkedHashSet()) { it.id }
            if (list.isEmpty()) errorMsg = "暂无可用收藏夹"
        } else {
            errorMsg = "读取收藏夹失败，请重试"
        }
        loading = false
    }

    val (addIds, delIds) =
        remember(folders, selectedIds) {
            computeFavoriteFolderDiff(folders, selectedIds)
        }
    val hasChanges = addIds.isNotEmpty() || delIds.isNotEmpty()

    ObsidianSheet(
        title = "选择收藏夹",
        onDismissRequest = onDismiss,
        width = 468.dp,
    ) {
        when {
            loading -> {
                Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CometSpinner(size = 18.dp)
                        PVText(
                            "正在读取收藏夹…",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                            color = PVColors.textSecondary,
                        )
                    }
                }
            }
            errorMsg.isNotBlank() && folders.isEmpty() -> {
                Column(
                    Modifier.fillMaxWidth().height(160.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                ) {
                    PVText(errorMsg, color = PVColors.textSecondary)
                    Pill("重试", icons.Refresh, compact = true) { reloadSeq++ }
                }
            }
            else -> {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 310.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(folders, key = { it.id }) { folder ->
                        val checked = folder.id in selectedIds
                        FavoriteFolderCheckRow(
                            folder = folder,
                            checked = checked,
                        ) {
                            selectedIds =
                                if (checked) selectedIds - folder.id
                                else selectedIds + folder.id
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill("取消", icons.Close, compact = true) { onDismiss() }
            Pill(
                name = if (hasChanges) "保存收藏" else "完成",
                icon = icons.Check,
                white = true,
                compact = true,
            ) {
                if (hasChanges) {
                    onConfirm(addIds, delIds, selectedIds.isNotEmpty())
                } else {
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun FavoriteFolderCheckRow(
    folder: FavoriteFolderOption,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 50.dp)
            .spatialHoverEffectGroup(group)
            .silentClick("${if (checked) "取消勾选" else "勾选"} ${folder.title}", onToggle),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(
                    if (checked) PVColors.accent.copy(alpha = 0.14f)
                    else Color.White.copy(alpha = 0.05f)
                )
                .border(
                    if (checked) 0.9.dp else 0.6.dp,
                    if (checked) PVColors.accent.copy(alpha = 0.48f) else Color.White.copy(alpha = 0.12f),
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
                .background(Color.White.copy(alpha = 0.09f))
                .border(0.85.dp, Color.White.copy(alpha = 0.28f), shape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(22.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (checked) PVColors.accent else Color.Transparent)
                    .border(
                        1.2.dp,
                        if (checked) PVColors.accent else Color.White.copy(alpha = 0.42f),
                        RoundedCornerShape(6.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Glyph(icons.Check, color = Color(0xFF060709), size = 15.dp)
                }
            }
            PVText(
                folder.title,
                modifier = Modifier.weight(1f),
                style =
                    PicoTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                color = if (checked) Color.White else PVColors.textPrimary,
            )
            PVText(
                "${folder.count} 个",
                style =
                    PicoTheme.typography.labelSmall.copy(
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum",
                    ),
                color = PVColors.textTertiary,
            )
        }
    }
}

/**
 * Reusable spatial interaction capsule (`>= 44 dp` height) supporting optional long-press
 * (used for long-pressing Like to trigger one-click triple).
 */
@Composable
fun BiliInteractionPill(
    icon: ImageVector,
    label: String,
    active: Boolean,
    height: Dp = 44.dp,
    enabled: Boolean = true,
    spatialKind: SpatialActionKind? = null,
    spatialTriggerSeq: Int = 0,
    spatialCoinCount: Int = 1,
    spatialDelayMs: Long = 0L,
    spatialPlaySound: Boolean = true,
    useUnclippedAugment: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    var centerInWindow by remember { mutableStateOf<Offset?>(null) }
    val activeIconTint =
        when (spatialKind) {
            SpatialActionKind.FAVORITE_HEART,
            SpatialActionKind.LIKE_THUMB,
            SpatialActionKind.TRIPLE_COMBO -> Color(0xFFFF5C8A)
            SpatialActionKind.COIN_GOLD,
            SpatialActionKind.STAR_COLLECT -> Color(0xFFFFC13B)
            null -> PVColors.accent
        }
    Box(
        Modifier.height(height)
            .let { m ->
                if (!useUnclippedAugment || spatialKind == null) m
                else
                    m.onGloballyPositioned { coords ->
                        val pos = coords.positionInWindow()
                        centerInWindow =
                            Offset(
                                pos.x + coords.size.width * 0.5f,
                                pos.y + coords.size.height * 0.5f,
                            )
                    }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(height)
                .alpha(if (enabled) 1f else 0.56f)
                .spatialHoverEffectGroup(group)
                .clip(CircleShape)
                .let { base ->
                    when {
                        !enabled -> base
                        onLongClick != null ->
                            base.silentCombinedClick(label = label, onClick = onClick, onLongClick = onLongClick)
                        else -> base.silentClick(label = label, on = onClick)
                    }
                }
                .spatialHoverEffect {
                    animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive && enabled) 1.03f else 1f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // Restrained VisionOS neutral smoked glass capsule (no loud neon pill fill — only the icon carries jewel color)
            Box(
                Modifier.matchParentSize()
                    .background(if (active) Color.White.copy(alpha = 0.15f) else PVColors.pillDefault, CircleShape)
                    .border(
                        if (active) 0.85.dp else 0.6.dp,
                        if (active) Color.White.copy(alpha = 0.30f) else PVColors.borderHairline,
                        CircleShape,
                    )
            )
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive && enabled) 1f else 0f)
                        }
                    }
                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
            )
            Row(
                Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (spatialKind != null) {
                    SpatialActionIcon(
                        icon = icon,
                        color = if (active) activeIconTint else Color.White.copy(alpha = 0.90f),
                        size = 16.dp,
                        kind = spatialKind,
                        triggerSeq = spatialTriggerSeq,
                        delayMs = spatialDelayMs,
                    )
                } else {
                    Glyph(
                        icon,
                        color = if (active) activeIconTint else Color.White.copy(alpha = 0.90f),
                        size = 16.dp,
                    )
                }
                PVText(
                    label,
                    style =
                        PicoTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (active) Color.White else PVColors.textPrimary,
                )
            }
        }
        if (spatialKind != null) {
            SpatialActionBurstLayer(
                kind = spatialKind,
                triggerSeq = spatialTriggerSeq,
                heroIcon =
                    if (spatialKind == SpatialActionKind.STAR_COLLECT) BiliSpatialIcons.StarFilled
                    else icon,
                coinCount = spatialCoinCount,
                delayMs = spatialDelayMs,
                playSound = spatialPlaySound,
                anchorWindowCenterPx = if (useUnclippedAugment) centerInWindow else null,
            )
        }
    }
}

/**
 * Detail-page UGC interaction pill group:
 * `[点赞 (长按三连)]` · `[投币]` · `[收藏]` · `[三连]` · `[稍后再看]`.
 */
@Composable
fun BiliDetailInteractionPills(
    state: EntryInteractionState,
    inToView: Boolean,
    busy: Boolean,
    actionSeq: Int = 0,
    onLikeClick: () -> Unit,
    onCoinClick: () -> Unit,
    onFavClick: () -> Unit,
    onTripleClick: () -> Unit,
    onToViewClick: () -> Unit,
) {
    val allTripled = state.liked && state.coined && state.favorited
    var prevActionSeq by remember { mutableIntStateOf(actionSeq) }
    var prevLiked by remember { mutableStateOf(state.liked) }
    var prevCoins by remember { mutableIntStateOf(state.coins) }
    var prevFav by remember { mutableStateOf(state.favorited) }
    var prevTripled by remember { mutableStateOf(allTripled) }

    var likeSeq by remember { mutableIntStateOf(0) }
    var coinSeq by remember { mutableIntStateOf(0) }
    var lastCoinDelta by remember { mutableIntStateOf(1) }
    var favSeq by remember { mutableIntStateOf(0) }
    var tripleSeq by remember { mutableIntStateOf(0) }
    var cascadeActive by remember { mutableStateOf(false) }

    LaunchedEffect(state.liked, state.coins, state.favorited, actionSeq) {
        val triggeredByUser = actionSeq > prevActionSeq
        if (triggeredByUser) {
            val gainedLike = !prevLiked && state.liked
            val gainedCoins = (state.coins - prevCoins).coerceAtLeast(0)
            val gainedFav = !prevFav && state.favorited
            val simultaneousMulti = listOf(gainedLike, gainedCoins > 0, gainedFav).count { it } >= 2
            if (!prevTripled && allTripled && simultaneousMulti) {
                cascadeActive = true
                lastCoinDelta = gainedCoins.coerceIn(1, 2)
                likeSeq++
                coinSeq++
                favSeq++
                tripleSeq++
            } else {
                cascadeActive = false
                if (gainedLike) likeSeq++
                if (gainedCoins > 0) {
                    lastCoinDelta = gainedCoins.coerceIn(1, 2)
                    coinSeq++
                }
                if (gainedFav) favSeq++
            }
        }
        prevActionSeq = actionSeq
        prevLiked = state.liked
        prevCoins = state.coins
        prevFav = state.favorited
        prevTripled = allTripled
    }

    BiliInteractionPill(
        icon = PVIcons.ThumbUpSmall,
        label = if (state.likeCount > 0L) formatBiliCompactCount(state.likeCount) else "点赞",
        active = state.liked,
        enabled = !busy,
        spatialKind = SpatialActionKind.LIKE_THUMB,
        spatialTriggerSeq = likeSeq,
        spatialPlaySound = !cascadeActive,
        onLongClick = onTripleClick,
        onClick = onLikeClick,
    )
    BiliInteractionPill(
        icon = if (state.coined) BiliSpatialIcons.CoinFilled else BiliSpatialIcons.Coin,
        label = if (state.coinCount > 0L) formatBiliCompactCount(state.coinCount) else "投币",
        active = state.coined,
        enabled = !busy,
        spatialKind = SpatialActionKind.COIN_GOLD,
        spatialTriggerSeq = coinSeq,
        spatialCoinCount = lastCoinDelta,
        spatialDelayMs = if (cascadeActive) 75L else 0L,
        spatialPlaySound = !cascadeActive,
        onClick = onCoinClick,
    )
    BiliInteractionPill(
        icon = if (state.favorited) BiliSpatialIcons.StarFilled else BiliSpatialIcons.StarOutline,
        label = if (state.favCount > 0L) formatBiliCompactCount(state.favCount) else "收藏",
        active = state.favorited,
        enabled = !busy,
        spatialKind = SpatialActionKind.STAR_COLLECT,
        spatialTriggerSeq = favSeq,
        spatialDelayMs = if (cascadeActive) 150L else 0L,
        spatialPlaySound = !cascadeActive,
        onClick = onFavClick,
    )
    BiliInteractionPill(
        icon = BiliSpatialIcons.Sparkle,
        label = if (allTripled) "已三连" else "三连",
        active = allTripled,
        enabled = !busy,
        spatialKind = SpatialActionKind.TRIPLE_COMBO,
        spatialTriggerSeq = tripleSeq,
        spatialPlaySound = true,
        onClick = onTripleClick,
    )
    BiliInteractionPill(
        icon = if (inToView) icons.Check else BiliSpatialIcons.Clock,
        label = if (inToView) "已加稍后再看" else "稍后再看",
        active = inToView,
        enabled = !busy,
        onClick = onToViewClick,
    )
}

/**
 * Creator Follow / Unfollow spatial pill (`>= 44 dp`), shared by `BiliDetail.kt` (next to UP chip)
 * and `BiliProfile.kt` (`BiliUpSpaceHeader`).
 */
@Composable
fun BiliFollowCreatorButton(
    l: Library,
    mid: String,
    initialFollowing: Boolean,
    height: Dp = 44.dp,
    onFeedback: ((String) -> Unit)? = null,
) {
    var following by remember(mid, initialFollowing) { mutableStateOf(initialFollowing) }
    var busy by remember(mid) { mutableStateOf(false) }
    var inlineToast by remember(mid) { mutableStateOf("") }

    LaunchedEffect(inlineToast) {
        if (inlineToast.isNotBlank()) {
            delay(2_000L)
            inlineToast = ""
        }
    }

    fun emitFeedback(msg: String) {
        if (onFeedback != null) onFeedback(msg) else inlineToast = msg
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BiliInteractionPill(
            icon = if (following) icons.Check else icons.Add,
            label = if (following) "已关注" else "关注",
            active = following,
            height = height,
            enabled = !busy,
        ) {
            if (!l.s.isLoggedInBili) {
                emitFeedback("请先扫码登录哔哩哔哩账号")
                return@BiliInteractionPill
            }
            if (mid.isBlank() || busy) return@BiliInteractionPill
            val prev = following
            val next = !prev
            following = next
            busy = true
            l.scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        l.shelf.bili.modifyRelation(mid, next)
                    }
                if (!res.ok) {
                    following = prev
                }
                emitFeedback(res.message.ifBlank { if (res.ok) (if (next) "已关注" else "已取消关注") else "操作失败" })
                busy = false
            }
        }
        if (onFeedback == null && inlineToast.isNotBlank()) {
            PVText(
                inlineToast,
                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = PVColors.textSecondary,
            )
        }
    }
}

/**
 * PGC Season Follow / Unfollow pill (`追番 / 已追番`, `>= 44 dp`) mounted in the PGC detail Hero row.
 */
@Composable
fun BiliPgcFollowButton(
    l: Library,
    seasonId: String,
    initialFollowed: Boolean,
) {
    val cleanSid = seasonId.removePrefix("ss:").trim()
    val sfxCtx = LocalContext.current
    var followed by remember(cleanSid, initialFollowed) { mutableStateOf(initialFollowed) }
    var followBurstSeq by remember(cleanSid) { mutableIntStateOf(0) }
    var busy by remember(cleanSid) { mutableStateOf(false) }
    var feedback by remember(cleanSid) { mutableStateOf("") }

    LaunchedEffect(feedback) {
        if (feedback.isNotBlank()) {
            delay(2_200L)
            feedback = ""
        }
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BiliInteractionPill(
            icon = if (followed) icons.Favorite else icons.FavoriteBorder,
            label = if (followed) "已追番" else "追番",
            active = followed,
            height = 44.dp,
            enabled = !busy,
            spatialKind = SpatialActionKind.FAVORITE_HEART,
            spatialTriggerSeq = followBurstSeq,
        ) {
            if (!l.s.isLoggedInBili) {
                feedback = "请先扫码登录哔哩哔哩账号"
                return@BiliInteractionPill
            }
            if (cleanSid.isBlank() || busy) return@BiliInteractionPill
            val prev = followed
            val next = !prev
            followed = next
            if (next) followBurstSeq++ else SpatialSoundEngine.play(sfxCtx, SpatialSoundKind.UNDO_SOFT)
            busy = true
            l.scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        l.shelf.bili.followPgcSeason(cleanSid, next)
                    }
                if (!res.ok) {
                    followed = prev
                } else {
                    val hero = l.frame.page.hero
                    if (hero != null && (hero.seriesId == cleanSid || hero.id == "ss:$cleanSid")) {
                        l.frame.page = l.frame.page.copy(hero = hero.copy(fav = next))
                    }
                }
                feedback = res.message.ifBlank { if (res.ok) (if (next) "已加入追番" else "已取消追番") else "操作失败" }
                busy = false
            }
        }
        if (feedback.isNotBlank()) {
            Box(
                Modifier.clip(CircleShape)
                    .background(Color(0xB80A0C10))
                    .border(0.6.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                PVText(
                    feedback,
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = Color.White.copy(alpha = 0.90f),
                )
            }
        }
    }
}

/**
 * Compact 4-button interaction strip mounted ONLY at the top of the Cinema Right Wing ("评论" tab)
 * during Bilibili UGC playback. Keeps the bottom player control bar 100% pure and distraction-free.
 * Every button maintains a `>= 44 dp` gaze/pinch hit target.
 */
@Composable
fun BiliWingInteractionBar(
    a: Session,
    modifier: Modifier = Modifier,
) {
    val state = a.biliInteraction
    val allTripled = state.liked && state.coined && state.favorited
    val actionSeq = a.biliInteractionActionSeq

    var prevActionSeq by remember(a.t.item.id) { mutableIntStateOf(actionSeq) }
    var prevLiked by remember(a.t.item.id) { mutableStateOf(state.liked) }
    var prevCoins by remember(a.t.item.id) { mutableIntStateOf(state.coins) }
    var prevFav by remember(a.t.item.id) { mutableStateOf(state.favorited) }
    var prevTripled by remember(a.t.item.id) { mutableStateOf(allTripled) }

    var likeSeq by remember(a.t.item.id) { mutableIntStateOf(0) }
    var coinSeq by remember(a.t.item.id) { mutableIntStateOf(0) }
    var lastCoinDelta by remember(a.t.item.id) { mutableIntStateOf(1) }
    var favSeq by remember(a.t.item.id) { mutableIntStateOf(0) }
    var tripleSeq by remember(a.t.item.id) { mutableIntStateOf(0) }
    var cascadeActive by remember(a.t.item.id) { mutableStateOf(false) }

    LaunchedEffect(state.liked, state.coins, state.favorited, actionSeq) {
        val triggeredByUser = actionSeq > prevActionSeq
        if (triggeredByUser) {
            val gainedLike = !prevLiked && state.liked
            val gainedCoins = (state.coins - prevCoins).coerceAtLeast(0)
            val gainedFav = !prevFav && state.favorited
            val simultaneousMulti = listOf(gainedLike, gainedCoins > 0, gainedFav).count { it } >= 2
            if (!prevTripled && allTripled && simultaneousMulti) {
                cascadeActive = true
                lastCoinDelta = gainedCoins.coerceIn(1, 2)
                likeSeq++
                coinSeq++
                favSeq++
                tripleSeq++
            } else {
                cascadeActive = false
                if (gainedLike) likeSeq++
                if (gainedCoins > 0) {
                    lastCoinDelta = gainedCoins.coerceIn(1, 2)
                    coinSeq++
                }
                if (gainedFav) favSeq++
            }
        }
        prevActionSeq = actionSeq
        prevLiked = state.liked
        prevCoins = state.coins
        prevFav = state.favorited
        prevTripled = allTripled
    }

    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WingInteractionButton(
                icon = PVIcons.ThumbUpSmall,
                label = if (state.liked) "取消点赞" else "点赞",
                active = state.liked,
                enabled = !a.biliInteractionBusy,
                spatialKind = SpatialActionKind.LIKE_THUMB,
                spatialTriggerSeq = likeSeq,
                spatialPlaySound = !cascadeActive,
                modifier = Modifier.weight(1f),
                onClick = { a.performBiliLike() },
            )
            WingInteractionButton(
                icon = if (state.coined) BiliSpatialIcons.CoinFilled else BiliSpatialIcons.Coin,
                label = if (state.coins > 0) "已投 ${state.coins} 币" else "投币",
                active = state.coined,
                enabled = !a.biliInteractionBusy,
                spatialKind = SpatialActionKind.COIN_GOLD,
                spatialTriggerSeq = coinSeq,
                spatialCoinCount = lastCoinDelta,
                spatialDelayMs = if (cascadeActive) 75L else 0L,
                spatialPlaySound = !cascadeActive,
                modifier = Modifier.weight(1f),
                onClick = { a.openBiliCoinPicker() },
            )
            WingInteractionButton(
                icon = if (state.favorited) BiliSpatialIcons.StarFilled else BiliSpatialIcons.StarOutline,
                label = if (state.favorited) "管理收藏" else "收藏",
                active = state.favorited,
                enabled = !a.biliInteractionBusy,
                spatialKind = SpatialActionKind.STAR_COLLECT,
                spatialTriggerSeq = favSeq,
                spatialDelayMs = if (cascadeActive) 150L else 0L,
                spatialPlaySound = !cascadeActive,
                modifier = Modifier.weight(1f),
                onClick = { a.openBiliFavoriteSheet() },
            )
            WingInteractionButton(
                icon = BiliSpatialIcons.Sparkle,
                label = if (allTripled) "已三连" else "一键三连",
                active = allTripled,
                enabled = !a.biliInteractionBusy,
                spatialKind = SpatialActionKind.TRIPLE_COMBO,
                spatialTriggerSeq = tripleSeq,
                spatialPlaySound = true,
                modifier = Modifier.weight(1f),
                onClick = { a.performBiliTriple() },
            )
        }
        if (a.biliInteractionFeedback.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                PVText(
                    a.biliInteractionFeedback,
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.90f),
                )
            }
        }
    }
}

@Composable
private fun WingInteractionButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    enabled: Boolean,
    spatialKind: SpatialActionKind,
    spatialTriggerSeq: Int,
    spatialCoinCount: Int = 1,
    spatialDelayMs: Long = 0L,
    spatialPlaySound: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(11.dp)
    val activeIconTint =
        when (spatialKind) {
            SpatialActionKind.FAVORITE_HEART,
            SpatialActionKind.LIKE_THUMB,
            SpatialActionKind.TRIPLE_COMBO -> Color(0xFFFF5C8A)
            SpatialActionKind.COIN_GOLD,
            SpatialActionKind.STAR_COLLECT -> Color(0xFFFFC13B)
        }
    Box(
        modifier.height(36.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Clip interactable RenderNode strictly to rounded shape right before silentClick (B3110 OS 6.4 rule),
        // keeping SpatialActionBurstLayer as an unclipped sibling outside `.clip(shape)` so sparks fly freely.
        Box(
            Modifier.matchParentSize()
                .alpha(if (enabled) 1f else 0.56f)
                .spatialHoverEffectGroup(group)
                .clip(shape)
                .let { base ->
                    if (!enabled) base
                    else base.silentClick(label = label, on = onClick)
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.matchParentSize()
                    .background(
                        if (active) Color.White.copy(alpha = 0.16f)
                        else Color.White.copy(alpha = 0.065f),
                        shape,
                    )
                    .border(
                        if (active) 0.9.dp else 0.6.dp,
                        if (active) activeIconTint.copy(alpha = 0.44f) else Color.White.copy(alpha = 0.13f),
                        shape,
                    )
            )
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive && enabled) 1f else 0f)
                        }
                    }
                    .background(Color.White.copy(alpha = 0.11f), shape)
                    .border(0.85.dp, Color.White.copy(alpha = 0.28f), shape)
            )
            SpatialActionIcon(
                icon = icon,
                color = if (active) activeIconTint else Color.White.copy(alpha = 0.90f),
                size = 17.dp,
                kind = spatialKind,
                triggerSeq = spatialTriggerSeq,
                delayMs = spatialDelayMs,
            )
        }
        SpatialActionBurstLayer(
            kind = spatialKind,
            triggerSeq = spatialTriggerSeq,
            heroIcon =
                if (spatialKind == SpatialActionKind.STAR_COLLECT) BiliSpatialIcons.StarFilled
                else icon,
            coinCount = spatialCoinCount,
            delayMs = spatialDelayMs,
            compact = true,
            playSound = spatialPlaySound,
            anchorWindowCenterPx = null,
        )
    }
}

/**
 * Tactile single-tap comment like pill shared between `BiliDetail.kt` full comments overlay
 * and `BiliWings.kt` player right wing comment stream.
 */
@Composable
fun BiliReplyLikeButton(
    likes: Int,
    liked: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = CircleShape
    val burstHost = LocalReplyLikeBurstHost.current
    var buttonCenterInRoot by remember { mutableStateOf<Offset?>(null) }
    var prevLiked by remember { mutableStateOf(liked) }
    var burstSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(liked) {
        if (!prevLiked && liked) {
            burstSeq++
            val center = buttonCenterInRoot
            if (burstHost != null && center != null) {
                burstHost(center)
            }
        }
        prevLiked = liked
    }
    val likeTint = Color(0xFFFF5C8A)
    Box(
        Modifier.heightIn(min = if (compact) 28.dp else 32.dp)
            .onGloballyPositioned { coords ->
                buttonCenterInRoot = coords.boundsInRoot().center
            }
            .spatialHoverEffectGroup(group)
            .clip(shape)
            .silentClick(if (liked) "取消点赞评论" else "点赞评论", onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .background(
                    if (liked) Color.White.copy(alpha = 0.13f)
                    else Color.White.copy(alpha = 0.04f),
                    shape,
                )
                .border(
                    if (liked) 0.75.dp else 0.5.dp,
                    if (liked) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.10f),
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
                .background(Color.White.copy(alpha = 0.11f), shape)
                .border(0.75.dp, Color.White.copy(alpha = 0.28f), shape)
        )
        Row(
            Modifier.padding(horizontal = if (compact) 7.dp else 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SpatialActionIcon(
                icon = PVIcons.ThumbUpSmall,
                color = if (liked) likeTint else PVColors.textTertiary,
                size = if (compact) 12.dp else 13.dp,
                kind = SpatialActionKind.LIKE_THUMB,
                triggerSeq = burstSeq,
            )
            if (likes > 0 || liked) {
                PVText(
                    formatBiliCompactCount(likes.toLong()),
                    style =
                        PicoTheme.typography.labelSmall.copy(
                            fontSize = if (compact) 10.5.sp else 11.5.sp,
                            fontWeight = if (liked) FontWeight.SemiBold else FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    color = if (liked) Color.White else PVColors.textTertiary,
                )
            }
        }
        if (burstHost == null) {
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
