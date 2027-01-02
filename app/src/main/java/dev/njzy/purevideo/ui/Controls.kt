package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import dev.njzy.puremvc.MvcStreamLayout
import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.MAX_SAFE_STEREO_DISPARITY
import dev.njzy.purevideo.core.model.NON_MVC_STEREO_LAYOUT_OPTIONS
import dev.njzy.purevideo.core.model.PLAYBACK_SPEED_PRESETS
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SQUARE_CORNER_LEVEL
import dev.njzy.purevideo.core.model.isAutoCropEnabledForMode
import dev.njzy.purevideo.core.model.resolveDanmakuTiltDeg
import dev.njzy.purevideo.core.model.resolveDanmakuZOffsetDp
import dev.njzy.purevideo.core.model.sanitizePlaybackSpeed
import dev.njzy.purevideo.core.model.sanitizeStereoDisparity
import dev.njzy.purevideo.core.model.stereoModeDisplayLabel
import dev.njzy.purevideo.core.scene.CinemaScenePlugin
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.ResolvedCinemaSceneState
import dev.njzy.purevideo.core.scene.SceneControlPlacement
import dev.njzy.purevideo.core.scene.SceneControlSpec
import dev.njzy.purevideo.core.scene.SceneIconKey
import dev.njzy.purevideo.core.scene.sceneBool
import dev.njzy.purevideo.core.scene.sceneFloat
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.EyesSurfaceFormat
import dev.njzy.purevideo.player.HdrBadgeKind
import dev.njzy.purevideo.player.formatRenderPipelineDiagnostic
import dev.njzy.purevideo.player.formatSpeed
import dev.njzy.purevideo.player.formatVideoBitrateDiagnostic
import dev.njzy.purevideo.player.formatVideoDecoderDiagnostic
import dev.njzy.purevideo.player.formatVideoFormatDiagnostic
import dev.njzy.purevideo.player.formatVideoResolutionBadge
import dev.njzy.purevideo.player.tracks
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

internal enum class BottomPopover {
    NONE,
    VOLUME,
    SPEED,
    SCENE,
}

/** Pure JVM visibility matrix enforcing strict 2D vs 3D separation in player settings. */
data class ScreenSettingsVisibility(
    val is3dContext: Boolean,
    val show3dSectionInScreenTab: Boolean,
    val showHdrToneMapInScreenTab: Boolean,
    val showPlaybackSpeedControl: Boolean,
    val showAssRichRenderToggle: Boolean,
)

fun resolveScreenSettingsVisibility(
    isMvcDisc: Boolean,
    isMvc3d: Boolean,
    stereoMode: String,
    detected3dFromMetadata: Boolean,
    isHdr: Boolean = false,
): ScreenSettingsVisibility {
    val is3dActive = isMvc3d || stereoMode != "2D"
    val is3dContext = isMvcDisc || is3dActive || detected3dFromMetadata
    return ScreenSettingsVisibility(
        is3dContext = is3dContext,
        show3dSectionInScreenTab = is3dContext,
        showHdrToneMapInScreenTab = !isMvc3d && (!is3dActive || isHdr),
        showPlaybackSpeedControl = !isMvc3d,
        showAssRichRenderToggle = !isMvc3d,
    )
}

private fun formatSpeedLabel(spd: Float): String =
    if (kotlin.math.abs(spd - 1f) < 0.01f) "1.0×"
    else if (kotlin.math.abs(spd - spd.toInt()) < 0.01f) "${spd.toInt()}.0×"
    else "${spd}×"

private fun SceneIconKey.toImageVector() =
    when (this) {
        SceneIconKey.PASSTHROUGH -> PVIcons.ScenePassthrough
        SceneIconKey.DIMMED -> PVIcons.SceneDimmed
        SceneIconKey.PURE_BLACK -> PVIcons.ScenePureBlack
        SceneIconKey.GRAND_CINEMA,
        SceneIconKey.CUSTOM_THEATER -> icons.Tv
    }

/**
 * Pure declarative renderer for any [CinemaScenePlugin]'s [SceneControlSpec] list.
 * Drives both the bottom Scene Popover and right Settings Drawer with zero scene-specific branches.
 */
@Composable
private fun RenderDeclarativeSceneControls(
    a: Session,
    resolved: ResolvedCinemaSceneState,
    inPopover: Boolean,
) {
    val specs =
        resolved.plugin.metadata.controls.filter { spec ->
            if (inPopover) spec.placement != SceneControlPlacement.DRAWER_ONLY
            else spec.placement != SceneControlPlacement.POPOVER_ONLY
        }
    specs.forEach { spec ->
        when (spec) {
            is SceneControlSpec.Notice -> {
                PVText(
                    spec.text,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textTertiary,
                    maxLines = 2,
                )
            }
            is SceneControlSpec.Slider -> {
                val cur = resolved.params.sceneFloat(spec.key, spec.defaultValue, spec.min, spec.max)
                val valueText =
                    if (spec.formatPercent) "${(cur * 100f + 0.5f).toInt()}%"
                    else String.format(Locale.US, "%.2f", cur)
                if (inPopover) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PVText(
                            spec.compactLabel,
                            style = PicoTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                            color = PVColors.textSecondary,
                        )
                        SpatialEyeSliderRail(
                            value = cur,
                            range = spec.min..spec.max,
                            onValueChange = { next ->
                                a.updateSceneParam(
                                    resolved.sceneId,
                                    spec.key,
                                    String.format(Locale.US, "%.4f", next),
                                )
                            },
                            hitHeight = 38.dp,
                            label = spec.title,
                            modifier = Modifier.weight(1f),
                        )
                        PVText(
                            valueText,
                            modifier = Modifier.width(36.dp),
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 11.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textSecondary,
                            textAlign = TextAlign.End,
                        )
                    }
                } else {
                    SettingSliderRow(
                        label = spec.title,
                        valueText = valueText,
                        value = cur,
                        range = spec.min..spec.max,
                    ) { next ->
                        a.updateSceneParam(
                            resolved.sceneId,
                            spec.key,
                            String.format(Locale.US, "%.4f", next),
                        )
                    }
                }
            }
            is SceneControlSpec.Toggle -> {
                val rawChecked = resolved.params.sceneBool(spec.key, spec.defaultValue)
                val effectiveChecked =
                    if (spec.isDynamicLightControl && resolved.dynamicLightFallback) false
                    else rawChecked
                val subtitle =
                    if (effectiveChecked) spec.subtitleOn
                    else spec.subtitleOff.ifBlank { spec.subtitleOn }
                SettingToggleRow(
                    title = spec.title,
                    subtitle = subtitle.ifBlank { null },
                    checked = effectiveChecked,
                ) { next ->
                    a.updateSceneParam(resolved.sceneId, spec.key, next.toString())
                }
            }
            is SceneControlSpec.Segmented -> {
                if (spec.options.isNotEmpty()) {
                    if (spec.sectionHeader.isNotBlank()) {
                        ObsidianSectionHeader(spec.sectionHeader)
                    }
                    val curVal = resolved.params[spec.key] ?: spec.defaultValue
                    val idx = spec.options.indexOfFirst { it.value == curVal }.coerceAtLeast(0)
                    ObsidianSegmentedControl(
                        options = spec.options.map { it.label },
                        selectedIndex = idx,
                        onSelect = { selectedIdx ->
                            spec.options.getOrNull(selectedIdx)?.let { opt ->
                                a.updateSceneParam(resolved.sceneId, spec.key, opt.value)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun Controls(a: Session, windowWidth: Dp, offsets: PlayerAugmentOffsets) {
    val ctx = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val hasEpisodeSeries = !a.t.isLive && a.t.episodeQueue.size > 1
    val barWidth = computeBottomControlBarWidthDp(windowWidth.value, hasEpisodeSeries).dp
    val hasChapters = a.t.title != null || a.t.item.chapters.isNotEmpty()
    val dualWindow = a.l.activePlaybackUsesSeparateWindow
    val browseVisible = CinemaWindowHub.isBrowseVisible
    var libraryButtonHovered by remember { mutableStateOf(false) }
    val activePopover = a.activePopover
    var rememberedDim by remember {
        mutableFloatStateOf(if (a.p.envDim > 0.05f) a.p.envDim else 0.60f)
    }
    if (a.p.envDim > 0.05f) rememberedDim = a.p.envDim.coerceIn(0.10f, 0.90f)
    val currentScene = a.resolvedScene
    val envMode = currentScene.envMode
    val settingsVis =
        resolveScreenSettingsVisibility(
            isMvcDisc = a.t.title?.stereo == true,
            isMvc3d = a.isMvc3d,
            stereoMode = a.p.mode,
            detected3dFromMetadata = a.autoStereo.detectedFromMetadata,
            isHdr = a.hdrColor.isHdr,
        )

    fun togglePopover(target: BottomPopover) {
        val next = if (a.activePopover == target) BottomPopover.NONE else target
        a.activePopover = next
        if (next == BottomPopover.VOLUME) a.syncVolumeFromSystem(force = true)
        a.touch()
    }

    LaunchedEffect(activePopover) {
        a.volumePopoverOpen = (activePopover == BottomPopover.VOLUME)
        a.hasBottomPopoverOpen = (activePopover != BottomPopover.NONE)
        if (activePopover == BottomPopover.VOLUME) {
            a.syncVolumeFromSystem(force = true)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            a.activePopover = BottomPopover.NONE
            a.volumePopoverOpen = false
            a.hasBottomPopoverOpen = false
            a.timelineTapPreviewActive = false
            a.timelineTapPreviewMs = null
        }
    }

    LaunchedEffect(a.locked, a.visible, a.panel) {
        if (a.locked || !a.visible || a.panel.isNotEmpty()) a.activePopover = BottomPopover.NONE
    }

    var tapPreviewMs by remember { mutableStateOf<Long?>(null) }
    var tapPreviewCenterXDp by remember { mutableStateOf<Dp?>(null) }
    LaunchedEffect(tapPreviewMs) {
        a.timelineTapPreviewActive = (tapPreviewMs != null)
        a.timelineTapPreviewMs = tapPreviewMs
    }
    // Safety auto-reset so the library hover tooltip can NEVER stick or block auto-hide if OS drops Exit
    LaunchedEffect(libraryButtonHovered, a.visible, a.barIdle, a.locked, activePopover) {
        if (!a.visible || a.barIdle || a.locked || activePopover != BottomPopover.NONE) {
            libraryButtonHovered = false
        } else if (libraryButtonHovered) {
            delay(2_500L)
            libraryButtonHovered = false
        }
    }
    val trackStartDp = 22.dp + 48.dp + 12.dp
    val trackWidthDp = (barWidth - 22.dp * 2 - 48.dp - 52.dp - 12.dp * 2).coerceAtLeast(120.dp)
    val controlsFadingOut =
        a.barIdle &&
            activePopover == BottomPopover.NONE &&
            !hasBlockingPlayerDrawer(a.panel, a.leftPanel, a.isPersistentDualWings) &&
            a.candidate == null &&
            tapPreviewMs == null
    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val controlsAlpha by
        animateFloatAsState(
            targetValue = if (appeared && !controlsFadingOut) 1f else 0f,
            animationSpec =
                composeTween(
                    durationMillis =
                        if (controlsFadingOut) PLAYER_CONTROLS_FADE_OUT_MS.toInt() else 160,
                    easing = FastOutSlowInEasing,
                ),
            label = "controlsBarAlpha",
        )

    // Narrow, sleek, strictly symmetric Dark Obsidian Spatial Glass playback capsule.
    // Driven by deterministic fade-out + real Augment unmount (zero reliance on flaky RenderNode
    // hover-exit transitions or sticky pointer hover flags).
    Augment(
        anchor = NormalizedPoint3D(0.5f, 1f, 0f),
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, offsets.bottomBarOffsetY.dp, 28.dp),
        rotation3D =
            Rotation3D(
                // Positive X rotation brings the bottom edge forward (+Z) so the control capsule
                // faces upward toward the viewer's eyes instead of tilting backward/concave away.
                degree = 7f,
                axis = RotationAxis3D.X,
                pivot = NormalizedPoint3D(0.5f, 0f, 0f),
            ),
        cornerRadius = if (a.locked) 24.dp else 26.dp,
        enableMaterialBackground = false,
    ) {
        AttachKeyboardShortcutWindowBridge()
        if (a.locked) {
            Box(
                Modifier.graphicsLayer { alpha = controlsAlpha }
                    .frostedGlassIsland(RoundedCornerShape(24.dp), PVColors.obsidianGlassGradient)
                    .padding(5.dp)
            ) {
                Pill("解锁控制", icons.LockOpen, compact = true) {
                    a.locked = false
                    a.touch()
                }
            }
        } else {
            Column(
                Modifier.width(barWidth)
                    .graphicsLayer { alpha = controlsAlpha }
                    .pointerInput(a) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                if (ev.type == PointerEventType.Press) {
                                    a.touch()
                                }
                            }
                        }
                    }
                    .frostedGlassIsland(RoundedCornerShape(26.dp), PVColors.obsidianGlassGradient)
                    .padding(horizontal = 22.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Row 1: Ultra-minimal header — mirror-symmetric back (left) & library recall (right in dual-window) + title + cinema-grade micro-badges
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassIconButton(
                        icon = icons.ArrowBack,
                        label = "返回",
                        size = 32.dp,
                        iconSize = 17.dp,
                    ) {
                        a.exitCinema()
                    }
                    PVText(
                        a.t.item.name,
                        modifier = Modifier.weight(1f),
                        style =
                            PicoTheme.typography.titleMedium.copy(
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                letterSpacing = (-0.1).sp,
                            ),
                        color = PVColors.textPrimary,
                    )
                    // Cinema-grade monochrome technical micro-badges (uniform 18dp height, baseline aligned)
                    val isBili = a.t.source.kind == Kind.BILI
                    val biliVideoOpt = if (isBili) a.t.activeVideoOption else null
                    val biliAudioOpt = if (isBili) a.t.activeAudioOption else null
                    val pluginVideoOpt = if (a.t.source.kind == Kind.PLUGIN) a.t.activeVideoOption else null
                    val modeTag =
                        when {
                            a.isMvc3d && a.p.swap -> "3D MVC · 反眼"
                            a.isMvc3d -> "3D MVC"
                            a.p.mode != "2D" && a.p.swap ->
                                if (a.autoStereo.autoRightFirst) "3D · RL"
                                else "3D · 反眼"
                            a.p.mode != "2D" -> "3D"
                            a.p.aiStereoEnabled -> "AI 3D"
                            else -> null
                        }
                    val (canonW, canonH) = a.canonicalVideoDimensions
                    val resTag =
                        when {
                            biliVideoOpt != null && biliVideoOpt.shortLabel.isNotBlank() ->
                                biliVideoOpt.shortLabel
                            pluginVideoOpt != null && pluginVideoOpt.shortLabel.isNotBlank() ->
                                pluginVideoOpt.shortLabel
                            else -> formatVideoResolutionBadge(canonW, canonH)
                        }
                    val hdrBadgeKind =
                        if (!a.isMvc3d && biliVideoOpt?.qn !in listOf(125, 126)) a.hdrColor.hdrBadgeKind
                        else HdrBadgeKind.NONE
                    val hasAtmos = a.hasActiveAtmos
                    val isBiliHiRes = biliAudioOpt?.id == 30251
                    val showSpeedBadge = settingsVis.showPlaybackSpeedControl && !a.t.isLive
                    val hasRightBadges =
                        resTag != null ||
                            hdrBadgeKind != HdrBadgeKind.NONE ||
                            hasAtmos ||
                            modeTag != null ||
                            showSpeedBadge

                    if (hasRightBadges) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if ((isBili || (a.t.source.kind == Kind.PLUGIN && a.t.videoOptions.size > 1)) && resTag != null) {
                                val qGroup = remember { SpatialHoverEffectGroup.obtain() }
                                val qShape = RoundedCornerShape(4.5.dp)
                                val qActive = a.panel == "画质"
                                Box(
                                    Modifier.height(18.dp)
                                        .spatialHoverEffectGroup(qGroup)
                                        .clip(qShape)
                                        .silentClick("切换画质 $resTag") {
                                            a.activePopover = BottomPopover.NONE
                                            a.panel("画质")
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier.matchParentSize()
                                            .clip(qShape)
                                            .background(
                                                if (qActive) Color.White.copy(alpha = 0.20f)
                                                else Color.White.copy(alpha = 0.06f)
                                            )
                                            .border(
                                                0.75.dp,
                                                if (qActive) Color.White.copy(alpha = 0.45f)
                                                else Color.White.copy(alpha = 0.24f),
                                                qShape,
                                            )
                                    )
                                    Box(
                                        Modifier.matchParentSize()
                                            .spatialHoverEffect {
                                                animation(
                                                    tween(durationMillis = 140, easing = FastOutSlowInEasing)
                                                ) {
                                                    alpha(if (it.isActive) 1f else 0f)
                                                }
                                            }
                                            .clip(qShape)
                                            .background(Color.White.copy(alpha = 0.14f))
                                    )
                                    PVText(
                                        resTag,
                                        modifier = Modifier.padding(horizontal = 6.dp),
                                        style =
                                            PicoTheme.typography.labelMedium.copy(
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                letterSpacing = 0.45.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = Color.White.copy(alpha = if (qActive) 0.98f else 0.88f),
                                    )
                                }
                                if (isBiliHiRes) {
                                    CinemaResolutionBadge("Hi-Res")
                                }
                            } else if (resTag != null) {
                                CinemaResolutionBadge(resTag)
                            }

                            if (hdrBadgeKind != HdrBadgeKind.NONE) {
                                CinemaHdrBadge(hdrBadgeKind)
                            }

                            if (hasAtmos) {
                                CinemaAtmosBadge()
                            }

                            if (modeTag != null) {
                                val swapWarn =
                                    (a.isMvc3d && a.p.swap) ||
                                        (a.p.mode != "2D" && a.p.swap && !a.autoStereo.autoRightFirst)
                                Cinema3dBadge(modeTag, warning = swapWarn)
                            }

                            if (showSpeedBadge) {
                                val curSpd = sanitizePlaybackSpeed(a.p.playSpeed)
                                val spdLabel = formatSpeedLabel(curSpd)
                                val spdGroup = remember { SpatialHoverEffectGroup.obtain() }
                                val spdShape = RoundedCornerShape(4.5.dp)
                                val spdActive =
                                    activePopover == BottomPopover.SPEED ||
                                        kotlin.math.abs(curSpd - 1f) >= 0.01f
                                Box(
                                    Modifier.height(18.dp)
                                        .spatialHoverEffectGroup(spdGroup)
                                        .silentClick("倍速 $spdLabel") {
                                            togglePopover(BottomPopover.SPEED)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier.matchParentSize()
                                            .clip(spdShape)
                                            .background(
                                                if (spdActive) Color.White.copy(alpha = 0.20f)
                                                else Color.White.copy(alpha = 0.06f)
                                            )
                                            .border(
                                                0.75.dp,
                                                if (spdActive) Color.White.copy(alpha = 0.48f)
                                                else Color.White.copy(alpha = 0.24f),
                                                spdShape,
                                            )
                                    )
                                    Box(
                                        Modifier.matchParentSize()
                                            .spatialHoverEffect {
                                                animation(
                                                    tween(durationMillis = 120, easing = FastOutSlowInEasing)
                                                ) {
                                                    alpha(if (it.isActive) 1f else 0f)
                                                }
                                            }
                                            .clip(spdShape)
                                            .background(Color.White.copy(alpha = 0.14f))
                                    )
                                    PVText(
                                        spdLabel,
                                        modifier = Modifier.padding(horizontal = 6.dp),
                                        style =
                                            PicoTheme.typography.labelMedium.copy(
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = Color.White.copy(alpha = if (spdActive) 0.98f else 0.86f),
                                    )
                                }
                            }
                        }
                    }

                    if (dualWindow) {
                        val libLabel =
                            if (browseVisible) "收起片库" else "展开片库 · 不中断播放"
                        Box(
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Main)
                                        when (ev.type) {
                                            PointerEventType.Enter -> {
                                                libraryButtonHovered = true
                                                a.touch()
                                            }
                                            PointerEventType.Exit -> libraryButtonHovered = false
                                        }
                                    }
                                }
                            }
                        ) {
                            GlassIconButton(
                                icon = PVIcons.MediaLibrary,
                                label = libLabel,
                                size = 32.dp,
                                iconSize = 17.dp,
                                active = browseVisible,
                            ) {
                                a.activePopover = BottomPopover.NONE
                                if (!browseVisible) {
                                    // Collapse same-side wing so Browse opens completely unobstructed
                                    val clearance =
                                        resolveBrowseSummonWingClearance(
                                            CinemaWindowHub.browsePlacement
                                        )
                                    if (clearance.clearRightWing) a.panel = ""
                                    if (clearance.clearLeftWing) a.leftPanel = ""
                                    SpatialSoundEngine.play(ctx, SpatialSoundKind.BROWSE_WINDOW_OPEN)
                                } else {
                                    SpatialSoundEngine.play(ctx, SpatialSoundKind.BROWSE_WINDOW_CLOSE)
                                }
                                CinemaWindowHub.toggleBrowseWindowFromCinema(ctx, navigator)
                                a.touch()
                            }
                        }
                    }
                }

                // Row 2: Live status bar (for live rooms) OR clean eye-tracked spatial timeline rail (for VOD)
                if (a.t.isLive) {
                    Row(
                        Modifier.fillMaxWidth().height(34.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.clip(CircleShape)
                                .background(Color(0x33FF4D6D))
                                .border(0.75.dp, Color(0x88FF4D6D), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                Modifier.size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFFF4D6D))
                            )
                            PVText(
                                "LIVE",
                                style =
                                    PicoTheme.typography.labelMedium.copy(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp,
                                    ),
                                color = Color.White,
                            )
                        }
                        val liveMeta =
                            formatLiveControlMeta(
                                sourceKind = a.t.source.kind,
                                authorName = a.t.item.authorName,
                                areaName = a.t.item.areaName,
                                subtitle = a.t.item.subtitle,
                            )
                        if (liveMeta.isNotBlank()) {
                            PVText(
                                liveMeta,
                                modifier = Modifier.weight(1f),
                                style =
                                    PicoTheme.typography.bodySmall.copy(
                                        fontSize = 12.5.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = PVColors.textSecondary,
                            )
                        }
                    }
                } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PVText(
                        clock(a.candidate ?: tapPreviewMs ?: a.time),
                        modifier = Modifier.width(48.dp),
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textSecondary,
                        textAlign = TextAlign.Start,
                    )
                    SpatialTimelineRail(
                        durationMs = a.duration,
                        positionMs = a.time,
                        scrubMs = a.candidate,
                        bufferedMs = a.bufferedMs,
                        onDragPreview = { ms ->
                            a.timeline.hold(ms)
                            a.skip = 0
                            a.candidate = ms
                            a.touch()
                        },
                        onTapPreviewChange = { ms, cxDp ->
                            tapPreviewMs = ms
                            tapPreviewCenterXDp = cxDp
                            a.timelineTapPreviewActive = (ms != null)
                            a.timelineTapPreviewMs = ms
                            if (ms != null) a.touch()
                        },
                        onCommitSeek = { ms ->
                            a.timeline.release(true)
                            a.candidate = null
                            tapPreviewMs = null
                            tapPreviewCenterXDp = null
                            a.timelineTapPreviewActive = false
                            a.timelineTapPreviewMs = null
                            a.seek(ms)
                        },
                        onCancelScrub = {
                            a.timeline.release(true)
                            a.candidate = null
                            tapPreviewMs = null
                            tapPreviewCenterXDp = null
                            a.timelineTapPreviewActive = false
                            a.timelineTapPreviewMs = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                    PVText(
                        "−" + clock((a.duration - (a.candidate ?: tapPreviewMs ?: a.time)).coerceAtLeast(0)),
                        modifier = Modifier.width(52.dp),
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textSecondary,
                        textAlign = TextAlign.End,
                    )
                }
                }

                // Row 3: Strictly symmetric 3-zone transport (Left icons | Dead-center Play/Skip | Right Scene/Volume/Lock/More)
                Row(
                    Modifier.fillMaxWidth().padding(top = 1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Left fixed-weight zone (uniform 38dp buttons, 19dp icons, 6dp spacing)
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.Start),
                    ) {
                        if (a.t.source.caps.comments) {
                            if (a.t.isLive) {
                                GlassIconButton(
                                    icon = PVIcons.SidePanel,
                                    label = "实时弹幕流",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = a.leftPanel.isNotEmpty(),
                                    subtle = a.leftPanel.isEmpty(),
                                ) {
                                    a.toggleBiliDualWings()
                                }
                            } else {
                                val dualWingsActive = a.leftPanel.isNotEmpty() && a.panel.isNotEmpty()
                                GlassIconButton(
                                    icon = PVIcons.DualWings,
                                    label = if (dualWingsActive) "收起双翼" else "展开双翼",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = dualWingsActive,
                                    subtle = !dualWingsActive,
                                ) {
                                    a.toggleBiliDualWings()
                                }
                            }
                        } else if (a.supportsPluginDualWings) {
                            if (a.t.isLive) {
                                GlassIconButton(
                                    icon = PVIcons.SidePanel,
                                    label = "实时弹幕流",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = a.leftPanel.isNotEmpty(),
                                    subtle = a.leftPanel.isEmpty(),
                                ) {
                                    a.togglePluginDualWings()
                                }
                            } else {
                                val dualWingsActive = a.leftPanel.isNotEmpty() && a.panel.isNotEmpty()
                                GlassIconButton(
                                    icon = PVIcons.DualWings,
                                    label = if (dualWingsActive) "收起双翼" else "展开双翼",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = dualWingsActive,
                                    subtle = !dualWingsActive,
                                ) {
                                    a.togglePluginDualWings()
                                }
                            }
                        } else {
                            if (
                                (a.t.source.isMediaServer || a.t.source.kind == Kind.OFFLINE) &&
                                    (a.t.episodeQueue.size > 1 || a.t.seriesSeasons.size > 1)
                            ) {
                                GlassIconButton(
                                    icon = icons.List,
                                    label = "选集",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = a.leftPanel == "选集",
                                    subtle = a.leftPanel != "选集",
                                ) {
                                    a.activePopover = BottomPopover.NONE
                                    a.leftWing("选集")
                                }
                            } else if (hasChapters) {
                                GlassIconButton(
                                    icon = icons.List,
                                    label = "章节",
                                    size = 38.dp,
                                    iconSize = 19.dp,
                                    active = a.panel == "章节",
                                    subtle = a.panel != "章节",
                                ) {
                                    a.activePopover = BottomPopover.NONE
                                    a.panel("章节")
                                }
                            }
                            GlassIconButton(
                                icon = icons.Subtitles,
                                label = "字幕",
                                size = 38.dp,
                                iconSize = 19.dp,
                                active = a.panel == "字幕",
                                subtle = a.panel != "字幕",
                            ) {
                                a.activePopover = BottomPopover.NONE
                                a.panel("字幕")
                            }
                            GlassIconButton(
                                icon = PVIcons.AudioWave,
                                label = "音轨",
                                size = 38.dp,
                                iconSize = 19.dp,
                                active = a.panel == "音轨",
                                subtle = a.panel != "音轨",
                            ) {
                                a.activePopover = BottomPopover.NONE
                                a.panel("音轨")
                            }
                        }
                    }

                    // Dead-center primary playback transport: strictly mirror-symmetric around Play/Pause
                    // so the center play button stays dead-aligned with PICO's bottom window resize control.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (hasEpisodeSeries) 12.dp else 16.dp),
                    ) {
                        if (hasEpisodeSeries) {
                            GlassIconButton(
                                icon = PVIcons.SkipPrevious,
                                label = "上一集",
                                size = 38.dp,
                                iconSize = 20.dp,
                                subtle = true,
                                enabled = a.t.prevEpisode != null,
                            ) {
                                a.playPrevEpisode()
                            }
                        }
                        if (!a.t.isLive) {
                            GlassIconButton(
                                icon = icons.Replay10,
                                label = "后退 10 秒",
                                size = 40.dp,
                                iconSize = 22.dp,
                                subtle = true,
                            ) {
                                a.tap(-10000)
                            }
                        }
                        GlassIconButton(
                            icon = if (a.playing) icons.Pause else icons.PlayArrow,
                            label = "播放或暂停",
                            size = 46.dp,
                            iconSize = 26.dp,
                            primary = true,
                        ) {
                            a.setPlayingState(!a.playing)
                        }
                        if (!a.t.isLive) {
                            GlassIconButton(
                                icon = icons.Forward10,
                                label = "前进 10 秒",
                                size = 40.dp,
                                iconSize = 22.dp,
                                subtle = true,
                            ) {
                                a.tap(10000)
                            }
                        }
                        if (hasEpisodeSeries) {
                            GlassIconButton(
                                icon = PVIcons.SkipNext,
                                label = "下一集",
                                size = 38.dp,
                                iconSize = 20.dp,
                                subtle = true,
                                enabled = a.t.nextEpisode != null,
                            ) {
                                a.playNextEpisode()
                            }
                        }
                    }

                    // Right fixed-weight zone: Dynamic Spatial Scene, System Volume, Touch Lock, Settings Drawer
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    ) {
                        val sceneActive =
                            activePopover == BottomPopover.SCENE ||
                                envMode != CinemaEnvMode.PASSTHROUGH
                        GlassIconButton(
                            icon = currentScene.plugin.metadata.icon.toImageVector(),
                            label = "空间场景",
                            size = 38.dp,
                            iconSize = 19.dp,
                            active = sceneActive,
                            subtle = !sceneActive,
                        ) {
                            togglePopover(BottomPopover.SCENE)
                        }
                        val volActive =
                            activePopover == BottomPopover.VOLUME || a.volume <= 0.01f
                        GlassIconButton(
                            icon = if (a.volume <= 0.01f) PVIcons.VolumeMuted else icons.VolumeUp,
                            label = "音量",
                            size = 38.dp,
                            iconSize = 19.dp,
                            active = volActive,
                            subtle = !volActive,
                        ) {
                            togglePopover(BottomPopover.VOLUME)
                        }
                        GlassIconButton(
                            icon = icons.Lock,
                            label = "锁定",
                            size = 38.dp,
                            iconSize = 18.dp,
                            subtle = true,
                        ) {
                            a.lockControls()
                        }
                        val dualCommentsActive =
                            (a.t.source.caps.comments || a.supportsPluginDualWings) &&
                                !a.t.isLive &&
                                a.panel == "评论" &&
                                a.leftPanel.isNotEmpty()
                        val moreSettingsActive = a.panel.isNotEmpty() && !dualCommentsActive
                        GlassIconButton(
                            icon = PVIcons.Sliders,
                            label = "更多设置",
                            size = 38.dp,
                            iconSize = 19.dp,
                            active = moreSettingsActive,
                            subtle = !moreSettingsActive,
                        ) {
                            a.activePopover = BottomPopover.NONE
                            if (a.panel.isEmpty() || dualCommentsActive) {
                                a.panel("银幕")
                            } else {
                                a.closeRightPanel()
                            }
                        }
                    }
                }
            }
        }
    }

    // Restrained hover tooltip anchored right-aligned directly above Row 1's top-right Library button
    // (mounted ONLY while hovered, non-touchable, clears title/badges/timeline completely)
    if (
        dualWindow &&
            libraryButtonHovered &&
            !a.locked &&
            activePopover == BottomPopover.NONE &&
            a.candidate == null &&
            tapPreviewMs == null
    ) {
        val tipShape = RoundedCornerShape(14.dp)
        val tipText = if (browseVisible) "收起片库" else "展开片库 · 不中断播放"
        Augment(
            anchor = NormalizedPoint3D(0.5f, 1f, 0f),
            alignment = AugmentContentAlignment.BottomRight,
            offset = DpOffset3D(barWidth / 2f - 22.dp, (offsets.bottomBarOffsetY - 10f).dp, 40.dp),
            cornerRadius = 0.dp,
            enableMaterialBackground = false,
        ) {
            MakeAugmentNonTouchable("LibraryButtonTooltip")
            Box(
                Modifier.height(30.dp)
                    .clip(tipShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xE80B0D12), Color(0xEE06070A))
                        )
                    )
                    .border(0.75.dp, PVColors.specularRim, tipShape)
                    .padding(horizontal = 13.dp),
                contentAlignment = Alignment.Center,
            ) {
                PVText(
                    text = tipText,
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = PVColors.textPrimary,
                    maxLines = 1,
                )
            }
        }
    }

    // Active scrub/tap preview lane mounted ONLY during scrub/tap (zero resting hitbox above bar)
    if (!a.locked && activePopover == BottomPopover.NONE && (a.candidate != null || tapPreviewMs != null)) {
        Augment(
            anchor = NormalizedPoint3D(0.5f, 1f, 0f),
            alignment = AugmentContentAlignment.BottomCenter,
            offset = DpOffset3D(0.dp, (offsets.bottomBarOffsetY - 8f).dp, 40.dp),
            cornerRadius = 0.dp,
            enableMaterialBackground = false,
        ) {
            MakeAugmentNonTouchable("TimelinePreview")
            SpatialTimelinePreviewLane(
                barWidth = barWidth,
                trackStartDp = trackStartDp,
                trackWidthDp = trackWidthDp,
                durationMs = a.duration,
                activeScrubMs = a.candidate,
                activeTapPreviewMs = tapPreviewMs,
                activeTapCenterXDp = tapPreviewCenterXDp,
                previewFrame = a.seekPreviewFrame,
                chapters = a.t.title?.chapters ?: a.t.item.chapters,
            )
        }
    }

    // Floating mutually-exclusive bottom popovers declared AFTER bottom bar at z=44dp with clean
    // vertical separation above the bar so eye-tracking rays hit every slider & button cleanly.
    if (!a.locked && activePopover != BottomPopover.NONE) {
        when (activePopover) {
            BottomPopover.VOLUME -> {
                Augment(
                    anchor = NormalizedPoint3D(0.5f, 1f, 0f),
                    alignment = AugmentContentAlignment.BottomCenter,
                    offset = DpOffset3D(barWidth / 2 - 174.dp, offsets.bottomPopupOffsetY.dp, 44.dp),
                    cornerRadius = 26.dp,
                    enableMaterialBackground = true,
                ) {
                    AttachKeyboardShortcutWindowBridge()
                    Row(
                        Modifier.width(348.dp)
                            .height(58.dp)
                            .obsidianAugment(26.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        GlassIconButton(
                            icon = if (a.volume <= 0.01f) PVIcons.VolumeMuted else icons.VolumeUp,
                            label = if (a.volume <= 0.01f) "取消静音" else "静音",
                            size = 38.dp,
                            iconSize = 19.dp,
                            active = a.volume <= 0.01f,
                            subtle = a.volume > 0.01f,
                        ) {
                            a.toggleSystemMute()
                        }
                        GlassIconButton(
                            icon = PVIcons.Minus,
                            label = "降低音量",
                            size = 36.dp,
                            iconSize = 17.dp,
                            subtle = true,
                        ) {
                            a.stepSystemVolume(-1)
                        }
                        SpatialEyeSliderRail(
                            value = a.volume,
                            range = 0f..1f,
                            onValueChange = { a.setVolumeLevel(it) },
                            hitHeight = 44.dp,
                            label = "系统媒体音量",
                            modifier = Modifier.weight(1f),
                        )
                        GlassIconButton(
                            icon = PVIcons.Plus,
                            label = "提高音量",
                            size = 36.dp,
                            iconSize = 17.dp,
                            subtle = true,
                        ) {
                            a.stepSystemVolume(1)
                        }
                        PVText(
                            "${(a.volume * 100f + 0.5f).toInt()}%",
                            modifier = Modifier.width(40.dp),
                            style =
                                PicoTheme.typography.labelLarge.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = PVColors.textPrimary,
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }

            BottomPopover.SPEED -> {
                val curSpd = sanitizePlaybackSpeed(a.p.playSpeed)
                Augment(
                    anchor = NormalizedPoint3D(0.5f, 1f, 0f),
                    alignment = AugmentContentAlignment.BottomCenter,
                    offset = DpOffset3D(barWidth / 2 - 178.dp, offsets.bottomPopupOffsetY.dp, 44.dp),
                    cornerRadius = 22.dp,
                    enableMaterialBackground = true,
                ) {
                    AttachKeyboardShortcutWindowBridge()
                    Row(
                        Modifier.width(348.dp)
                            .height(52.dp)
                            .obsidianAugment(22.dp)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PLAYBACK_SPEED_PRESETS.forEach { spd ->
                            val selected = kotlin.math.abs(spd - curSpd) < 0.05f
                            val lbl = formatSpeedLabel(spd)
                            val itemGroup = remember { SpatialHoverEffectGroup.obtain() }
                            val itemShape = RoundedCornerShape(14.dp)
                            Box(
                                Modifier.weight(1f)
                                    .fillMaxHeight()
                                    .spatialHoverEffectGroup(itemGroup)
                                    .silentClick("倍速 $lbl") {
                                        a.setPlaybackSpeed(spd)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.matchParentSize()
                                        .clip(itemShape)
                                        .background(
                                            if (selected) PVColors.accent.copy(alpha = 0.22f)
                                            else Color.White.copy(alpha = 0.05f)
                                        )
                                        .border(
                                            if (selected) 0.9.dp else 0.5.dp,
                                            if (selected) PVColors.accent.copy(alpha = 0.62f)
                                            else Color.White.copy(alpha = 0.10f),
                                            itemShape,
                                        )
                                )
                                if (!selected) {
                                    Box(
                                        Modifier.matchParentSize()
                                            .spatialHoverEffect {
                                                animation(
                                                    tween(durationMillis = 120, easing = FastOutSlowInEasing)
                                                ) {
                                                    alpha(if (it.isActive) 1f else 0f)
                                                }
                                            }
                                            .clip(itemShape)
                                            .background(Color.White.copy(alpha = 0.12f))
                                    )
                                }
                                PVText(
                                    lbl,
                                    style =
                                        PicoTheme.typography.labelLarge.copy(
                                            fontSize = 12.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = if (selected) PVColors.accent else PVColors.textPrimary,
                                )
                            }
                        }
                    }
                }
            }

            BottomPopover.SCENE -> {
                a.l.sceneRegistryRevision
                val scenes = CinemaSceneRegistry.default.listForSurface(a.p.native)
                val popoverWidth = if (scenes.size >= 4) 388.dp else 348.dp
                Augment(
                    anchor = NormalizedPoint3D(0.5f, 1f, 0f),
                    alignment = AugmentContentAlignment.BottomCenter,
                    offset = DpOffset3D(barWidth / 2 - 178.dp, offsets.bottomPopupOffsetY.dp, 44.dp),
                    cornerRadius = 24.dp,
                    enableMaterialBackground = true,
                ) {
                    AttachKeyboardShortcutWindowBridge()
                    Column(
                        Modifier.width(popoverWidth)
                            .obsidianAugment(24.dp)
                            .padding(horizontal = 12.dp, vertical = 11.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        scenes.chunked(4).forEach { rowScenes ->
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                rowScenes.forEach { scene: CinemaScenePlugin ->
                                    val meta = scene.metadata
                                    val selected = currentScene.sceneId == scene.id
                                    val icon = meta.icon.toImageVector()
                                    val cardGroup = remember(scene.id) { SpatialHoverEffectGroup.obtain() }
                                    val cardShape = RoundedCornerShape(16.dp)
                                    Box(
                                        Modifier.weight(1f)
                                            .height(66.dp)
                                            .spatialHoverEffectGroup(cardGroup)
                                            .clip(cardShape)
                                            .silentClick("空间场景 ${meta.title}") {
                                                a.selectScene(scene.id, rememberedDim)
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            Modifier.matchParentSize()
                                                .clip(cardShape)
                                                .background(
                                                    if (selected) PVColors.accent.copy(alpha = 0.20f)
                                                    else Color.White.copy(alpha = 0.06f)
                                                )
                                                .border(
                                                    if (selected) 0.9.dp else 0.5.dp,
                                                    if (selected) PVColors.accent.copy(alpha = 0.62f)
                                                    else Color.White.copy(alpha = 0.12f),
                                                    cardShape,
                                                )
                                        )
                                        if (!selected) {
                                            Box(
                                                Modifier.matchParentSize()
                                                    .spatialHoverEffect {
                                                        animation(
                                                            tween(durationMillis = 120, easing = FastOutSlowInEasing)
                                                        ) {
                                                            alpha(if (it.isActive) 1f else 0f)
                                                        }
                                                    }
                                                    .clip(cardShape)
                                                    .background(Color.White.copy(alpha = 0.11f))
                                            )
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Glyph(
                                                icon,
                                                color = if (selected) PVColors.accent else Color.White.copy(alpha = 0.90f),
                                                size = 20.dp,
                                            )
                                            PVText(
                                                meta.title,
                                                style =
                                                    PicoTheme.typography.labelLarge.copy(
                                                        fontSize = 11.5.sp,
                                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                    ),
                                                color = if (selected) PVColors.accent else PVColors.textPrimary,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        RenderDeclarativeSceneControls(
                            a = a,
                            resolved = currentScene,
                            inPopover = true,
                        )
                        val activeDir = a.activeDirectorMatch
                        if (activeDir != null) {
                            HairlineHorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                PVText(
                                    if (a.directorUserOverrode) "导演轨已暂停（手动接管）"
                                    else if (a.p.sceneDirectorEnabled) "导演轨 · ${activeDir.spec.name}"
                                    else "导演轨已关闭",
                                    style = PicoTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                                    color =
                                        if (a.p.sceneDirectorEnabled && !a.directorUserOverrode) PVColors.accent
                                        else PVColors.textTertiary,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f),
                                )
                                if (a.directorUserOverrode && a.p.sceneDirectorEnabled) {
                                    Pill("恢复自动", compact = true) {
                                        a.resumeSceneDirectorAuto()
                                    }
                                }
                            }
                        }
                    }
                }
            }

            BottomPopover.NONE -> Unit
        }
    }
}

/**
 * VisionOS-grade Zero-Nesting Right Spatial Drawer:
 * - Single uninterrupted Dark Obsidian Spatial Glass sheet (ZERO nested grey boxes!)
 * - Minimal text-only top segmented tabs with subtle luminous underline indicator (ZERO pill stack!)
 * - Editorial 12.sp muted group headers + 0.5.dp hairline dividers + sleek segmented controls & sliders
 */
@Composable
fun Adjust(a: Session, offsets: PlayerAugmentOffsets) {
    val p = a.p
    val t = a.t
    val hasChapters = t.title != null || t.item.chapters.isNotEmpty()
    val tabs =
        buildList {
            if (t.source.kind == Kind.BILI) {
                add("画质")
                if (!t.isLive) add("评论")
                add("弹幕")
                if (!t.isLive) add("字幕")
                if (!t.isLive) add("音轨")
                add("银幕")
                add("画质与声音")
            } else if (t.source.kind == Kind.PLUGIN) {
                if (t.videoOptions.isNotEmpty()) add("画质")
                if (!t.isLive && a.pluginCapabilities.comments) add("评论")
                if (t.isLive && a.pluginCapabilities.liveChat) add("弹幕")
                add("银幕")
                if (!t.isLive) add("字幕")
                if (!t.isLive) add("音轨")
                if (hasChapters) add("章节")
                add("画质与声音")
            } else {
                add("银幕")
                add("字幕")
                add("音轨")
                if (hasChapters) add("章节")
                add("画质与声音")
            }
        }
    val drawerWidth = if (tabs.size >= 7) 424.dp else 396.dp

    // Concave theater wrap: spacious 396dp drawer hinged at its inner left edge (`pivot=(0,0.5,0)`)
    // with adaptive -sideWingYawDegrees (`~-12.2°` on narrow portrait, `~-25.9°` on 1600 dp cinema
    // widescreen, softly capped at `-28°`) at z=28dp for natural sightline wrap and zero screen clip
    Augment(
        anchor = NormalizedPoint3D(1f, 0.5f, 0f),
        alignment = AugmentContentAlignment.CenterLeft,
        offset = DpOffset3D(offsets.rightDrawerOffsetX.dp, 0.dp, 28.dp),
        rotation3D =
            Rotation3D(
                degree = -offsets.sideWingYawDegrees,
                axis = RotationAxis3D.Y,
                pivot = NormalizedPoint3D(0f, 0.5f, 0f),
            ),
        cornerRadius = 26.dp,
        enableMaterialBackground = true,
    ) {
        AttachKeyboardShortcutWindowBridge()
        Column(
            Modifier.width(drawerWidth)
                .height(offsets.sidePanelHeight.dp)
                .obsidianAugment(26.dp)
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Generous non-scrolling equal-weight top tab bar (>=46x44dp per tab) so leftmost tabs hover effortlessly
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val compactTabs = tabs.size >= 6
                val denseTabs = tabs.size >= 7
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(if (denseTabs) 2.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEach { name ->
                        val label = if (name == "画质与声音") "诊断" else name
                        val selected = a.panel == name
                        ObsidianDrawerTab(
                            label = label,
                            selected = selected,
                            modifier = Modifier.weight(1f),
                            horizontalPad = if (denseTabs) 2.dp else if (compactTabs) 4.dp else 8.dp,
                            fontSizeSp = if (denseTabs) 12.2f else if (compactTabs) 13f else 14f,
                        ) {
                            a.panel = name
                            if (name == "评论") {
                                if (t.source.kind == Kind.BILI) {
                                    a.ensureRepliesLoaded()
                                    a.ensureBiliInteractionLoaded()
                                } else if (t.source.kind == Kind.PLUGIN) {
                                    a.ensurePluginCommentsLoaded()
                                    a.ensurePluginInteractionLoaded()
                                }
                            }
                            a.touch()
                        }
                    }
                }
                GlassIconButton(
                    icon = icons.Close,
                    label = "关闭面板",
                    size = 34.dp,
                    iconSize = 16.dp,
                    subtle = true,
                ) {
                    a.closeRightPanel()
                }
            }

            HairlineHorizontalDivider()

            key(a.panel) {
                if (a.panel == "评论" && t.source.kind == Kind.BILI) {
                    BiliCommentsContent(a, Modifier.weight(1f))
                } else if (a.panel == "评论" && t.source.kind == Kind.PLUGIN) {
                    PluginCommentsDrawerContent(a, Modifier.weight(1f))
                } else {
                Column(
                    Modifier.weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    @Composable
                    fun slide(
                        label: String,
                        v: Float,
                        range: ClosedFloatingPointRange<Float> = 0f..1f,
                        unit: String = "",
                        change: (Float) -> Prefs,
                    ) {
                        val txt =
                            if (range.endInclusive <= 1f && range.start >= 0f && unit.isEmpty())
                                "${(100 * v + 0.5f).toInt()}%"
                            else if (unit == "sp" || unit == "dp") "${v.toInt()} $unit"
                            else "%.2f%s".format(v, unit)
                        SettingSliderRow(label, txt, v, range) {
                            a.p = change(it)
                            a.touch()
                        }
                    }

                    when (a.panel) {
                        "画质" ->
                            if (t.source.kind == Kind.PLUGIN) {
                                ObsidianSectionHeader("画质档位（仅本次播放）")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    t.videoOptions.forEach { opt ->
                                        val subMeta =
                                            buildList {
                                                if (opt.codecLabel.isNotBlank()) add(opt.codecLabel)
                                                if (opt.fps.isNotBlank()) add("${opt.fps}fps")
                                                if (opt.bandwidth > 0L) add("${opt.bandwidth / 1000} kbps")
                                            }.joinToString(" · ")
                                        ObsidianOptionRow(
                                            title = opt.label,
                                            subtitle = subMeta,
                                            selected = opt.qn == t.selectedVideoQn,
                                        ) {
                                            a.switchPluginQuality(opt)
                                        }
                                    }
                                }
                            } else {
                                BiliQualityContent(a)
                            }
                        "银幕" -> {
                            val isMvcDisc = t.title?.stereo == true
                            val screenVis =
                                resolveScreenSettingsVisibility(
                                    isMvcDisc = isMvcDisc,
                                    isMvc3d = a.isMvc3d,
                                    stereoMode = p.mode,
                                    detected3dFromMetadata = a.autoStereo.detectedFromMetadata,
                                    isHdr = a.hdrColor.isHdr,
                                )

                            // 1. HDR Tone-Mapping (strictly shown only for applicable 2D / HDR pipelines)
                            if (screenVis.showHdrToneMapInScreenTab) {
                                ObsidianSectionHeader("HDR 色调映射")
                                ObsidianSegmentedControl(
                                    options = ColorMappingMode.entries.map { it.label },
                                    selectedIndex = p.colorMap.coerceIn(0, 2),
                                    onSelect = { i ->
                                        a.p = a.p.copy(colorMap = i)
                                        a.touch()
                                    },
                                )
                                val toneMapHint =
                                    if (
                                        p.colorMap == ColorMappingMode.PASSTHROUGH.prefValue &&
                                            a.hdrColor.isHdr
                                    ) {
                                        when (a.eyesSurfaceFormat) {
                                            null ->
                                                if (a.scenePrefs.pureBlack && p.feather > 0)
                                                    "当前生效：零拷贝 P010 原生直通（纯黑无损羽化）"
                                                else "当前生效：零拷贝 P010 原生直通"
                                            EyesSurfaceFormat.HDR_RGBA16F ->
                                                "当前生效：已启浮点特效管线（RGBA16F · 羽化/柔光共存）"
                                            EyesSurfaceFormat.DV_RGBA16F ->
                                                "当前生效：杜比视界 16-bit 浮点保真管线（RGBA16F）"
                                            EyesSurfaceFormat.HDR_RGB10A2 ->
                                                "当前生效：已启 10-bit 特效管线（RGB10_A2）"
                                            EyesSurfaceFormat.SDR_RGBA8 ->
                                                "当前生效：已启特效管线（RGBA8 回落）"
                                        }
                                    } else if (p.colorMap != ColorMappingMode.PASSTHROUGH.prefValue) {
                                        "当前生效：${a.toneMapDecision.pipelineLabel}（仅本次播放生效）"
                                    } else {
                                        "当前生效：${a.toneMapDecision.pipelineLabel}"
                                    }
                                PVText(
                                    toneMapHint,
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = PVColors.textTertiary,
                                    maxLines = 2,
                                )
                                HairlineHorizontalDivider()
                            }

                            // 2. 3D Stereo Mode: strictly visible ONLY for 3D sources (0% 3D clutter in 2D!)
                            if (screenVis.show3dSectionInScreenTab) {
                                if (isMvcDisc) {
                                    ObsidianSectionHeader("3D 立体模式")
                                    ObsidianSegmentedControl(
                                        options = listOf("3D MVC", "2D 基础视图"),
                                        selectedIndex = if (p.mode == "3D MVC") 0 else 1,
                                        onSelect = { idx ->
                                            a.userSelectedStereoMode = true
                                            a.p =
                                                if (idx == 0) a.p.copy(mode = "3D MVC", swap = false)
                                                else a.p.copy(mode = "2D", swap = false)
                                        },
                                    )
                                    if (a.isMvc3d) {
                                        SettingToggleRow(
                                            title = "交换左右眼",
                                            checked = p.swap,
                                            subtitle =
                                                if (p.swap) "已临时反转左右眼（仅本次生效，重开自动恢复）"
                                                else "自动按原盘 MPLS 眼序直出 · 仅本次播放生效",
                                        ) {
                                            a.p = a.p.copy(swap = it)
                                        }
                                        val dispVal = sanitizeStereoDisparity(p.stereoDisparity)
                                        val dispPct = kotlin.math.round(dispVal * 100f).toInt()
                                        val dispText =
                                            if (dispPct == 0) "默认 0"
                                            else "%+d%%".format(Locale.US, dispPct)
                                        SettingSliderRow(
                                            label = "3D 视差舒适度",
                                            valueText = dispText,
                                            value = dispVal,
                                            range = -MAX_SAFE_STEREO_DISPARITY..MAX_SAFE_STEREO_DISPARITY,
                                            resetLabel = if (dispPct != 0) "归零" else null,
                                            onReset = {
                                                a.p = a.p.copy(stereoDisparity = 0f)
                                                a.touch()
                                            },
                                        ) { v ->
                                            a.p = a.p.copy(stereoDisparity = sanitizeStereoDisparity(v))
                                            a.touch()
                                        }
                                    }
                                    val stats = a.mvcStats
                                    val layoutLabel =
                                        t.title.mvcLayout.ifBlank {
                                            if (t.title.ssif) "SSIF" else "Dual-M2TS"
                                        }
                                    val statusText =
                                        when {
                                            !a.isMvc3d -> "已临时回退至 2D 基础视图（仅本次播放生效）"
                                            stats != null &&
                                                (stats.missingDependentFrames > 0L ||
                                                    (stats.renderedPairs > 0L &&
                                                        !stats.lastFrameWasTrueStereo)) ->
                                                "检测到依赖视图缺失（缺眼 ${stats.missingDependentFrames} 帧），已诚实降级单眼"
                                            else -> "BD 3D MVC ($layoutLabel) · 真双眼全宽 SBS 零拷贝直出"
                                        }
                                    PVText(
                                        statusText,
                                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = PVColors.textTertiary,
                                        maxLines = 3,
                                    )
                                } else {
                                    ObsidianSectionHeader("3D 立体模式")
                                    val row1 = NON_MVC_STEREO_LAYOUT_OPTIONS.take(3) // 2D, 左右半宽, 左右全宽
                                    val row2 = NON_MVC_STEREO_LAYOUT_OPTIONS.drop(3) // 上下半高, 上下全高
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ObsidianSegmentedControl(
                                            options = row1.map { it.label },
                                            selectedIndex = row1.indexOfFirst { it.modeKey == p.mode },
                                            onSelect = { idx ->
                                                a.userSelectedStereoMode = true
                                                val nextMode = row1[idx].modeKey
                                                a.p =
                                                    a.p.copy(
                                                        mode = nextMode,
                                                        swap =
                                                            if (nextMode == "2D") false
                                                            else a.autoStereo.autoRightFirst,
                                                    )
                                                a.touch()
                                            },
                                        )
                                        ObsidianSegmentedControl(
                                            options = row2.map { it.label },
                                            selectedIndex = row2.indexOfFirst { it.modeKey == p.mode },
                                            onSelect = { idx ->
                                                a.userSelectedStereoMode = true
                                                val nextMode = row2[idx].modeKey
                                                a.p =
                                                    a.p.copy(
                                                        mode = nextMode,
                                                        swap = a.autoStereo.autoRightFirst,
                                                    )
                                                a.touch()
                                            },
                                        )
                                    }
                                    if (p.mode != "2D") {
                                        SettingToggleRow(
                                            title = "交换左右眼",
                                            checked = p.swap,
                                            subtitle =
                                                when {
                                                    p.swap && a.autoStereo.autoRightFirst ->
                                                        "已自动识别右眼优先 (RL) · 仅本次播放生效"
                                                    p.swap ->
                                                        "已临时反转左右眼（仅本次生效，重开自动恢复）"
                                                    else ->
                                                        "已自动按标准左眼优先 (LR) · 仅本次播放生效"
                                                },
                                        ) {
                                            a.p = a.p.copy(swap = it)
                                        }
                                        val dispVal = sanitizeStereoDisparity(p.stereoDisparity)
                                        val dispPct = kotlin.math.round(dispVal * 100f).toInt()
                                        val dispText =
                                            if (dispPct == 0) "默认 0"
                                            else "%+d%%".format(Locale.US, dispPct)
                                        SettingSliderRow(
                                            label = "3D 视差舒适度",
                                            valueText = dispText,
                                            value = dispVal,
                                            range = -MAX_SAFE_STEREO_DISPARITY..MAX_SAFE_STEREO_DISPARITY,
                                            resetLabel = if (dispPct != 0) "归零" else null,
                                            onReset = {
                                                a.p = a.p.copy(stereoDisparity = 0f)
                                                a.touch()
                                            },
                                        ) { v ->
                                            a.p = a.p.copy(stereoDisparity = sanitizeStereoDisparity(v))
                                            a.touch()
                                        }
                                    }
                                }

                                HairlineHorizontalDivider()
                            }

                            // 2B. Real-Time AI 2D-to-3D (only shown when enabled in top Settings & playing 2D video)
                            if (a.l.aiStereoFeatureEnabled && !isMvcDisc && !a.isMvc3d && p.mode == "2D") {
                                ObsidianSectionHeader("原生 2D 转 3D（Mono2Stereo）")
                                val live = a.aiStereoStats
                                val sub =
                                    when {
                                        p.aiStereoEnabled && live?.error != null -> live.error
                                        p.aiStereoEnabled && live != null && live.avgInferMs > 0f ->
                                            "${live.backendLabel} · ${live.activeWidth}×${live.activeHeight} · ${"%.1f".format(Locale.US, live.avgInferMs)} ms · ${"%.0f".format(Locale.US, live.depthFps)} FPS"
                                        p.aiStereoEnabled && live != null ->
                                            "${live.backendLabel} · ${live.activeWidth}×${live.activeHeight} · 正在处理首帧"
                                        p.aiStereoEnabled ->
                                            "正在初始化系统 Mono2Stereo 管线..."
                                        else ->
                                            "与 B3110 系统播放器同源的立体管线 · 支持 HDR 与羽化柔光 · 仅本次播放生效"
                                    }
                                SettingToggleRow(
                                    title = "开启实时 2D 转 3D",
                                    subtitle = sub,
                                    checked = p.aiStereoEnabled,
                                ) { on ->
                                    a.p = a.p.copy(aiStereoEnabled = on)
                                    a.touch()
                                }
                                if (p.aiStereoEnabled) {
                                    val modeIndex =
                                        when {
                                            p.aiStereoStrength < 0.36f -> 0
                                            p.aiStereoStrength < 0.72f -> 1
                                            else -> 2
                                        }
                                    ObsidianSegmentedControl(
                                        options = listOf("柔和", "标准", "强烈"),
                                        selectedIndex = modeIndex,
                                        onSelect = { idx ->
                                            a.p =
                                                a.p.copy(
                                                    aiStereoStrength =
                                                        when (idx) {
                                                            0 -> 0.20f
                                                            1 -> 0.50f
                                                            else -> 0.90f
                                                        },
                                                )
                                            a.touch()
                                        },
                                    )
                                }
                                HairlineHorizontalDivider()
                            }

                            // 3. Aspect Ratio & Auto-Crop (default OFF for pure zero-copy HDR)
                            ObsidianSectionHeader("画幅比例")
                            ObsidianSegmentedControl(
                                options = listOf("原始", "16 : 9", "2.39 : 1"),
                                selectedIndex = p.aspect.coerceIn(0, 2),
                                onSelect = { i -> a.p = a.p.copy(aspect = i) },
                            )
                            val autoCropOn = isAutoCropEnabledForMode(p, a.isMvc3d)
                            val cropActiveNow =
                                (a.detectedCropTop > 0.01f || a.detectedCropLeft > 0.01f) &&
                                    autoCropOn &&
                                    p.aspect == 0
                            val activeRatioLabel =
                                when {
                                    cropActiveNow -> {
                                        val effAspect =
                                            effectiveVideoAspect(
                                                a.ratio,
                                                0,
                                                p.mode,
                                                a.detectedCropTop,
                                                a.detectedCropBottom,
                                                a.detectedCropLeft,
                                                a.detectedCropRight,
                                            )
                                        "已稳定裁切至 %.2f : 1 有效画幅（零黑边）".format(Locale.US, effAspect)
                                    }
                                    a.isMvc3d && !autoCropOn ->
                                        "已临时关闭去黑边（仅本次播放生效）"
                                    a.isMvc3d ->
                                        "3D MVC 默认开启去黑边（支持 IMAX 变画幅自动回退）"
                                    autoCropOn ->
                                        "已临时开启去黑边（仅本次播放生效）"
                                    else ->
                                        "默认关闭以保持零拷贝直通 · 开启后仅本次生效"
                                }
                            SettingToggleRow(
                                title = "自动去除视频黑边",
                                subtitle = activeRatioLabel,
                                checked = autoCropOn,
                            ) { on ->
                                a.p =
                                    if (a.isMvc3d) a.p.copy(mvcAutoCrop = if (on) 0 else 1)
                                    else a.p.copy(autoCrop = if (on) 0 else 1)
                                a.touch()
                            }

                            HairlineHorizontalDivider()

                            // 4. Screen Optical Effects & Corner Radius
                            val activeScene = a.resolvedScene
                            ObsidianSectionHeader("银幕光效与圆角")
                            if (activeScene.ownsScreenGeometry) {
                                PVText(
                                    "影厅模式下已自动锁定直角无羽化银幕，退出影厅后自动恢复原设置",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = PVColors.textTertiary,
                                    maxLines = 2,
                                )
                            } else {
                                ObsidianSegmentedControl(
                                    options = listOf("虚化关闭", "轻微虚化", "柔和虚化"),
                                    selectedIndex = p.feather.coerceIn(0, 2),
                                    onSelect = { i ->
                                        a.p = a.p.copy(feather = i)
                                        a.touch()
                                    },
                                )
                                SettingToggleRow(
                                    title = "动态外沿柔光",
                                    subtitle = "随画面四边主色泛出璀璨空间流光",
                                    checked = p.glowEnabled,
                                ) { on ->
                                    val cur = a.p
                                    a.p =
                                        cur.copy(
                                            glowEnabled = on,
                                            glow =
                                                if (on && cur.glow < 0.05f) 0.72f
                                                else cur.glow,
                                        )
                                    a.touch()
                                }
                                if (p.glowEnabled) {
                                    slide("柔光强度", p.glow.coerceIn(0.05f, 1f), 0.05f..1f) {
                                        a.p.copy(glow = it)
                                    }
                                }
                                ObsidianSegmentedControl(
                                    options = listOf("标准圆角", "紧致圆角", "大圆角", "直角"),
                                    selectedIndex = p.corner.coerceIn(0, SQUARE_CORNER_LEVEL),
                                    onSelect = { i ->
                                        a.p = a.p.copy(corner = i)
                                        a.touch()
                                    },
                                )
                                if (a.isMvc3d && p.corner == SQUARE_CORNER_LEVEL && p.feather > 0) {
                                    PVText(
                                        "3D MVC 直角模式暂时关闭边缘虚化，切回圆角后恢复",
                                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                        color = PVColors.textTertiary,
                                    )
                                }
                            }

                            HairlineHorizontalDivider()

                            // 5. Spatial Scene / Environment (synced with bottom Scene popover via CinemaScenePlugin SPI)
                            ObsidianSectionHeader("空间场景")
                            var rememberedDim by remember {
                                mutableFloatStateOf(if (p.envDim > 0.05f) p.envDim else 0.60f)
                            }
                            if (p.envDim > 0.05f) rememberedDim = p.envDim.coerceIn(0.10f, 0.90f)
                            a.l.sceneRegistryRevision
                            val scenes = CinemaSceneRegistry.default.listForSurface(p.native)
                            if (scenes.size <= 4) {
                                ObsidianSegmentedControl(
                                    options = scenes.map { it.metadata.title },
                                    selectedIndex = scenes.indexOfFirst { it.id == activeScene.sceneId }.coerceAtLeast(0),
                                    onSelect = { idx ->
                                        scenes.getOrNull(idx)?.let { chosen ->
                                            a.selectScene(chosen.id, rememberedDim)
                                        }
                                    },
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    scenes.chunked(3).forEach { chunk ->
                                        val selectedIdx = chunk.indexOfFirst { it.id == activeScene.sceneId }
                                        ObsidianSegmentedControl(
                                            options = chunk.map { it.metadata.title },
                                            selectedIndex = selectedIdx,
                                            onSelect = { idx ->
                                                chunk.getOrNull(idx)?.let { chosen ->
                                                    a.selectScene(chosen.id, rememberedDim)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                            RenderDeclarativeSceneControls(
                                a = a,
                                resolved = activeScene,
                                inPopover = false,
                            )
                            val matchedDirector = a.activeDirectorMatch
                            SettingToggleRow(
                                title = "随片动态切换影厅",
                                subtitle =
                                    when {
                                        matchedDirector != null && a.directorUserOverrode ->
                                            "已匹配「${matchedDirector.spec.name}」· 当前会话已手动接管"
                                        matchedDirector != null && p.sceneDirectorEnabled ->
                                            "已启用导演轨：${matchedDirector.spec.name}（${matchedDirector.matchedBy}）"
                                        a.l.installedDirectors.isNotEmpty() ->
                                            "已装 ${a.l.installedDirectors.size} 条导演轨，按影片与时间轴自动切厅"
                                        else -> "在「插件管理 → 导演轨」导入 .pvdirector.json 后生效"
                                    },
                                checked = p.sceneDirectorEnabled,
                            ) { enabled ->
                                a.setSceneDirectorEnabled(enabled)
                            }
                            if (matchedDirector != null && a.directorUserOverrode && p.sceneDirectorEnabled) {
                                Pill("恢复本片导演轨自动切厅", icons.Refresh, compact = true) {
                                    a.resumeSceneDirectorAuto()
                                }
                            }

                            if (!activeScene.ownsScreenGeometry) {
                                HairlineHorizontalDivider()

                                // 6. Screen Size Presets
                                ObsidianSectionHeader("银幕尺寸预设")
                                val screenPresets = listOf(1280 to "标准", 1600 to "宽幕", 2048 to "巨幕")
                                val savedScreen = a.l.screenWidthDp
                                val matchedPresetIdx =
                                    screenPresets.indexOfFirst { kotlin.math.abs(it.first - savedScreen) <= 16 }
                                ObsidianSegmentedControl(
                                    options = screenPresets.map { (w, lbl) -> "$lbl $w" },
                                    selectedIndex = matchedPresetIdx,
                                    onSelect = { idx ->
                                        val w = screenPresets[idx].first
                                        a.l.setScreenWidthPreset(w)
                                        a.touch()
                                    },
                                )
                                PVText(
                                    if (matchedPresetIdx >= 0) "已记忆 · 支持自由拖拽缩放并自动适配比例"
                                    else "自定义宽度 $savedScreen dp（已记忆，跨视频自动适配）",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = PVColors.textTertiary,
                                    maxLines = 1,
                                )
                            }
                        }

                        "字幕",
                        "音轨" -> {
                            val text = a.panel == "字幕"
                            if (!text && t.source.kind == Kind.BILI && t.audioOptions.isNotEmpty()) {
                                ObsidianSectionHeader("B 站高品音质（Hi-Res / 杜比 / AAC）")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    t.audioOptions.forEach { opt ->
                                        ObsidianOptionRow(
                                            title = opt.label,
                                            subtitle = opt.detail.ifBlank { null },
                                            selected = opt.id == t.selectedAudioId,
                                        ) {
                                            a.switchBiliAudio(opt)
                                        }
                                    }
                                }
                            } else {
                            ObsidianSectionHeader(
                                if (a.isMvc3d) {
                                    if (text) "原盘 PGS 字幕" else "原盘音轨"
                                } else {
                                    if (text) "字幕轨道" else "音频轨道"
                                }
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (a.isMvc3d) {
                                    val discTracks =
                                        if (text) t.title?.pgsTracks.orEmpty()
                                        else t.title?.audioTracks.orEmpty()
                                    if (text) {
                                        ObsidianOptionRow("关闭字幕", selected = p.text == "off") {
                                            a.selectMvcPgs(null)
                                        }
                                    }
                                    if (discTracks.isEmpty()) {
                                        PVText(
                                            if (text) "当前原盘标题无 PGS 图形字幕" else "使用默认原盘音轨",
                                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                            color = PVColors.textTertiary,
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                    }
                                    discTracks.forEach { tr ->
                                        val isSel =
                                            if (text) p.text != "off" && a.mvcPgsPid == tr.pid
                                            else a.mvcAudioPid == tr.pid
                                        ObsidianOptionRow(
                                            title = tr.label,
                                            subtitle = "PID 0x%04x".format(tr.pid),
                                            selected = isSel,
                                        ) {
                                            if (text) a.selectMvcPgs(tr) else a.selectMvcAudio(tr)
                                        }
                                    }
                                } else {
                                    val items =
                                        tracks(a.groups).filter {
                                            it.group.type ==
                                                if (text) C.TRACK_TYPE_TEXT else C.TRACK_TYPE_AUDIO
                                        }
                                    if (text) {
                                        ObsidianOptionRow("关闭字幕", selected = p.text == "off") {
                                            a.p = p.copy(text = "off")
                                            a.exo?.let {
                                                it.trackSelectionParameters =
                                                    it.trackSelectionParameters
                                                        .buildUpon()
                                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                                        .build()
                                            }
                                        }
                                    }
                                    if (items.isEmpty()) {
                                        PVText(
                                            when {
                                                !text -> "使用默认音轨"
                                                t.source.kind == Kind.BILI ->
                                                    "当前视频暂无自带外挂字幕（AI 字幕需登录 B 站账号）"
                                                else -> "当前片源无可选内嵌/外挂字幕"
                                            },
                                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                            color = PVColors.textTertiary,
                                            maxLines = 2,
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                    }
                                    items.forEach { track ->
                                        ObsidianOptionRow(
                                            title = track.label,
                                            selected = track.group.isTrackSelected(track.idx),
                                        ) {
                                            a.p =
                                                if (text) p.copy(text = track.id)
                                                else p.copy(audio = track.id)
                                            a.exo?.let { track.choose(it) }
                                        }
                                    }
                                }
                            }
                            }

                            HairlineHorizontalDivider()

                            if (text) {
                                val isStereo3d = a.isMvc3d || p.mode != "2D"
                                if (!a.isMvc3d && t.source.kind != Kind.BILI) {
                                    SettingToggleRow(
                                        title = "ASS 特效排版 (libass)",
                                        subtitle = "当前状态：${a.assEngineDiag}",
                                        checked = p.assRichRender,
                                    ) { on ->
                                        a.p = a.p.copy(assRichRender = on)
                                        a.touch()
                                    }
                                }
                                ObsidianSectionHeader(if (isStereo3d) "排版与空间景深" else "字幕排版")
                                slide("HDR 亮度", p.dim, 0.4f..1f) { a.p.copy(dim = it) }
                                slide("字号", p.size, 18f..52f, "sp") { a.p.copy(size = it) }
                                slide("垂直高度", p.height, 0f..0.7f) { a.p.copy(height = it) }
                                SettingSliderRow(
                                    label = "时间同步",
                                    valueText = "%.2fs".format(p.delay),
                                    value = p.delay,
                                    range = -5f..5f,
                                    resetLabel = if (kotlin.math.abs(p.delay) >= 0.05f) "归零" else null,
                                    onReset = {
                                        a.p = a.p.copy(delay = 0f)
                                        a.touch()
                                    },
                                ) { v ->
                                    a.p = a.p.copy(delay = v)
                                    a.touch()
                                }
                                if (isStereo3d) {
                                    slide("3D 字幕前置景深", p.depth, 0f..48f, "dp") { a.p.copy(depth = it) }
                                }
                                if (t.source.kind != Kind.BILI) {
                                    slide("PGS 不透明度", p.opacity) { a.p.copy(opacity = it) }
                                }
                                ObsidianSectionHeader("字幕配色")
                                ObsidianSegmentedControl(
                                    options = listOf("纯白", "暖黄", "冰蓝"),
                                    selectedIndex = p.color.coerceIn(0, 2),
                                    onSelect = { i -> a.p = a.p.copy(color = i) },
                                )
                                SettingToggleRow("文字描边", p.outline) { a.p = a.p.copy(outline = it) }
                                SettingToggleRow("半透明底框", p.bg) { a.p = a.p.copy(bg = it) }
                            } else {
                                ObsidianSectionHeader("空间音频")
                                val spatialPrefs = listOf(0, 1, 3, 2)
                                val selectedSpatialIdx = spatialPrefs.indexOf(p.spatial).coerceAtLeast(0)
                                ObsidianSegmentedControl(
                                    options = listOf("自动", "跟随银幕", "环绕声场", "关闭"),
                                    selectedIndex = selectedSpatialIdx,
                                    onSelect = { i ->
                                        a.p = a.p.copy(spatial = spatialPrefs.getOrElse(i) { 0 })
                                    },
                                )
                                PVText(
                                    "当前生效：${if (a.isMvc3d) a.mvcSpatialDiag else a.spatialDiag}",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = PVColors.textTertiary,
                                    maxLines = 1,
                                )
                            }
                        }

                        "选集" -> {
                            ObsidianSectionHeader("本季剧集 (${t.episodeQueue.size} 集)")
                            SettingToggleRow(
                                title = "播完自动连播下一集",
                                subtitle = "保留当前倍速并自动进入下一集",
                                checked = p.autoPlayNext,
                            ) { on ->
                                a.p = a.p.copy(autoPlayNext = on)
                                a.touch()
                            }
                            HairlineHorizontalDivider()
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                t.episodeQueue.forEach { ep ->
                                    ObsidianOptionRow(
                                        title = ep.name,
                                        subtitle =
                                            listOf(
                                                ep.subtitle,
                                                if (ep.duration > 0L) clock(ep.duration) else "",
                                            ).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { null },
                                        selected = ep.id == t.item.id,
                                    ) {
                                        if (ep.id != t.item.id) a.switchEpisode(ep)
                                    }
                                }
                            }
                        }

                        "章节" -> {
                            if (t.titles.isNotEmpty()) {
                                ObsidianSectionHeader("原盘标题")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    t.titles.forEach { title ->
                                        val tag = if (title.stereo) " · 3D MVC" else ""
                                        ObsidianOptionRow(
                                            title = "标题 ${title.id}$tag",
                                            leading = clock(title.duration),
                                            selected = title == t.title,
                                        ) {
                                            a.l.start = null
                                            a.l.select(t, title)
                                        }
                                    }
                                }
                                HairlineHorizontalDivider()
                            }
                            ObsidianSectionHeader("章节列表")
                            val chs = t.title?.chapters ?: t.item.chapters
                            if (chs.isEmpty()) {
                                PVText(
                                    "暂无章节信息",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                    color = PVColors.textTertiary,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    chs.forEachIndexed { idx, c ->
                                        ObsidianOptionRow(
                                            title = c.name,
                                            leading = clock(c.at),
                                        ) {
                                            a.seekChapter(idx, c.at)
                                        }
                                    }
                                }
                            }
                        }

                        "弹幕" -> {
                            val dmMode = DanmakuDisplayMode.fromPref(p.dmMode)
                            ObsidianSectionHeader("弹幕显示")
                            SettingToggleRow("开启弹幕", p.dm) {
                                a.p = a.p.copy(dm = it)
                                if (
                                    it &&
                                        dmMode != DanmakuDisplayMode.OVERLAY &&
                                        (t.source.kind == Kind.BILI || (t.source.kind == Kind.PLUGIN && t.isLive && a.pluginCapabilities.liveChat))
                                ) {
                                    a.leftPanel = "弹幕流"
                                }
                            }
                            ObsidianSectionHeader("显示模式")
                            ObsidianSegmentedControl(
                                options = DanmakuDisplayMode.entries.map { it.label },
                                selectedIndex = dmMode.prefValue.coerceIn(0, 2),
                                onSelect = { idx ->
                                    a.setDanmakuMode(DanmakuDisplayMode.fromPref(idx))
                                },
                            )
                            val singleRowAboveStage =
                                a.resolvedScene.ownsScreenGeometry &&
                                    a.resolvedScene.plugin.metadata.prefersSingleRowAboveDanmaku
                            if (dmMode != DanmakuDisplayMode.SIDEBAR) {
                                val dmPos = DanmakuPosition.fromPref(p.dmPosition)
                                ObsidianSectionHeader("弹幕位置")
                                ObsidianSegmentedControl(
                                    options = DanmakuPosition.entries.map { it.label },
                                    selectedIndex = dmPos.prefValue.coerceIn(0, 1),
                                    onSelect = { idx ->
                                        a.p = a.p.copy(dmPosition = idx)
                                        a.touch()
                                    },
                                )
                                PVText(
                                    when {
                                        dmPos == DanmakuPosition.ABOVE_SCREEN && singleRowAboveStage ->
                                            "巨幕影厅已自动微调顶部净空，以精简单行悬浮在银幕正上方"
                                        dmPos == DanmakuPosition.ABOVE_SCREEN ->
                                            "独立悬浮在银幕正上方，完全不遮挡视频画面"
                                        else -> "贴合视频画面平面播放，可按需调节下方立体景深"
                                    },
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                    color = PVColors.textTertiary,
                                    maxLines = 2,
                                )
                            }
                            HairlineHorizontalDivider()
                            val isAboveScreen =
                                dmMode != DanmakuDisplayMode.SIDEBAR &&
                                    DanmakuPosition.fromPref(p.dmPosition) == DanmakuPosition.ABOVE_SCREEN
                            if (dmMode != DanmakuDisplayMode.SIDEBAR) {
                                ObsidianSectionHeader("空间与布局")
                                if (isAboveScreen) {
                                    val rows = computeAboveScreenDanmakuRowCount(p.area)
                                    SettingSliderRow(
                                        label =
                                            when {
                                                singleRowAboveStage -> "上方行数（透视）"
                                                a.resolvedScene.ownsScreenGeometry -> "上方行数上限"
                                                else -> "上方行数"
                                            },
                                        valueText = if (singleRowAboveStage) "1 行 · 影厅" else "$rows 行",
                                        value = p.area.coerceIn(0.2f, 1f),
                                        range = 0.2f..1f,
                                    ) { v ->
                                        a.p = a.p.copy(area = v.coerceIn(0.2f, 1f))
                                        a.touch()
                                    }
                                    if (singleRowAboveStage) {
                                        PVText(
                                            "当前巨幕影厅固定精简单行（退出影厅恢复 $rows 行）",
                                            style = PicoTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                            color = PVColors.textTertiary,
                                            maxLines = 2,
                                        )
                                    }
                                } else {
                                    slide("显示区域", p.area, 0.2f..1f) { a.p.copy(area = it) }
                                }
                                val dmDepthDp = resolveDanmakuZOffsetDp(p.dmDepth)
                                val dmDepthInt = kotlin.math.round(dmDepthDp).toInt()
                                SettingSliderRow(
                                    label = "弹幕景深",
                                    valueText = if (dmDepthInt == 0) "贴合画面" else "$dmDepthInt dp",
                                    value = dmDepthDp,
                                    range = 0f..24f,
                                    resetLabel = if (dmDepthInt > 0) "归零" else null,
                                    onReset = {
                                        a.p = a.p.copy(dmDepth = 0f)
                                        a.touch()
                                    },
                                ) { v ->
                                    a.p = a.p.copy(dmDepth = resolveDanmakuZOffsetDp(v))
                                    a.touch()
                                }
                                if (isAboveScreen) {
                                    val dmTiltDeg = resolveDanmakuTiltDeg(p.dmTilt)
                                    val dmTiltInt = kotlin.math.round(dmTiltDeg).toInt()
                                    SettingSliderRow(
                                        label = "上方倾角",
                                        valueText = if (dmTiltInt == 0) "竖直" else "${dmTiltInt}°",
                                        value = dmTiltDeg,
                                        range = 0f..35f,
                                        resetLabel = if (dmTiltInt > 0) "归零" else null,
                                        onReset = {
                                            a.p = a.p.copy(dmTilt = 0f)
                                            a.touch()
                                        },
                                    ) { v ->
                                        a.p = a.p.copy(dmTilt = resolveDanmakuTiltDeg(v))
                                        a.touch()
                                    }
                                }
                                HairlineHorizontalDivider()
                            }
                            ObsidianSectionHeader("外观与速度")
                            slide("不透明度", p.dmAlpha) { a.p.copy(dmAlpha = it) }
                            slide("字号缩放", p.dmScale.coerceIn(0.7f, 1.4f), 0.7f..1.4f, "×") {
                                a.p.copy(dmScale = it)
                            }
                            slide("滚动速度", p.speed, 0.5f..2f, "×") { a.p.copy(speed = it) }
                            slide("弹幕亮度", p.dmDim, 0.4f..1f) { a.p.copy(dmDim = it) }
                        }

                        else -> {
                            val st = a.mvcStats
                            if (a.isMvc3d) {
                                val layoutName =
                                    when (st?.layout) {
                                        MvcStreamLayout.SSIF_INTERLEAVED -> "SSIF"
                                        MvcStreamLayout.DUAL_M2TS -> "Dual-M2TS"
                                        MvcStreamLayout.BASE_ONLY_2D -> "缺失依赖视图"
                                        else -> t.title?.mvcLayout?.ifBlank { "SSIF" } ?: "SSIF"
                                    }
                                val trueStereo =
                                    st != null &&
                                        st.is3d &&
                                        st.lastFrameWasTrueStereo &&
                                        st.missingDependentFrames == 0L &&
                                        st.layout != MvcStreamLayout.BASE_ONLY_2D

                                ObsidianSectionHeader("立体与渲染管线")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DiagnosticRow("原盘管线", "BD 3D MVC ($layoutName)", accent = true)
                                    DiagnosticRow("片源信息", a.info)
                                    DiagnosticRow(
                                        "立体输出",
                                        if (st == null) "正在建立 GPU 全宽 SBS…"
                                        else if (trueStereo)
                                            "真双眼 FSBS (GPU) · ${st.sbsWidth}×${st.sbsHeight}"
                                        else "依赖视图缺失 · 降级单眼 (${st.width}×${st.height})",
                                    )
                                    if (st != null) {
                                        val effRight = st.baseViewIsRightEye xor st.swapEyes
                                        DiagnosticRow(
                                            "眼序映射",
                                            (if (effRight) "右眼基础 / 左眼依赖" else "左眼基础 / 右眼依赖") +
                                                if (st.swapEyes) " · 临时反转" else "",
                                        )
                                        val safeDisp = sanitizeStereoDisparity(p.stereoDisparity)
                                        DiagnosticRow(
                                            "立体显示",
                                            if (safeDisp == 0f) "STEREO · 视差 0"
                                            else "STEREO · 视差 %+.2f".format(Locale.US, safeDisp),
                                        )
                                        DiagnosticRow(
                                            "实时帧率",
                                            if (st.realtimeFps >= 0.1)
                                                "%.1f fps · 渲染 %d · 丢帧 %d"
                                                    .format(st.realtimeFps, st.renderedPairs, st.droppedPairs)
                                            else
                                                "待播/暂停 · 渲染 %d · 丢帧 %d"
                                                    .format(st.renderedPairs, st.droppedPairs),
                                            accent = st.realtimeFps >= 20.0,
                                        )
                                        DiagnosticRow(
                                            "缓冲队列",
                                            "AU ${st.auQueueDepth}/48 · 帧池 ${st.readyFrameQueueDepth}/6 · 音频 ${st.audioQueueDepth}",
                                        )
                                        val net = a.mvcNetworkDiag
                                        DiagnosticRow(
                                            "实时网速",
                                            if (a.isLocalPlayback) "本地直读"
                                            else formatSpeed(net?.bytesPerSec ?: a.speedBps),
                                            accent = !a.isLocalPlayback && (net?.bytesPerSec ?: a.speedBps) >= 1024L * 1024L,
                                        )
                                        DiagnosticRow(
                                            "I/O 预读",
                                            if (net != null) {
                                                val cachedMib = net.cachedBytes / (1024.0 * 1024.0)
                                                val capMib = net.capacityBytes / (1024.0 * 1024.0)
                                                val hitPct = (net.hitRate * 100f).toInt().coerceIn(0, 100)
                                                val tag = if (net.redirectCached) " · 直链" else ""
                                                "%.1f/%.0f MiB · 命中 %d%%%s".format(cachedMib, capMib, hitPct, tag)
                                            } else {
                                                "本地随机直读 (POSIX pread)"
                                            },
                                        )
                                        DiagnosticRow(
                                            "完整性校验",
                                            "缺眼 ${st.missingDependentFrames} · POC 错配 ${st.pocMismatchCount} · 错帧 ${st.decodeErrors}",
                                        )
                                        DiagnosticRow(
                                            "解码 / 上传 / 渲染",
                                            "%.2f / %.2f / %.2f ms"
                                                .format(
                                                    Locale.US,
                                                    st.avgDecodePairMs,
                                                    st.avgGpuUploadMs,
                                                    st.avgRenderMs,
                                                ),
                                        )
                                        DiagnosticRow(
                                            "音轨 / 字幕包",
                                            "音频 ${st.audioPacketsExtracted} 包 · PGS ${st.pgsPacketsExtracted} 段",
                                        )
                                    }
                                }

                                HairlineHorizontalDivider()

                                ObsidianSectionHeader("解码与空间音频")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    DiagnosticRow("视频解码", a.vd)
                                    DiagnosticRow("音频解码", a.ad)
                                    DiagnosticRow("音频输出", a.pcm)
                                    DiagnosticRow("空间音频", a.mvcSpatialDiag)
                                    DiagnosticRow(
                                        "沉浸环境",
                                        formatCinemaEnvDiag(a.scenePrefs, CinemaEnvironmentState.activeStageKind, a.resolvedScene),
                                        accent = a.scenePrefs.pureBlack,
                                    )
                                }
                            } else {
                                ObsidianSectionHeader("播放管线")
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (t.source.kind == Kind.BILI) {
                                        t.activeVideoOption?.let { vOpt ->
                                            val br =
                                                if (vOpt.bandwidth >= 1_000_000L)
                                                    String.format(Locale.US, "%.1f Mbps", vOpt.bandwidth / 1_000_000.0)
                                                else if (vOpt.bandwidth >= 1_000L) "${vOpt.bandwidth / 1_000L} kbps"
                                                else ""
                                            DiagnosticRow(
                                                "B 站画质",
                                                listOf(vOpt.label, vOpt.codecLabel, br)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" · "),
                                                accent = vOpt.qn >= 116,
                                            )
                                        }
                                        t.activeAudioOption?.let { aOpt ->
                                            DiagnosticRow(
                                                "B 站音质",
                                                listOf(aOpt.label, aOpt.detail)
                                                    .filter { it.isNotBlank() }
                                                    .joinToString(" · "),
                                                accent = aOpt.id in listOf(30250, 30251),
                                            )
                                        }
                                    }
                                    DiagnosticRow("片源信息", a.info)
                                    val activeItag =
                                        if (t.source.kind == Kind.PLUGIN) {
                                            t.pluginPlayback?.sabr?.selectedVideoItag?.takeIf { it > 0 }
                                                ?: t.selectedVideoQn
                                        } else 0
                                    DiagnosticRow(
                                        "视频格式",
                                        formatVideoFormatDiagnostic(
                                            codecs = a.activeVideoCodecs,
                                            mimeType = a.activeVideoMime,
                                            itag = activeItag,
                                            fps = a.sourceFps,
                                        ),
                                    )
                                    DiagnosticRow(
                                        "视频码率",
                                        formatVideoBitrateDiagnostic(
                                            videoBitrateBps = a.activeVideoBitrateBps,
                                            audioBitrateBps = a.activeAudioBitrateBps,
                                        ),
                                        accent = a.activeVideoBitrateBps >= 10_000_000L,
                                    )
                                    DiagnosticRow(
                                        "HDR 色调映射",
                                        a.toneMapDecision.pipelineLabel,
                                        accent = a.toneMapDecision.useGpuToneMap,
                                    )
                                    DiagnosticRow(
                                        "实时网速",
                                        if (a.isLocalPlayback) "本地直读" else formatSpeed(a.speedBps),
                                        accent = !a.isLocalPlayback && a.speedBps >= 1024L * 1024L,
                                    )
                                    DiagnosticRow(
                                        "渲染管线",
                                        formatRenderPipelineDiagnostic(
                                            isNativeSurface = p.native,
                                            stereoModeLabel = stereoModeDisplayLabel(p.mode),
                                            eyesSurfaceFormatLabel = a.eyesSurfaceFormat?.label,
                                            pureBlackZeroCopyFeather = a.scenePrefs.pureBlack && p.feather > 0 && a.hdrColor.isHdr,
                                        ),
                                    )
                                    DiagnosticRow(
                                        "视频解码",
                                        formatVideoDecoderDiagnostic(a.vd, a.vdHardwareAccelerated),
                                        accent = a.vdHardwareAccelerated == true,
                                    )
                                    DiagnosticRow(
                                        "累计丢帧",
                                        "${a.droppedVideoFrames} 帧",
                                        accent = a.droppedVideoFrames > 0L,
                                    )
                                    DiagnosticRow("音频解码", a.ad)
                                    DiagnosticRow("音频输出", a.pcm)
                                    DiagnosticRow("空间音频", a.spatialDiag)
                                    DiagnosticRow(
                                        "沉浸环境",
                                        formatCinemaEnvDiag(a.scenePrefs, CinemaEnvironmentState.activeStageKind, a.resolvedScene),
                                        accent = a.scenePrefs.pureBlack,
                                    )
                                    t.title?.let { DiagnosticRow("原盘轨道", it.tracks) }
                                }
                            }

                            HairlineHorizontalDivider()

                            PVText(
                                if (a.isMvc3d)
                                    "全部指标实时采样自 PureMvc 原生引擎，依赖视图异常将如实标示降级"
                                else "HDR / DV 最终输出与空间声道路由以真机实测为准",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = PVColors.textMuted,
                                maxLines = 2,
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

/**
 * Pure JVM formatter for the live cinema bottom bar metadata line beside the red `LIVE` badge:
 * - Bilibili live rooms store bare viewer counts in `subtitle`, so append `"人看过"`.
 * - Dynamic JS plugins (e.g. YouTube Live) and other non-Bilibili live sources already format
 *   descriptive subtitles (`"Channel · 632人正在观看 · 直播中"`), so avoid duplicating `authorName`
 *   or appending a Bilibili-only `"人看过"` suffix.
 */
internal fun formatLiveControlMeta(
    sourceKind: Kind,
    authorName: String,
    areaName: String,
    subtitle: String,
): String {
    val parts =
        if (sourceKind == Kind.BILI) {
            listOf(
                authorName,
                areaName,
                subtitle.takeIf { it.isNotBlank() }?.let { "${it}人看过" },
            )
        } else {
            val cleanSub = subtitle.trim()
            val cleanAuthor = authorName.trim()
            listOf(
                cleanAuthor.takeIf { it.isNotBlank() && !cleanSub.contains(it, ignoreCase = true) },
                cleanSub.ifBlank { areaName.trim() },
            )
        }
    return parts.filterNotNull().map { it.trim() }.filter { it.isNotBlank() }.joinToString("  ·  ")
}
