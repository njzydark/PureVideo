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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.layout.zOffset
import dev.njzy.purevideo.core.offline.computeProgressPercent
import dev.njzy.purevideo.core.offline.formatOfflineBytes
import dev.njzy.purevideo.core.offline.formatOfflineSpeed
import dev.njzy.purevideo.core.update.*

fun isUpdateStateOrbVisible(
    state: AppUpdateState,
    isEligible: Boolean,
    isPlayer: Boolean,
    skippedVersion: String,
): Boolean {
    val activeOrReady =
        state is AppUpdateState.Downloading ||
            state is AppUpdateState.Verifying ||
            state is AppUpdateState.ReadyToInstall ||
            state is AppUpdateState.NeedInstallPermission
    val availableVer = (state as? AppUpdateState.Available)?.release?.versionName.orEmpty()
    return shouldShowUpdateOrb(
        isEligible = isEligible,
        isPlayer = isPlayer,
        hasActiveDownloadOrReady = activeOrReady,
        availableVersion = availableVer,
        skippedVersion = skippedVersion,
    )
}

const val UPDATE_ORB_WIDTH_DP = 48
const val UPDATE_ORB_GAP_DP = 10
const val UPDATE_TOOLTIP_SLOT_WIDTH_DP = 180
const val UPDATE_TOOLTIP_RIGHT_OVERHANG_DP = (UPDATE_TOOLTIP_SLOT_WIDTH_DP - UPDATE_ORB_WIDTH_DP) / 2

/**
 * Compensates `(10 + 48 + 66) / 2 = +62.dp` so the original 3 TopNavBar islands keep 0.0 px
 * horizontal shift while centering the Tooltip directly above the 48×48 dp update orb with
 * full rightward overhang clearance (zero clipping up to 180 dp width).
 */
fun resolveTopNavOffsetX(showUpdateOrb: Boolean): Dp =
    if (showUpdateOrb) {
        ((UPDATE_ORB_GAP_DP + UPDATE_ORB_WIDTH_DP + UPDATE_TOOLTIP_RIGHT_OVERHANG_DP) / 2).dp
    } else {
        0.dp
    }

fun resolveUpdateOrbTooltipText(state: AppUpdateState): String =
    when (state) {
        is AppUpdateState.Available -> "发现新版本 v${state.release.versionName}"
        is AppUpdateState.Downloading ->
            "正在下载 ${computeProgressPercent(state.downloadedBytes, state.totalBytes)}%"
        is AppUpdateState.Verifying -> "正在校验安装包..."
        is AppUpdateState.ReadyToInstall,
        is AppUpdateState.NeedInstallPermission -> "更新已就绪，点击安装"
        is AppUpdateState.Error -> "更新异常，点击查看"
        else -> ""
    }

fun resolveUpdateSettingsSubtitle(state: AppUpdateState, currentVersion: String): String =
    when (state) {
        is AppUpdateState.Available ->
            if (state.skipped) "发现新版本 v${state.release.versionName}（已跳过）"
            else "发现新版本 v${state.release.versionName}"
        is AppUpdateState.Downloading ->
            "正在下载 v${state.release.versionName} · ${computeProgressPercent(state.downloadedBytes, state.totalBytes)}%"
        is AppUpdateState.Verifying -> "正在校验 v${state.release.versionName} 安装包..."
        is AppUpdateState.ReadyToInstall -> "v${state.release.versionName} 已就绪，点击安装"
        is AppUpdateState.NeedInstallPermission -> "v${state.release.versionName} 待系统授权安装"
        is AppUpdateState.Checking -> "正在检查最新版本..."
        is AppUpdateState.UpToDate -> "当前已是最新版本 v$currentVersion"
        is AppUpdateState.Error -> "更新检查或下载异常，点击查看"
        else -> "当前版本 v$currentVersion · 检查开源正式版更新"
    }

private val UpdateBadgeRed = Color(0xFFFF453A)
private val UpdateBadgeGreen = Color(0xFF30D158)

private fun resolveUpdateIndicatorColor(state: AppUpdateState): Color =
    when (state) {
        is AppUpdateState.Downloading,
        is AppUpdateState.Verifying -> PVColors.accent
        is AppUpdateState.ReadyToInstall,
        is AppUpdateState.NeedInstallPermission -> UpdateBadgeGreen
        else -> UpdateBadgeRed
    }

/**
 * Purely drawn smoked-glass tooltip capsule mounted in the empty space directly above TopNavBar.
 * - Intentionally omits `backgroundMaterial` so PICO OS 6 never leaves a frosted ghost at `alpha = 0`.
 * - Non-clickable `Responder` bound to the update orb's `SpatialHoverEffectGroup`, plus pointer/debug fallback.
 */
@Composable
fun UpdateTopBarTooltip(
    text: String,
    hoverGroup: SpatialHoverEffectGroup,
    forceVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    val capsuleShape = RoundedCornerShape(15.dp)
    val forcedAlpha by
        animateFloatAsState(
            targetValue = if (forceVisible) 1f else 0f,
            animationSpec = composeTween(durationMillis = 150, easing = FastOutSlowInEasing),
            label = "updateTooltipForcedAlpha",
        )
    Box(
        modifier
            .height(30.dp)
            .spatialHoverEffectGroup(hoverGroup.behavior(SpatialHoverEffectGroup.Behavior.Responder))
            .let { base ->
                if (forceVisible) {
                    base.graphicsLayer { alpha = forcedAlpha }
                } else {
                    base.spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                }
            }
            .clip(capsuleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xE60B0D12), Color(0xEC06070A))
                )
            )
            .border(BorderStroke(0.75.dp, PVColors.specularRim), capsuleShape)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        PVText(
            text = text,
            style =
                PicoTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
            color = PVColors.textPrimary,
            maxLines = 1,
        )
    }
}

/**
 * Independent 48×48 dp single-layer smoked-glass update orb rendered 10 dp to the right of `⋯`.
 * - Owns its own `SpatialHoverEffectGroup` (`TriggerAndResponder`) so it never interferes with `⋯`.
 * - Enters with a ~280 ms soft spring (`scale 0.75 -> 1.0`, `alpha 0 -> 1`).
 * - Top-right `7 dp` ice-blue `#7AD2FF` micro-glow dot breathes gently once then settles static.
 * - Background download draws a crisp `2 dp` ice-blue circular progress arc along the outer rim.
 */
@Composable
fun UpdateTopBarOrb(
    state: AppUpdateState,
    hoverGroup: SpatialHoverEffectGroup,
    onPointerHoverChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val enterScale = remember { Animatable(0.75f) }
    val enterAlpha = remember { Animatable(0f) }
    val dotPulse = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        enterAlpha.animateTo(1f, composeTween(durationMillis = 220, easing = FastOutSlowInEasing))
    }
    LaunchedEffect(Unit) {
        enterScale.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.76f, stiffness = Spring.StiffnessMediumLow),
        )
    }
    LaunchedEffect(Unit) {
        // Single gentle breathing halo on appearance, then settles completely calm (zero infinite flashing)
        dotPulse.animateTo(1f, composeTween(durationMillis = 420, easing = FastOutSlowInEasing))
        dotPulse.animateTo(0f, composeTween(durationMillis = 560, easing = FastOutSlowInEasing))
    }

    val downloading = state as? AppUpdateState.Downloading
    val targetFraction =
        if (downloading != null && downloading.totalBytes > 0L) {
            (downloading.downloadedBytes.toFloat() / downloading.totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    val smoothFraction by
        animateFloatAsState(
            targetValue = targetFraction,
            animationSpec = composeTween(durationMillis = 220, easing = FastOutSlowInEasing),
            label = "updateOrbRingProgress",
        )
    val isReady = state is AppUpdateState.ReadyToInstall || state is AppUpdateState.NeedInstallPermission

    val isEntering = enterScale.value < 0.999f || enterAlpha.value < 0.999f

    Box(
        Modifier.size(48.dp)
            .let { base ->
                if (isEntering) {
                    base.graphicsLayer {
                        scaleX = enterScale.value
                        scaleY = enterScale.value
                        alpha = enterAlpha.value
                    }
                } else {
                    base
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Single-layer neutral smoked frosted glass orb — exact same modifier order as Search / More orbs
        // so PICO OS 6 hardware backgroundMaterial renders true translucent charcoal (never milky white).
        Box(
            Modifier.size(48.dp)
                .spatialHoverEffectGroup(
                    hoverGroup.behavior(SpatialHoverEffectGroup.Behavior.TriggerAndResponder)
                )
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Main)
                            when (ev.type) {
                                PointerEventType.Enter -> onPointerHoverChanged(true)
                                PointerEventType.Exit -> onPointerHoverChanged(false)
                            }
                        }
                    }
                }
                .silentClick("软件更新") { onClick() }
                .spatialHoverEffect {
                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.045f else 1f)
                    }
                }
                .frostedGlassIsland(CircleShape, PVColors.obsidianOrbGradient),
            contentAlignment = Alignment.Center,
        ) {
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
            // Outer 2 dp ice-blue progress arc during background download, or subtle ready rim
            if (downloading != null || isReady) {
                Canvas(Modifier.matchParentSize()) {
                    val strokePx = 2.2.dp.toPx()
                    val inset = strokePx / 2f + 0.5.dp.toPx()
                    val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                    if (downloading != null) {
                        drawArc(
                            color = Color.White.copy(alpha = 0.16f),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx),
                        )
                        val sweep = (smoothFraction * 360f).coerceAtLeast(12f)
                        drawArc(
                            color = PVColors.accent,
                            startAngle = -90f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    } else if (isReady) {
                        drawArc(
                            color = UpdateBadgeGreen.copy(alpha = 0.78f),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = 1.6.dp.toPx()),
                        )
                    }
                }
            }
            if (state is AppUpdateState.Verifying) {
                CometSpinner(size = 18.dp, strokeWidth = 1.9.dp)
            } else {
                Glyph(
                    PVIcons.UpdateArrow,
                    label = "软件更新",
                    color = if (isReady) UpdateBadgeGreen else Color.White.copy(alpha = 0.94f),
                    size = 19.dp,
                )
            }
        }

        // Foreground notification badge dot lifted cleanly in front of the frosted orb via zOffset
        // so PICO OS 6 hardware backgroundMaterial never occludes or clips the lower-left edge.
        if (downloading == null && state !is AppUpdateState.Verifying) {
            val pulse = dotPulse.value
            val badgeColor = resolveUpdateIndicatorColor(state)
            Canvas(
                Modifier.align(Alignment.TopEnd)
                    .offset(x = (-1).dp, y = 1.dp)
                    .zOffset { 4.dp.toPx() }
                    .size(16.dp)
            ) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val coreR = 4.0.dp.toPx() // crisp 8 dp notification badge
                val haloR = coreR * (1.45f + 0.50f * pulse)
                val haloAlpha = 0.18f + 0.24f * pulse
                drawCircle(
                    brush =
                        Brush.radialGradient(
                            colors = listOf(badgeColor.copy(alpha = haloAlpha), Color.Transparent),
                            center = center,
                            radius = haloR,
                        ),
                    radius = haloR,
                    center = center,
                )
                drawCircle(
                    color = badgeColor,
                    radius = coreR,
                    center = center,
                )
                // Crisp subtle specular edge for optical glass integration
                drawCircle(
                    color = Color.White.copy(alpha = 0.28f),
                    radius = coreR - 0.35.dp.toPx(),
                    center = center,
                    style = Stroke(width = 0.7.dp.toPx()),
                )
            }
        }
    }
}

@Composable
fun UpdateDetailsSheetContent(l: Library) {
    val manager = l.updateManager
    val state by manager.state.collectAsState()
    val notice by manager.notice.collectAsState()
    val currentVer = manager.currentVersionName
    val isSheetWindowFocused = LocalWindowInfo.current.isWindowFocused

    // Entry pre-check: never display stale "待系统授权安装" if permission was already granted
    LaunchedEffect(Unit) {
        manager.syncInstallPermissionState(isPlayer = isPureVideoPlaybackActive(l))
    }

    // ObsidianSheet renders in its own BasicSheet modal window; catch focus return here too
    LaunchedEffect(isSheetWindowFocused) {
        if (isSheetWindowFocused) {
            manager.onWindowFocused(isPlayer = isPureVideoPlaybackActive(l))
        }
    }

    val release: UpdateReleaseInfo? =
        when (val s = state) {
            is AppUpdateState.Available -> s.release
            is AppUpdateState.Downloading -> s.release
            is AppUpdateState.Verifying -> s.release
            is AppUpdateState.ReadyToInstall -> s.release
            is AppUpdateState.NeedInstallPermission -> s.release
            is AppUpdateState.Error -> s.release
            else -> null
        }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (release != null) {
            // Version comparison header
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
                            "v$currentVer",
                            style =
                                PicoTheme.typography.titleMedium.copy(
                                    fontSize = 15.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textSecondary,
                        )
                        Glyph(icons.KeyboardArrowRight, color = PVColors.textTertiary, size = 16.dp)
                        PVText(
                            "v${release.versionName}",
                            style =
                                PicoTheme.typography.titleMedium.copy(
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.accent,
                        )
                    }
                    if (release.sourceLabel.isNotBlank()) {
                        Box(
                            Modifier.clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(0.5.dp, PVColors.borderHairline, CircleShape)
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                        ) {
                            PVText(
                                release.sourceLabel,
                                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = PVColors.textSecondary,
                            )
                        }
                    }
                }
                val metaParts =
                    buildList {
                        val date = formatPublishedDate(release.publishedAt)
                        if (date.isNotBlank()) add("发布日期 $date")
                        if (release.apkSize > 0L) add("体积 ${formatOfflineBytes(release.apkSize)}")
                        add("arm64-v8a · 官方签名校验")
                    }
                PVText(
                    metaParts.joinToString("  ·  "),
                    style =
                        PicoTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    color = PVColors.textTertiary,
                    maxLines = 2,
                )
            }

            HairlineHorizontalDivider()

            // Concise single-version or combined multi-version release notes rendered via pure Kotlin Markdown parser
            val combinedNotes =
                remember(release, currentVer) {
                    resolveCombinedReleaseNotes(release = release, currentVersionName = currentVer)
                }
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (combinedNotes.isEmpty()) {
                    ObsidianSectionHeader("更新亮点")
                    PVText(
                        "包含体验优化与稳定性提升，建议升级至最新版本。",
                        style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
                        color = PVColors.textSecondary,
                        maxLines = 4,
                    )
                } else if (combinedNotes.size == 1) {
                    val blocks =
                        remember(combinedNotes.first().notesMarkdown) {
                            parseReleaseNotesBlocks(combinedNotes.first().notesMarkdown)
                        }
                    if (blocks.isEmpty()) {
                        ObsidianSectionHeader("更新亮点")
                        PVText(
                            "包含体验优化与稳定性提升，建议升级至最新版本。",
                            style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
                            color = PVColors.textSecondary,
                            maxLines = 4,
                        )
                    } else {
                        if (blocks.firstOrNull() !is MarkdownBlock.Heading) {
                            ObsidianSectionHeader("更新亮点")
                        }
                        RenderMarkdownBlocks(blocks)
                    }
                } else {
                    // Multi-version catch-up: show newest -> oldest per-version headings & highlights
                    combinedNotes.forEachIndexed { idx, entry ->
                        if (idx > 0) {
                            HairlineHorizontalDivider(Modifier.padding(vertical = 2.dp))
                        }
                        val date = formatPublishedDate(entry.publishedAt)
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PVText(
                                "v${entry.versionName}",
                                style =
                                    PicoTheme.typography.labelLarge.copy(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = if (idx == 0) PVColors.accent else PVColors.textPrimary,
                            )
                            if (date.isNotBlank()) {
                                PVText(
                                    "·  $date",
                                    style =
                                        PicoTheme.typography.labelSmall.copy(
                                            fontSize = 11.5.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = PVColors.textMuted,
                                )
                            }
                        }
                        val blocks =
                            remember(entry.versionName, entry.notesMarkdown) {
                                parseReleaseNotesBlocks(entry.notesMarkdown).filterNot { block ->
                                    block is MarkdownBlock.Heading && block.text == "更新亮点"
                                }
                            }
                        if (blocks.isEmpty()) {
                            PVText(
                                "体验优化与稳定性修复",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                color = PVColors.textTertiary,
                            )
                        } else {
                            RenderMarkdownBlocks(blocks)
                        }
                    }
                }
            }

            HairlineHorizontalDivider()
        }

        // State status banner
        UpdateStatusPanel(state = state, currentVersion = currentVer)

        if (notice.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(0.5.dp, PVColors.borderHairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(icons.Info, color = PVColors.accent, size = 16.dp)
                PVText(
                    notice,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = PVColors.textSecondary,
                    maxLines = 3,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Bottom action buttons
        UpdateActionButtonsRow(
            l = l,
            state = state,
            release = release,
        )
    }
}

@Composable
private fun RenderMarkdownBlocks(blocks: List<MarkdownBlock>) {
    blocks.forEach { block ->
        when (block) {
            is MarkdownBlock.Heading -> {
                ObsidianSectionHeader(block.text)
            }
            is MarkdownBlock.Bullet -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        Modifier.padding(top = 7.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(PVColors.accent.copy(alpha = 0.85f))
                    )
                    MarkdownInlineText(
                        runs = block.runs,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            is MarkdownBlock.Paragraph -> {
                MarkdownInlineText(
                    runs = block.runs,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun MarkdownInlineText(
    runs: List<MarkdownInline>,
    modifier: Modifier = Modifier,
) {
    val annotated =
        remember(runs) {
            buildAnnotatedString {
                runs.forEach { run ->
                    when (run) {
                        is MarkdownInline.Plain -> append(run.text)
                        is MarkdownInline.Bold ->
                            withStyle(
                                SpanStyle(
                                    color = PVColors.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            ) {
                                append(run.text)
                            }
                        is MarkdownInline.Code ->
                            withStyle(
                                SpanStyle(
                                    color = PVColors.accent,
                                    fontFamily = FontFamily.Monospace,
                                    background = Color.White.copy(alpha = 0.09f),
                                )
                            ) {
                                append(" ${run.text} ")
                            }
                    }
                }
            }
        }
    Text(
        text = annotated,
        modifier = modifier,
        color = PVColors.textSecondary,
        style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
    )
}

@Composable
private fun UpdateStatusPanel(
    state: AppUpdateState,
    currentVersion: String,
) {
    when (state) {
        is AppUpdateState.Checking -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CometSpinner(size = 20.dp, strokeWidth = 2.dp)
                PVText(
                    "正在检查开源正式版更新...",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = PVColors.textSecondary,
                )
            }
        }
        is AppUpdateState.UpToDate,
        is AppUpdateState.Idle -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Glyph(icons.Check, color = PVColors.accent, size = 18.dp)
                PVText(
                    "当前已是最新版本 v$currentVersion",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = PVColors.textPrimary,
                )
            }
        }
        is AppUpdateState.Available -> {
            val sub =
                if (state.skipped) "您之前已跳过此版本，仍可随时在此下载安装"
                else "下载前将校验 SHA-256 哈希与官方签名证书，完整保留本地数据"
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(icons.Lock, color = PVColors.textTertiary, size = 15.dp)
                PVText(
                    sub,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = PVColors.textTertiary,
                    maxLines = 2,
                )
            }
        }
        is AppUpdateState.Downloading -> {
            val pct = computeProgressPercent(state.downloadedBytes, state.totalBytes)
            val frac =
                if (state.totalBytes > 0L) {
                    (state.downloadedBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else 0f
            val speedStr = formatOfflineSpeed(state.speedBytesPerSec)
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PVText(
                        "正在下载 · $pct%",
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textPrimary,
                    )
                    val rightMeta =
                        buildString {
                            append(formatOfflineBytes(state.downloadedBytes))
                            if (state.totalBytes > 0L) {
                                append(" / ")
                                append(formatOfflineBytes(state.totalBytes))
                            }
                            if (speedStr.isNotBlank()) {
                                append("  ·  ")
                                append(speedStr)
                            }
                        }
                    PVText(
                        rightMeta,
                        style =
                            PicoTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textSecondary,
                    )
                }
                // Crisp smoked progress bar with ice-blue #7AD2FF fill
                Box(
                    Modifier.fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                ) {
                    Box(
                        Modifier.fillMaxHeight()
                            .fillMaxWidth(frac.coerceAtLeast(0.02f))
                            .clip(CircleShape)
                            .background(PVColors.accent)
                    )
                }
            }
        }
        is AppUpdateState.Verifying -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CometSpinner(size = 18.dp, strokeWidth = 2.dp)
                PVText(
                    "正在校验 SHA-256 完整性与官方签名证书...",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                    color = PVColors.textPrimary,
                )
            }
        }
        is AppUpdateState.ReadyToInstall -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Glyph(icons.Check, color = PVColors.accent, size = 18.dp)
                PVText(
                    "SHA-256 与官方证书双重校验通过，安装包已就绪",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                    color = PVColors.textPrimary,
                    maxLines = 2,
                )
            }
        }
        is AppUpdateState.NeedInstallPermission -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Glyph(icons.Info, color = PVColors.gold, size = 18.dp)
                PVText(
                    "请先在系统设置中允许 PureVideo 安装应用，返回后将自动继续安装",
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = PVColors.gold.copy(alpha = 0.94f),
                    maxLines = 3,
                )
            }
        }
        is AppUpdateState.Error -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Glyph(icons.Info, color = PVColors.gold, size = 18.dp)
                PVText(
                    state.message,
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = PVColors.gold.copy(alpha = 0.94f),
                    maxLines = 4,
                )
            }
        }
        AppUpdateState.Hidden -> Unit
    }
}

@Composable
private fun UpdateActionButtonsRow(
    l: Library,
    state: AppUpdateState,
    release: UpdateReleaseInfo?,
) {
    val manager = l.updateManager
    when (state) {
        is AppUpdateState.Checking -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Pill("关闭", compact = true) { l.cancel() }
            }
        }
        is AppUpdateState.UpToDate,
        is AppUpdateState.Idle -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                Pill("重新检查", icons.Refresh, compact = true) {
                    manager.clearNotice()
                    manager.checkForUpdate(manual = true)
                }
                Pill("完成", white = true, compact = true) { l.cancel() }
            }
        }
        is AppUpdateState.Available -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!state.skipped) {
                    Pill("跳过此版本", compact = true) {
                        manager.skipVersion(state.release.versionName)
                        l.cancel()
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Pill("浏览器下载", compact = true) {
                        manager.openReleaseInBrowser(state.release)
                    }
                    Pill("下载并安装", PVIcons.Download, white = true, compact = true) {
                        manager.clearNotice()
                        manager.startDownload(state.release) { isPureVideoPlaybackActive(l) }
                    }
                }
            }
        }
        is AppUpdateState.Downloading -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                Pill("取消", compact = true) {
                    manager.cancelDownload()
                }
                Pill("后台下载", white = true, compact = true) {
                    l.cancel()
                }
            }
        }
        is AppUpdateState.Verifying -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Pill("后台等待", compact = true) { l.cancel() }
            }
        }
        is AppUpdateState.ReadyToInstall -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill("导出到下载目录", compact = true) {
                    manager.exportReadyApkToDownloads()
                }
                Pill("立即安装", PVIcons.UpdateArrow, white = true, compact = true) {
                    manager.installReadyApk(isPlayer = isPureVideoPlaybackActive(l))
                }
            }
        }
        is AppUpdateState.NeedInstallPermission -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Pill("导出到下载目录", compact = true) {
                    manager.exportReadyApkToDownloads()
                }
                Pill("前往授权", white = true, compact = true) {
                    manager.openInstallPermissionSettings(isPlayer = isPureVideoPlaybackActive(l))
                }
            }
        }
        is AppUpdateState.Error -> {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("浏览器下载", compact = true) {
                        manager.openReleaseInBrowser(release)
                    }
                    Pill("复制链接", compact = true) {
                        manager.copyDownloadLink(release)
                    }
                }
                if (state.canRetry && release != null) {
                    Pill("重试", icons.Refresh, white = true, compact = true) {
                        manager.clearNotice()
                        manager.startDownload(release) { isPureVideoPlaybackActive(l) }
                    }
                } else {
                    Pill("重新检查", icons.Refresh, white = true, compact = true) {
                        manager.clearNotice()
                        manager.checkForUpdate(manual = true)
                    }
                }
            }
        }
        AppUpdateState.Hidden -> Unit
    }
}
