package dev.njzy.purevideo.ui

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SortAsUIElementComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.TextureCreateOption
import com.pico.spatial.core.ecs.resource.TextureEncoding
import com.pico.spatial.core.ecs.resource.TextureMipmapMode
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.DisplayMode
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.layout.DepthAlignment
import com.pico.spatial.ui.foundation.layout.alignDepth
import com.pico.spatial.ui.foundation.layout.depth
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SQUARE_CORNER_LEVEL
import dev.njzy.purevideo.core.model.sanitizeStereoDisparity
import dev.njzy.purevideo.core.scene.ResolvedCinemaSceneState
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.Eyes
import dev.njzy.purevideo.player.EyesSurfaceFormat
import dev.njzy.purevideo.player.HdrColorInfo
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.ToneMapDecision
import dev.njzy.purevideo.player.computeVideoTrimMarginRect
import dev.njzy.purevideo.player.resolveEyesSurfaceSize
import dev.njzy.purevideo.player.shouldBypassEyesForHdrPassthrough
import dev.njzy.purevideo.player.shouldUseDolbyVisionFp16
import dev.njzy.purevideo.player.shouldUseDolbyVisionScrgbLinear
import dev.njzy.purevideo.player.shouldUsePureBlackZeroCopyVignette
import dev.njzy.purevideo.player.stereo.AiStereoLiveStats
import dev.njzy.purevideo.player.stereo.AiStereoProcessor
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class Output(val surface: Surface, val entity: Entity?)

/** Unified pointer gesture bridge connecting Screen.kt to Session's state machine. */
interface ScreenGestureHandler {
    fun onDown(pointerId: Long, channel: GestureInputChannel, nowMs: Long)
    fun onMove(pointerId: Long, nowMs: Long, dxDp: Float, upwardDp: Float)
    fun onUp(pointerId: Long, nowMs: Long)
    fun onCancel(pointerId: Long?, nowMs: Long, showInterruptToast: Boolean = true)
    fun onAccessibilityTap()
    fun shouldConsumeMove(): Boolean = false
}

/**
 * Single unified Compose `pointerInput` gesture recognizer shared by `SpatialView` and `p.native`.
 *
 * Mirrors `SpatialTimelineRail`'s proven B3110 window-local coordinate pipeline:
 * - Captures `awaitFirstDown(requireUnconsumed = false)` and consumes `down` immediately so parent
 *   or system containers cannot steal drags.
 * - Strictly ignores hover `Enter`/`Exit` and unrelated second-hand/gaze pointer events so holding
 *   a pinch never gets spuriously cancelled.
 * - Uses window-local `change.position` (px -> dp) so horizontal drag and upward cancel stay
 *   aligned to the viewer's screen plane regardless of room facing or reclined posture.
 */
internal fun Modifier.spatialScreenGestures(
    key1: Any?,
    key2: Any?,
    channel: GestureInputChannel,
    gestureHandlerState: State<ScreenGestureHandler?>,
    screenTapState: State<() -> Unit>,
): Modifier =
    this.pointerInput(key1, key2) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pid = down.id.value
            down.consume()
            val tracker = SpatialPointerCoordinateTracker()
            tracker.begin(
                viewXPx = down.position.x,
                viewYPx = down.position.y,
                density = density,
                preferDevicePose = false,
            )
            var finished = false
            try {
                gestureHandlerState.value?.onDown(
                    pid,
                    channel,
                    SystemClock.elapsedRealtime(),
                )
                while (true) {
                    val ev = awaitPointerEvent()
                    val nowMs = SystemClock.elapsedRealtime()
                    val ch = ev.changes.firstOrNull { it.id == down.id }
                    when (
                        classifyScreenPointerFrame(
                            isEnterOrExit =
                                ev.type == PointerEventType.Enter ||
                                    ev.type == PointerEventType.Exit,
                            isReleaseEvent = ev.type == PointerEventType.Release,
                            trackedPointerPresent = ch != null,
                            trackedPointerPressed = ch?.pressed == true,
                            trackedPointerConsumed = ch?.isConsumed == true,
                            anyPointerPressed = ev.changes.any { it.pressed },
                        )
                    ) {
                        ScreenPointerFrameAction.IGNORE -> continue
                        ScreenPointerFrameAction.END_MISSING_RELEASE -> {
                            finished = true
                            gestureHandlerState.value?.onCancel(
                                pid,
                                nowMs,
                                showInterruptToast = false,
                            )
                            break
                        }
                        ScreenPointerFrameAction.CANCEL -> {
                            finished = true
                            gestureHandlerState.value?.onCancel(
                                pid,
                                nowMs,
                                showInterruptToast = true,
                            )
                            break
                        }
                        ScreenPointerFrameAction.UP -> {
                            ch!!.consume()
                            finished = true
                            val handler = gestureHandlerState.value
                            if (handler != null) {
                                handler.onUp(pid, nowMs)
                            } else {
                                screenTapState.value.invoke()
                            }
                            break
                        }
                        ScreenPointerFrameAction.MOVE -> {
                            val active = ch!!
                            val delta = tracker.computeDelta(active.position.x, active.position.y)
                            val handler = gestureHandlerState.value
                            handler?.onMove(pid, nowMs, delta.dxDp, delta.upwardDp)
                            val shouldConsume =
                                handler?.shouldConsumeMove() == true ||
                                    abs(delta.dxDp) >= 6f ||
                                    abs(delta.upwardDp) >= 6f
                            if (shouldConsume) {
                                active.consume()
                            }
                        }
                    }
                }
            } finally {
                tracker.reset()
                if (!finished) {
                    gestureHandlerState.value?.onCancel(
                        pid,
                        SystemClock.elapsedRealtime(),
                        showInterruptToast = true,
                    )
                }
            }
        }
    }

/**
 * Determines whether the 3D `VideoMaterial` uses `BlendingMode.TRANSPARENT` + `depthWrite = false`.
 *
 * For 3D MVC (`isMvc3d == true`), we ALWAYS keep `BlendingMode.TRANSPARENT` fixed: PureMvc's native
 * GLES3 shader outputs `alpha = 1.0` when `uFeather == 0` and modulates alpha live via uniform when
 * feathering is enabled. Keeping `transparentVideo` invariant under 3D MVC makes toggling edge
 * feathering a 0 ms instant uniform switch with ZERO Surface/VideoMaterial/engine rebuild!
 */
fun shouldUseTransparentVideoMaterial(
    isMvc3d: Boolean,
    featherActive: Boolean,
    usePureBlackZeroCopyVignette: Boolean,
): Boolean = isMvc3d || (featherActive && !usePureBlackZeroCopyVignette)

/**
 * Computes the physical 3D corner radius (meters) for `MeshResource.createVideoPanel`.
 *
 * Never drops corner radius to 0f when edge feathering is active: because the feathered SDF outer
 * zero-alpha contour has normalized corner radius `r = max(cornerNorm, featherNorm * 1.15)` (in
 * height units), clamping the mesh corner radius to `<= 0.92 * r * heightMeter` guarantees ZERO
 * clipping of any semi-transparent pixel while keeping the 3D panel geometry genuinely rounded at
 * all four corners (preventing ugly 90° corners from ever showing).
 */
fun computeVideoPanelCornerRadiusMeter(
    widthMeter: Float,
    heightMeter: Float,
    rawCornerMeter: Float,
    featherNorm: Float,
    cornerNorm: Float,
): Float {
    val safeW = widthMeter.coerceAtLeast(0.05f)
    val safeH = heightMeter.coerceAtLeast(0.05f)
    val baseCap = minOf(safeW, safeH) * 0.12f
    val clamped = rawCornerMeter.coerceIn(0f, baseCap)
    if (featherNorm <= 0.0005f) return clamped
    val sdfCornerNorm = featheredCornerNorm(cornerNorm, featherNorm)
    val featherSafeCap = (sdfCornerNorm * safeH * 0.92f).coerceAtMost(baseCap)
    return clamped.coerceAtMost(featherSafeCap)
}

/**
 * Pure JVM resolution of Screen's lighting & GPU processor routing so unit tests can verify:
 * - Toggling Stage dynamic lighting or 2D passthrough outer glow NEVER rebuilds the video Surface.
 * - Enabling 2D auto-crop keeps GPU output surface size stable across dynamic lighting toggles.
 * - 10-bit P010 HDR passthrough stays zero-copy whenever `NativeLightSampler` supplies thumbnails.
 */
internal data class ScreenLightingPipeline(
    val showWindowGlow: Boolean,
    val sampleAmbient: Boolean,
    val nativeLightEligible: Boolean,
    val glowNeedsEyes: Boolean,
    val roomNeedsEyes: Boolean,
    val usePureBlackZeroCopyVignette: Boolean,
    val bypassEyesForHdrPassthrough: Boolean,
    val needsEyesWithoutRoom: Boolean,
    val needsMedia3Processor: Boolean,
    val readNativeLight: Boolean,
)

internal fun resolveScreenLightingPipeline(
    isNativeSurface: Boolean,
    isMvc3d: Boolean,
    aiStereoActive: Boolean,
    stereoMode: String,
    colorMode: ColorMappingMode,
    hdrColor: HdrColorInfo,
    toneMapDecision: ToneMapDecision,
    glowActive: Boolean,
    envTintActive: Boolean,
    featherActive: Boolean,
    featherLevel: Int,
    pureBlackBackdrop: Boolean,
    sceneOwnsScreenGeometry: Boolean,
    sceneDynamicLightingActive: Boolean,
    needsEyesSwap: Boolean,
    wants2dAutoCropScan: Boolean,
    needsEyesManualCrop: Boolean,
    windowNativeLightFallback: Boolean = false,
): ScreenLightingPipeline {
    val showWindowGlow = glowActive && !sceneOwnsScreenGeometry
    val effectiveEnvTint = envTintActive && !sceneOwnsScreenGeometry
    val roomLight = sceneDynamicLightingActive
    val sampleAmbient = showWindowGlow || effectiveEnvTint || roomLight
    val nativeLightEligible =
        !isNativeSurface &&
            !aiStereoActive &&
            !isMvc3d &&
            colorMode == ColorMappingMode.PASSTHROUGH &&
            (sceneOwnsScreenGeometry || (stereoMode == "2D" && !windowNativeLightFallback))
    val glowNeedsEyes = showWindowGlow && !nativeLightEligible
    val roomNeedsEyes = roomLight && !nativeLightEligible && !aiStereoActive && !isMvc3d
    val canUseZeroCopyVignette =
        shouldUsePureBlackZeroCopyVignette(
            pureBlack = pureBlackBackdrop,
            mode = colorMode,
            hdrInfo = hdrColor,
            featherLevel = featherLevel,
            isMvc3d = isMvc3d,
            isNativeSurface = isNativeSurface,
            glowActive = glowNeedsEyes,
            needsEyesSwap = needsEyesSwap,
            wants2dAutoCropScan = wants2dAutoCropScan,
            needsEyesManualCrop = needsEyesManualCrop,
        )
    val usePureBlackZeroCopyVignette = canUseZeroCopyVignette && !roomNeedsEyes
    val hasActiveSpatialEffectsForEyes =
        needsEyesSwap ||
            (featherActive && !canUseZeroCopyVignette) ||
            glowNeedsEyes ||
            effectiveEnvTint ||
            needsEyesManualCrop ||
            wants2dAutoCropScan
    val canBypassEyesForHdr =
        shouldBypassEyesForHdrPassthrough(
            mode = colorMode,
            hdrInfo = hdrColor,
            isMvc3d = isMvc3d,
            isNativeSurface = isNativeSurface,
            needsEyesSwap = needsEyesSwap,
            hasActiveSpatialEffects = hasActiveSpatialEffectsForEyes,
        )
    val bypassEyesForHdrPassthrough = canBypassEyesForHdr && !roomNeedsEyes
    val needsEyesWithoutRoom =
        !isMvc3d &&
            !aiStereoActive &&
            !canBypassEyesForHdr &&
            (hasActiveSpatialEffectsForEyes || toneMapDecision.needsEyesForColor)
    val needsMedia3Processor = needsEyesWithoutRoom || roomNeedsEyes
    val readNativeLight = nativeLightEligible && !needsMedia3Processor && (roomLight || showWindowGlow)
    return ScreenLightingPipeline(
        showWindowGlow = showWindowGlow,
        sampleAmbient = sampleAmbient,
        nativeLightEligible = nativeLightEligible,
        glowNeedsEyes = glowNeedsEyes,
        roomNeedsEyes = roomNeedsEyes,
        usePureBlackZeroCopyVignette = usePureBlackZeroCopyVignette,
        bypassEyesForHdrPassthrough = bypassEyesForHdrPassthrough,
        needsEyesWithoutRoom = needsEyesWithoutRoom,
        needsMedia3Processor = needsMedia3Processor,
        readNativeLight = readNativeLight,
    )
}

/**
 * Effective screen corner & edge-feather geometry resolved for the active spatial scene:
 * - In fixed-screen theaters (`sceneOwnsScreenGeometry == true`, e.g. `builtin.grand_cinema` or
 *   external `.pvscene.zip` halls), ALWAYS locks sharp 90° corners (`cornerNorm = 0f`) and zero
 *   edge feathering (`featherNorm = 0f`, `featherActive = false`) without mutating `Prefs.corner`
 *   or `Prefs.feather`, preserving 4K HDR10/DV zero-copy passthrough inside theaters.
 * - Exiting back to Passthrough / Dimmed / Pure Black seamlessly restores the user's preferences.
 */
internal data class EffectiveScreenFrameStyle(
    val effectiveCornerLevel: Int,
    val effectiveFeatherLevel: Int,
    val cornerNorm: Float,
    val featherNorm: Float,
    val featherActive: Boolean,
    val mvcFeatherNorm: Float,
    val lockedSharpTheaterScreen: Boolean,
)

internal fun resolveEffectiveScreenFrameStyle(
    p: Prefs,
    sceneOwnsScreenGeometry: Boolean,
): EffectiveScreenFrameStyle {
    if (sceneOwnsScreenGeometry) {
        return EffectiveScreenFrameStyle(
            effectiveCornerLevel = SQUARE_CORNER_LEVEL,
            effectiveFeatherLevel = 0,
            cornerNorm = 0f,
            featherNorm = 0f,
            featherActive = false,
            mvcFeatherNorm = 0f,
            lockedSharpTheaterScreen = true,
        )
    }
    val clampedCorner = p.corner.coerceIn(0, SQUARE_CORNER_LEVEL)
    val clampedFeather = p.feather.coerceIn(0, 2)
    val active = !p.native && clampedFeather > 0
    return EffectiveScreenFrameStyle(
        effectiveCornerLevel = clampedCorner,
        effectiveFeatherLevel = clampedFeather,
        cornerNorm = cornerNormForLevel(clampedCorner),
        featherNorm = if (active) featherNormForLevel(clampedFeather) else 0f,
        featherActive = active,
        mvcFeatherNorm = if (clampedCorner == SQUARE_CORNER_LEVEL) 0f else featherNormForLevel(clampedFeather),
        lockedSharpTheaterScreen = false,
    )
}

@Composable
fun Screen(
    p: Prefs,
    ratio: Float,
    videoW: Int,
    videoH: Int,
    lightingSurfaceW: Int = videoW,
    lightingSurfaceH: Int = videoH,
    videoFps: Float = 0f,
    isMvc3d: Boolean,
    hdrColor: HdrColorInfo = HdrColorInfo.Unknown,
    toneMapDecision: ToneMapDecision,
    rawAmbientRef: AtomicReference<EdgePalette>,
    rawAmbientFieldRef: AtomicReference<AmbientField> = remember { AtomicReference(AmbientField.Black) },
    cropLeftFrac: Float = 0f,
    cropTopFrac: Float = 0f,
    cropRightFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
    allow2dAutoCrop: Boolean = true,
    aiStereoSeekEpoch: Int = 0,
    resolvedScene: ResolvedCinemaSceneState? = null,
    stageSceneSession: Session? = null,
    onDetectedBars: ((Float, Float, Float, Float) -> Unit)? = null,
    onEyesSurfaceFormat: ((EyesSurfaceFormat?) -> Unit)? = null,
    onAiStereoStats: ((AiStereoLiveStats?) -> Unit)? = null,
    onAiStereoFailure: ((String) -> Unit)? = null,
    onDynamicLightUnavailable: ((String) -> Unit)? = null,
    onScreenTap: () -> Unit = {},
    gestureHandler: ScreenGestureHandler? = null,
    ready: (Output?) -> Unit,
    failed: () -> Unit,
) {
    val ctx = LocalContext.current
    val latestScreenTapState = rememberUpdatedState(onScreenTap)
    val latestGestureHandlerState = rememberUpdatedState(gestureHandler)
    val conv = LocalPhysicalLengthConverter.current
    val aspect =
        effectiveVideoAspect(
            ratio,
            p.aspect,
            p.mode,
            cropTopFrac,
            cropBottomFrac,
            cropLeftFrac,
            cropRightFrac,
        )

    val colorMode = ColorMappingMode.fromPref(p.colorMap)
    val needsEyesSwap = p.swap && p.mode != "2D" && !isMvc3d
    val rawBaseAspect = effectiveVideoAspect(ratio, aspectPreset = 0, stereoMode = p.mode)
    val holdingStageScene = CinemaSceneHost.isHoldingStage(stageSceneSession)
    val sceneOwnsScreenGeometry =
        (resolvedScene?.ownsScreenGeometry == true || holdingStageScene) && stageSceneSession != null
    var lastStageDynamicLighting by remember(stageSceneSession) { mutableStateOf(false) }
    if (resolvedScene?.ownsScreenGeometry == true) {
        lastStageDynamicLighting = resolvedScene.dynamicLightingActive
    }
    val sceneDynamicLightingActive =
        sceneOwnsScreenGeometry &&
            (if (resolvedScene?.ownsScreenGeometry == true) resolvedScene.dynamicLightingActive else lastStageDynamicLighting)
    val glowActive = !p.native && p.glowEnabled && p.glow > 0.01f
    val envTintActive = !p.native && !sceneOwnsScreenGeometry && !p.pureBlack && p.envDim > 0.01f && p.envTint
    val aiStereoActive = !isMvc3d && !p.native && p.mode == "2D" && p.aiStereoEnabled
    val frameStyle = resolveEffectiveScreenFrameStyle(p, sceneOwnsScreenGeometry)
    val featherActive = frameStyle.featherActive
    val wants2dAutoCropScan =
        !isMvc3d &&
            !p.native &&
            allow2dAutoCrop &&
            p.autoCrop == 0 &&
            p.aspect == 0 &&
            rawBaseAspect in 1.25f..1.95f
    val needsManualCrop =
        !isMvc3d &&
            !p.native &&
            computeManualVerticalCrop(ratio, p.aspect, p.mode) > 0.005f
    // Use zero-copy VideoComponent.trimMarginRect for 2D manual aspect crop when video dimensions are known
    val canUseZeroCopyTrimMargin =
        needsManualCrop &&
            p.mode == "2D" &&
            videoW >= 32 &&
            videoH >= 32
    val needsEyesManualCrop = needsManualCrop && !canUseZeroCopyTrimMargin

    var windowNativeLightFallback by remember(videoW, videoH, p.mode) { mutableStateOf(false) }
    val lightingPipeline =
        resolveScreenLightingPipeline(
            isNativeSurface = p.native,
            isMvc3d = isMvc3d,
            aiStereoActive = aiStereoActive,
            stereoMode = p.mode,
            colorMode = colorMode,
            hdrColor = hdrColor,
            toneMapDecision = toneMapDecision,
            glowActive = glowActive,
            envTintActive = envTintActive,
            featherActive = featherActive,
            featherLevel = frameStyle.effectiveFeatherLevel,
            pureBlackBackdrop = p.pureBlack || holdingStageScene,
            sceneOwnsScreenGeometry = sceneOwnsScreenGeometry,
            sceneDynamicLightingActive = sceneDynamicLightingActive,
            needsEyesSwap = needsEyesSwap,
            wants2dAutoCropScan = wants2dAutoCropScan,
            needsEyesManualCrop = needsEyesManualCrop,
            windowNativeLightFallback = windowNativeLightFallback,
        )
    val showWindowGlow = lightingPipeline.showWindowGlow
    val sampleAmbient = lightingPipeline.sampleAmbient
    val usePureBlackZeroCopyVignette = lightingPipeline.usePureBlackZeroCopyVignette
    val bypassEyesForHdrPassthrough = lightingPipeline.bypassEyesForHdrPassthrough
    val needsEyesWithoutRoom = lightingPipeline.needsEyesWithoutRoom
    val roomNeedsEyes = lightingPipeline.roomNeedsEyes
    val needsMedia3Processor = lightingPipeline.needsMedia3Processor
    val readNativeLight = lightingPipeline.readNativeLight

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().alignDepth(DepthAlignment.DepthBack),
        contentAlignment = Alignment.Center,
    ) {
        // Reserve a lush optical diffusion halo margin inside the transparent WindowContainer when Ambient Glow is on
        // so the 2D Gaussian colored aura blooms organically to 0% alpha before reaching the quad boundary.
        val glowMarginDp = computeGlowMarginDp(showWindowGlow, p.glow).dp
        val fitted =
            computeFittedVideoRect(
                windowW = maxWidth.value,
                windowH = maxHeight.value,
                rawRatio = ratio,
                aspectPreset = p.aspect,
                stereoMode = p.mode,
                glowMargin = glowMarginDp.value,
                cropTopFrac = cropTopFrac,
                cropBottomFrac = cropBottomFrac,
                cropLeftFrac = cropLeftFrac,
                cropRightFrac = cropRightFrac,
            )
        val width = fitted.width.dp
        val height = fitted.height.dp

        val viewW = (width + glowMarginDp * 2).coerceAtMost(maxWidth)
        val viewH = (height + glowMarginDp * 2).coerceAtMost(maxHeight)

        if (p.native) {
            Box(
                modifier =
                    Modifier.fillMaxSize()
                        .semantics {
                            contentDescription = "银幕 · 显示或隐藏控制条"
                            onClick(label = "显示或隐藏控制条") {
                                latestGestureHandlerState.value?.onAccessibilityTap()
                                    ?: latestScreenTapState.value.invoke()
                                true
                            }
                        }
                        .spatialScreenGestures(
                            key1 = ctx,
                            key2 = Unit,
                            channel = GestureInputChannel.FALLBACK_2D,
                            gestureHandlerState = latestGestureHandlerState,
                            screenTapState = latestScreenTapState,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(width, height).clip(RoundedCornerShape(if (frameStyle.effectiveCornerLevel == SQUARE_CORNER_LEVEL) 0.dp else 20.dp))) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { viewCtx ->
                            SurfaceView(viewCtx).apply {
                                holder.addCallback(
                                    object : SurfaceHolder.Callback {
                                        override fun surfaceCreated(h: SurfaceHolder) =
                                            ready(Output(h.surface, null))

                                        override fun surfaceChanged(
                                            h: SurfaceHolder,
                                            f: Int,
                                            w: Int,
                                            y: Int,
                                        ) {}

                                        override fun surfaceDestroyed(h: SurfaceHolder) = ready(null)
                                    }
                                )
                            }
                        },
                    )
                }
            }
        } else {
            val widthMeter = conv.dpToLength(width, LengthUnit.Meters).coerceAtLeast(0.05f)
            val heightMeter = conv.dpToLength(height, LengthUnit.Meters).coerceAtLeast(0.05f)
            // Dead-air-trimmed symmetric behind-screen Augment halo (35.84..224 dp per side, 1:1 optical match with zero video shrinking!)
            val haloDp = computeGlowHaloDp(width.value, height.value, showWindowGlow, p.glow).dp
            val glowAugWidth = width + haloDp * 2
            val glowAugHeight = height + haloDp * 2

            val cornerDp =
                when (frameStyle.effectiveCornerLevel) {
                    SQUARE_CORNER_LEVEL -> 0.dp
                    2 -> 32.dp
                    1 -> 14.dp
                    else -> 22.dp
                }
            val effectiveFeatherNormForGeometry = frameStyle.featherNorm
            val cornerNorm = frameStyle.cornerNorm
            val cornerRadiusMeter =
                computeVideoPanelCornerRadiusMeter(
                    widthMeter = widthMeter,
                    heightMeter = heightMeter,
                    rawCornerMeter = conv.dpToLength(cornerDp, LengthUnit.Meters),
                    featherNorm = if (featherActive) effectiveFeatherNormForGeometry else 0f,
                    cornerNorm = cornerNorm,
                )
            val glowPadXFrac =
                if (glowAugWidth.value > 1f) (haloDp.value / glowAugWidth.value).coerceIn(0.04f, 0.40f)
                else 0.08f
            val glowPadYFrac =
                if (glowAugHeight.value > 1f) (haloDp.value / glowAugHeight.value).coerceIn(0.04f, 0.40f)
                else 0.12f

            // Smooth 24 Hz Photon ambient glow bitmap + stage wash smoother (persists cleanly across slider drags)
            val curGlow by rememberUpdatedState(p.glow)
            val curPadX by rememberUpdatedState(glowPadXFrac)
            val curPadY by rememberUpdatedState(glowPadYFrac)
            val curAspect by rememberUpdatedState(aspect)
            val curCornerNorm by rememberUpdatedState(cornerNorm)
            val curGlowFeatherNorm by rememberUpdatedState(if (featherActive) effectiveFeatherNormForGeometry else 0f)
            val fieldSmoother = remember { AmbientFieldSmoother(tauSec = 0.22f) }
            val photonGlowEngine = remember { PhotonGlowBitmapRenderer() }
            val glowRenderGate = remember { PhotonGlowRenderGate() }
            var glowImageBitmap by remember { mutableStateOf<ImageBitmap?>(null) }

            LaunchedEffect(showWindowGlow, envTintActive) {
                if (!showWindowGlow) {
                    glowImageBitmap = null
                    glowRenderGate.markCleared()
                }
                if (!showWindowGlow && !envTintActive) return@LaunchedEffect

                var lastMs = SystemClock.elapsedRealtime()
                var lastEnvAvg: Rgb? = null
                while (true) {
                    val rawField = rawAmbientFieldRef.get()
                    if (glowRenderGate.shouldSkipBlackIdle(rawField, fieldSmoother)) {
                        // Startup loading or settled black fade: 0 blur, 0 Bitmap allocation, 0 CPU contention
                        if (glowImageBitmap != null) {
                            glowImageBitmap = null
                            glowRenderGate.markCleared()
                        }
                        lastMs = SystemClock.elapsedRealtime()
                        delay(80L)
                        continue
                    }

                    val now = SystemClock.elapsedRealtime()
                    val dtSec = ((now - lastMs).coerceAtLeast(16L)) / 1000f
                    lastMs = now
                    val smoothedField = fieldSmoother.step(rawField, dtSec)
                    if (showWindowGlow) {
                        val intensity = curGlow
                        val padX = curPadX
                        val padY = curPadY
                        val asp = curAspect
                        val cNorm = curCornerNorm
                        val fNorm = curGlowFeatherNorm
                        when (
                            glowRenderGate.evaluateAfterStep(
                                smoothedField = smoothedField,
                                intensity = intensity,
                                padX = padX,
                                padY = padY,
                                aspect = asp,
                                cornerNorm = cNorm,
                                featherNorm = fNorm,
                            )
                        ) {
                            GlowRenderAction.SKIP -> Unit
                            GlowRenderAction.CLEAR -> {
                                glowImageBitmap = null
                                glowRenderGate.markCleared()
                            }
                            GlowRenderAction.RENDER -> {
                                val nextBmp =
                                    withContext(Dispatchers.Default) {
                                        photonGlowEngine.renderBitmap(
                                            field = smoothedField,
                                            intensity = intensity,
                                            padXFrac = padX,
                                            padYFrac = padY,
                                            aspect = asp,
                                            cornerNorm = cNorm,
                                            featherNorm = fNorm,
                                        )
                                    }
                                glowImageBitmap = nextBmp?.asImageBitmap()
                                if (nextBmp != null) {
                                    glowRenderGate.markRendered(
                                        smoothedField = smoothedField,
                                        intensity = intensity,
                                        padX = padX,
                                        padY = padY,
                                        aspect = asp,
                                        cornerNorm = cNorm,
                                        featherNorm = fNorm,
                                    )
                                } else {
                                    glowRenderGate.markCleared()
                                }
                            }
                        }
                    }
                    if (envTintActive) {
                        val avg = smoothedField.average
                        val prev = lastEnvAvg
                        if (
                            prev == null ||
                                abs(avg.r - prev.r) > 0.003f ||
                                abs(avg.g - prev.g) > 0.003f ||
                                abs(avg.b - prev.b) > 0.003f
                        ) {
                            lastEnvAvg = avg
                            CinemaEnvironmentState.updateAvgColor(avg)
                        }
                    }
                    delay(42L)
                }
            }

            // Unclipped Photon optical halo mounted in a dedicated behind-screen Augment (z = -36dp)
            // so WindowContainer never clips the luminous aura radiating into physical space and the
            // Augment sorts cleanly behind videoEntity (-0.008m bias) for seamless transparent feather blend.
            if (showWindowGlow) {
                val activeGlowBmp = glowImageBitmap
                Augment(
                    anchor = NormalizedPoint3D(0.5f, 0.5f, 0f),
                    alignment = AugmentContentAlignment.Center,
                    offset = DpOffset3D(0.dp, 0.dp, (-36).dp),
                    cornerRadius = 0.dp,
                    enableMaterialBackground = false,
                ) {
                    // Pure visual halo extending past every edge — MUST be non-touchable so
                    // eye-gaze rays over the left/right side wings and controls never hit it!
                    MakeAugmentNonTouchable("PhotonGlow")
                    Box(Modifier.size(glowAugWidth, glowAugHeight)) {
                        if (activeGlowBmp != null) {
                            Image(
                                bitmap = activeGlowBmp,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                filterQuality = FilterQuality.High,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            val surfaceModeKey =
                when {
                    aiStereoActive -> "SBS"
                    p.mode == "3D MVC" || p.mode == "HSBS" || p.mode == "FSBS" -> "SBS"
                    p.mode == "HOU" || p.mode == "FOU" -> "OU"
                    else -> "MONO"
                }
            val stereoLayoutInt =
                when (surfaceModeKey) {
                    "SBS" -> 1
                    "OU" -> 2
                    else -> 0
                }
            // Keep GPU output dimensions stable using canonical decoded/source dimensions so toggling
            // dynamic lighting while 2D auto-crop is active never rebuilds the Surface between 1080p & 4K.
            val stableSurfaceW = lightingSurfaceW.takeIf { it >= 16 } ?: videoW
            val stableSurfaceH = lightingSurfaceH.takeIf { it >= 16 } ?: videoH
            val eyesSurfaceSize =
                if (needsMedia3Processor && !isMvc3d && !aiStereoActive) {
                    resolveEyesSurfaceSize(stableSurfaceW, stableSurfaceH)
                } else {
                    null
                }
            var eyesSurfaceSizeFallback by remember(stableSurfaceW, stableSurfaceH) { mutableStateOf(false) }
            val activeEyesSurfaceSize =
                if (needsMedia3Processor && !eyesSurfaceSizeFallback) eyesSurfaceSize else null
            val transparentVideo =
                shouldUseTransparentVideoMaterial(
                    isMvc3d = isMvc3d || aiStereoActive,
                    featherActive = featherActive,
                    usePureBlackZeroCopyVignette = if (aiStereoActive) false else usePureBlackZeroCopyVignette,
                )
            val shaderTransfer =
                if (toneMapDecision.useGpuToneMap) toneMapDecision.shaderTransfer
                else ShaderTransfer.SDR
            val shaderBt2020 = toneMapDecision.useGpuToneMap && toneMapDecision.shaderBt2020
            val hdrPassthroughTransfer =
                if (
                    needsMedia3Processor &&
                        colorMode == ColorMappingMode.PASSTHROUGH &&
                        hdrColor.isHdr &&
                        !hdrColor.codecToneMappedToSdr
                ) {
                    hdrColor.effectiveTransfer
                } else {
                    ShaderTransfer.SDR
                }
            val hdrPassthroughBt2020 =
                hdrPassthroughTransfer != ShaderTransfer.SDR && hdrColor.effectiveBt2020
            val useDolbyVisionFp16 =
                needsMedia3Processor && shouldUseDolbyVisionFp16(hdrColor)
            val useDolbyVisionBt2020Scrgb =
                needsMedia3Processor && shouldUseDolbyVisionScrgbLinear(hdrColor)
            val aiToneTransfer =
                if (hdrColor.isHdr && !hdrColor.codecToneMappedToSdr) hdrColor.effectiveTransfer
                else ShaderTransfer.SDR
            val aiToneBt2020 =
                hdrColor.isHdr && !hdrColor.codecToneMappedToSdr && hdrColor.effectiveBt2020
            val aiHdrPassthroughTransfer =
                if (
                    aiStereoActive &&
                        colorMode == ColorMappingMode.PASSTHROUGH &&
                        aiToneTransfer != ShaderTransfer.SDR
                ) {
                    aiToneTransfer
                } else {
                    ShaderTransfer.SDR
                }
            val aiHdrPassthroughBt2020 =
                aiHdrPassthroughTransfer != ShaderTransfer.SDR && aiToneBt2020

            val featherNorm =
                if (usePureBlackZeroCopyVignette && !aiStereoActive) 0f else effectiveFeatherNormForGeometry
            val vignetteFeatherNorm =
                if (usePureBlackZeroCopyVignette && !aiStereoActive) effectiveFeatherNormForGeometry else 0f

            key(
                surfaceModeKey,
                aiStereoActive,
                needsMedia3Processor,
                activeEyesSurfaceSize,
                needsEyesSwap,
                transparentVideo,
                isMvc3d,
                hdrPassthroughTransfer,
                useDolbyVisionFp16,
                useDolbyVisionBt2020Scrgb,
                usePureBlackZeroCopyVignette,
                aiToneTransfer,
                aiToneBt2020,
                aiHdrPassthroughTransfer,
            ) {
                val videoEntity = remember { Entity() }
                val vignetteEntity = remember { if (usePureBlackZeroCopyVignette && !aiStereoActive) Entity() else null }
                val eyesRef = remember { arrayOfNulls<Eyes>(1) }
                val aiStereoRef = remember { arrayOfNulls<AiStereoProcessor>(1) }
                var activeSurface by remember { mutableStateOf<Surface?>(null) }
                var videoWindow by remember { mutableStateOf<SpatialViewContent?>(null) }
                val entityInScene = videoWindow != null

                // NativeLightSampler host capability: reads 96x56 SDR thumbnails via PixelCopy
                // without inserting Eyes.kt or breaking 10-bit P010 HDR passthrough.
                val lightSource = activeSurface.takeIf { readNativeLight }
                val nativeLightSampleIntervalMs =
                    resolveNativeLightSampleIntervalMs(
                        sceneOwnsScreenGeometry = sceneOwnsScreenGeometry,
                        sceneDynamicLightingActive = sceneDynamicLightingActive,
                    )
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(
                    lightSource,
                    lifecycleOwner,
                    sceneOwnsScreenGeometry,
                    nativeLightSampleIntervalMs,
                    stereoLayoutInt,
                    cropLeftFrac,
                    cropTopFrac,
                    cropRightFrac,
                    cropBottomFrac,
                ) {
                    val source = lightSource ?: return@LaunchedEffect
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        var last: AmbientField? = null
                        try {
                            sampleNativeLight(
                                surface = source,
                                stereoLayout = stereoLayoutInt,
                                left = cropLeftFrac,
                                top = cropTopFrac,
                                right = cropRightFrac,
                                bottom = cropBottomFrac,
                                sampleIntervalMs = nativeLightSampleIntervalMs,
                            ) { field ->
                                last = field
                                rawAmbientFieldRef.set(field)
                            }
                            if (source.isValid) {
                                if (sceneOwnsScreenGeometry) {
                                    onDynamicLightUnavailable?.invoke("无法开启画面取色，已恢复静态光影")
                                } else if (showWindowGlow) {
                                    windowNativeLightFallback = true
                                }
                            }
                        } finally {
                            last?.let { rawAmbientFieldRef.compareAndSet(it, AmbientField.Black) }
                        }
                    }
                }

                // Emit Output ONLY after BOTH Surface is ready AND videoEntity is live inside SpatialView's scene,
                // guaranteeing SpatialAudioTrackExtension.attachToEntityWithBuilder always binds a live 3D Entity.
                LaunchedEffect(activeSurface, entityInScene, videoEntity) {
                    val s = activeSurface
                    if (s != null && entityInScene) {
                        ready(Output(s, videoEntity))
                    }
                }

                var lastW by remember { mutableFloatStateOf(0f) }
                var lastH by remember { mutableFloatStateOf(0f) }
                var lastCorner by remember { mutableFloatStateOf(0f) }

                // PICO SDK 6.3.4 SpatialView computes entity center offset from Android SpaceView.width/height
                // inside AndroidView's update block, which runs BEFORE Android View.layout() finishes after a
                // window resize. Re-triggering SpatialView.update across post-layout frames re-runs
                // updateViewGlobalMatrix(Matrix4.identity()) with final bounds so the video stays dead-center.
                var layoutSyncTick by remember { mutableIntStateOf(0) }
                LaunchedEffect(maxWidth, maxHeight, viewW, viewH) {
                    withFrameNanos {}
                    layoutSyncTick++
                    delay(48)
                    layoutSyncTick++
                    delay(160)
                    layoutSyncTick++
                }
                val activeLayoutSyncTick = layoutSyncTick

                SideEffect {
                    eyesRef[0]?.updateEffects(
                        feather = featherNorm,
                        corner = cornerNorm,
                        sampleAmbientColor = sampleAmbient,
                        aspect = aspect,
                        transfer = shaderTransfer,
                        bt2020 = shaderBt2020,
                        cropLeft = cropLeftFrac,
                        cropTop = cropTopFrac,
                        cropRight = cropRightFrac,
                        cropBottom = cropBottomFrac,
                        autoCrop = wants2dAutoCropScan,
                        rawAspect = rawBaseAspect,
                        passthroughBt2020 = hdrPassthroughBt2020,
                    )
                    aiStereoRef[0]?.updateConfig(
                        strength = p.aiStereoStrength,
                        feather = featherNorm,
                        corner = cornerNorm,
                        sampleAmbientColor = sampleAmbient,
                        aspect = aspect,
                        transfer = aiToneTransfer,
                        bt2020 = aiToneBt2020,
                        cropLeft = cropLeftFrac,
                        cropTop = cropTopFrac,
                        cropRight = cropRightFrac,
                        cropBottom = cropBottomFrac,
                        videoFps = videoFps,
                    )
                }

                LaunchedEffect(aiStereoSeekEpoch) {
                    if (aiStereoSeekEpoch > 0) {
                        aiStereoRef[0]?.invalidateDepth()
                    }
                }

                DisposableEffect(videoEntity) {
                    var disposed = false
                    var texture: SurfaceRenderTexture? = null
                    var surface: Surface? = null
                    var eyes: Eyes? = null
                    var aiStereo: AiStereoProcessor? = null
                    var vignetteTex: TextureResource? = null
                    var vignetteMat: UnlitMaterial? = null
                    var vignetteMesh: MeshResource? = null
                    runCatching {
                            // Primary spatial cinema video plane
                            val mesh =
                                MeshResource.createVideoPanel(
                                    widthMeter,
                                    heightMeter,
                                    cornerRadiusMeter,
                                )
                            val mode =
                                when (surfaceModeKey) {
                                    "SBS" -> VideoDimensionMode.SIDE_BY_SIDE
                                    "OU" -> VideoDimensionMode.TOP_AND_DOWN
                                    else -> VideoDimensionMode.MONO
                                }
                            val material =
                                VideoMaterial(
                                    if (transparentVideo) BlendingMode.TRANSPARENT
                                    else BlendingMode.OPAQUE,
                                    mode,
                                    MaterialCullingMode.BACK,
                                )
                            val defaultDepthWrite = runCatching { material.getDepthWrite() }.getOrNull()
                            val defaultDepthTest = runCatching { material.getDepthTest() }.getOrNull()
                            if (transparentVideo) {
                                // CRITICAL: Transparent feathered video MUST NOT write to depth buffer,
                                // otherwise transparent alpha=0 pixels depth-occlude the behind-screen
                                // Photon glow Augment and punch a razor-sharp cutout out of the halo!
                                runCatching {
                                    material.setDepthTest(true)
                                    material.setDepthWrite(false)
                                }
                            }
                            Log.i(
                                "PureVideoColor",
                                ("VideoMaterial init transparent=$transparentVideo cornerRadiusM=%.4f " +
                                    "defaultDepth=(test=$defaultDepthTest,write=$defaultDepthWrite) " +
                                    "appliedDepth=(test=${runCatching { material.getDepthTest() }.getOrNull()},write=${runCatching { material.getDepthWrite() }.getOrNull()})")
                                    .format(cornerRadiusMeter),
                            )
                            // Pre-size 3D MVC and AI 2D-to-3D Full-Width SBS SurfaceRenderTexture (3840x1080, 3 buffers)
                            // from Frame 0; size >1080p Eyes.kt surfaces up to 4K so spatial effects preserve 4K clarity.
                            val srt =
                                when {
                                    isMvc3d || aiStereoActive -> SurfaceRenderTexture(3840, 1080, 3)
                                    activeEyesSurfaceSize != null ->
                                        SurfaceRenderTexture(
                                            activeEyesSurfaceSize.width,
                                            activeEyesSurfaceSize.height,
                                            3,
                                        )
                                    else -> SurfaceRenderTexture()
                                }
                            texture = srt
                            srt.toGlobal()
                            material.bindSurfaceRenderTexture(srt)

                            videoEntity.components.set(TransformComponent())
                            val videoComp = VideoComponent(mesh, material)
                            videoEntity.components.set(videoComp)
                            // Pure Black Cinema zero-copy front vignette overlay (+1.5mm in front of video,
                            // SortAsUIElementComponent(-0.05f), NO CollisionComponent so gaze clicks pass straight through!)
                            if (usePureBlackZeroCopyVignette && vignetteEntity != null) {
                                runCatching {
                                    val bmp =
                                        createVignetteOverlayBitmap(
                                            featherNorm = vignetteFeatherNorm,
                                            cornerNorm = cornerNorm,
                                            aspect = aspect,
                                        )
                                    val opt =
                                        TextureCreateOption().apply {
                                            textureEncoding = TextureEncoding.LINEAR
                                            mipmapMode = TextureMipmapMode.NONE
                                        }
                                    val tex = TextureResource.create(bmp, opt)
                                    bmp.recycle()
                                    vignetteTex = tex
                                    val vMat =
                                        UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                                            setBaseColor(Color4(1f, 1f, 1f, 1f))
                                            setBaseColorTexture(tex)
                                            setCullingMode(MaterialCullingMode.BACK)
                                            setDepthTest(true)
                                            setDepthWrite(false)
                                        }
                                    vignetteMat = vMat
                                    val vMesh =
                                        MeshResource.createVideoPanel(
                                            widthMeter,
                                            heightMeter,
                                            cornerRadiusMeter,
                                        )
                                    vignetteMesh = vMesh
                                    vignetteEntity.components.set(
                                        TransformComponent().apply {
                                            setPosition(Vector3(0f, 0f, 0.0015f))
                                        }
                                    )
                                    vignetteEntity.components.set(ModelComponent(vMesh, vMat))
                                    vignetteEntity.components.set(
                                        SortAsUIElementComponent(distanceBias = -0.004f)
                                    )
                                    Log.i(
                                        "PureVideoColor",
                                        "PureBlack zero-copy vignette mounted z=+0.0015m bias=-0.004 feather=$vignetteFeatherNorm cornerR=%.4f size=%.3fx%.3fm"
                                            .format(cornerRadiusMeter, widthMeter, heightMeter),
                                    )
                                }.onFailure { err ->
                                    Log.w("PureVideoColor", "Failed to mount PureBlack vignette overlay", err)
                                }
                            }
                            // Explicitly configure stereoscopic DisplayMode & disparity comfort for 3D playback
                            val defaultDisplayMode = runCatching { videoComp.getDisplayMode() }.getOrNull()
                            val defaultDisparity = runCatching { videoComp.getStereoDisparity() }.getOrNull()
                            val targetDisplayMode =
                                if (surfaceModeKey == "MONO") DisplayMode.MONO else DisplayMode.STEREO
                            val targetDisparity =
                                if (surfaceModeKey == "MONO") 0f
                                else sanitizeStereoDisparity(p.stereoDisparity)
                            runCatching {
                                videoComp.setDisplayMode(targetDisplayMode)
                                if (surfaceModeKey != "MONO") {
                                    videoComp.setStereoDisparity(targetDisparity)
                                }
                            }
                            Log.i(
                                "PureVideo3D",
                                "VideoComponent init mode=$surfaceModeKey isMvc3d=$isMvc3d swap=${p.swap} " +
                                    "defaultDisplayMode=$defaultDisplayMode defaultDisparity=$defaultDisparity " +
                                    "appliedDisplayMode=${runCatching { videoComp.getDisplayMode() }.getOrNull()} " +
                                    "appliedDisparity=${runCatching { videoComp.getStereoDisparity() }.getOrNull()} " +
                                    "size=%.3fx%.3fm".format(widthMeter, heightMeter),
                            )
                            // Keep 3D video strictly behind 2D Compose overlays (subtitles/HUD at 0f)
                            // while sorting IN FRONT OF the behind-screen Photon glow Augment (z = -36dp)
                            // so transparent feathered video blends cleanly OVER the glow without occluding it!
                            videoEntity.components.set(
                                SortAsUIElementComponent(distanceBias = -0.008f)
                            )
                            // Enable true PICO OS 6 eye-gaze + pinch & controller ray hit-testing on the video plane
                            runCatching {
                                videoEntity.components.set(
                                    CollisionComponent(
                                        collisionShape =
                                            listOf(
                                                ShapeResource.createBox(
                                                    Vector3(widthMeter, heightMeter, 0.02f)
                                                )
                                            ),
                                        physicsMaterial = PhysicsMaterialResource(),
                                    )
                                )
                                videoEntity.components.set(InteractableComponent())
                            }.onFailure { err ->
                                Log.w("PureVideoTap", "Failed to attach videoEntity collider/interactable", err)
                            }

                            lastW = widthMeter
                            lastH = heightMeter
                            lastCorner = cornerRadiusMeter

                            val srf = checkNotNull(srt.acquireSurface())
                            surface = srf
                            Log.i(
                                "PureVideoColor",
                                "Surface pipeline ready mode=$colorMode hdr=${hdrColor.isHdr} " +
                                    "bypassEyes=$bypassEyesForHdrPassthrough needsEyes=$needsMedia3Processor " +
                                    "eyesSurface=${activeEyesSurfaceSize?.let { "${it.width}x${it.height}" } ?: "default"} " +
                                    "pureBlackVignette=$usePureBlackZeroCopyVignette zeroCopyTrim=$canUseZeroCopyTrimMargin " +
                                    "shaderTransfer=$shaderTransfer hdrPassthroughTransfer=$hdrPassthroughTransfer " +
                                    "dvFp16=$useDolbyVisionFp16 dvBt2020Scrgb=$useDolbyVisionBt2020Scrgb",
                            )
                            if (aiStereoActive) {
                                onEyesSurfaceFormat?.invoke(null)
                                aiStereo =
                                    AiStereoProcessor(
                                        context = ctx.applicationContext,
                                        output = srf,
                                        videoW = videoW.coerceAtLeast(16),
                                        videoH = videoH.coerceAtLeast(16),
                                        initialAspect = aspect,
                                        initialStrength = p.aiStereoStrength,
                                        initialFeather = featherNorm,
                                        initialCorner = cornerNorm,
                                        initialSampleAmbient = sampleAmbient,
                                        initialToneMapTransfer = aiToneTransfer,
                                        initialToneMapBt2020 = aiToneBt2020,
                                        hdrPassthroughTransfer = aiHdrPassthroughTransfer,
                                        initialHdrPassthroughBt2020 = aiHdrPassthroughBt2020,
                                        useDolbyVisionBt2020Scrgb = shouldUseDolbyVisionScrgbLinear(hdrColor),
                                        initialCropLeft = cropLeftFrac,
                                        initialCropTop = cropTopFrac,
                                        initialCropRight = cropRightFrac,
                                        initialCropBottom = cropBottomFrac,
                                        initialVideoFps = videoFps,
                                        onStats = { st -> onAiStereoStats?.invoke(st) },
                                        onAmbientPalette = { pal -> rawAmbientRef.set(pal) },
                                        onAmbientField = { field -> rawAmbientFieldRef.set(field) },
                                        onInitFailure = { reason -> onAiStereoFailure?.invoke(reason) },
                                    ) {
                                        if (it == null) {
                                            if (onAiStereoFailure == null) failed()
                                        } else {
                                            activeSurface = it
                                        }
                                    }
                                aiStereoRef[0] = aiStereo
                            } else if (needsMedia3Processor) {
                                onAiStereoStats?.invoke(null)
                                eyes =
                                    Eyes(
                                        output = srf,
                                        stereoLayout = stereoLayoutInt,
                                        swapEyes = needsEyesSwap,
                                        w = activeEyesSurfaceSize?.width ?: stableSurfaceW.coerceAtLeast(16),
                                        h = activeEyesSurfaceSize?.height ?: stableSurfaceH.coerceAtLeast(16),
                                        initialFeather = featherNorm,
                                        initialCorner = cornerNorm,
                                        initialSampleAmbient = sampleAmbient,
                                        initialToneMapTransfer = shaderTransfer,
                                        initialToneMapBt2020 = shaderBt2020,
                                        initialCropLeft = cropLeftFrac,
                                        initialCropTop = cropTopFrac,
                                        initialCropRight = cropRightFrac,
                                        initialCropBottom = cropBottomFrac,
                                        initialAutoCrop = wants2dAutoCropScan,
                                        initialRawAspect = rawBaseAspect,
                                        hdrPassthroughTransfer = hdrPassthroughTransfer,
                                        initialHdrPassthroughBt2020 = hdrPassthroughBt2020,
                                        useDolbyVisionFp16 = useDolbyVisionFp16,
                                        useDolbyVisionBt2020Scrgb = useDolbyVisionBt2020Scrgb,
                                        onSurfaceFormatResolved = { fmt ->
                                            onEyesSurfaceFormat?.invoke(fmt)
                                        },
                                        onAmbientPalette = { pal -> rawAmbientRef.set(pal) },
                                        onAmbientField = { field -> rawAmbientFieldRef.set(field) },
                                        onDetectedBars = onDetectedBars,
                                    ) {
                                        if (disposed) return@Eyes
                                        if (it == null) {
                                            if (activeEyesSurfaceSize != null && !eyesSurfaceSizeFallback) {
                                                Log.w(
                                                    "PureVideoColor",
                                                    "High-res Eyes init failed for ${activeEyesSurfaceSize.width}x${activeEyesSurfaceSize.height}, falling back to default SurfaceRenderTexture",
                                                )
                                                eyesSurfaceSizeFallback = true
                                            } else if (!needsEyesWithoutRoom && roomNeedsEyes && sceneOwnsScreenGeometry) {
                                                onDynamicLightUnavailable?.invoke("无法开启画面取色，已恢复静态光影")
                                            } else {
                                                failed()
                                            }
                                        } else {
                                            activeSurface = it
                                        }
                                    }
                                eyesRef[0] = eyes
                            } else {
                                onEyesSurfaceFormat?.invoke(null)
                                onAiStereoStats?.invoke(null)
                                activeSurface = srf
                            }
                        }
                        .onFailure { err ->
                            if (!disposed && activeEyesSurfaceSize != null && !eyesSurfaceSizeFallback) {
                                Log.w(
                                    "PureVideoColor",
                                    "High-res SurfaceRenderTexture(${activeEyesSurfaceSize.width}x${activeEyesSurfaceSize.height}) failed, falling back to default SurfaceRenderTexture",
                                    err,
                                )
                                eyesSurfaceSizeFallback = true
                            } else if (!disposed) {
                                failed()
                            }
                        }

                    onDispose {
                        disposed = true
                        activeSurface = null
                        videoWindow = null
                        ready(null)
                        eyesRef[0] = null
                        aiStereoRef[0] = null
                        onAiStereoStats?.invoke(null)
                        runCatching { aiStereo?.close() }
                        runCatching { eyes?.close() }
                        runCatching { surface?.release() }
                        runCatching { vignetteEntity?.destroy() }
                        runCatching { vignetteMesh?.close() }
                        runCatching { vignetteMat?.close() }
                        runCatching { vignetteTex?.close() }
                        runCatching { videoEntity.destroy() }
                        runCatching { texture?.close() }
                    }
                }

                // Live zero-copy VideoComponent.trimMarginRect update for 2D manual aspect crop (no Eyes rebuild!)
                LaunchedEffect(
                    videoEntity,
                    entityInScene,
                    aiStereoActive,
                    needsMedia3Processor,
                    videoW,
                    videoH,
                    cropLeftFrac,
                    cropTopFrac,
                    cropRightFrac,
                    cropBottomFrac,
                    p.mode,
                ) {
                    if (!entityInScene) return@LaunchedEffect
                    runCatching {
                        val vc = videoEntity.components[VideoComponent::class.java] ?: return@LaunchedEffect
                        if (!needsMedia3Processor && !aiStereoActive) {
                            val pxRect =
                                computeVideoTrimMarginRect(
                                    videoW = videoW,
                                    videoH = videoH,
                                    cropLeftFrac = cropLeftFrac,
                                    cropTopFrac = cropTopFrac,
                                    cropRightFrac = cropRightFrac,
                                    cropBottomFrac = cropBottomFrac,
                                    stereoMode = p.mode,
                                )
                            val androidRect =
                                if (pxRect != null)
                                    Rect(pxRect.left, pxRect.top, pxRect.right, pxRect.bottom)
                                else Rect(0, 0, 0, 0)
                            vc.trimMarginRect(androidRect)
                            Log.i(
                                "PureVideoColor",
                                "VideoComponent.trimMarginRect applied rect=${androidRect.toShortString()} video=${videoW}x${videoH} zeroCopy=true",
                            )
                        } else {
                            vc.trimMarginRect(Rect(0, 0, 0, 0))
                        }
                    }.onFailure { err ->
                        Log.w("PureVideoColor", "trimMarginRect failed", err)
                    }
                }

                // Update Pure Black vignette texture live when feather level, corner, or aspect changes
                LaunchedEffect(
                    vignetteEntity,
                    entityInScene,
                    vignetteFeatherNorm,
                    cornerNorm,
                    aspect,
                ) {
                    if (!entityInScene || vignetteEntity == null || vignetteFeatherNorm <= 0f) return@LaunchedEffect
                    runCatching {
                        val modelComp = vignetteEntity.components[ModelComponent::class.java] ?: return@runCatching
                        val unlitMat = modelComp.materials[0] as? UnlitMaterial ?: return@runCatching
                        val bmp =
                            withContext(Dispatchers.Default) {
                                createVignetteOverlayBitmap(
                                    featherNorm = vignetteFeatherNorm,
                                    cornerNorm = cornerNorm,
                                    aspect = aspect,
                                )
                            }
                        val opt =
                            TextureCreateOption().apply {
                                textureEncoding = TextureEncoding.LINEAR
                                mipmapMode = TextureMipmapMode.NONE
                            }
                        val newTex = TextureResource.create(bmp, opt)
                        bmp.recycle()
                        val oldTex = unlitMat.getBaseColorTexture()
                        unlitMat.setBaseColorTexture(newTex)
                        runCatching { oldTex?.close() }
                    }
                }

                // Apply live 3D stereo disparity comfort updates immediately without rebuilding surfaces
                LaunchedEffect(videoEntity, surfaceModeKey, p.stereoDisparity) {
                    if (surfaceModeKey != "MONO") {
                        runCatching {
                            val clamped = sanitizeStereoDisparity(p.stereoDisparity)
                            videoEntity.components[VideoComponent::class.java]?.apply {
                                setDisplayMode(DisplayMode.STEREO)
                                setStereoDisparity(clamped)
                            }
                            Log.i("PureVideo3D", "Updated stereoDisparity=$clamped")
                        }
                    }
                }

                SpatialView(
                    modifier =
                        Modifier.fillMaxSize()
                            .depth(0.dp)
                            .semantics {
                                contentDescription = "银幕 · 显示或隐藏控制条"
                                onClick(label = "显示或隐藏控制条") {
                                    latestGestureHandlerState.value?.onAccessibilityTap()
                                        ?: latestScreenTapState.value.invoke()
                                    true
                                }
                            }
                            .spatialScreenGestures(
                                key1 = ctx,
                                key2 = videoEntity,
                                channel = GestureInputChannel.SPATIAL_ECS,
                                gestureHandlerState = latestGestureHandlerState,
                                screenTapState = latestScreenTapState,
                            ),
                    initial = { content, _ ->
                        // Hide freshly created panels in the near window while a Stage-owning scene
                        // is ready to borrow them so no flash appears in front of the user.
                        if (CinemaSceneHost.isAwaitingStageScene(stageSceneSession)) {
                            videoEntity.enabled = false
                            vignetteEntity?.enabled = false
                        }
                        content.addEntity(videoEntity)
                        if (vignetteEntity != null) content.addEntity(vignetteEntity)
                        videoWindow = content
                    },
                    update = { _, _ ->
                        // Capture activeLayoutSyncTick so Compose re-invokes SpatialView's AndroidView.update
                        // after WindowContainer resize completes Android View.layout(), keeping video centered.
                        if (activeLayoutSyncTick < 0) return@SpatialView
                        val videoChanged =
                            abs(widthMeter - lastW) > 1e-4f ||
                                abs(heightMeter - lastH) > 1e-4f ||
                                abs(cornerRadiusMeter - lastCorner) > 1e-4f
                        if (videoChanged) {
                            runCatching {
                                val newMesh =
                                    MeshResource.createVideoPanel(
                                        widthMeter,
                                        heightMeter,
                                        cornerRadiusMeter,
                                    )
                                videoEntity.components[VideoComponent::class.java]?.setMesh(newMesh)
                                videoEntity.components[CollisionComponent::class.java]
                                    ?.collisionShape =
                                    listOf(
                                        ShapeResource.createBox(
                                            Vector3(widthMeter, heightMeter, 0.02f)
                                        )
                                    )
                                if (vignetteEntity != null) {
                                    val newVignetteMesh =
                                        MeshResource.createVideoPanel(
                                            widthMeter,
                                            heightMeter,
                                            cornerRadiusMeter,
                                        )
                                    vignetteEntity.components[ModelComponent::class.java]?.mesh =
                                        newVignetteMesh
                                }
                                lastW = widthMeter
                                lastH = heightMeter
                                lastCorner = cornerRadiusMeter
                            }
                        }
                    },
                )

                val window = videoWindow
                if (!CinemaSceneHost.isHoldingStage(stageSceneSession)) {
                    LaunchedEffect(videoEntity) {
                        videoEntity.enabled = true
                        vignetteEntity?.enabled = true
                    }
                } else if (stageSceneSession != null && resolvedScene != null && window != null) {
                    CinemaSceneHost.Present(
                        session = stageSceneSession,
                        resolvedScene = resolvedScene,
                        window = window,
                        video = videoEntity,
                        vignette = vignetteEntity,
                        width = lastW,
                        height = lastH,
                        cropTop = cropTopFrac,
                        cropBottom = cropBottomFrac,
                        aiStereo = aiStereoActive,
                    )
                }
            }
        }
    }
}
