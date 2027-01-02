package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.Chapter
import dev.njzy.purevideo.core.model.MediaSkipSegment
import dev.njzy.purevideo.core.model.OPEN_ENDED_SKIP_SEGMENT_END_MS
import dev.njzy.purevideo.core.model.SkipSegmentKind
import dev.njzy.purevideo.core.source.COMMUNITY_SOURCE_INTRODB
import dev.njzy.purevideo.core.source.COMMUNITY_SOURCE_THEINTRODB_V2
import dev.njzy.purevideo.core.source.Dan
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Exact fitted video screen rectangle centered inside the available playback window.
 * Shared 1:1 between Screen.kt (VideoComponent / SurfaceView) and Captions (text / PGS / Bili danmaku).
 */
data class FittedVideoRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val aspect: Float,
) {
    val right: Float
        get() = left + width

    val bottom: Float
        get() = top + height
}

/**
 * Outer layout inset (dp) reserved inside WindowContainer for ambient glow.
 * Photon ambient glow lives in a dedicated behind-screen Augment (`z = -36dp`), so toggling
 * Ambient Glow never shrinks the movie screen or shifts control overlays.
 */
fun computeGlowMarginDp(glowActive: Boolean, glow: Float): Float = 0f

/** Deduplicates simultaneous 3D spatial tap + 2D Compose tap events fired from one user pinch/click. */
fun shouldAcceptScreenTap(nowMs: Long, lastAcceptedMs: Long, cooldownMs: Long = 240L): Boolean =
    lastAcceptedMs <= 0L || nowMs < lastAcceptedMs || (nowMs - lastAcceptedMs) >= cooldownMs

/**
 * 3D spatial halo extension (meters per side) around the video plane for Photon-grade optical
 * ambient glow. Scales smoothly with user intensity so 5% is a delicate rim, 70% is a lush
 * cinema aura, and 100% is a full theatrical bloom.
 */
fun computeGlowHaloMeters(
    widthMeter: Float,
    heightMeter: Float,
    glowActive: Boolean,
    glow: Float,
): Float {
    if (!glowActive) return 0f
    val s = glow.coerceIn(0f, 1f)
    if (s <= 0.01f) return 0f
    return min(widthMeter, heightMeter).coerceAtLeast(0.05f) * (0.26f + 0.30f * s)
}

/**
 * Dead-air trim scale for the symmetric behind-screen PhotonGlow Augment canvas:
 * Legacy (`ba54b91`) glow reaches `alpha <= 0.01..0.000` for `outDist in [0.56, 1.00]`, so
 * trimming the outer 44% invisible dead air (`0.56f`) cuts 123–176 dp of empty transparent padding
 * per side while keeping physical-dp glow luminance, spread, and blur 1:1 identical via exact
 * coordinate equivalence in [PhotonGlowBitmapRenderer].
 */
const val PHOTON_GLOW_DEAD_AIR_SCALE = 0.56f

/**
 * Dead-air-trimmed symmetric spatial Augment halo extension (dp per side) around the video window
 * for unclipped behind-screen Photon ambient glow on PICO OS 6.
 *
 * Preserves the exact legacy ratio curve (`[64, 400] dp`) scaled by [PHOTON_GLOW_DEAD_AIR_SCALE]
 * (`[35.84, 224.0] dp`) so visible bloom matches legacy `ba54b91` 1:1 in physical dp while
 * eliminating 44% outer transparent dead air and keeping all 4 sides strictly symmetric.
 */
fun computeGlowHaloDp(
    videoWidthDp: Float,
    videoHeightDp: Float,
    glowActive: Boolean,
    glow: Float,
): Float {
    if (!glowActive) return 0f
    val s = glow.coerceIn(0f, 1f)
    if (s <= 0.01f) return 0f
    val base = min(videoWidthDp, videoHeightDp).coerceAtLeast(120f)
    val legacyHalo = (base * (0.28f + 0.30f * s)).coerceIn(64f, 400f)
    return legacyHalo * PHOTON_GLOW_DEAD_AIR_SCALE
}

/**
 * Computes symmetric top/bottom vertical UV crop fraction when user selects the 2.39:1 preset on a
 * taller letterboxed source (e.g. 16:9 Blu-ray -> crops ~12.8% top & bottom instead of squishing).
 */
fun computeManualVerticalCrop(
    rawRatio: Float,
    aspectPreset: Int,
    stereoMode: String = "2D",
): Float {
    if (aspectPreset != 2) return 0f
    val baseAspect = effectiveVideoAspect(rawRatio, aspectPreset = 0, stereoMode = stereoMode)
    if (baseAspect >= 2.25f) return 0f
    return ((1f - (baseAspect / 2.39f)) * 0.5f).coerceIn(0f, 0.22f)
}

fun effectiveVideoAspect(
    rawRatio: Float,
    aspectPreset: Int = 0,
    stereoMode: String = "2D",
    cropTopFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
    cropLeftFrac: Float = 0f,
    cropRightFrac: Float = 0f,
): Float =
    when (aspectPreset) {
        1 -> 16f / 9f
        2 -> 2.39f
        else -> {
            val safeRatio =
                if (rawRatio.isFinite() && rawRatio > 0.05f) rawRatio.coerceIn(0.4f, 4f)
                else 16f / 9f
            val factor =
                when (stereoMode) {
                    "FSBS" -> 0.5f
                    "FOU" -> 2f
                    else -> 1f
                }
            val base = (safeRatio * factor).coerceIn(0.4f, 4f)
            val totalCropY = (cropTopFrac.coerceIn(0f, 0.25f) + cropBottomFrac.coerceIn(0f, 0.25f))
            val totalCropX = (cropLeftFrac.coerceIn(0f, 0.25f) + cropRightFrac.coerceIn(0f, 0.25f))
            val activeScaleY = (1f - totalCropY).coerceIn(0.45f, 1f)
            val activeScaleX = (1f - totalCropX).coerceIn(0.45f, 1f)
            (base * activeScaleX / activeScaleY).coerceIn(0.4f, 4f)
        }
    }

fun computeFittedVideoRect(
    windowW: Float,
    windowH: Float,
    rawRatio: Float,
    aspectPreset: Int = 0,
    stereoMode: String = "2D",
    glowMargin: Float = 0f,
    cropTopFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
    cropLeftFrac: Float = 0f,
    cropRightFrac: Float = 0f,
): FittedVideoRect {
    val safeW = windowW.coerceAtLeast(1f)
    val safeH = windowH.coerceAtLeast(1f)
    val aspect =
        effectiveVideoAspect(
            rawRatio,
            aspectPreset,
            stereoMode,
            cropTopFrac,
            cropBottomFrac,
            cropLeftFrac,
            cropRightFrac,
        )
    val margin = glowMargin.coerceIn(0f, min(safeW, safeH) * 0.35f)
    val availW = (safeW - margin * 2f).coerceAtLeast(1f)
    val availH = (safeH - margin * 2f).coerceAtLeast(1f)

    val fittedW: Float
    val fittedH: Float
    if (availW / availH >= aspect) {
        fittedH = availH
        fittedW = min(availW, fittedH * aspect)
    } else {
        fittedW = availW
        fittedH = min(availH, fittedW / aspect)
    }
    return FittedVideoRect(
        left = (safeW - fittedW) * 0.5f,
        top = (safeH - fittedH) * 0.5f,
        width = fittedW,
        height = fittedH,
        aspect = aspect,
    )
}

/**
 * Computes the concave Y-axis inward yaw angle (degrees, non-negative) for the left (`+yaw`) and
 * right (`-yaw`) spatial wings based on real viewing-distance geometry (`~1.76 m` sightline to the
 * side wing center outside the fitted video edge) with a `C¹`-smooth ergonomic shoulder capping
 * ultrawide screens softly at `28°`:
 *
 * - Non-positive / `NaN` / `-∞`: safely returns `0°`.
 * - Narrow portrait (`500..650 dp`): stays gently wrapped at **`12.2°..14.5°`** (never flat).
 * - 4:3 / squarish (`~960 dp`): wraps naturally at **`~19.1°`**.
 * - Standard 16:9 (`1280 dp`): wraps at **`~23.3°`**.
 * - Default cinema 16:9 (`1600 dp`): wraps at **`~25.9°`**.
 * - Ultrawide (`>= 1900 dp` / `+∞`): softly approaches and caps at **`28°`**.
 */
fun computeSideWingYawDegrees(videoWidthDp: Float): Float {
    if (videoWidthDp.isNaN() || videoWidthDp <= 0f) return 0f
    if (videoWidthDp == Float.POSITIVE_INFINITY) return 28f
    val wingCenterOffsetDp = videoWidthDp * 0.5f + 130f
    val viewDistanceDp = 1760f
    val rawDeg = (atan(wingCenterOffsetDp.toDouble() / viewDistanceDp.toDouble()) * (180.0 / PI)).toFloat()
    val kneeDeg = 19.5f
    val maxDeg = 28f
    val shaped =
        if (rawDeg <= kneeDeg) {
            rawDeg
        } else {
            val span = (maxDeg - kneeDeg).toDouble()
            (kneeDeg + span * tanh((rawDeg - kneeDeg).toDouble() / span)).toFloat()
        }
    return shaped.coerceIn(12f, maxDeg)
}

/**
 * Computes the shared dynamic height (dp) for left and right spatial wings so both wings offer
 * generous vertical reading space for Bilibili details/playlists and comments:
 * - Widescreen (`videoWidthDp >= 760 dp`): because the bottom control capsule (`<= 704 dp`) sits
 *   strictly inside the video width with zero horizontal overlap against side wings, wings track
 *   **`100%`** of `videoHeightDp` clamped to **`[680, 920] dp`** with NO artificial video-height
 *   clearance cap — allowing wings on compact 16:9 (`960×540`, `1100×619`) or 2.39:1 Cinemascope
 *   (`1280×535`, `1600×670`) windows to extend cleanly above/below the screen at `680 dp`, while
 *   default `1600×900` reaches `900 dp` and `1920×1080` caps gracefully at `920 dp`.
 * - Narrow / portrait (`videoWidthDp < 760 dp`): smoothly transitions height fraction (`1.00 -> 0.80`),
 *   ceiling (`920 -> 740 dp`), floor (`680 -> 320 dp`), and bottom-bar clearance cap
 *   (`videoHeightDp - 48 dp` at full narrow) so 9:16 portrait windows keep `>= 24 dp` bottom inset
 *   and never collide with the wider `600..640 dp` bottom control bar.
 */
fun computeSideWingHeightDp(
    videoHeightDp: Float,
    videoWidthDp: Float = 1600f,
): Float {
    if (!videoHeightDp.isFinite() || videoHeightDp <= 0f) return 680f
    val safeW =
        when {
            videoWidthDp.isNaN() || videoWidthDp <= 0f -> 400f
            videoWidthDp == Float.POSITIVE_INFINITY -> 1600f
            else -> videoWidthDp
        }
    val narrowFactor = ((760f - safeW) / (760f - 650f)).coerceIn(0f, 1f)
    val heightFraction = 1.00f - 0.20f * narrowFactor
    val maxHeight = 920f - 180f * narrowFactor
    val minHeight = 680f - 360f * narrowFactor
    val target = videoHeightDp * heightFraction
    val effectiveMax =
        if (narrowFactor > 0f) {
            val narrowCap = (videoHeightDp - 48f).coerceAtLeast(minHeight)
            val blendedCap = maxHeight + (narrowCap - maxHeight) * narrowFactor
            min(maxHeight, blendedCap).coerceAtLeast(minHeight)
        } else {
            maxHeight
        }
    return target.coerceIn(minHeight, effectiveMax)
}

/**
 * Computes the width (dp) of the floating bottom playback control capsule.
 *
 * - Single movie / live (`hasEpisodeSeries == false`): clamps `(windowWidthDp - 80)` into `[600, 704] dp`.
 * - Multi-episode / multi-part series (`hasEpisodeSeries == true`): raises the floor to `640 dp`
 *   so the symmetric 5-button center transport (`250 dp`) leaves `>= 173 dp` on both left and right
 *   zones (keeping the 4-icon `170 dp` right cluster and up-to-4-icon left cluster squeeze-free on
 *   narrow / portrait windows).
 */
fun computeBottomControlBarWidthDp(
    windowWidthDp: Float,
    hasEpisodeSeries: Boolean,
): Float {
    val minWidth = if (hasEpisodeSeries) 640f else 600f
    val maxWidth = 704f
    if (windowWidthDp.isNaN() || windowWidthDp <= 0f) return minWidth
    if (windowWidthDp == Float.POSITIVE_INFINITY) return maxWidth
    return (windowWidthDp - 80f).coerceIn(minWidth, maxWidth)
}

/**
 * Spatial Augment offsets anchored to the actual fitted video edge instead of the outer WindowContainer
 * bounds — keeps bottom capsule & side wings tightly hugged to the cinema screen after any window resize,
 * aspect ratio change, letterbox crop, or Ambient Edge Glow margin.
 */
data class PlayerAugmentOffsets(
    val bottomBarOffsetY: Float,
    val bottomPopupOffsetY: Float,
    val topDanmakuOffsetY: Float,
    val rightDrawerOffsetX: Float,
    val leftWingOffsetX: Float,
    val sidePanelHeight: Float,
    val sideWingYawDegrees: Float = 26f,
)

fun computePlayerAugmentOffsets(
    windowW: Float,
    windowH: Float,
    fittedRect: FittedVideoRect,
): PlayerAugmentOffsets {
    val horizInset = ((windowW - fittedRect.width) * 0.5f).coerceAtLeast(0f)
    val vertInset = ((windowH - fittedRect.height) * 0.5f).coerceAtLeast(0f)
    return PlayerAugmentOffsets(
        bottomBarOffsetY = -vertInset + 14f,
        bottomPopupOffsetY = -vertInset + 2f,
        topDanmakuOffsetY = vertInset - 10f,
        rightDrawerOffsetX = -horizInset + 12f,
        leftWingOffsetX = horizInset - 10f,
        sidePanelHeight = computeSideWingHeightDp(fittedRect.height, fittedRect.width),
        sideWingYawDegrees = computeSideWingYawDegrees(fittedRect.width),
    )
}

/**
 * Maps `areaRatio` (`0.2..1.0`) to an intuitive bounded row count (`2..5` rows) for the above-screen
 * floating danmaku strip so `100%` never expands endlessly toward the ceiling.
 */
fun computeAboveScreenDanmakuRowCount(areaRatio: Float): Int {
    val safeArea = areaRatio.coerceIn(0.2f, 1f)
    val t = ((safeArea - 0.2f) / 0.8f).coerceIn(0f, 1f)
    return (2 + (t * 3f).roundToInt()).coerceIn(2, 5)
}

/**
 * Computes the height (dp) of the dedicated non-touchable above-screen danmaku spatial Augment,
 * scaling cleanly with user `area` (`2..5` rows) while staying balanced above the top video bezel.
 */
fun computeAboveScreenDanmakuHeightDp(videoHeightDp: Float, areaRatio: Float): Float {
    val safeH = videoHeightDp.coerceAtLeast(320f)
    val rows = computeAboveScreenDanmakuRowCount(areaRatio)
    val laneDp = safeH * (36f / 720f)
    return (rows * laneDp + 18f).coerceIn(104f, 256f)
}

enum class GestureHudAnchor {
    BELOW_SCREEN,
    ABOVE_BOTTOM_BAR,
    ABOVE_SCREEN,
    CENTER_SCREEN,
}

enum class GestureHudAvoidance {
    NONE,
    SHIFTED_ABOVE_BOTTOM_BAR,
    LIFTED_OVER_ABOVE_DANMAKU,
    ELEVATED_OVER_ON_SCREEN_DANMAKU,
}

/**
 * Pure JVM placement descriptor for the morphing spatial gesture feedback capsule, resolving
 * all 3 user-preferred positions (`BELOW_SCREEN`, `ABOVE_SCREEN`, `CENTER_SCREEN`) with full
 * bottom-bar and Bilibili above-screen / on-screen 3D danmaku collision avoidance.
 */
data class GestureHudPlacement(
    val anchor: GestureHudAnchor,
    val offsetYDp: Float,
    val zOffsetDp: Float,
    val avoidance: GestureHudAvoidance,
)

const val GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA = 0.35f
const val GESTURE_ABOVE_DANMAKU_DIM_ALPHA = 0.25f

fun resolveGestureHudPlacement(
    preferredPosition: dev.njzy.purevideo.core.model.GestureHudPosition,
    augmentOffsets: PlayerAugmentOffsets,
    bottomBarVisible: Boolean,
    hasBottomPopoverOpen: Boolean = false,
    showAboveScreenDanmaku: Boolean = false,
    aboveDanmakuStripHeightDp: Float = 0f,
    onScreenDanmakuActive: Boolean = false,
    dmDepthDp: Float = 0f,
    dmTiltDeg: Float = 0f,
): GestureHudPlacement {
    val safeDmDepth = if (dmDepthDp.isFinite()) dmDepthDp.coerceIn(0f, 24f) else 0f
    val safeTiltDeg = if (dmTiltDeg.isFinite()) dmTiltDeg.coerceIn(0f, 35f) else 0f
    val safeStripH = if (aboveDanmakuStripHeightDp.isFinite()) aboveDanmakuStripHeightDp.coerceAtLeast(0f) else 0f

    return when (preferredPosition) {
        dev.njzy.purevideo.core.model.GestureHudPosition.BELOW_SCREEN -> {
            if (!bottomBarVisible) {
                GestureHudPlacement(
                    anchor = GestureHudAnchor.BELOW_SCREEN,
                    offsetYDp = augmentOffsets.bottomBarOffsetY,
                    zOffsetDp = 28f,
                    avoidance = GestureHudAvoidance.NONE,
                )
            } else if (!hasBottomPopoverOpen) {
                GestureHudPlacement(
                    anchor = GestureHudAnchor.ABOVE_BOTTOM_BAR,
                    offsetYDp = augmentOffsets.bottomBarOffsetY - 12f,
                    zOffsetDp = 42f,
                    avoidance = GestureHudAvoidance.SHIFTED_ABOVE_BOTTOM_BAR,
                )
            } else {
                GestureHudPlacement(
                    anchor = GestureHudAnchor.ABOVE_BOTTOM_BAR,
                    offsetYDp = augmentOffsets.bottomPopupOffsetY - 76f,
                    zOffsetDp = 48f,
                    avoidance = GestureHudAvoidance.SHIFTED_ABOVE_BOTTOM_BAR,
                )
            }
        }

        dev.njzy.purevideo.core.model.GestureHudPosition.ABOVE_SCREEN -> {
            if (!showAboveScreenDanmaku) {
                GestureHudPlacement(
                    anchor = GestureHudAnchor.ABOVE_SCREEN,
                    offsetYDp = augmentOffsets.topDanmakuOffsetY,
                    zOffsetDp = 24f,
                    avoidance = GestureHudAvoidance.NONE,
                )
            } else {
                // Hug the top screen edge directly in front of the overhead 3D danmaku strip
                // (with forward +Z tilt clearance and smooth danmaku dimming) instead of pushing
                // the HUD 180+ dp up onto the ceiling.
                val tiltForwardZ =
                    (safeStripH * sin(safeTiltDeg.toDouble() * PI / 180.0)).toFloat().coerceAtLeast(0f)
                val clearedZ = max(24f, safeDmDepth + tiltForwardZ + 14f)
                GestureHudPlacement(
                    anchor = GestureHudAnchor.ABOVE_SCREEN,
                    offsetYDp = augmentOffsets.topDanmakuOffsetY,
                    zOffsetDp = clearedZ,
                    avoidance = GestureHudAvoidance.LIFTED_OVER_ABOVE_DANMAKU,
                )
            }
        }

        dev.njzy.purevideo.core.model.GestureHudPosition.CENTER_SCREEN -> {
            val zDp = max(16f, safeDmDepth + 12f)
            GestureHudPlacement(
                anchor = GestureHudAnchor.CENTER_SCREEN,
                offsetYDp = 0f,
                zOffsetDp = zDp,
                avoidance =
                    if (onScreenDanmakuActive) GestureHudAvoidance.ELEVATED_OVER_ON_SCREEN_DANMAKU
                    else GestureHudAvoidance.NONE,
            )
        }
    }
}

/**
 * Computes the target opacity multiplier for `ON_SCREEN` Bilibili danmaku so centered active
 * continuous gestures (`LONG_PRESS_SPEED` / `HORIZONTAL_SCRUB`) dim competing danmaku to `0.35f`
 * and restore immediately to `1.0f` on release.
 */
fun resolveOnScreenDanmakuAlphaMultiplier(
    preferredPosition: dev.njzy.purevideo.core.model.GestureHudPosition,
    activePhase: SpatialGesturePhase,
    onScreenDanmakuActive: Boolean,
): Float {
    if (!onScreenDanmakuActive) return 1f
    if (preferredPosition != dev.njzy.purevideo.core.model.GestureHudPosition.CENTER_SCREEN) return 1f
    return when (activePhase) {
        SpatialGesturePhase.LONG_PRESS_SPEED,
        SpatialGesturePhase.HORIZONTAL_SCRUB -> GESTURE_CENTER_ON_SCREEN_DANMAKU_DIM_ALPHA
        else -> 1f
    }
}

/**
 * Computes the target opacity multiplier for overhead (`ABOVE_SCREEN`) Bilibili 3D danmaku when
 * the gesture HUD overlays it directly above the cinema screen's top edge, keeping both the Mini
 * progress bar and preview thumbnail crisp while restoring full danmaku opacity on release.
 */
fun resolveAboveScreenDanmakuAlphaMultiplier(
    preferredPosition: dev.njzy.purevideo.core.model.GestureHudPosition,
    hudVisible: Boolean,
    aboveScreenDanmakuActive: Boolean,
): Float {
    if (!aboveScreenDanmakuActive || !hudVisible) return 1f
    if (preferredPosition != dev.njzy.purevideo.core.model.GestureHudPosition.ABOVE_SCREEN) return 1f
    return GESTURE_ABOVE_DANMAKU_DIM_ALPHA
}

/** Target Spatial WindowContainer size (dp) adapted to video aspect ratio and optional glow margin. */
data class TargetWindowSize(
    val widthDp: Int,
    val heightDp: Int,
)

fun computeTargetPlayerWindowSize(
    preferredWidthDp: Int,
    videoAspect: Float,
    glowMarginDp: Float = 0f,
    minWidthDp: Int = 480,
    maxWidthDp: Int = 2700,
    minHeightDp: Int = 320,
    maxHeightDp: Int = 1800,
): TargetWindowSize {
    val safeAspect =
        if (videoAspect.isFinite() && videoAspect > 0.1f) videoAspect.coerceIn(0.45f, 3.2f)
        else 16f / 9f
    val margin2 = glowMarginDp.coerceAtLeast(0f) * 2f
    val baseW = preferredWidthDp.coerceIn(640, maxWidthDp).toFloat()
    val std16x9 = 16f / 9f

    val rawContentW: Float
    val rawContentH: Float
    if (safeAspect < 1f) {
        // Portrait video: anchor height to preferred 16:9 cinema height so it stays balanced & tight
        val targetH = (baseW / std16x9).coerceIn(minHeightDp.toFloat(), maxHeightDp.toFloat())
        rawContentH = (targetH - margin2).coerceAtLeast(240f)
        rawContentW = rawContentH * safeAspect
    } else if (safeAspect < std16x9 - 0.03f) {
        // Tall landscape (e.g. 4:3, 3:2, 1:1): cap height slightly above preferred 16:9 height so
        // controls & PICO bottom icon never get pushed off the bottom of the field of view
        val maxComfyH = (baseW / std16x9 * 1.08f).coerceIn(minHeightDp.toFloat(), maxHeightDp.toFloat())
        val uncappedW = (baseW - margin2).coerceAtLeast(320f)
        val uncappedH = uncappedW / safeAspect
        if (uncappedH + margin2 > maxComfyH) {
            rawContentH = (maxComfyH - margin2).coerceAtLeast(240f)
            rawContentW = rawContentH * safeAspect
        } else {
            rawContentW = uncappedW
            rawContentH = uncappedH
        }
    } else {
        rawContentW = (baseW - margin2).coerceAtLeast(320f)
        rawContentH = rawContentW / safeAspect
    }

    var w = rawContentW + margin2
    var h = rawContentH + margin2
    if (h > maxHeightDp) {
        val scale = (maxHeightDp - margin2).coerceAtLeast(240f) / rawContentH
        w = rawContentW * scale + margin2
        h = maxHeightDp.toFloat()
    }
    if (w > maxWidthDp) {
        val scale = (maxWidthDp - margin2).coerceAtLeast(320f) / rawContentW
        h = rawContentH * scale + margin2
        w = maxWidthDp.toFloat()
    }
    return TargetWindowSize(
        widthDp = w.roundToInt().coerceIn(minWidthDp, maxWidthDp),
        heightDp = h.roundToInt().coerceIn(minHeightDp, maxHeightDp),
    )
}

/**
 * Infers the user's preferred 16:9-equivalent cinema width after a manual corner-drag resize,
 * and signals whether the window container drifted out of aspect with the video (which would
 * leave empty gaps separating controls and the PICO bottom bar icon from the movie screen).
 */
data class DraggedPlayerSnapResult(
    val newPreferredWidthDp: Int,
    val preferredChanged: Boolean,
    val needsAspectSnap: Boolean,
)

fun evaluateDraggedPlayerWindow(
    actualWidthDp: Int,
    actualHeightDp: Int,
    fittedWidthDp: Float,
    fittedHeightDp: Float,
    videoAspect: Float,
    currentPreferredWidthDp: Int,
    glowMarginDp: Float = 0f,
): DraggedPlayerSnapResult {
    val safeAspect =
        if (videoAspect.isFinite() && videoAspect > 0.1f) videoAspect.coerceIn(0.45f, 3.2f)
        else 16f / 9f
    val std16x9 = 16f / 9f
    val inferredW =
        when {
            safeAspect < 1f -> (fittedHeightDp * std16x9).roundToInt()
            safeAspect < std16x9 - 0.03f -> (fittedHeightDp * std16x9 / 1.08f).roundToInt()
            else -> fittedWidthDp.roundToInt()
        }.coerceIn(640, 2700)
    val preferredChanged = kotlin.math.abs(inferredW - currentPreferredWidthDp) >= 24
    val chosenPreferred = if (preferredChanged) inferredW else currentPreferredWidthDp
    val ideal =
        computeTargetPlayerWindowSize(
            preferredWidthDp = chosenPreferred,
            videoAspect = safeAspect,
            glowMarginDp = glowMarginDp,
        )
    val needsSnap =
        kotlin.math.abs(actualWidthDp - ideal.widthDp) > WINDOW_RESIZE_CONVERGENCE_TOLERANCE_DP ||
            kotlin.math.abs(actualHeightDp - ideal.heightDp) > WINDOW_RESIZE_CONVERGENCE_TOLERANCE_DP
    return DraggedPlayerSnapResult(
        newPreferredWidthDp = chosenPreferred,
        preferredChanged = preferredChanged,
        needsAspectSnap = needsSnap,
    )
}

// PICO OS 6 CaptionBarType.AutomaticHide 自身已内置约 3 秒隐藏倒计时，将其与底栏真实自动收起并行同步，避免系统底栏在播放控条卸载后额外滞留。
const val PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS = 0L
const val PLAYER_CONTROLS_AUTO_HIDE_MS = 4_500L
const val PLAYER_LOCK_PILL_AUTO_HIDE_MS = 3_000L
const val PLAYER_CONTROLS_FADE_OUT_MS = 220L
const val WINDOW_RESIZE_UNLOCK_SETTLE_MS = 35L
const val WINDOW_RESIZE_CONVERGENCE_TOLERANCE_DP = 16
const val WINDOW_RESIZE_MATCH_TOLERANCE_DP = 12

enum class PlayerControlsAutoHideDecision {
    KEEP_VISIBLE,
    AUTO_HIDE,
}

/**
 * Pure JVM deterministic auto-hide policy for the bottom playback control capsule & lock pill:
 * - Normal playback (`!locked`): auto-hides after [PLAYER_CONTROLS_AUTO_HIDE_MS] (`4.5 s`) when
 *   actively playing, with no blocking side drawer (persistent Bilibili Dual Wings do NOT block!),
 *   no bottom popover, no timeline scrub/tap preview, no auto-next countdown, and no error dialog.
 * - Locked mode (`locked == true`): auto-hides the floating "解锁控制" capsule after
 *   [PLAYER_LOCK_PILL_AUTO_HIDE_MS] (`3.0 s`) whenever no error dialog is active.
 */
fun resolvePlayerControlsAutoHide(
    visible: Boolean,
    locked: Boolean,
    activePlaying: Boolean,
    elapsedSinceLastTouchMs: Long,
    hasBlockingDrawer: Boolean,
    hasBottomPopoverOpen: Boolean,
    isTimelineScrubbing: Boolean,
    autoNextCountdownSec: Int,
    hasError: Boolean,
    normalTimeoutMs: Long = PLAYER_CONTROLS_AUTO_HIDE_MS,
    lockedTimeoutMs: Long = PLAYER_LOCK_PILL_AUTO_HIDE_MS,
): PlayerControlsAutoHideDecision {
    if (!visible || hasError) return PlayerControlsAutoHideDecision.KEEP_VISIBLE
    val elapsed = elapsedSinceLastTouchMs.coerceAtLeast(0L)
    if (locked) {
        return if (elapsed >= lockedTimeoutMs) PlayerControlsAutoHideDecision.AUTO_HIDE
        else PlayerControlsAutoHideDecision.KEEP_VISIBLE
    }
    if (
        !activePlaying ||
            hasBlockingDrawer ||
            hasBottomPopoverOpen ||
            isTimelineScrubbing ||
            autoNextCountdownSec > 0
    ) {
        return PlayerControlsAutoHideDecision.KEEP_VISIBLE
    }
    return if (elapsed >= normalTimeoutMs) PlayerControlsAutoHideDecision.AUTO_HIDE
    else PlayerControlsAutoHideDecision.KEEP_VISIBLE
}

/**
 * Returns true when Bilibili VOD is actively in persistent Dual Wings viewing mode
 * (Left wing open on Detail/Danmaku + Right wing open on Comments with persisted preference ON).
 * Unlike blocking settings drawers (`银幕`/`画质`/`字幕`/etc.), persistent Dual Wings are passive
 * companion panes: the bottom control bar & system CaptionBar still auto-fade after 3.5 s and
 * screen taps toggle bottom-bar visibility while keeping both wings pinned.
 */
fun isPersistentBiliDualWingsActive(
    isBili: Boolean,
    isLive: Boolean,
    biliDualWingsPref: Boolean,
    panel: String,
    leftPanel: String,
): Boolean = isBili && !isLive && biliDualWingsPref && panel == "评论" && leftPanel.isNotEmpty()

/**
 * Returns true when a `Kind.PLUGIN` VOD (e.g. YouTube) is actively in persistent Dual Wings
 * viewing mode (Left wing open on Detail + Right wing open on Comments with persisted preference ON),
 * matching Bilibili `v1.0.52` so the bottom control bar auto-fades and screen taps toggle ONLY the
 * bottom bar while keeping BOTH wings pinned visible.
 */
fun isPersistentPluginDualWingsActive(
    isPlugin: Boolean,
    isLive: Boolean,
    pluginDualWingsPref: Boolean,
    panel: String,
    leftPanel: String,
): Boolean = isPlugin && !isLive && pluginDualWingsPref && panel == "评论" && leftPanel.isNotEmpty()

/**
 * Returns true when a blocking/modal player side drawer is open (technical settings drawer or a
 * non-persistent temporary 选集/详情 left wing) that should keep controls & CaptionBar pinned and
 * absorb the first screen tap to dismiss.
 */
fun hasBlockingPlayerDrawer(
    panel: String,
    leftPanel: String,
    persistentBiliDualWings: Boolean,
): Boolean {
    if (persistentBiliDualWings) return false
    return panel.isNotEmpty() || leftPanel == "选集" || leftPanel == "详情"
}

enum class PlayerScreenTapAction {
    CLOSE_RIGHT_PANEL,
    CLOSE_LEFT_WING,
    TOUCH_LOCKED,
    WAKE_IDLE_CONTROLS,
    HIDE_CONTROLS,
    SHOW_CONTROLS,
}

/**
 * Pure JVM resolver for tapping the cinema video screen:
 * - Blocking right drawer -> dismiss right drawer.
 * - Non-persistent temporary left wing (`选集` or single-open `详情`) -> dismiss left wing.
 * - Persistent Bilibili Dual Wings -> leave BOTH wings open and toggle bottom-bar visibility
 *   normally (`barIdle` 1-tap wake, visible -> hide, hidden -> show).
 */
fun resolvePlayerScreenTapAction(
    panel: String,
    leftPanel: String,
    persistentBiliDualWings: Boolean,
    locked: Boolean,
    visible: Boolean,
    barIdle: Boolean,
    elapsedSinceLastTouchMs: Long,
): PlayerScreenTapAction =
    when {
        !persistentBiliDualWings && panel.isNotEmpty() -> PlayerScreenTapAction.CLOSE_RIGHT_PANEL
        !persistentBiliDualWings && (leftPanel == "选集" || leftPanel == "详情") ->
            PlayerScreenTapAction.CLOSE_LEFT_WING
        locked -> PlayerScreenTapAction.TOUCH_LOCKED
        visible && barIdle && elapsedSinceLastTouchMs >= PLAYER_CONTROLS_AUTO_HIDE_MS ->
            PlayerScreenTapAction.WAKE_IDLE_CONTROLS
        visible -> PlayerScreenTapAction.HIDE_CONTROLS
        else -> PlayerScreenTapAction.SHOW_CONTROLS
    }

data class PlayerLockStateTransition(
    val locked: Boolean,
    val nextPanel: String,
    val nextLeftPanel: String,
    val preservedBiliDualWingsPref: Boolean,
)

/**
 * Pure JVM transition when tapping the player Lock button: temporarily clears both side wings
 * for an unobstructed locked screen while preserving the user's persisted `biliDualWings` flag.
 */
fun resolvePlayerLockTransition(biliDualWingsPref: Boolean): PlayerLockStateTransition =
    PlayerLockStateTransition(
        locked = true,
        nextPanel = "",
        nextLeftPanel = "",
        preservedBiliDualWingsPref = biliDualWingsPref,
    )

/**
 * Pure JVM resolver deciding whether the PICO OS 6 bottom system CaptionBar / App Icon should
 * remain visible (`CaptionBarType.Default`) or auto-hide (`CaptionBarType.AutomaticHide`) in
 * playback mode, keeping the system drag handle synchronized with PureVideo's own control bar.
 */
fun resolvePlayerCaptionBarVisible(
    visible: Boolean,
    barIdle: Boolean,
    locked: Boolean,
    panel: String,
    leftPanel: String,
    hasBottomPopoverOpen: Boolean,
    hasError: Boolean,
    autoNextCountdownSec: Int,
    isScrubbing: Boolean = false,
    persistentBiliDualWings: Boolean = false,
): Boolean {
    if (
        hasBlockingPlayerDrawer(panel, leftPanel, persistentBiliDualWings) ||
            hasBottomPopoverOpen ||
            hasError ||
            autoNextCountdownSec > 0 ||
            isScrubbing
    ) {
        return true
    }
    if (locked) return visible
    return visible && !barIdle
}

/**
 * Returns the hide delay (ms) before switching CaptionBar to `AutomaticHide`:
 * - Explicit user hide (`!controlsVisible`) or locked hide -> `0L` (immediate).
 * - Idle playback auto-fade (`controlsVisible && barIdle && !locked`) -> [PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS]
 *   (`0L`) so PICO OS 6 `CaptionBarType.AutomaticHide`'s built-in ~3 s countdown runs in parallel
 *   with our 2.2 s gaze fade-out buffer instead of stacking serially.
 * - Showing (`targetVisible == true`) -> `0L` (immediate).
 */
fun resolvePlayerCaptionBarTransitionDelayMs(
    targetVisible: Boolean,
    controlsVisible: Boolean,
    barIdle: Boolean,
    locked: Boolean,
): Long =
    if (!targetVisible && controlsVisible && barIdle && !locked) {
        PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS
    } else {
        0L
    }

/** Pure mirror of PICO OS 6 `ContainerResizeRestriction` for deterministic JVM testing. */
enum class WindowResizeLockMode {
    NON_UNIFORM,
    UNIFORM,
}

data class WindowResizePlan(
    val shouldResize: Boolean,
    val unlockBeforeResize: Boolean,
    val unlockSettleDelayMs: Long,
    val finalLockMode: WindowResizeLockMode,
)

/**
 * Computes the strict unlock -> resize -> re-lock execution plan for `HomePage()` so PICO OS 6
 * never clamps programmatic aspect-ratio transitions against a stale `UniformResizable` lock.
 */
fun resolveWindowResizePlan(
    isPlayer: Boolean,
    shouldApply: Boolean,
    forcePreset: Boolean,
    returningToBrowse: Boolean,
    actualWidthDp: Int,
    actualHeightDp: Int,
    targetWidthDp: Int,
    targetHeightDp: Int,
    currentLockMode: WindowResizeLockMode?,
): WindowResizePlan {
    val finalLock =
        if (isPlayer) WindowResizeLockMode.UNIFORM
        else WindowResizeLockMode.NON_UNIFORM
    val matchesActual =
        actualWidthDp > 0 &&
            actualHeightDp > 0 &&
            kotlin.math.abs(actualWidthDp - targetWidthDp) <= WINDOW_RESIZE_MATCH_TOLERANCE_DP &&
            kotlin.math.abs(actualHeightDp - targetHeightDp) <= WINDOW_RESIZE_MATCH_TOLERANCE_DP
    val shouldResize = shouldApply && (forcePreset || returningToBrowse || !matchesActual)
    val unlockBeforeResize =
        shouldResize && currentLockMode != WindowResizeLockMode.NON_UNIFORM
    val unlockSettleDelayMs =
        if (unlockBeforeResize) WINDOW_RESIZE_UNLOCK_SETTLE_MS else 0L
    return WindowResizePlan(
        shouldResize = shouldResize,
        unlockBeforeResize = unlockBeforeResize,
        unlockSettleDelayMs = unlockSettleDelayMs,
        finalLockMode = finalLock,
    )
}

fun hasWindowResizeConverged(
    actualWidthDp: Int,
    actualHeightDp: Int,
    targetWidthDp: Int,
    targetHeightDp: Int,
    toleranceDp: Int = WINDOW_RESIZE_CONVERGENCE_TOLERANCE_DP,
): Boolean {
    if (actualWidthDp <= 0 || actualHeightDp <= 0) return true
    return kotlin.math.abs(actualWidthDp - targetWidthDp) <= toleranceDp &&
        kotlin.math.abs(actualHeightDp - targetHeightDp) <= toleranceDp
}

/** Result of checking whether outer WindowContainer drifted >16dp from fitted video bounds. */
data class PlayerWindowDriftCheck(
    val drifted: Boolean,
    val shouldRecover: Boolean,
    val signature: String,
    val excessWidthDp: Int,
    val excessHeightDp: Int,
)

fun evaluatePlayerWindowAspectDrift(
    actualWidthDp: Int,
    actualHeightDp: Int,
    fittedWidthDp: Float,
    fittedHeightDp: Float,
    targetWidthDp: Int,
    targetHeightDp: Int,
    glowMarginDp: Float,
    previousRecoverySig: String,
    toleranceDp: Int = WINDOW_RESIZE_CONVERGENCE_TOLERANCE_DP,
): PlayerWindowDriftCheck {
    if (actualWidthDp <= 0 || actualHeightDp <= 0) {
        return PlayerWindowDriftCheck(false, false, "", 0, 0)
    }
    val margin2 = glowMarginDp.coerceAtLeast(0f) * 2f
    val excessW = (actualWidthDp - (fittedWidthDp + margin2)).roundToInt().coerceAtLeast(0)
    val excessH = (actualHeightDp - (fittedHeightDp + margin2)).roundToInt().coerceAtLeast(0)
    val offFromFitted = excessW > toleranceDp || excessH > toleranceDp
    val offFromTarget =
        kotlin.math.abs(actualWidthDp - targetWidthDp) > toleranceDp ||
            kotlin.math.abs(actualHeightDp - targetHeightDp) > toleranceDp
    val drifted = offFromFitted && offFromTarget
    val sig = "${actualWidthDp}x${actualHeightDp}->${targetWidthDp}x${targetHeightDp}"
    val shouldRecover = drifted && sig != previousRecoverySig
    return PlayerWindowDriftCheck(
        drifted = drifted,
        shouldRecover = shouldRecover,
        signature = if (drifted) sig else "",
        excessWidthDp = excessW,
        excessHeightDp = excessH,
    )
}

/** Adaptive text subtitle metrics strictly bounded inside the fitted video rect. */
data class TextSubtitleLayout(
    val maxWidth: Float,
    val horizontalPadding: Float,
    val fontSizeSp: Float,
    val bottomMargin: Float,
)

fun computeTextSubtitleLayout(
    videoW: Float,
    videoH: Float,
    userFontSp: Float,
    userHeightFrac: Float,
): TextSubtitleLayout {
    val safeW = videoW.coerceAtLeast(1f)
    val safeH = videoH.coerceAtLeast(1f)
    // Scale proportionally to video height (900 dp = baseline 1600x900 cinema window)
    val scale = (safeH / 900f).coerceIn(0.42f, 1.85f)
    val fontSp = (userFontSp * scale).coerceIn(11f, 64f)
    val maxWidth = safeW * 0.88f
    val horizPad = ((safeW - maxWidth) * 0.5f).coerceAtLeast(6f)
    // Reserve space for at least 2 lines so bottom margin can never push subtitles out of top edge
    val minBottom = (safeH * 0.03f).coerceAtLeast(4f)
    val maxBottom = (safeH - fontSp * 2.4f).coerceAtLeast(0f)
    val desiredBottom = safeH * userHeightFrac.coerceIn(0f, 0.7f)
    val clampedBottom =
        if (maxBottom <= minBottom) maxBottom
        else desiredBottom.coerceIn(minBottom, maxBottom)
    return TextSubtitleLayout(
        maxWidth = maxWidth,
        horizontalPadding = horizPad,
        fontSizeSp = fontSp,
        bottomMargin = clampedBottom,
    )
}

/** Clamped destination rect for Blu-ray PGS bitmap subtitles inside [0, videoW] x [0, videoH]. */
data class PgsCueRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

fun computePgsCueRect(
    videoW: Float,
    videoH: Float,
    bitmapW: Int,
    bitmapH: Int,
    cueSize: Float,
    cueBitmapHeight: Float,
    cuePosition: Float,
    cueLine: Float,
    userHeightFrac: Float,
    cropTopFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
): PgsCueRect {
    val safeW = videoW.coerceAtLeast(1f)
    val safeH = videoH.coerceAtLeast(1f)
    val bmpW = bitmapW.coerceAtLeast(1).toFloat()
    val bmpH = bitmapH.coerceAtLeast(1).toFloat()
    val cTop = cropTopFrac.coerceIn(0f, 0.25f)
    val cBot = cropBottomFrac.coerceIn(0f, 0.25f)
    val activeScale = (1f - cTop - cBot).coerceIn(0.45f, 1f)

    var dstW = safeW * (if (cueSize in 0.001f..1f) cueSize else 0.7f)
    var dstH =
        if (cueBitmapHeight in 0.001f..1f) safeH * (cueBitmapHeight / activeScale)
        else dstW * (bmpH / bmpW)

    // Uniformly shrink if bitmap aspect exceeds fitted video dimensions
    if (dstW > safeW || dstH > safeH) {
        val fit = min(safeW / max(dstW, 1f), safeH / max(dstH, 1f))
        dstW *= fit
        dstH *= fit
    }
    dstW = dstW.coerceIn(1f, safeW)
    dstH = dstH.coerceIn(1f, safeH)

    val rawX = if (cuePosition in 0f..1f) safeW * cuePosition else (safeW - dstW) * 0.5f
    val liftPx = safeH * (userHeightFrac.coerceIn(0f, 0.7f) - 0.1f)
    val effectiveLine =
        if (cueLine in 0f..1f && (cTop > 0.005f || cBot > 0.005f)) {
            ((cueLine - cTop) / activeScale).coerceIn(0.02f, 0.96f)
        } else {
            cueLine
        }
    val rawY =
        if (effectiveLine in 0f..1f) safeH * effectiveLine - liftPx
        else safeH * (1f - userHeightFrac.coerceIn(0f, 0.7f)) - dstH

    val clampedX = rawX.coerceIn(0f, (safeW - dstW).coerceAtLeast(0f))
    val clampedY = rawY.coerceIn(0f, (safeH - dstH).coerceAtLeast(0f))
    return PgsCueRect(x = clampedX, y = clampedY, width = dstW, height = dstH)
}

/** Dynamic per-comment placement strictly bounded inside [0, videoW] x [0, videoH]. */
data class DanmakuDrawPlacement(
    val x: Float,
    val topY: Float,
    val baselineY: Float,
    val laneHeight: Float,
    val fontSizePx: Float,
    val measuredWidthPx: Float,
)

fun computeDanmakuPlacement(
    videoW: Float,
    videoH: Float,
    mode: Int,
    danSize: Int,
    index: Int,
    progress: Float,
    areaRatio: Float,
    measureWidthAtFontPx: (Float) -> Float,
    dmScale: Float = 1f,
): DanmakuDrawPlacement {
    val safeW = videoW.coerceAtLeast(1f)
    val safeH = videoH.coerceAtLeast(1f)
    val scale = dmScale.coerceIn(0.65f, 1.6f)

    // Scale font & lane height directly with current fitted video height (720px reference)
    val baseFontPx = (safeH * (danSize.coerceIn(16, 32) / 720f) * scale).coerceIn(11f, 72f)
    val laneHeight = (safeH * (36f / 720f) * scale).coerceIn(16f, safeH)
    val topMargin = (safeH * 0.022f).coerceAtLeast(2f)
    val bottomMargin = (safeH * 0.025f).coerceAtLeast(2f)

    val maxTop = (safeH - laneHeight).coerceAtLeast(0f)
    val clampedArea = areaRatio.coerceIn(0.2f, 1f)
    val areaBottom = (safeH * clampedArea).coerceAtMost((safeH - bottomMargin).coerceAtLeast(laneHeight))
    val usableH = (areaBottom - topMargin).coerceAtLeast(laneHeight)
    val lanes = (usableH / laneHeight).toInt().coerceAtLeast(1)
    val lane = Math.floorMod(index, lanes)

    val isBottomCenter = mode == 4
    val isTopCenter = mode == 5
    val isCentered = isBottomCenter || isTopCenter

    var fontPx = baseFontPx
    var widthPx = measureWidthAtFontPx(fontPx).coerceAtLeast(0f)

    if (isCentered) {
        val maxCenterW = safeW * 0.92f
        if (widthPx > maxCenterW && widthPx > 1f) {
            val shrink = (maxCenterW / widthPx).coerceIn(0.35f, 1f)
            fontPx = (baseFontPx * shrink).coerceAtLeast(9f)
            widthPx = min(measureWidthAtFontPx(fontPx), maxCenterW)
        }
    }

    val x =
        if (isCentered) {
            val sidePad = safeW * 0.04f
            val maxX = (safeW - widthPx - sidePad).coerceAtLeast(0f)
            val minX = min(sidePad, maxX)
            ((safeW - widthPx) * 0.5f).coerceIn(minX, maxX)
        } else {
            safeW - (widthPx + safeW) * progress
        }

    val rawTopY =
        if (isBottomCenter) {
            val bottomLanes = ((safeH - bottomMargin - topMargin) / laneHeight).toInt().coerceAtLeast(1)
            val bLane = Math.floorMod(index, min(lanes, bottomLanes))
            safeH - bottomMargin - (bLane + 1) * laneHeight
        } else {
            topMargin + lane * laneHeight
        }

    val topY = rawTopY.coerceIn(0f, maxTop)
    val baselineY = (topY + laneHeight * 0.78f).coerceIn(fontPx.coerceAtMost(safeH), safeH)

    return DanmakuDrawPlacement(
        x = x,
        topY = topY,
        baselineY = baselineY,
        laneHeight = laneHeight,
        fontSizePx = fontPx,
        measuredWidthPx = widthPx,
    )
}

/** Aggregated spatial danmaku bubble produced by [foldDanmakuStream]. */
data class FoldedDanmaku(
    val text: String,
    val normalizedText: String,
    val firstAt: Long,
    val lastAt: Long,
    val color: Int,
    val mode: Int,
    val count: Int,
)

data class FoldedDanmakuStream(
    val items: List<FoldedDanmaku>,
    val activeIndex: Int,
)

private val DANMAKU_WHITESPACE_REGEX = Regex("\\s+")

private val TRAD_TO_SIMP: Map<Char, Char> =
    hashMapOf(
        '無' to '无', '進' to '进', '視' to '视', '頻' to '频', '畫' to '画', '質' to '质',
        '彈' to '弹', '電' to '电', '這' to '这', '個' to '个', '為' to '为', '爲' to '为',
        '時' to '时', '來' to '来', '國' to '国', '學' to '学', '會' to '会', '說' to '说',
        '過' to '过', '對' to '对', '點' to '点', '裡' to '里', '裏' to '里', '麼' to '么',
        '麽' to '么', '從' to '从', '與' to '与', '還' to '还', '沒' to '没', '發' to '发',
        '髮' to '发', '後' to '后', '經' to '经', '動' to '动', '現' to '现', '實' to '实',
        '體' to '体', '機' to '机', '當' to '当', '應' to '应', '讓' to '让', '給' to '给',
        '長' to '长', '風' to '风', '雲' to '云', '聲' to '声', '聽' to '听', '見' to '见',
        '觀' to '观', '愛' to '爱', '樂' to '乐', '夢' to '梦', '華' to '华', '萬' to '万',
        '億' to '亿', '極' to '极', '絕' to '绝', '頂' to '顶', '強' to '强', '讚' to '赞',
        '贊' to '赞', '帥' to '帅', '驚' to '惊', '嘆' to '叹', '歎' to '叹', '歲' to '岁',
        '願' to '愿', '總' to '总', '頭' to '头', '號' to '号', '專' to '专', '業' to '业',
        '變' to '变', '導' to '导', '師' to '师', '們' to '们', '嗎' to '吗', '請' to '请',
        '謝' to '谢', '錯' to '错', '難' to '难', '離' to '离', '關' to '关', '門' to '门',
        '問' to '问', '題' to '题', '錄' to '录', '製' to '制', '雙' to '双', '邊' to '边',
        '遠' to '远', '選' to '选', '達' to '达', '連' to '连', '歡' to '欢', '劇' to '剧',
        '場' to '场', '氣' to '气', '節' to '节', '戲' to '戏', '網' to '网', '評' to '评',
        '論' to '论', '傳' to '传', '統' to '统', '級' to '级', '線' to '线', '飛' to '飞',
        '淚' to '泪', '滿' to '满', '開' to '开', '結' to '结', '終' to '终', '勝' to '胜',
        '戰' to '战', '衝' to '冲', '裝' to '装', '備' to '备', '鏡' to '镜', '燈' to '灯',
        '顏' to '颜', '藝' to '艺', '術' to '术', '藍' to '蓝', '紅' to '红', '綠' to '绿',
        '黃' to '黄', '銀' to '银', '鐵' to '铁', '鋼' to '钢', '龍' to '龙', '鳳' to '凤',
        '鳥' to '鸟', '魚' to '鱼', '貓' to '猫', '錢' to '钱', '買' to '买', '賣' to '卖',
        '貴' to '贵', '寶' to '宝', '寫' to '写', '讀' to '读', '認' to '认', '識' to '识',
        '記' to '记', '講' to '讲', '談' to '谈', '語' to '语', '誰' to '谁', '該' to '该',
        '試' to '试', '證' to '证', '護' to '护', '報' to '报', '換' to '换', '據' to '据',
        '舉' to '举', '斷' to '断', '舊' to '旧', '歷' to '历', '條' to '条', '標' to '标',
        '樣' to '样', '權' to '权', '檔' to '档', '檢' to '检', '構' to '构', '畢' to '毕',
        '決' to '决', '測' to '测', '準' to '准', '溫' to '温', '漢' to '汉', '熱' to '热',
        '獨' to '独', '環' to '环', '產' to '产', '盡' to '尽', '確' to '确', '碼' to '码',
        '禮' to '礼', '稱' to '称', '積' to '积', '穩' to '稳', '簡' to '简', '類' to '类',
        '紀' to '纪', '約' to '约', '純' to '纯', '紙' to '纸', '細' to '细', '組' to '组',
        '絡' to '络', '繼' to '继', '續' to '续', '維' to '维', '緊' to '紧', '練' to '练',
        '義' to '义', '習' to '习', '聯' to '联', '職' to '职', '聰' to '聪', '腦' to '脑',
        '臉' to '脸', '興' to '兴', '處' to '处', '虛' to '虚', '補' to '补', '複' to '复',
        '親' to '亲', '覺' to '觉', '覽' to '览', '設' to '设', '許' to '许', '詞' to '词',
        '詩' to '诗', '話' to '话', '誇' to '夸', '誤' to '误', '課' to '课', '調' to '调',
        '議' to '议', '負' to '负', '財' to '财', '責' to '责', '敗' to '败', '貨' to '货',
        '費' to '费', '賞' to '赏', '贏' to '赢', '趕' to '赶', '輕' to '轻', '載' to '载',
        '較' to '较', '輩' to '辈', '輝' to '辉', '輪' to '轮', '輸' to '输', '轉' to '转',
        '運' to '运', '遲' to '迟', '鄉' to '乡', '醫' to '医', '釋' to '释', '鐘' to '钟',
        '鍵' to '键', '間' to '间', '聞' to '闻', '閱' to '阅', '隊' to '队', '陽' to '阳',
        '陰' to '阴', '際' to '际', '陸' to '陆', '險' to '险', '隨' to '随', '隱' to '隐',
        '隻' to '只', '雖' to '虽', '靈' to '灵', '靜' to '静', '響' to '响', '頁' to '页',
        '順' to '顺', '須' to '须', '預' to '预', '領' to '领', '顧' to '顾', '顯' to '显',
        '飄' to '飘', '飯' to '饭', '飲' to '饮', '養' to '养', '餘' to '余', '館' to '馆',
        '馬' to '马', '駕' to '驾', '驗' to '验', '鬆' to '松', '鬥' to '斗', '鬱' to '郁',
        '麗' to '丽', '麵' to '面', '黨' to '党', '齊' to '齐', '齡' to '龄',
    )

private val DANMAKU_EDGE_PUNCT: Set<Char> =
    hashSetOf(
        '《', '》', '【', '】', '「', '」', '『', '』',
        '(', ')', '[', ']', '!', '！', '?', '？',
        '。', '.', '~', '～',
    )

private val DANMAKU_REPEAT_PUNCT: Set<Char> =
    hashSetOf('!', '?', '。', '.', '~')

fun normalizeDanmakuText(raw: String): String {
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        val mapped =
            when {
                ch == '\u3000' -> ' '
                ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
                ch == '～' -> '~'
                else -> TRAD_TO_SIMP[ch] ?: ch
            }
        sb.append(mapped)
    }
    val collapsed = sb.toString().trim().replace(DANMAKU_WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)
    if (collapsed.isEmpty()) return ""

    // Collapse repeated inline punctuation (e.g. "!!!" -> "!", "。。。" -> "。")
    val deduped = StringBuilder(collapsed.length)
    var prev = '\u0000'
    for (ch in collapsed) {
        if (ch in DANMAKU_REPEAT_PUNCT && ch == prev) continue
        deduped.append(ch)
        prev = ch
    }
    val base = deduped.toString()

    // Strip leading/trailing book-title marks, brackets, and trailing/leading punctuation
    var start = 0
    var end = base.length
    while (start < end && (base[start].isWhitespace() || base[start] in DANMAKU_EDGE_PUNCT)) start++
    while (end > start && (base[end - 1].isWhitespace() || base[end - 1] in DANMAKU_EDGE_PUNCT)) end--
    val stripped = base.substring(start, end).trim()
    return if (stripped.isNotEmpty()) stripped else base
}

/**
 * Computes the horizontally clamped left X offset for the scrub-bar live time preview bubble
 * relative to the playback control capsule width, preventing overflow past either edge.
 */
fun computeScrubPreviewLeftX(
    fraction: Float,
    trackStartX: Float,
    trackWidth: Float,
    bubbleWidth: Float,
    containerWidth: Float,
    edgePadding: Float = 16f,
): Float {
    val safeContainer = containerWidth.coerceAtLeast(1f)
    val safeBubble = bubbleWidth.coerceIn(0f, safeContainer)
    val safeEdge = edgePadding.coerceIn(0f, ((safeContainer - safeBubble) * 0.5f).coerceAtLeast(0f))
    val anchorX = trackStartX + trackWidth.coerceAtLeast(0f) * fraction.coerceIn(0f, 1f)
    val rawLeft = anchorX - safeBubble * 0.5f
    val minLeft = safeEdge
    val maxLeft = (safeContainer - safeBubble - safeEdge).coerceAtLeast(minLeft)
    return rawLeft.coerceIn(minLeft, maxLeft)
}

/**
 * Intelligently folds repeated spam danmaku (matching [normalizeDanmakuText]) occurring within
 * [windowMs] (default 12 s) into a single spatial bubble with `count`, preserving:
 * - [FoldedDanmaku.firstAt] for accurate 1-tap seek jump to the start of the burst
 * - [FoldedDanmaku.lastAt] for live active-row highlighting while the burst is ongoing
 * Non-repeated danmaku stay independent with `count == 1`.
 */
fun foldDanmakuStream(
    items: List<Dan>,
    currentTimeMs: Long,
    windowMs: Long = 12_000L,
): FoldedDanmakuStream {
    if (items.isEmpty()) return FoldedDanmakuStream(emptyList(), -1)
    val safeWindowMs = windowMs.coerceAtLeast(0L)

    var sorted = true
    for (i in 1 until items.size) {
        if (items[i].at < items[i - 1].at) {
            sorted = false
            break
        }
    }
    val ordered = if (sorted) items else items.sortedBy { it.at }

    class MutableBucket(
        val text: String,
        val normalizedText: String,
        val firstAt: Long,
        var lastAt: Long,
        val color: Int,
        val mode: Int,
        var count: Int,
    )

    val buckets = ArrayList<MutableBucket>(ordered.size.coerceAtMost(256))
    val latestByNorm = HashMap<String, Int>()

    for (d in ordered) {
        val trimmed = d.text.trim()
        if (trimmed.isEmpty()) continue
        val norm = normalizeDanmakuText(trimmed)
        val existingIdx = latestByNorm[norm]
        if (existingIdx != null) {
            val b = buckets[existingIdx]
            if (d.at - b.firstAt <= safeWindowMs) {
                b.count += 1
                if (d.at > b.lastAt) b.lastAt = d.at
                continue
            }
        }
        latestByNorm[norm] = buckets.size
        buckets +=
            MutableBucket(
                text = trimmed,
                normalizedText = norm,
                firstAt = d.at,
                lastAt = d.at,
                color = d.color,
                mode = d.mode,
                count = 1,
            )
    }

    if (buckets.isEmpty()) return FoldedDanmakuStream(emptyList(), -1)

    val folded =
        buckets.map { b ->
            FoldedDanmaku(
                text = b.text,
                normalizedText = b.normalizedText,
                firstAt = b.firstAt,
                lastAt = b.lastAt,
                color = b.color,
                mode = b.mode,
                count = b.count,
            )
        }

    var activeIdx = -1
    var bestEffectiveAt = Long.MIN_VALUE
    for (i in folded.indices) {
        val item = folded[i]
        if (item.firstAt <= currentTimeMs) {
            val effectiveAt = min(item.lastAt, currentTimeMs)
            if (effectiveAt >= bestEffectiveAt) {
                bestEffectiveAt = effectiveAt
                activeIdx = i
            }
        }
    }

    return FoldedDanmakuStream(items = folded, activeIndex = activeIdx)
}

/** Active intro/recap/credits skip segment detected from media server, chapters, or community DB. */
data class SkipSegment(
    val id: String,
    val label: String,
    val startMs: Long,
    val targetMs: Long,
    val kind: SkipSegmentKind = SkipSegmentKind.INTRO,
    val hasPostCredits: Boolean = false,
)

private val INTRO_CHAPTER_REGEX =
    Regex("""(?i)(?:^|[\s._\-\[(])(intro|opening|op|片头|片头曲|序幕)(?:$|[\s._\-\])0-9])""")
private val RECAP_CHAPTER_REGEX =
    Regex("""(?i)(?:^|[\s._\-\[(])(recap|previously\s+on|前情提要|上集回顾|剧情回顾)(?:$|[\s._\-\])0-9])""")
private val CREDITS_CHAPTER_REGEX =
    Regex("""(?i)(?:^|[\s._\-\[(])(credits|outro|ending|ed|片尾|片尾曲|演职员表)(?:$|[\s._\-\])0-9])""")

private const val SKIP_MIN_SEGMENT_MS = 3_000L
private const val SKIP_ACTIVE_END_MARGIN_MS = 2_000L
private const val POST_CREDITS_MIN_TAIL_MS = 8_000L
private const val INTRO_START_CAP_MIN_MS = 360_000L
private const val INTRO_START_CAP_MAX_MS = 900_000L

/**
 * Maximum start offset allowed for chapter-name `INTRO`/`RECAP` matching:
 * `max(360_000L, min(900_000L, durationMs * 35 / 100))` (supports up to 15 min cold opens on
 * modern TV dramas while capping at 35% of runtime to prevent mid-episode false positives).
 */
fun resolveNamedIntroStartCapMs(durationMs: Long): Long =
    maxOf(INTRO_START_CAP_MIN_MS, minOf(INTRO_START_CAP_MAX_MS, durationMs.coerceAtLeast(0L) * 35L / 100L))

private fun buildOutroSkipSegment(
    startMs: Long,
    explicitEndMs: Long?,
    durationMs: Long,
    idPrefix: String,
    label: String = "跳过片尾",
    requireLateStart: Boolean = true,
): SkipSegment? {
    if (startMs < 0L) return null
    if (explicitEndMs != null && explicitEndMs != OPEN_ENDED_SKIP_SEGMENT_END_MS) {
        if (explicitEndMs <= startMs + SKIP_MIN_SEGMENT_MS) return null
        val hasPostCredits = durationMs > 0L && explicitEndMs < durationMs - POST_CREDITS_MIN_TAIL_MS
        val targetMs =
            when {
                hasPostCredits -> explicitEndMs
                durationMs > 0L -> explicitEndMs.coerceAtMost((durationMs - 1_000L).coerceAtLeast(startMs))
                else -> explicitEndMs
            }
        if (targetMs <= startMs + SKIP_ACTIVE_END_MARGIN_MS) return null
        return SkipSegment(
            id = "$idPrefix:$startMs:$targetMs",
            label = label.ifBlank { "跳过片尾" },
            startMs = startMs,
            targetMs = targetMs,
            kind = SkipSegmentKind.OUTRO,
            hasPostCredits = hasPostCredits,
        )
    }
    if (durationMs <= 0L) return null
    if (requireLateStart) {
        if (durationMs <= 60_000L || startMs < durationMs * 65L / 100L) return null
    } else {
        if (startMs <= 0L || durationMs <= startMs + SKIP_MIN_SEGMENT_MS) return null
    }
    val endTarget = (durationMs - 1_000L).coerceAtLeast(startMs)
    if (endTarget <= startMs + SKIP_ACTIVE_END_MARGIN_MS) return null
    return SkipSegment(
        id = "$idPrefix:$startMs:$endTarget",
        label = label.ifBlank { "跳过片尾" },
        startMs = startMs,
        targetMs = endTarget,
        kind = SkipSegmentKind.OUTRO,
        hasPostCredits = false,
    )
}

private fun resolveMediaSkipSegment(
    seg: MediaSkipSegment,
    durationMs: Long,
    idScope: String,
): SkipSegment? {
    if (seg.startMs < 0L) return null
    return when (seg.kind) {
        SkipSegmentKind.INTRO -> {
            if (seg.endMs <= seg.startMs + SKIP_MIN_SEGMENT_MS) return null
            val endTarget = if (durationMs > 0L) seg.endMs.coerceAtMost(durationMs) else seg.endMs
            if (endTarget <= seg.startMs + SKIP_MIN_SEGMENT_MS) null
            else
                SkipSegment(
                    id = "$idScope:intro:${seg.startMs}:$endTarget",
                    label = seg.label.ifBlank { "跳过片头" },
                    startMs = seg.startMs,
                    targetMs = endTarget,
                    kind = SkipSegmentKind.INTRO,
                    hasPostCredits = false,
                )
        }
        SkipSegmentKind.RECAP -> {
            if (seg.endMs <= seg.startMs + SKIP_MIN_SEGMENT_MS) return null
            val endTarget = if (durationMs > 0L) seg.endMs.coerceAtMost(durationMs) else seg.endMs
            if (endTarget <= seg.startMs + SKIP_MIN_SEGMENT_MS) null
            else
                SkipSegment(
                    id = "$idScope:recap:${seg.startMs}:$endTarget",
                    label = seg.label.ifBlank { "跳过前情提要" },
                    startMs = seg.startMs,
                    targetMs = endTarget,
                    kind = SkipSegmentKind.RECAP,
                    hasPostCredits = false,
                )
        }
        SkipSegmentKind.OUTRO -> {
            val explicitEnd =
                if (seg.endMs == OPEN_ENDED_SKIP_SEGMENT_END_MS) null else seg.endMs
            buildOutroSkipSegment(
                startMs = seg.startMs,
                explicitEndMs = explicitEnd,
                durationMs = durationMs,
                idPrefix = "$idScope:outro",
                label = seg.label.ifBlank { "跳过片尾" },
                requireLateStart = false,
            )
        }
    }
}

private fun communitySourcePriority(source: String): Int =
    when (source.lowercase(Locale.ROOT)) {
        COMMUNITY_SOURCE_INTRODB -> 0
        COMMUNITY_SOURCE_THEINTRODB_V2 -> 1
        else -> 2
    }

/**
 * Pure JVM merger unifying all skip segment sources with strict per-kind priority:
 * 1. Jellyfin `mediaSegments` (official `/MediaSegments/{id}` or legacy Intro Skipper)
 * 2. Emby / Bilibili explicit `Chapter.markerType` (`IntroStart`/`IntroEnd`, `RecapStart`/`RecapEnd`,
 *    `CreditsStart`/`CreditsEnd`)
 * 3. Valid MKV/server chapter names (`Intro/Opening/OP/片头`, `Recap/前情提要`, `Credits/Outro/ED/片尾`)
 * 4. Community crowd-sourced DB (`IntroDB` > `TheIntroDB v2`) filling only missing `SkipSegmentKind`s
 */
@JvmOverloads
fun resolveSkipSegments(
    durationMs: Long,
    chapters: List<Chapter>,
    mediaSegments: List<MediaSkipSegment> = emptyList(),
    communitySegments: List<MediaSkipSegment> = emptyList(),
): List<SkipSegment> {
    val byKind = LinkedHashMap<SkipSegmentKind, MutableList<SkipSegment>>()
    val introStartCapMs = resolveNamedIntroStartCapMs(durationMs)

    // Tier 1: Server-provided MediaSkipSegments (highest priority)
    for (seg in mediaSegments.sortedBy { it.startMs }) {
        val resolved = resolveMediaSkipSegment(seg, durationMs, idScope = "media") ?: continue
        byKind.getOrPut(seg.kind) { mutableListOf() } += resolved
    }

    val ordered = if (chapters.isNotEmpty()) chapters.sortedBy { it.at } else emptyList()

    // Tier 2: Explicit Emby / Bilibili Chapter MarkerType (fills any SkipSegmentKind absent from Tier 1)
    if (ordered.isNotEmpty()) {
        if (SkipSegmentKind.INTRO !in byKind) {
            val introStartIdx = ordered.indexOfFirst { it.markerType.equals("IntroStart", ignoreCase = true) }
            if (introStartIdx >= 0) {
                val introStart = ordered[introStartIdx]
                val introEnd =
                    ordered.firstOrNull {
                        it.markerType.equals("IntroEnd", ignoreCase = true) && it.at > introStart.at + SKIP_MIN_SEGMENT_MS
                    }
                val resolvedTarget =
                    when {
                        introEnd != null -> introEnd.at
                        introStartIdx < ordered.lastIndex -> {
                            val next = ordered[introStartIdx + 1]
                            val segDur = next.at - introStart.at
                            if (introStart.at <= introStartCapMs && segDur in 8_000L..240_000L) next.at else -1L
                        }
                        else -> -1L
                    }
                if (resolvedTarget > introStart.at + SKIP_MIN_SEGMENT_MS) {
                    byKind.getOrPut(SkipSegmentKind.INTRO) { mutableListOf() } +=
                        SkipSegment(
                            id = "intro:${introStart.at}:$resolvedTarget",
                            label = "跳过片头",
                            startMs = introStart.at,
                            targetMs = resolvedTarget,
                            kind = SkipSegmentKind.INTRO,
                            hasPostCredits = false,
                        )
                }
            }
        }

        if (SkipSegmentKind.RECAP !in byKind) {
            val recapStartIdx = ordered.indexOfFirst { it.markerType.equals("RecapStart", ignoreCase = true) }
            if (recapStartIdx >= 0) {
                val recapStart = ordered[recapStartIdx]
                val recapEnd =
                    ordered.firstOrNull {
                        it.markerType.equals("RecapEnd", ignoreCase = true) && it.at > recapStart.at + SKIP_MIN_SEGMENT_MS
                    }
                val resolvedTarget =
                    when {
                        recapEnd != null -> recapEnd.at
                        recapStartIdx < ordered.lastIndex -> {
                            val next = ordered[recapStartIdx + 1]
                            val segDur = next.at - recapStart.at
                            if (recapStart.at <= introStartCapMs && segDur in 8_000L..300_000L) next.at else -1L
                        }
                        else -> -1L
                    }
                if (resolvedTarget > recapStart.at + SKIP_MIN_SEGMENT_MS) {
                    byKind.getOrPut(SkipSegmentKind.RECAP) { mutableListOf() } +=
                        SkipSegment(
                            id = "recap:${recapStart.at}:$resolvedTarget",
                            label = "跳过前情提要",
                            startMs = recapStart.at,
                            targetMs = resolvedTarget,
                            kind = SkipSegmentKind.RECAP,
                            hasPostCredits = false,
                        )
                }
            }
        }

        if (SkipSegmentKind.OUTRO !in byKind) {
            val creditsStart = ordered.lastOrNull { it.markerType.equals("CreditsStart", ignoreCase = true) }
            if (creditsStart != null) {
                val creditsEnd =
                    ordered.firstOrNull {
                        it.markerType.equals("CreditsEnd", ignoreCase = true) &&
                            it.at > creditsStart.at + SKIP_MIN_SEGMENT_MS
                    }
                buildOutroSkipSegment(
                    startMs = creditsStart.at,
                    explicitEndMs = creditsEnd?.at,
                    durationMs = durationMs,
                    idPrefix = "credits",
                )?.let { seg ->
                    byKind.getOrPut(SkipSegmentKind.OUTRO) { mutableListOf() } += seg
                }
            }
        }

        // Tier 3: Standard chapter names (fills any SkipSegmentKind absent from Tiers 1 & 2)
        if (SkipSegmentKind.INTRO !in byKind) {
            for (i in 0 until ordered.lastIndex) {
                val ch = ordered[i]
                val next = ordered[i + 1]
                val segDur = next.at - ch.at
                if (
                    INTRO_CHAPTER_REGEX.containsMatchIn(ch.name.trim()) &&
                        ch.at <= introStartCapMs &&
                        segDur in 8_000L..240_000L
                ) {
                    byKind.getOrPut(SkipSegmentKind.INTRO) { mutableListOf() } +=
                        SkipSegment(
                            id = "intro:${ch.at}:${next.at}",
                            label = "跳过片头",
                            startMs = ch.at,
                            targetMs = next.at,
                            kind = SkipSegmentKind.INTRO,
                            hasPostCredits = false,
                        )
                }
            }
        }

        if (SkipSegmentKind.RECAP !in byKind) {
            for (i in 0 until ordered.lastIndex) {
                val ch = ordered[i]
                val next = ordered[i + 1]
                val segDur = next.at - ch.at
                if (
                    RECAP_CHAPTER_REGEX.containsMatchIn(ch.name.trim()) &&
                        ch.at <= introStartCapMs &&
                        segDur in 8_000L..300_000L
                ) {
                    byKind.getOrPut(SkipSegmentKind.RECAP) { mutableListOf() } +=
                        SkipSegment(
                            id = "recap:${ch.at}:${next.at}",
                            label = "跳过前情提要",
                            startMs = ch.at,
                            targetMs = next.at,
                            kind = SkipSegmentKind.RECAP,
                            hasPostCredits = false,
                        )
                }
            }
        }

        if (SkipSegmentKind.OUTRO !in byKind) {
            val creditsIdx = ordered.indexOfLast { CREDITS_CHAPTER_REGEX.containsMatchIn(it.name.trim()) }
            if (creditsIdx >= 0) {
                val credits = ordered[creditsIdx]
                if (durationMs > 60_000L && credits.at >= durationMs * 65L / 100L) {
                    val nextChapter = ordered.getOrNull(creditsIdx + 1)
                    val explicitEndMs =
                        nextChapter?.at?.takeIf { endAt ->
                            val segDur = endAt - credits.at
                            segDur in 8_000L..600_000L
                        }
                    buildOutroSkipSegment(
                        startMs = credits.at,
                        explicitEndMs = explicitEndMs,
                        durationMs = durationMs,
                        idPrefix = "credits",
                    )?.let { seg ->
                        byKind.getOrPut(SkipSegmentKind.OUTRO) { mutableListOf() } += seg
                    }
                }
            }
        }
    }

    // Tier 4: Community crowd-sourced DB fallback (IntroDB > TheIntroDB v2), strictly filling only
    // SkipSegmentKinds still absent after Tiers 1–3.
    if (communitySegments.isNotEmpty()) {
        val missingKinds = SkipSegmentKind.entries.filterTo(HashSet()) { it !in byKind }
        if (missingKinds.isNotEmpty()) {
            val winningSourceByKind = HashMap<SkipSegmentKind, Int>()
            val ranked =
                communitySegments
                    .filter { it.kind in missingKinds }
                    .sortedWith(
                        compareBy<MediaSkipSegment> { communitySourcePriority(it.source) }
                            .thenBy { it.startMs }
                    )
            for (seg in ranked) {
                val prio = communitySourcePriority(seg.source)
                val existingPrio = winningSourceByKind[seg.kind]
                if (existingPrio != null && prio > existingPrio) continue
                val resolved = resolveMediaSkipSegment(seg, durationMs, idScope = "community") ?: continue
                winningSourceByKind.putIfAbsent(seg.kind, prio)
                byKind.getOrPut(seg.kind) { mutableListOf() } += resolved
            }
        }
    }

    return byKind.values.flatten().sortedBy { it.startMs }
}

/**
 * Pure JVM detector for Jellyfin MediaSegments, Emby/Bilibili `MarkerType`, MKV chapter titles,
 * and community skip segments (`IntroDB` > `TheIntroDB v2`).
 * Keeps 3- and 4-argument compatibility for existing callers.
 */
@JvmOverloads
fun detectActiveSkipSegment(
    positionMs: Long,
    durationMs: Long,
    chapters: List<Chapter>,
    mediaSegments: List<MediaSkipSegment> = emptyList(),
    communitySegments: List<MediaSkipSegment> = emptyList(),
): SkipSegment? {
    if (
        positionMs < 0L ||
            (chapters.isEmpty() && mediaSegments.isEmpty() && communitySegments.isEmpty())
    ) {
        return null
    }
    val resolved = resolveSkipSegments(durationMs, chapters, mediaSegments, communitySegments)
    return resolved.firstOrNull { seg ->
        seg.targetMs > seg.startMs + SKIP_ACTIVE_END_MARGIN_MS &&
            positionMs in seg.startMs until (seg.targetMs - SKIP_ACTIVE_END_MARGIN_MS)
    }
}

/**
 * Decides whether clicking "跳过片尾" should advance directly to the next episode instead of
 * seeking to `segment.targetMs` (always seeks when `hasPostCredits == true` so viewers never
 * miss post-credits scenes).
 */
fun shouldSkipOutroAdvanceToNextEpisode(
    segment: SkipSegment,
    hasAutoNextCandidate: Boolean,
): Boolean =
    segment.kind == SkipSegmentKind.OUTRO &&
        !segment.hasPostCredits &&
        hasAutoNextCandidate

/** Pure JVM resolver for top-right cinema activation toast (Dolby Vision / Atmos / HDR / 3D MVC). */
data class PlaybackActivationToast(
    val hdrKind: dev.njzy.purevideo.player.HdrBadgeKind,
    val hasAtmos: Boolean,
    val isMvc3d: Boolean,
)

fun resolvePlaybackActivationToast(
    hdrKind: dev.njzy.purevideo.player.HdrBadgeKind,
    hasAtmos: Boolean,
    isMvc3d: Boolean,
): PlaybackActivationToast? {
    val effectiveHdr = if (isMvc3d) dev.njzy.purevideo.player.HdrBadgeKind.NONE else hdrKind
    if (effectiveHdr == dev.njzy.purevideo.player.HdrBadgeKind.NONE && !hasAtmos && !isMvc3d) {
        return null
    }
    return PlaybackActivationToast(
        hdrKind = effectiveHdr,
        hasAtmos = hasAtmos,
        isMvc3d = isMvc3d,
    )
}

internal const val ACTIVATION_TOAST_DURATION_MS = 4_200L

/**
 * Pure JVM state machine decoupling top-right activation toast triggering from its 4.2s auto-hide
 * timer so transient buffering (`toastReady` flicker) can never cancel dismissal and pin the badge.
 */
data class ActivationToastState(
    val lastShownSig: String = "",
    val activeSpec: PlaybackActivationToast? = null,
    val visible: Boolean = false,
    val showSeq: Int = 0,
)

fun reduceActivationToastTrigger(
    state: ActivationToastState,
    toastReady: Boolean,
    toastSpec: PlaybackActivationToast?,
): ActivationToastState {
    if (!toastReady || toastSpec == null) return state
    val sig = "${toastSpec.hdrKind}:${toastSpec.hasAtmos}:${toastSpec.isMvc3d}"
    if (sig == state.lastShownSig) return state
    return state.copy(
        lastShownSig = sig,
        activeSpec = toastSpec,
        visible = true,
        showSeq = state.showSeq + 1,
    )
}

fun reduceActivationToastTimeout(
    state: ActivationToastState,
    expectedShowSeq: Int,
): ActivationToastState {
    if (!state.visible || state.showSeq != expectedShowSeq) return state
    return state.copy(visible = false)
}

internal const val PRE_END_AUTO_NEXT_MIN_DURATION_MS = 8_000L
internal const val PRE_END_AUTO_NEXT_WINDOW_MS = 5_000L
internal const val SHORT_VIDEO_POST_END_COUNTDOWN_SEC = 3

/**
 * Pure JVM pre-end auto-next countdown resolver:
 * During the final 5 real-time seconds of playback (`durationMs >= 8s`), returns `5..1` (taking
 * current [playSpeed] into account) so the countdown card appears seamlessly ahead of playback end
 * and auto-suppresses the lower-right `跳过片尾` pill. Returns `0` otherwise.
 */
fun resolvePreEndAutoNextCountdownSec(
    positionMs: Long,
    durationMs: Long,
    playSpeed: Float,
    enabled: Boolean,
    hasCandidate: Boolean,
    dismissed: Boolean,
    isLive: Boolean,
    hasError: Boolean,
    isLoading: Boolean,
): Int {
    if (!enabled || !hasCandidate || dismissed || isLive || hasError || isLoading) return 0
    if (durationMs < PRE_END_AUTO_NEXT_MIN_DURATION_MS) return 0
    val safePos = positionMs.coerceAtLeast(0L)
    val remainingContentMs = (durationMs - safePos).coerceAtLeast(0L)
    if (remainingContentMs <= 0L) return 0
    val speed = dev.njzy.purevideo.core.model.sanitizePlaybackSpeed(playSpeed)
    val realRemainingMs = kotlin.math.round(remainingContentMs.toDouble() / speed.toDouble()).toLong()
    if (realRemainingMs !in 1L..PRE_END_AUTO_NEXT_WINDOW_MS) return 0
    return kotlin.math.ceil(realRemainingMs / 1000.0).toInt().coerceIn(1, 5)
}

/**
 * Returns `true` when an explicit user `seek(targetMs)` moves playback back out of the final 5s
 * pre-end window (or back to `0ms` / short videos), resetting a prior "取消" dismissal cleanly.
 */
fun shouldResetAutoNextDismissalOnSeek(
    targetMs: Long,
    durationMs: Long,
    playSpeed: Float,
): Boolean {
    if (targetMs <= 0L || durationMs < PRE_END_AUTO_NEXT_MIN_DURATION_MS) return true
    val remContentMs = (durationMs - targetMs).coerceAtLeast(0L)
    val speed = dev.njzy.purevideo.core.model.sanitizePlaybackSpeed(playSpeed)
    val realRemMs = kotlin.math.round(remContentMs.toDouble() / speed.toDouble()).toLong()
    return realRemMs > PRE_END_AUTO_NEXT_WINDOW_MS
}
